package app.oriel.core.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.SocketTimeoutException

/** What a server said, read whole. */
class Answer(val status: Int, val retryAfter: Long?, val text: String)

/** How the way to YouTube is doing, going by how soon it answers. */
enum class Pace { FAST, FAIR, SLOW }

/**
 * The way to YouTube: whether it's answering, how soon, and what to do when it goes quiet.
 *
 * A phone's connection often dies without a word (a lift, a hand-over between masts), and a
 * socket left like that only fails at its timeout. So a read that hasn't begun to be answered
 * well past the usual time is asked again on a fresh connection beside the first, and whichever
 * answers first is used. [onStall] is called when that was the fresh one.
 */
class Link(
    private val deadlineMs: Long = 15_000L,
    private val patience: LongRange = 1_500L..6_000L,
    private val onStall: () -> Unit = {},
) {
    private val _answering = MutableStateFlow(true)

    /** False from a request that got no answer until one that does. */
    val answering: StateFlow<Boolean> = _answering.asStateFlow()

    /** When a request last went unanswered, by [System.nanoTime] in ms; null if none has. */
    @Volatile
    var failedAt: Long? = null
        private set

    @Volatile
    private var usual: Double? = null
    private val spares = Semaphore(SPARES)

    /** The usual time to an answer's first byte, ms; null until there's been one. */
    val latencyMs: Long? get() = usual?.toLong()

    val pace: Pace
        get() = when {
            !_answering.value -> Pace.SLOW
            else -> usual.let { if (it == null) Pace.FAIR else if (it < FAST_MS) Pace.FAST else if (it > SLOW_MS) Pace.SLOW else Pace.FAIR }
        }

    /**
     * [ms] made longer over a slow line, up to [most] times: a wait that's enough on a fast one
     * cuts off an answer that's only slow in coming, and asking another client meanwhile makes
     * both slower still.
     */
    fun patient(ms: Long, most: Int = 3): Long = usual?.let { (ms * it / FAST_MS).toLong().coerceIn(ms, ms * most) } ?: ms

    /** Forgets how the last network did. */
    fun reset() { usual = null }

    /** An answer began, after [tookMs] if that says anything of the usual time. */
    fun answered(tookMs: Long? = null) {
        if (tookMs != null) usual = usual?.let { it + (tookMs - it) * WEIGHT } ?: tookMs.toDouble()
        _answering.value = true
    }

    fun failed() {
        failedAt = now()
        _answering.value = false
    }

    private fun patienceMs(): Long = usual?.let { (it * 3).toLong().coerceIn(patience) } ?: ((patience.first + patience.last) / 3)

    /**
     * [send]s a request, on a spare connection when told to, calling back as its answer begins.
     * With [again], it may be sent twice: only for what's safe to ask twice.
     */
    suspend fun ask(again: Boolean, send: suspend (spare: Boolean, begun: () -> Unit) -> Answer): Answer = try {
        race(again, send)
    } catch (e: IOException) {
        failed()
        throw e
    }

    private suspend fun race(again: Boolean, send: suspend (Boolean, () -> Unit) -> Answer): Answer = coroutineScope {
        val begun = CompletableDeferred<Unit>()
        fun go(spare: Boolean): Deferred<Result<Answer>> {
            val from = now()
            return async {
                try {
                    Result.success(send(spare) { answered(now() - from); begun.complete(Unit) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
        val first = go(spare = false)
        val wait = if (again) patienceMs().coerceAtMost(deadlineMs) else deadlineMs
        var spare: Deferred<Result<Answer>>? = null
        if (!heard(wait, begun, first) && again && spares.tryAcquire()) {
            spare = go(spare = true).also { it.invokeOnCompletion { spares.release() } }
        }
        if (!begun.isCompleted && !heard(deadlineMs - if (again) wait else 0L, begun, first, spare)) {
            first.cancel()
            spare?.cancel()
            throw SocketTimeoutException("No answer")
        }
        spare?.let { sooner(first, it) } ?: first.await().getOrThrow()
    }

    /** What the first of the two to be answered says, the other let go. */
    private suspend fun sooner(first: Deferred<Result<Answer>>, second: Deferred<Result<Answer>>): Answer {
        val (won, other) = select<Pair<Deferred<Result<Answer>>, Deferred<Result<Answer>>>> {
            first.onAwait { first to second }
            second.onAwait { second to first }
        }
        val result = won.await()
        if (result.isFailure) return other.await().getOrThrow()
        other.cancel()
        if (won === second) onStall()
        return result.getOrThrow()
    }

    /** Whether within [ms] an answer began, or one of [calls] was over. */
    private suspend fun heard(ms: Long, begun: Deferred<Unit>, vararg calls: Deferred<Result<Answer>>?): Boolean =
        withTimeoutOrNull(ms) {
            select {
                begun.onAwait { }
                calls.forEach { c -> c?.onAwait { } }
            }
            true
        } ?: false

    companion object {
        private const val SPARES = 3
        private const val WEIGHT = 0.3
        private const val FAST_MS = 1_000.0
        private const val SLOW_MS = 2_500.0

        internal fun now() = System.nanoTime() / 1_000_000
    }
}
