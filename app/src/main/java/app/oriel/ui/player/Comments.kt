package app.oriel.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Comment
import app.oriel.core.model.SortOption
import app.oriel.ui.AlertAction
import app.oriel.ui.AlertSpec
import app.oriel.ui.AppState
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.LoadingRow
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SegmentedControl
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SkeletonLine
import app.oriel.ui.components.VerifiedBadge
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.shimmer
import app.oriel.ui.components.toPx
import app.oriel.ui.components.veil
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.NoticeRow
import app.oriel.ui.theme.HeartRed
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.motion

private fun orderName(title: String): String = when {
    title.startsWith("New", ignoreCase = true) -> "New"
    title.startsWith("Top", ignoreCase = true) -> "Top"
    else -> title
}

/** What a comment's taps do; [onTime] is null where there's no video to seek (a Short loops). */
@Stable
internal class CommentTaps(val text: TextTaps, val onAuthor: (String) -> Unit, val onReplies: (Comment) -> Unit, val onAnswer: (Comment) -> Unit, val onOwn: (Comment) -> Unit)

/**
 * The comments under a video or a Short: their order, then each beside its author's face. Replies open in place, under their comment. [clock] adds Timed: the comments
 * that name a moment, in the video's order, following it as it plays.
 */
@Composable
internal fun CommentList(app: AppState, model: CommentsModel, list: LazyListState, creator: String?, clock: CommentClock? = null) {
    val c by model.state.collectAsState()
    val timed = remember(c.comments, clock) { if (clock == null) emptyList() else timed(c.comments, clock.duration) }
    var byTime by rememberSaveable { mutableStateOf(false) }
    val showTimed = byTime && timed.isNotEmpty()
    val nearEnd by remember(list) { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 5 } == true } }
    // By time, more are only fetched when asked: most comments name no moment, so the end would never be reached.
    LaunchedEffect(nearEnd, c.continuation, c.moreFailed, showTimed) { if (nearEnd && !showTimed && !c.moreFailed) model.loadMore() }
    val shown = if (showTimed) timed.map { it.comment } else c.comments
    val taps = remember(app, model, clock) {
        CommentTaps(
            TextTaps(onTime = { clock?.seek?.invoke(it) }, onLink = { if (!app.openLink(it)) app.openExternally(it) }),
            onAuthor = { app.openChannel(it) },
            onReplies = { if (model.state.value.thread?.id == it.id) model.closeReplies() else model.openReplies(it) },
            onAnswer = model::answer,
            onOwn = { changeOwn(app, model, it) },
        )
    }
    Column(Modifier.fillMaxSize()) {
        Orders(c.sort, timed.isNotEmpty(), showTimed, onTimed = { byTime = true }) { byTime = false; if (!it.selected) model.sort(it) }
        if (showTimed && clock != null) {
            CommentRidge(timed, clock)
            FollowClock(timed, clock, list)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp)) {
            if (c.comments.isEmpty()) noComments(c, model) else threads(shown, c, creator, taps, model)
            commentsEnd(c, showTimed, model)
        }
        CommentWriter(app, model) { byTime = false; list.animateScrollToItem(0) }
    }
}

/** What the account can do with a comment it wrote. Deleting can't be undone, so it's asked about by itself. */
private fun changeOwn(app: AppState, model: CommentsModel, comment: Comment) {
    val delete = AlertSpec("Delete this comment?", comment.text.take(120), listOf(
        AlertAction("Delete", destructive = true) { model.delete(comment) { failure -> app.notice(failure ?: "Comment deleted") } },
        AlertAction("Cancel", emphasized = true),
    ))
    app.alert = AlertSpec("Your comment", comment.text.take(120), listOf(
        AlertAction("Edit") { model.edit(comment) },
        AlertAction("Delete", destructive = true) { app.alert = delete },
        AlertAction("Cancel", emphasized = true),
    ))
}

/** Those of [comments] that name a moment in the video, in its order. */
private fun timed(comments: List<Comment>, duration: Long): List<TimedComment> =
    comments.mapNotNull { x -> moments(x.text).firstOrNull { it <= duration }?.let { TimedComment(x, it) } }.sortedBy { it.at }

private fun LazyListScope.commentsEnd(c: CommentsState, showTimed: Boolean, model: CommentsModel) = when {
    c.moreFailed -> item(key = "more-failed") { NoticeRow("Couldn't load more.", action = "Try again", onAction = model::loadMore) }
    c.loadingMore -> item(key = "more") { LoadingRow() }
    showTimed && c.continuation != null -> item(key = "look") { SheetActions(listOf("Look through more comments" to model::loadMore)) }
    else -> Unit
}

