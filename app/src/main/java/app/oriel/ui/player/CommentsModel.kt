package app.oriel.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.oriel.core.YouTube
import app.oriel.core.deleteComment
import app.oriel.core.editComment
import app.oriel.core.model.AccountInfo
import app.oriel.core.model.Comment
import app.oriel.core.model.CommentsPage
import app.oriel.core.model.SortOption
import app.oriel.core.parse.CommentRefused
import app.oriel.core.writeComment
import app.oriel.core.writeReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CommentsState(
    val loading: Boolean = false,
    val page: CommentsPage? = null,
    val comments: List<Comment> = emptyList(),
    val continuation: String? = null,
    val loadingMore: Boolean = false,
    /** The next page failed: the list then ends in Try again rather than asking over and over. */
    val moreFailed: Boolean = false,
    val sort: List<SortOption> = emptyList(),
    val error: String? = null,
    /** The last load failed (rather than the comments being off): [error] then offers Try again. */
    val failed: Boolean = false,
    /** The comment whose replies are open under it, and those replies. */
    val thread: Comment? = null,
    val replies: List<Comment> = emptyList(),
    val repliesContinuation: String? = null,
    val loadingReplies: Boolean = false,
    val repliesFailed: Boolean = false,
    /** The comment being answered; null while what's written is a comment of its own. */
    val answering: Comment? = null,
    /** The comment of the account's own being changed; what's written then replaces it. */
    val editing: Comment? = null,
    val sending: Boolean = false,
)

/** The comments under one video or Short: their order, their pages, and one open thread of replies. */
@Stable
class CommentsModel(private val yt: YouTube, private val scope: CoroutineScope, private val preferBrowse: Boolean = false) {
    private val _state = MutableStateFlow(CommentsState())
    val state: StateFlow<CommentsState> = _state.asStateFlow()

    // Tracked so a new video, order or thread cancels them: a late answer would land on whatever is shown by then.
    private var job: Job? = null
    private var moreJob: Job? = null
    private var repliesJob: Job? = null
    private var firstToken: String? = null

    /** What's being written. Kept while the panel is closed, gone with the video. */
    var draft by mutableStateOf(TextFieldValue())

    /** What was being written, and to whom, when an edit began: back once the edit is over. */
    private var aside: Pair<TextFieldValue, Comment?>? = null

    fun clear(to: CommentsState = CommentsState()) {
        job?.cancel()
        moreJob?.cancel()
        repliesJob?.cancel()
        firstToken = null
        draft = TextFieldValue()
        aside = null
        _state.value = to
    }

    /** Loads the comments behind [token]; [sort] is the orders to offer if the page doesn't say. */
    fun load(token: String?, sort: List<SortOption> = emptyList()) {
        firstToken = token
        fetch(token ?: return _state.update { CommentsState(error = "Comments are turned off") }, sort)
    }

    /** [previousSort] is the orders as they were before a change of order, put back if it fails. */
    private fun fetch(token: String, sort: List<SortOption>, previousSort: List<SortOption>? = null) {
        job?.cancel()
        // A page of the old order mustn't be appended to the new list.
        moreJob?.cancel()
        closeReplies()
        _state.update { it.copy(loading = true, loadingMore = false, moreFailed = false, error = null, failed = false, comments = if (it.sort.isEmpty()) emptyList() else it.comments) }
        job = scope.launch {
            val p = ask(token)
            if (p == null) {
                _state.update { it.copy(loading = false, failed = true, error = "Couldn't load comments", sort = previousSort ?: it.sort) }
            } else {
                _state.update {
                    CommentsState(page = p, comments = p.comments, continuation = p.continuation,
                        sort = p.sort.ifEmpty { it.sort }.ifEmpty { sort }, error = p.disabledReason, answering = it.answering, editing = it.editing, sending = it.sending)
                }
            }
        }
    }

    private suspend fun ask(token: String): CommentsPage? = withContext(Dispatchers.IO) {
        runCatching { if (preferBrowse) yt.postComments(token) else yt.comments(token) }.getOrNull()
    }

