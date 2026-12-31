/*
 * Rows, cards and shelves in the manner of BitChord's Common.kt (GPL-3.0):
 * SongRow → VideoRow, ShelfCard → VideoCard/ShortCard, ShelfRow.
 */
package app.oriel.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Channel
import app.oriel.core.model.Playlist
import app.oriel.core.model.Post
import app.oriel.core.model.Video
import app.oriel.ui.LocalAppState
import app.oriel.ui.player.CommentList
import app.oriel.ui.player.CommentsModel
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.CardPress
import app.oriel.ui.theme.EaseOutCubic
import app.oriel.ui.theme.GlyphPress
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.OriginCapture
import app.oriel.ui.theme.TilePress
import app.oriel.util.Thumbnails

/**
 * The cards' quieter line: who and when, "Channel · 2 days ago". The view count waits for
 * the watch page, except on a live stream, where how many are watching is the news.
 */
fun Video.calmLine(withChannel: Boolean = true): String = listOfNotNull(
    channel?.name?.takeIf { withChannel },
    if (isLive || publishedText == null) viewsText else publishedText,
).joinToString(" · ")

/** "Owner · Playlist · 12 videos". A mix's count text is just "Mix" again, so it's left out. */
fun playlistMeta(p: Playlist): String {
    val kind = if (p.isMix) "Mix" else "Playlist"
    return listOfNotNull(p.owner?.name, kind, p.countText?.takeUnless { it.equals(kind, ignoreCase = true) }).joinToString(" · ")
}

/** Artwork corners on cards: rounder than YouTube's, as Apple's apps round theirs. */
val CARD_CORNER = 18.dp
val ROW_CORNER = 12.dp

/** The ⋮ button: a 44dp target (it sits on a card, which would take a near miss), hung into the gutter so its glyph lines up with the page edge. */
@Composable
fun MoreButton(onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val haptics = rememberHaptics()
    Box(
        modifier.offset(x = 6.dp).size(44.dp).sheetOrigin(22.dp, MaterialTheme.colorScheme.surfaceVariant).clickable(null, GlyphPress, role = Role.Button) {
            haptics.play(Haptic.Tap)
            onClick()
        },
        contentAlignment = Alignment.Center,
    ) { Icon(OrielIcons.More, "More", tint = tint, modifier = Modifier.size(20.dp)) }
}

/** The shorts of the list a card sits in, in order: tapping one carries on through them rather than the general feed. */
val LocalShortsFeed = compositionLocalOf<List<String>> { emptyList() }

// ---- videos ------------------------------------------------------------------------------

/** The full card, in the feed's gutters. */
@Composable
fun VideoCard(video: Video, modifier: Modifier = Modifier) = FeedCard(video, CardSize.LARGE, modifier.fillMaxWidth().feedGutter())

/** A compact row: a 160dp frame beside two lines of title, channel and meta. Search results, related, playlists. */
@Composable
fun VideoRow(
    video: Video,
    modifier: Modifier = Modifier,
    index: Int? = null,
    active: Boolean = false,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    metaColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    activeTint: Color = MaterialTheme.colorScheme.primary,
    thumbWidth: Dp = 160.dp,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val app = LocalAppState.current
    val shortsFeed = LocalShortsFeed.current
    val origin = remember { OriginCapture() }
    Row(
        modifier
            .fillMaxWidth()
            .background(if (active) activeTint.copy(alpha = 0.14f) else Color.Transparent)
            .longPressMenuClickable(onClick = { origin.record(); onClick?.invoke() ?: app.openVideo(video, shortsFeed = shortsFeed) }, onLongClick = { app.showMenu(video) }, onPress = { app.press(video) })
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (index != null) {
            Text("$index", style = MaterialTheme.typography.labelMedium, color = metaColor, textAlign = TextAlign.Center, modifier = Modifier.width(24.dp))
            Spacer(Modifier.width(8.dp))
        }
        VideoThumbnail(video, Modifier.width(thumbWidth), corner = ROW_CORNER, widthHint = thumbWidth, origin = origin)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(video.title, style = MaterialTheme.typography.titleMedium, color = if (active) activeTint else titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            val meta = video.calmLine()
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = metaColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) trailing() else MoreButton({ app.showMenu(video) }, tint = metaColor)
    }
}

/** A carousel card. */
@Composable
fun VideoShelfCard(video: Video, width: Dp = 220.dp) = FeedCard(video, CardSize.HALF, Modifier.width(width))

