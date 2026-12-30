package app.oriel.data

import app.oriel.core.YouTube
import app.oriel.core.net.Pace
import app.oriel.core.reach
import app.oriel.util.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * Whether YouTube can be reached, put together from what Android says of the network and from
 * whether requests are answered. The one place that keeps trying while it can't be: pages that
 * failed wait here ([resumed]) rather than each asking on a timer of its own.
 *
 * After T3 Code's connection supervisor (one owner of retries, growing jittered waits, a probe on
 * coming back to the app); none of its code is used.
 */
class Connection(private val network: NetworkMonitor, private val yt: () -> YouTube, private val scope: CoroutineScope) {
    enum class State { ONLINE, RECONNECTING, OFFLINE }

    private val _state = MutableStateFlow(State.ONLINE)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Set while the app is on screen: nothing is tried behind the reader's back. */
    private val shown = MutableStateFlow(true)
    private val nudge = Channel<Unit>(Channel.CONFLATED)

    /** How many are in [reached]: for them it's tried with the app out of sight too. */
    private val waiting = MutableStateFlow(0)

    @Volatile
    private var started: YouTube? = null
    private var hiddenAt = 0L
    private var resumes = 0
    private var resumedAt = 0L
    private var doubtedAt = 0L

    /** Time enough for more than what's asked for: a fast answer lately, on a network that isn't counted by the byte. */
    val roomy: Boolean get() = started?.link?.pace == Pace.FAST && !network.metered.value

    /** Something has been answered here, and not slowly. */
    val steady: Boolean get() = started?.link?.let { it.latencyMs != null && it.pace != Pace.SLOW } == true

    /** Answering, but slowly: pictures come small, so there are some. */
    val crawling: Boolean get() = started?.link?.let { it.answering.value && it.pace == Pace.SLOW } == true

    /** Called off the main thread: the first use of [yt] builds it. */
    fun start() {
        val link = yt().also { started = it }.link
        scope.launch {
            combine(network.online, link.answering) { online, answering ->
                if (!online) State.OFFLINE else if (!answering) State.RECONNECTING else State.ONLINE
            }.collect { _state.value = it }
        }
        scope.launch {
            while (true) {
                link.answering.first { !it }
                var tries = 0
                while (!link.answering.value) {
                    combine(shown, waiting) { front, waiters -> front || waiters > 0 }.first { it }
                    // Android can be wrong about being offline, so it's tried even then, only less often.
                    val wait = WAITS[tries.coerceAtMost(WAITS.lastIndex)] * if (network.online.value) 1 else 2
                    if (withTimeoutOrNull(jittered(wait)) { nudge.receive() } != null) tries = 0 else tries++
                    if (!link.answering.value) yt().reach()
                }
            }
        }
        scope.launch {
            var before = network.online.value
            network.online.collect { online -> if (online && !before) recheck(); before = online }
        }
        scope.launch { runCatching { yt().reach(PICTURES) } }
    }

    /** The app came to the front, or left it. After a while away the kept connections are often dead: found out now, not by the first tap. */
    fun onShown(front: Boolean) {
        shown.value = front
        val now = System.nanoTime() / 1_000_000
        if (!front) hiddenAt = now
        else if (hiddenAt > 0L && now - hiddenAt > AWAY_MS) recheck()
    }

    /** The default network became another one: what's pooled belongs to the last. */
    fun onSwitch() {
        val yt = started ?: return
        yt.dropConnections()
        yt.link.reset()
        recheck()
    }

    private fun recheck() {
        val yt = started ?: return
        nudge.trySend(Unit)
        if (yt.link.answering.value) scope.launch { runCatching { yt.reach() } }
    }

    /**
     * Returns when a page that failed is worth asking for again without being told to: once
     * YouTube answers, and after longer and longer if that hasn't helped lately. Never returns for
     * a failure that wasn't the connection's.
     */
    suspend fun resumed() {
        val link = started?.link
        val failed = link?.failedAt ?: 0L
        val recent = link != null && failed > 0L && System.nanoTime() / 1_000_000 - failed < RECENT_MS
        if (!recent) state.first { it != State.ONLINE }
        state.first { it == State.ONLINE }
        shown.first { it }
        val now = System.nanoTime() / 1_000_000
        if (now - resumedAt > CALM_MS) resumes = 0
        // Everything on the page that failed goes at once, as one try.
        if (now - resumedAt > TOGETHER_MS) { resumes++; resumedAt = now }
        delay(jittered(RESUMES[(resumes - 1).coerceIn(0, RESUMES.lastIndex)]))
    }

    /** Whether YouTube answers right now. */
    suspend fun reaches(): Boolean = started?.reach() ?: true

    /**
     * Returns once there's a network and YouTube answers on it. For playback, which goes on with
     * the app out of sight: while something waits here, it's tried for even then.
     */
    suspend fun reached() {
        val link = started?.link
        if (link == null) {
            network.online.first { it }
            return
        }
        waiting.update { it + 1 }
        try {
            combine(network.online, link.answering) { online, answering -> online && answering }.first { it }
        } finally {
            waiting.update { it - 1 }
        }
    }

    /**
     * Returns when a picture that didn't arrive is worth asking for again, for the [tries]th time:
     * a little later each time, and not before YouTube answers.
     */
    suspend fun pictureAgain(tries: Int) {
        // Pictures aren't asked for through the link, so it's asked whether that's what went.
        val now = System.nanoTime() / 1_000_000
        if (now - doubtedAt > DOUBT_MS) { doubtedAt = now; recheck() }
        delay(jittered(PICTURES_AGAIN[tries.coerceIn(0, PICTURES_AGAIN.lastIndex)]))
        shown.first { it }
        started?.link?.answering?.first { it }
    }

    private fun jittered(ms: Long) = ms * 3 / 4 + Random.nextLong(ms / 2 + 1)

    private companion object {
        const val PICTURES = "i.ytimg.com"
        const val AWAY_MS = 20_000L
        const val RECENT_MS = 12_000L
        const val CALM_MS = 90_000L
        const val TOGETHER_MS = 1_000L
        const val DOUBT_MS = 10_000L
        val WAITS = longArrayOf(1_000, 2_000, 4_000, 8_000, 16_000, 30_000)
        val RESUMES = longArrayOf(200, 3_000, 8_000, 20_000, 45_000)
        val PICTURES_AGAIN = longArrayOf(1_500, 6_000, 20_000)
    }
}