    fun loadMore() {
        val token = _state.value.continuation ?: return
        if (_state.value.loadingMore) return
        _state.update { it.copy(loadingMore = true, moreFailed = false) }
        moreJob = scope.launch {
            val more = ask(token)
            _state.update {
                if (it.continuation != token) it
                else if (more == null) it.copy(loadingMore = false, moreFailed = true)
                else it.copy(comments = (it.comments + more.comments).distinctBy { c -> c.id }, continuation = more.continuation, loadingMore = false)
            }
        }
    }

    fun sort(option: SortOption) {
        val before = _state.value.sort
        _state.update { it.copy(sort = it.sort.map { s -> s.copy(selected = s.token == option.token) }) }
        fetch(option.token, before, previousSort = before)
    }

    /** Tries the last load again, in the order that's selected. */
    fun retry() {
        val s = _state.value.sort
        load(s.firstOrNull { it.selected }?.token ?: firstToken, s)
    }

    fun openReplies(comment: Comment) {
        val token = comment.repliesToken ?: return
        repliesJob?.cancel()
        _state.update { it.copy(thread = comment, replies = emptyList(), repliesContinuation = null, loadingReplies = true, repliesFailed = false) }
        repliesJob = scope.launch { addReplies(comment.id, token) }
    }

    fun loadMoreReplies() {
        val c = _state.value
        val token = c.repliesContinuation ?: return
        val thread = c.thread ?: return
        if (c.loadingReplies) return
        _state.update { it.copy(loadingReplies = true, repliesFailed = false) }
        repliesJob = scope.launch { addReplies(thread.id, token) }
    }

    private suspend fun addReplies(threadId: String, token: String) {
        val page = ask(token)
        // Another thread may have been opened meanwhile; these aren't its replies.
        _state.update {
            when {
                it.thread?.id != threadId -> it
                page == null -> it.copy(loadingReplies = false, repliesFailed = true)
                else -> it.copy(replies = (it.replies + page.comments).distinctBy { c -> c.id }, repliesContinuation = page.continuation, loadingReplies = false)
            }
        }
    }

    fun closeReplies() {
        repliesJob?.cancel()
        _state.update { it.copy(thread = null, replies = emptyList(), repliesContinuation = null, loadingReplies = false, repliesFailed = false) }
    }

    // ---- writing ---------------------------------------------------------------------------

    /** Turns what's written into an answer to [comment], or with null back into a comment. */
    fun answer(comment: Comment?) {
        if (_state.value.editing != null) edit(null)
        val before = _state.value.answering?.let(::mention).orEmpty()
        val mention = comment?.let(::mention).orEmpty()
        val text = mention + draft.text.removePrefix(before)
        draft = TextFieldValue(text, TextRange(text.length))
        _state.update { it.copy(answering = comment) }
    }

    /** Puts [comment]'s own words up to be changed, or with null puts them away. */
    fun edit(comment: Comment?) {
        val now = _state.value
        if (comment != null && now.editing == null) aside = draft to now.answering
        val back = aside.takeIf { comment == null }
        if (comment == null) aside = null
        val text = comment?.let { it.editText ?: it.text }
        draft = if (text != null) TextFieldValue(text, TextRange(text.length)) else back?.first ?: TextFieldValue()
        _state.update { it.copy(editing = comment, answering = back?.second) }
    }

    /** Back to a comment of one's own, from an answer or an edit. */
    fun stop() = if (_state.value.editing != null) edit(null) else answer(null)

    private fun change(comment: Comment, text: String, onDone: (String?) -> Unit) = ask(onDone, "Couldn't change your comment", { yt.editComment(comment, text) }) {
        _state.update { s ->
            fun Comment.changed() = if (id == comment.id) copy(text = text, editText = editText?.let { text }) else this
            s.copy(comments = s.comments.map { it.changed() }, replies = s.replies.map { it.changed() }, thread = s.thread?.changed())
        }
        edit(null)
    }