/** A Short: a 9:16 poster with its title over its foot. [corner] is 0 where posters touch, in a strip or a grid. */
@Composable
fun ShortCard(video: Video, modifier: Modifier = Modifier, width: Dp? = 150.dp, corner: Dp = CARD_CORNER) {
    val app = LocalAppState.current
    val shortsFeed = LocalShortsFeed.current
    val origin = remember { OriginCapture() }
    origin.corner = with(androidx.compose.ui.platform.LocalDensity.current) { corner.toPx() }
    CompositionLocalProvider(LocalIndication provides TilePress) {
        Box(
            modifier
                .then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
                .longPressMenuClickable(onClick = { origin.record(); app.openShort(video, feed = shortsFeed) }, onLongClick = { app.showMenu(video) })
                .clip(RoundedCornerShape(corner)),
        ) {
            RemoteImage(Thumbnails.short(video), Modifier.fillMaxWidth().aspectRatio(9f / 16f).then(origin.modifier), RectangleShape, border = false)
            ShortCaption(video)
        }
    }
}

// ---- playlists, channels, posts --------------------------------------------------------

@Composable
private fun PlaylistFrame(playlist: Playlist, modifier: Modifier, corner: Dp, widthHint: Dp) {
    val video = Video(id = playlist.firstVideoId ?: "", title = "", thumbnail = playlist.thumbnail)
    Column(modifier) {
        // Two sleeves peeking above: the stack that says "more than one".
        Box(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)))
        Spacer(Modifier.height(2.dp))
        VideoThumbnail(video.copy(durationSec = null), Modifier.fillMaxWidth(), corner = corner, widthHint = widthHint, badge = false) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (playlist.isMix) OrielIcons.Shuffle else OrielIcons.Playlist, null, tint = Color.White, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (playlist.isMix) "Mix" else playlist.countText?.substringBefore(' ') ?: "", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
    }
}

