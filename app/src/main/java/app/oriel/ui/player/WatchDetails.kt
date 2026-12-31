package app.oriel.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Channel
import app.oriel.core.model.Video
import app.oriel.core.model.WatchPage
import app.oriel.ui.AppState
import app.oriel.ui.components.ActionsDock
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.DockAction
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.SkeletonLine
import app.oriel.ui.components.SubscribePill
import app.oriel.ui.components.VerifiedBadge
import app.oriel.ui.theme.ArtworkPalette
import app.oriel.ui.theme.CardPress
import app.oriel.util.Format

@Composable
internal fun TitleBlock(
    video: Video,
    palette: ArtworkPalette,
    description: String? = null,
    expanded: Boolean? = null,
    onToggle: (() -> Unit)? = null,
    onOpenAbout: (() -> Unit)? = null,
) {
    val cleanDesc = description
        ?.replace(Regex("""[→\-–>]*\s*Show\s+more\s*>?""", RegexOption.IGNORE_CASE), "")
        ?.replace(Regex("""\n{3,}"""), "\n\n")
        ?.trim()
        .orEmpty()
    val canExpand = cleanDesc.isNotEmpty()
    var localExpanded by rememberSaveable(video.id) { mutableStateOf(false) }
    val isExpanded = expanded ?: localExpanded
    val toggle = onToggle ?: { localExpanded = !localExpanded }
    val chevronRot by animateFloatAsState(if (isExpanded) 90f else 0f, label = "titleDescChevron")
    Column(
        Modifier.fillMaxWidth()
            .animateContentSize()
            .clickable(enabled = canExpand) { toggle() }
            .padding(horizontal = PAGE_GUTTER)
            .padding(top = 16.dp, bottom = 6.dp),
    ) {
        if (video.title.isNotEmpty()) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    video.title,
                    style = MaterialTheme.typography.headlineMedium.copy(lineBreak = LineBreak.Heading),
                    color = palette.onBackground,
                    maxLines = if (isExpanded) 6 else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (canExpand) {
                    Icon(
                        OrielIcons.Chevron,
                        contentDescription = if (isExpanded) "Hide description" else "Show description",
                        tint = palette.onBackground.copy(alpha = QUIET),
                        modifier = Modifier.padding(start = 8.dp, top = 7.dp).size(13.dp)
                            .graphicsLayer { rotationZ = chevronRot },
                    )
                }
            }
            AnimatedVisibility(visible = isExpanded && canExpand) {
                Column(
                    Modifier.fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.onBackground.copy(alpha = 0.08f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        cleanDesc,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onBackground.copy(alpha = 0.88f),
                    )
                    if (onOpenAbout != null) {
                        Text(
                            "Full details & Ask AI",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.onBackground,
                            modifier = Modifier.padding(top = 10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenAbout() }
                                .padding(vertical = 3.dp, horizontal = 2.dp),
                        )
                    }
                }
            }
        } else {
            SkeletonLine(0.8f, height = 22.dp)
        }
    }
}

/** The second ink on the watch page: over the picture's light a plain grey turns muddy, the page's own ink thinned doesn't. */
internal const val QUIET = 0.66f

@Composable
internal fun ChannelLine(app: AppState, video: Video, subscribers: String?, palette: ArtworkPalette, inset: androidx.compose.ui.unit.Dp = PAGE_GUTTER) {
    val channel = video.channel ?: return
    val subscribed by app.graph.library.subscribedIds.collectAsState()
    Row(
        Modifier.fillMaxWidth().clickable(enabled = channel.id != null) { app.openChannel(channel.id!!) }.padding(horizontal = inset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(channel.avatar, 38.dp, name = channel.name)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.name, style = MaterialTheme.typography.titleMedium, color = palette.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (channel.verified) VerifiedBadge(palette.onBackgroundVariant)
            }
            subscribers?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.onBackground.copy(alpha = QUIET), maxLines = 1) }
        }
        channel.id?.let { id -> SubscribePill(id in subscribed, onClick = { app.toggleSubscribe(Channel(id, channel.name, channel.avatar, verified = channel.verified)) }) }
    }
}

/** What can be done with the video playing, and its comments. */
@Composable
internal fun WatchDock(app: AppState, video: Video, state: WatchState, modifier: Modifier, onComments: () -> Unit, onChat: () -> Unit) {
    val liked = video.id in app.graph.library.likedIds.collectAsState().value
    val disliked = video.id in app.graph.library.dislikedIds.collectAsState().value
    val actions = app.graph.actions
    ActionsDock(
        listOf(
            DockAction(OrielIcons.Like, "Like", state.page?.likeCount ?: state.votes?.likes?.let(Format::compact), liked, OrielIcons.Liked) { actions.toggleLike(video) },
            DockAction(OrielIcons.Dislike, "Dislike", state.votes?.dislikes?.let(Format::compact), disliked, OrielIcons.Disliked) { actions.toggleDislike(video) },
            DockAction(OrielIcons.Save, "Save") { app.saveTarget = video },
            DockAction(OrielIcons.Share, "Share") { app.share(video) },
        ),
        if (state.page?.chatToken != null) DockAction(OrielIcons.Chat, "Live chat", onClick = onChat)
        else DockAction(OrielIcons.Comments, "Comments", state.page?.commentsCount, enabled = state.page?.hasComments == true, onClick = onComments),
        modifier,
    )
}

internal val WatchPage.hasComments: Boolean get() = commentsToken != null || commentsCount != null

/** What someone said of it, as they'd say it: their picture and a bubble. Tap for all of it. */
@Composable
internal fun CommentsTeaser(page: WatchPage, palette: ArtworkPalette, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val teaser = page.commentTeaser ?: return
    Row(
        Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp).fillMaxWidth().clickable(null, CardPress, onClickLabel = "Open the comments", onClick = onClick),
        verticalAlignment = Alignment.Bottom,
    ) {
        Avatar(page.commentTeaserAvatar, 30.dp)
        Spacer(Modifier.width(8.dp))
        Column(modifier.clip(Bubble).background(palette.onBackground.copy(alpha = 0.09f)).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(teaser, style = MaterialTheme.typography.bodyMedium, color = palette.onBackground, maxLines = 3, overflow = TextOverflow.Ellipsis)
            page.commentsCount?.let {
                Text("$it comments", style = MaterialTheme.typography.labelMedium, color = palette.onBackground.copy(alpha = QUIET), modifier = Modifier.padding(top = 5.dp))
            }
        }
    }
}

private val Bubble = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 5.dp)