private fun LazyListScope.noComments(c: CommentsState, model: CommentsModel) = when {
    c.loading -> items(6, key = { "sk$it" }) { CommentSkeleton() }
    c.error != null -> item(key = "error") { MessageState(c.error, action = if (c.failed) "Try again" else null, onAction = model::retry) }
    else -> item(key = "empty") { MessageState("No comments yet.") }
}

@Composable
private fun Orders(sort: List<SortOption>, canTime: Boolean, timed: Boolean, onTimed: () -> Unit, onSort: (SortOption) -> Unit) {
    // Null stands for Timed, which is the app's own order rather than one the page offers.
    val options: List<SortOption?> = if (canTime) sort + null else sort
    if (options.size < 2) return
    SegmentedControl(
        options, if (timed) null else sort.firstOrNull { it.selected } ?: sort.firstOrNull(), { it?.let { o -> orderName(o.title) } ?: "Timed" },
        onSelect = { if (it == null) onTimed() else onSort(it) },
        modifier = Modifier.padding(horizontal = SHEET_GUTTER - 4.dp).padding(bottom = 8.dp).height(40.dp),
    )
}

private fun LazyListScope.threads(shown: List<Comment>, c: CommentsState, creator: String?, taps: CommentTaps, model: CommentsModel) {
    shown.forEach { comment ->
        val open = c.thread?.id == comment.id
        item(key = comment.id, contentType = "comment") { CommentRow(comment, creator, open, taps, feedItem()) }
        if (!open) return@forEach
        items(c.replies, key = { "r" + it.id }, contentType = { "reply" }) { ReplyRow(it, creator, taps, feedItem()) }
        when {
            c.loadingReplies -> item(key = "replies-loading") { LoadingRow() }
            c.repliesFailed -> item(key = "replies-failed") {
                NoticeRow("Replies couldn't be loaded.", action = "Try again", onAction = { if (c.repliesContinuation != null) model.loadMoreReplies() else model.openReplies(comment) })
            }
            c.repliesContinuation != null -> item(key = "replies-more") { SheetActions(listOf("More replies" to model::loadMoreReplies), Modifier.padding(start = REPLY_INDENT)) }
        }
    }
}

private val FACE = 34.dp
private val FACE_GAP = 12.dp
private val REPLY_INDENT = FACE + FACE_GAP

/** Looser than the app's running text: a comment is read among others, over glass. */
@Composable
private fun commentStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp)

/** The line from a comment down past its open replies, under its face. */
@Composable
private fun Modifier.thread(shown: Boolean, from: Dp): Modifier {
    if (!shown) return this
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    return drawBehind {
        val x = (SHEET_GUTTER + FACE / 2).toPx().let { if (layoutDirection == LayoutDirection.Rtl) size.width - it else it }
        drawLine(line, Offset(x, from.toPx()), Offset(x, size.height), 1.5.dp.toPx())
    }
}

/** A comment: whose it is and when, its words, then how many liked it and its replies. */
@Composable
private fun CommentRow(comment: Comment, creator: String?, open: Boolean, taps: CommentTaps, modifier: Modifier) {
    Row(modifier.fillMaxWidth().thread(open, from = 14.dp + FACE + 8.dp).padding(horizontal = SHEET_GUTTER).padding(top = 14.dp, bottom = 4.dp)) {
        Face(comment, FACE, taps)
        Column(Modifier.padding(start = FACE_GAP).weight(1f)) {
            Author(comment, taps)
            LinkedText(comment.text, taps.text, Modifier.padding(top = 3.dp), style = commentStyle(), foldAt = 8)
            comment.attachmentImageUrl?.let { url -> CommentAttachment(url, comment.attachmentIsGif) }
            Reception(comment, creator, open, taps)
        }
    }
}

@Composable
private fun ReplyRow(reply: Comment, creator: String?, taps: CommentTaps, modifier: Modifier) {
    Row(modifier.fillMaxWidth().thread(true, from = 0.dp).padding(start = SHEET_GUTTER + REPLY_INDENT, end = SHEET_GUTTER, top = 8.dp)) {
        Face(reply, 24.dp, taps)
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            Author(reply, taps)
            LinkedText(reply.text, taps.text, Modifier.padding(top = 2.dp), style = commentStyle(), foldAt = 8)
            reply.attachmentImageUrl?.let { url -> CommentAttachment(url, reply.attachmentIsGif) }
            Reception(reply, creator, open = false, taps)
        }
    }
}

@Composable
private fun Face(comment: Comment, size: Dp, taps: CommentTaps) = Avatar(
    comment.authorAvatar, size, name = comment.author,
    modifier = Modifier.clickable(null, TilePress, enabled = comment.authorChannelId != null) { comment.authorChannelId?.let(taps.onAuthor) }.clearAndSetSemantics { },
)