    /** Takes down [comment], the account's own. [onDone] hears null once it's gone, or why it isn't. */
    fun delete(comment: Comment, onDone: (String?) -> Unit) = ask(onDone, "Couldn't delete your comment", { yt.deleteComment(comment) }) {
        if (_state.value.editing?.id == comment.id) edit(null)
        if (_state.value.answering?.id == comment.id) answer(null)
        if (_state.value.thread?.id == comment.id) closeReplies()
        _state.update { s ->
            val parent = s.thread?.id.takeIf { s.replies.any { it.id == comment.id } }
            s.copy(
                comments = s.comments.mapNotNull { if (it.id == comment.id) null else if (it.id == parent) it.copy(replyCount = (it.replyCount - 1).coerceAtLeast(0)) else it },
                replies = s.replies.filter { it.id != comment.id },
            )
        }
    }

    /** Has YouTube do [what], seen through once asked; [then] shows it, if these are still the same comments. */
    private fun ask(onDone: (String?) -> Unit, failure: String, what: suspend () -> Unit, then: () -> Unit) {
        if (_state.value.sending) return onDone("Still sending the last one")
        val page = firstToken
        _state.update { it.copy(sending = true) }
        scope.launch {
            val done = withContext(Dispatchers.IO + NonCancellable) { runCatching { what() } }
            if (firstToken != page) return@launch
            if (done.isSuccess) then()
            _state.update { it.copy(sending = false) }
            onDone(done.exceptionOrNull()?.let { (it as? CommentRefused)?.message ?: failure })
        }
    }

    /** An answer to a reply sits in the same thread, so it names who it's for. */
    private fun mention(comment: Comment) = if (comment.isReply) "@${comment.author.removePrefix("@")} " else ""

    /** Sends what's written as [me]. [onDone] hears null once it's up, or why it isn't; the words are kept then. */
    fun send(me: AccountInfo?, onDone: (String?) -> Unit) {
        val now = _state.value
        val text = draft.text.trim()
        if (now.editing != null) return if (text.isEmpty()) Unit else change(now.editing, text, onDone)
        val to = now.answering
        val token = (if (to != null) to.replyToken else now.page?.writeToken) ?: return
        if (text.isEmpty() || now.sending) return
        val page = firstToken
        _state.update { it.copy(sending = true) }
        scope.launch {
            // Once asked for it's seen through: closing the comments doesn't leave it half sent.
            val sent = withContext(Dispatchers.IO + NonCancellable) {
                runCatching { if (to != null) yt.writeReply(token, text) else yt.writeComment(token, text) }
            }
            if (firstToken != page) return@launch
            sent.onSuccess { put(it ?: written(text, me, to != null), to); draft = TextFieldValue() }
            _state.update { it.copy(sending = false, answering = if (sent.isSuccess) null else it.answering) }
            onDone(sent.exceptionOrNull()?.let { (it as? CommentRefused)?.message ?: "Couldn't post your comment" })
        }
    }

    /** Shows [mine] where it was written: first of the comments, or last in the thread it answers. */
    private fun put(mine: Comment, to: Comment?) = _state.update { s ->
        if (to == null) return@update s.copy(comments = listOf(mine) + s.comments, error = null)
        val open = s.thread
        val inOpen = open != null && (open.id == to.id || s.replies.any { it.id == to.id })
        val parent = if (inOpen) open else to
        val counted = s.comments.map { if (it.id == parent.id) it.copy(replyCount = it.replyCount + 1) else it }
        if (inOpen) s.copy(comments = counted, replies = s.replies + mine)
        else s.copy(comments = counted, thread = parent, replies = listOf(mine), repliesContinuation = parent.repliesToken, loadingReplies = false, repliesFailed = false)
    }

    private fun written(text: String, me: AccountInfo?, reply: Boolean) =
        Comment("mine${System.nanoTime()}", me?.handle ?: me?.name.orEmpty(), me?.avatar, text = text, published = "Just now", isReply = reply)
}
