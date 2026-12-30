package app.oriel.ui.player

import androidx.compose.runtime.Stable
import app.oriel.core.YouTube
import app.oriel.core.liveChat
import app.oriel.core.model.ChatMessage
import app.oriel.core.model.ChatPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

data class LiveChatState(
    /** The newest first. */
    val messages: List<ChatMessage> = emptyList(),
    val loading: Boolean = true,
    val failed: Boolean = false,
    val over: Boolean = false,
)

/** The chat of the stream on the page. It's only asked for while someone is reading it. */
@Stable
class LiveChatModel(private val yt: YouTube, private val retryMs: Long = 2_000L) {
    private val _state = MutableStateFlow(LiveChatState())
    val state: StateFlow<LiveChatState> = _state.asStateFlow()

    /** The token of the chat [state] is of, and the one that asks for what comes next in it: null once it's over. */
    private var opened: String? = null
    private var next: String? = null

    fun clear() = show(null, LiveChatState())

    /** Shows [state] as the chat [token] opens, already over, for screenshots. */
    @androidx.annotation.VisibleForTesting
    internal fun preview(token: String, state: LiveChatState) = show(token, state)

    private fun show(token: String?, state: LiveChatState) {
        opened = token
        next = null
        _state.value = state
    }

    /** Keeps up with the chat [token] opens, from where it had got to, until it ends, fails, or this is cancelled. */
    suspend fun follow(token: String) {
        if (opened != token) {
            show(token, LiveChatState())
            next = token
        }
        var misses = 0
        if (next != null) _state.update { it.copy(loading = it.messages.isEmpty(), failed = false) }
        while (true) {
            val from = next ?: break
            val page = try {
                withContext(Dispatchers.IO) { yt.liveChat(from) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (opened != token) return
                if (++misses < MISSES) {
                    delay(retryMs * misses)
                    continue
                }
                // Where it had got to may be what YouTube no longer takes: trying again starts from the page's own.
                next = token
                return _state.update { it.copy(loading = false, failed = true) }
            }
            // Another stream's chat was opened while this was on its way.
            if (opened != token) return
            misses = 0
            next = page.continuation
            _state.update { it.copy(messages = it.messages.with(page), loading = false, over = page.continuation == null) }
            if (page.continuation != null) delay(page.waitMs)
        }
    }

    private companion object {
        const val MISSES = 4
    }
}

private const val KEPT = 250

/** The newest-first list after [page]: what's new on top, what was taken down gone, the oldest let go. */
internal fun List<ChatMessage>.with(page: ChatPage): List<ChatMessage> =
    (page.messages.asReversed() + this).distinctBy { it.id }
        .filter { it.id !in page.removedIds && it.channelId !in page.removedAuthors }
        .take(KEPT)