/** Who said it, marked when it's the video's own creator, and when. */
@Composable
private fun Author(comment: Comment, taps: CommentTaps) {
    val quiet = quietInk()
    val ink = MaterialTheme.colorScheme.onSurface
    val channel = comment.authorChannelId
    Row(
        Modifier.heightIn(min = 22.dp).clickable(null, TilePress, enabled = channel != null, onClickLabel = "Open ${comment.author}'s channel") { channel?.let(taps.onAuthor) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (comment.pinned) Icon(OrielIcons.Pin, "Pinned", tint = quiet, modifier = Modifier.padding(end = 6.dp).size(13.dp))
        Text(
            comment.author, style = MaterialTheme.typography.titleSmall, color = ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).then(if (comment.isCreator) Modifier.background(veil(), CircleShape).padding(horizontal = 9.dp, vertical = 1.dp) else Modifier),
        )
        if (comment.verified) VerifiedBadge(quiet)
        comment.published?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = quiet, maxLines = 1, modifier = Modifier.padding(start = 8.dp)) }
    }
}

/** How it went down: its likes, the creator's heart, and its replies. */
@Composable
private fun Reception(comment: Comment, creator: String?, open: Boolean, taps: CommentTaps) {
    val quiet = quietInk()
    val replies = comment.replyCount > 0 && comment.repliesToken != null
    val answerable = comment.replyToken != null
    val own = comment.editToken != null
    val received = comment.likes != null || comment.hearted
    val tappable = replies || answerable || own
    if (!received && !tappable) return Spacer(Modifier.height(10.dp))
    Row(Modifier.heightIn(min = if (tappable) 44.dp else 34.dp), verticalAlignment = Alignment.CenterVertically) {
        comment.likes?.let { Likes(it, quiet) }
        if (comment.hearted) Icon(OrielIcons.Heart, "${creator ?: "The creator"} liked this", tint = HeartRed, modifier = Modifier.padding(end = 18.dp).size(15.dp))
        if (answerable) AnswerButton(comment) { taps.onAnswer(comment) }
        if (replies) RepliesButton(comment, open) { taps.onReplies(comment) }
        if (own) OwnButton { taps.onOwn(comment) }
    }
}

@Composable
private fun AnswerButton(comment: Comment, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.heightIn(min = 44.dp).clickable(null, TilePress, role = Role.Button, onClickLabel = "Reply to ${comment.author}") { haptics.play(Haptic.Tap); onClick() }.padding(end = 18.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text("Reply", style = MaterialTheme.typography.labelLarge, color = quietInk()) }
}

@Composable
private fun Likes(count: String, quiet: Color) {
    Icon(OrielIcons.Like, "Likes", tint = quiet, modifier = Modifier.size(16.dp))
    Text(count, style = MaterialTheme.typography.labelLarge, color = quiet, modifier = Modifier.padding(start = 6.dp, end = 18.dp))
}

@Composable
private fun OwnButton(onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.size(44.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() },
        contentAlignment = Alignment.CenterStart,
    ) { Icon(OrielIcons.More, "Edit or delete your comment", tint = quietInk(), modifier = Modifier.size(20.dp)) }
}

@Composable
private fun RepliesButton(comment: Comment, open: Boolean, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val turn = animateFloatAsState(if (open) -90f else 90f, motion(Sp.Snappy.unit), label = "replies")
    Row(
        Modifier.heightIn(min = 44.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val replies = if (comment.replyCount == 1) "1 reply" else "${comment.replyCount} replies"
        Text(if (open) "Hide replies" else replies, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        Icon(OrielIcons.Chevron, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 6.dp).size(12.dp).graphicsLayer { rotationZ = turn.value })
    }
}

@Composable
private fun CommentAttachment(url: String, isGif: Boolean) {
    Box(Modifier.padding(top = 6.dp).widthIn(max = 220.dp)) {
        RemoteImage(url, Modifier.fillMaxWidth().aspectRatio(1.35f), RoundedCornerShape(10.dp), border = false)
        if (isGif) {
            Box(
                Modifier.align(Alignment.BottomStart).padding(6.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            ) {
                Text("GIF", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
    }
}

@Composable
private fun CommentSkeleton() {
    Row(Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 14.dp)) {
        Box(Modifier.size(FACE).clip(CircleShape).shimmer())
        Column(Modifier.padding(start = FACE_GAP).weight(1f)) {
            SkeletonLine(0.35f, height = 11.dp)
            Spacer(Modifier.height(12.dp))
            SkeletonLine(0.95f)
            Spacer(Modifier.height(8.dp))
            SkeletonLine(0.6f)
        }
    }
}