@Composable
fun PlaylistShelfCard(playlist: Playlist, width: Dp = 220.dp) {
    val app = LocalAppState.current
    CompositionLocalProvider(LocalIndication provides TilePress) {
        Column(Modifier.width(width).longPressMenuClickable(onClick = { app.openItem(playlist) }, onLongClick = { app.showMenu(playlist) })) {
            PlaylistFrame(playlist, Modifier.fillMaxWidth(), CARD_CORNER - 2.dp, width)
            Spacer(Modifier.height(10.dp))
            Text(playlist.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(playlist.owner?.name, playlist.countText).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun PlaylistRow(playlist: Playlist, modifier: Modifier = Modifier) {
    val app = LocalAppState.current
    Row(
        modifier.fillMaxWidth().longPressMenuClickable(onClick = { app.openItem(playlist) }, onLongClick = { app.showMenu(playlist) }).padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaylistFrame(playlist, Modifier.width(160.dp), ROW_CORNER, 160.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text(playlistMeta(playlist), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        MoreButton({ app.showMenu(playlist) })
    }
}

@Composable
fun ChannelRow(channel: Channel, modifier: Modifier = Modifier) {
    val app = LocalAppState.current
    val subscribed by app.graph.library.subscribedIds.collectAsState()
    Row(
        modifier.fillMaxWidth().longPressMenuClickable(onClick = { app.openChannel(channel.id) }, onLongClick = { app.showMenu(channel) })
            .padding(start = PAGE_GUTTER, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(channel.avatar, 52.dp, name = channel.title)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (channel.verified) VerifiedBadge()
            }
            (channel.subscribersText ?: channel.handle)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = quietInk(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        FollowText(channel.id in subscribed) { app.toggleSubscribe(channel) }
    }
}

/** Following or not, as one word to tap. */
@Composable
fun FollowText(following: Boolean, ink: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.heightIn(min = 44.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(if (following) Haptic.ToggleOff else Haptic.ToggleOn); onClick() }.padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(if (following) "Following" else "Follow", style = MaterialTheme.typography.titleSmall, color = ink.copy(alpha = if (following) 0.6f else 1f)) }
}

@Composable
fun ChannelShelfCard(channel: Channel) {
    val app = LocalAppState.current
    val haptics = rememberHaptics()
    Column(Modifier.width(110.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); app.openChannel(channel.id) }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(channel.avatar, 88.dp, name = channel.title)
        Spacer(Modifier.height(8.dp))
        Text(channel.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        channel.subscribersText?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
    }
}

@Composable
fun VerifiedBadge(tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(OrielIcons.Verified, "Verified", tint = tint, modifier = Modifier.padding(start = 4.dp).size(14.dp))
}

/** A community post's card. [inset] keeps it in the page's gutters; a carousel, which has its own, passes false. */
@Composable
fun PostCard(post: Post, modifier: Modifier = Modifier, inset: Boolean = true) {
    val app = LocalAppState.current
    Column(
        modifier.padding(horizontal = if (inset) PAGE_GUTTER else 0.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(CARD_CORNER)).background(MaterialTheme.colorScheme.surfaceVariant).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(post.author?.avatar, 32.dp, name = post.author?.name)
            Spacer(Modifier.width(10.dp))
            Text(post.author?.name ?: "", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            post.publishedText?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.height(10.dp))
        ExpandableText(post.title, style = MaterialTheme.typography.bodyLarge, collapsedLines = 6)
        post.images.firstOrNull()?.let { url ->
            Spacer(Modifier.height(10.dp))
            RemoteImage(url, Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(12.dp))
        }
        post.video?.let { v ->
            Spacer(Modifier.height(10.dp))
            val origin = remember { OriginCapture() }
            VideoThumbnail(v, Modifier.fillMaxWidth().clickable(null, CardPress) { origin.record(); app.openVideo(v) }, corner = 12.dp, origin = origin)
        }
        if (post.pollChoices.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            var votedIndex by remember(post.id) { mutableStateOf<Int?>(null) }
            post.pollChoices.forEachIndexed { idx, choice ->
                val selected = votedIndex == idx
                val hasVote = votedIndex != null
                Row(
                    Modifier.padding(vertical = 3.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                        )
                        .border(
                            width = if (selected) 1.dp else 0.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable {
                            votedIndex = if (selected) null else idx
                            if (votedIndex != null) {
                                app.notice("Vote recorded locally · Sign in on YouTube to sync")
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selected) {
                        Icon(
                            OrielIcons.Check,
                            "Selected",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp).padding(end = 4.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        choice,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = if (hasVote && !selected) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        var commentsOpen by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            post.likesText?.let {
                Text("$it likes", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val commentLabel = post.commentsText?.let { "$it comments" } ?: "Comments"
            Text(
                commentLabel,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    commentsOpen = true
                }.padding(vertical = 4.dp, horizontal = 4.dp),
            )
        }
        if (commentsOpen) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var resolvedToken by remember(post.id, post.commentsToken) { mutableStateOf(post.commentsToken) }
            var triedResolve by remember(post.id) { mutableStateOf(false) }
            var resolving by remember(post.id) { mutableStateOf(post.commentsToken == null) }
            var resolveFailed by remember(post.id) { mutableStateOf(false) }
            val postModel = remember(post.id, resolvedToken) {
                resolvedToken?.let { tok -> CommentsModel(app.graph.yt, scope, preferBrowse = true).also { it.load(tok) } }
            }
            val modelState = postModel?.state?.collectAsState()?.value
            androidx.compose.runtime.LaunchedEffect(post.id, resolvedToken, modelState?.loading, modelState?.comments?.size) {
                val needFresh = resolvedToken == null || (
                    !triedResolve && modelState != null && !modelState.loading && modelState.comments.isEmpty() && !post.commentsText.isNullOrBlank()
                    )
                if (needFresh && !triedResolve) {
                    triedResolve = true
                    resolving = true
                    resolveFailed = false
                    val fetched = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { app.graph.yt.postCommentsToken(post.id) }.getOrNull()
                    }
                    if (!fetched.isNullOrBlank() && fetched != resolvedToken) {
                        resolvedToken = fetched
                    } else if (resolvedToken == null) {
                        resolveFailed = true
                    }
                    resolving = false
                }
            }
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            OrielSheet({ commentsOpen = false }, scrollable = false, maxHeight = 620.dp) {
                SheetTitle("Post comments")
                when {
                    resolving -> {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            ActivityIndicator()
                        }
                    }
                    postModel != null -> {
                        CommentList(app, postModel, list, creator = post.author?.name)
                    }
                    resolveFailed -> {
                        Column(
                            Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "YouTube didn't expose comments for this post here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            ActionPill("Open on YouTube", OrielIcons.Globe, onClick = {
                                app.openExternally("https://www.youtube.com/post/${post.id}")
                            })
                        }
                    }
                }
            }
        }
    }
}

/**
 * A feed row's arrival and moves: new pages and fresh content fade in over the skeletons
 * rather than popping, and rows shifted by an insert glide on a spring. Removals just go.
 */
@Composable
fun LazyItemScope.feedItem(): Modifier =
    if (LocalReduceAnimation.current) Modifier
    else Modifier.animateItem(
        fadeInSpec = tween(260, easing = EaseOutCubic),
        placementSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold),
        fadeOutSpec = null,
    ).arrives()
