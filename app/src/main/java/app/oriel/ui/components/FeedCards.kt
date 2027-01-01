package app.oriel.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Video
import app.oriel.sources.ExternalStreams
import app.oriel.sources.HomeSourceMixer
import app.oriel.ui.LocalAppState
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.CardPress
import app.oriel.ui.theme.GlyphPress
import app.oriel.ui.theme.LiveRed
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.OriginCapture
import app.oriel.ui.theme.accentOnMedia
import app.oriel.util.Format
import app.oriel.util.Thumbnails
import kotlin.math.roundToInt

/** The one gap of a feed: screen edge, between cards, between rows. */
val FEED_GAP = 8.dp

/** How a card sits in the feed: the page's width, half of it, or a row with the picture at its side. */
enum class CardSize { LARGE, HALF, ROW }

private val CardShape = RoundedCornerShape(CARD_CORNER)
/** The picture's share of a [CardSize.ROW] card. */
private const val ROW_PICTURE = 0.43f

private val Meta = TextStyle(fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = 0.sp)
private val MetaSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)

@Composable
private fun meta(small: Boolean = false): TextStyle = MaterialTheme.typography.bodyMedium.merge(if (small) MetaSmall else Meta)

private fun Video.stats(short: Boolean): String =
    listOfNotNull(viewsText, publishedText?.let { if (short) Format.shortAge(it) else it }.takeUnless { isLive }).joinToString(" · ")

/**
 * A video as one object: its picture dissolving into a panel of the picture's own colour, the
 * words set on that. The colour and the fade are drawn, never composed, so a feed can fling.
 */
@Composable
fun FeedCard(video: Video, size: CardSize, modifier: Modifier = Modifier) {
    val app = LocalAppState.current
    val shortsFeed = LocalShortsFeed.current
    val playFrom = LocalPlayFrom.current
    val origin = remember { OriginCapture() }
    val hint = when (size) { CardSize.LARGE -> 480.dp; CardSize.HALF -> 240.dp; CardSize.ROW -> 200.dp }
    val px = with(LocalDensity.current) { hint.roundToPx() }
    val url = remember(video.id, video.thumbnail, px) { Thumbnails.of(video, if (app.graph.connection.crawling) 320 else px) }
    var loaded by remember(url) { mutableStateOf(false) }
    val tint = rememberCardTint(url, loaded)
    origin.art = url
    origin.corner = with(LocalDensity.current) { CARD_CORNER.toPx() }
    val rim = if (LocalIsDark.current) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.06f)
    CompositionLocalProvider(LocalIndication provides CardPress) {
        Box(
            modifier
                .longPressMenuClickable(
                    onClick = {
                        origin.record()
                        when {
                            HomeSourceMixer.isMixedId(video.id) -> HomeSourceMixer.openMixedVideo(app, video)
                            playFrom != null -> playFrom(video)
                            else -> app.openVideo(video, shortsFeed = shortsFeed)
                        }
                    },
                    onLongClick = { app.showMenu(video) },
                    onPress = { if (!HomeSourceMixer.isMixedId(video.id) && !ExternalStreams.isExternalId(video.id)) app.press(video) },
                )
                // A card that stays on screen gets its stream resolved, so the tap plays at once. Lists keep
                // cards made beyond the screen's edges, so being composed isn't being seen.
                .onVisibilityChanged(minDurationMs = 700, minFractionVisible = 0.5f) {
                    if (it && !HomeSourceMixer.isMixedId(video.id) && !ExternalStreams.isExternalId(video.id)) {
                        app.connection.warmAhead(video, pressed = false)
                    }
                }
                .clip(CardShape)
                .drawBehind { drawRect(tint.value) }
                .border(1.dp, rim, CardShape),
        ) {
            val picture: @Composable (Modifier) -> Unit = { m -> CardPicture(video, url, tint, origin, sideways = size == CardSize.ROW, onLoaded = { loaded = true }, m) }
            when (size) {
                CardSize.LARGE -> LargeCard(video, picture)
                CardSize.HALF -> HalfCard(video, picture)
                CardSize.ROW -> RowCard(video, picture)
            }
            MoreButton({ app.showMenu(video) }, Modifier.align(Alignment.BottomEnd).offset(x = if (size == CardSize.LARGE) (-10).dp else (-6).dp, y = if (size == CardSize.LARGE) (-5).dp else 3.dp))
        }
    }
}

@Composable
private fun LargeCard(video: Video, picture: @Composable (Modifier) -> Unit) = Column(Modifier.fillMaxWidth()) {
    val app = LocalAppState.current
    val haptics = rememberHaptics()
    picture(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 3.dp)) {
        Text(video.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        video.snippet?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = secondInk(), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
        }
    }
    Row(Modifier.padding(start = 8.dp, end = 52.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
        val channel = video.channel
        if (channel != null) {
            val open = channel.id?.let { id ->
                Modifier.clip(CircleShape).clickable(null, GlyphPress, onClickLabel = "Open channel", role = Role.Button) { haptics.play(Haptic.Tap); app.openChannel(id) }
            } ?: Modifier
            Box(open.size(44.dp), contentAlignment = Alignment.Center) { Avatar(channel.avatar, 28.dp, name = channel.name) }
            Text(channel.name, style = meta().copy(fontWeight = FontWeight.W600), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
        } else Spacer(Modifier.width(6.dp))
        Text(video.stats(short = true), style = meta(), color = secondInk(), maxLines = 1)
    }
}

@Composable
private fun HalfCard(video: Video, picture: @Composable (Modifier) -> Unit) = Column(Modifier.fillMaxWidth()) {
    picture(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
    Column(Modifier.padding(start = 11.dp, end = 11.dp, top = 2.dp, bottom = 11.dp)) {
        // Always two lines, so the two cards of a row end level without measuring each other.
        Text(video.title, style = MaterialTheme.typography.titleSmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(5.dp))
        Who(video)
    }
}

@Composable
private fun RowCard(video: Video, picture: @Composable (Modifier) -> Unit) = Layout(
    content = {
        picture(Modifier)
        Column(Modifier.padding(start = 6.dp, end = 12.dp, top = 9.dp, bottom = 9.dp)) {
            Text(video.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Who(video)
        }
    },
) { (picture, words), c ->
    val w = c.maxWidth
    val pw = (w * ROW_PICTURE).roundToInt()
    val text = words.measure(Constraints(minWidth = w - pw, maxWidth = w - pw))
    val h = maxOf((pw * 9f / 16f).roundToInt(), text.height)
    val image = picture.measure(Constraints.fixed(pw, h))
    layout(w, h) {
        image.placeRelative(0, 0)
        text.placeRelative(pw, (h - text.height) / 2)
    }
}

/** Whose it is, then how it's doing, one line each and always both, keeping rows level. */
@Composable
private fun Who(video: Video) {
    Text(video.channel?.name.orEmpty(), style = meta(small = true), color = secondInk(), maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(video.stats(short = true), style = meta(small = true), color = secondInk(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 26.dp))
}

/** The second voice on a tinted panel: the page's ink let through, so it takes a little of the colour. */
@Composable
private fun secondInk(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalIsDark.current) 0.66f else 0.64f)

@Composable
private fun CardPicture(video: Video, url: String, tint: State<Color>, origin: OriginCapture, sideways: Boolean, onLoaded: () -> Unit, modifier: Modifier) {
    val dark = LocalIsDark.current
    Box(modifier.then(origin.modifier)) {
        val veiled = Modifier.fillMaxSize().drawWithCache {
            val c = tint.value
            // Light panels take less of the picture: a pale veil greys it where a dark one deepens it.
            val from = if (sideways) (if (dark) 0.68f else 0.84f) else if (dark) 0.58f else 0.77f
            val clear = 0f to c.copy(alpha = 0f)
            val half = 0.54f to c.copy(alpha = 0.5f)
            val full = 0.97f to c
            val at = if (sideways) Offset(size.width * from, 0f) else Offset(0f, size.height * from)
            val veil = if (sideways) Brush.horizontalGradient(clear, half, full, startX = at.x, endX = size.width) else Brush.verticalGradient(clear, half, full, startY = at.y, endY = size.height)
            onDrawWithContent {
                drawContent()
                drawRect(veil, at, Size(size.width - at.x, size.height - at.y))
            }
        }
        val fitPoster = remember(video.id, video.channel?.name) { HomeSourceMixer.isSextb(video) }
        val supportsPreview = remember(video.previewThumbnails, video.previewClipUrl) {
            hasInlinePreview(video.previewThumbnails, video.previewClipUrl)
        }
        var previewActive by remember(video.id) { mutableStateOf(false) }
        var previewFraction by remember(video.id) { mutableStateOf(0f) }
        val previewBoxMod = veiled.inlineSwipePreview(
            enabled = supportsPreview,
            key = video.id,
            onActive = { previewActive = it },
            onFraction = { previewFraction = it },
        )
        RemoteImage(url, previewBoxMod, RectangleShape, border = false, fitWithBackdrop = fitPoster, onLoaded = onLoaded)
        if (supportsPreview) {
            InlineSwipePreviewOverlay(
                previewThumbnails = video.previewThumbnails,
                previewClipUrl = video.previewClipUrl,
                fraction = previewFraction,
                active = previewActive,
                modifier = Modifier.matchParentSize(),
            )
        }
        val app = LocalAppState.current
        val showQuick by app.graph.settings.state.collectSlice { it.showThumbQuickActions }
        val sourceBadge = remember(video.id) { HomeSourceMixer.badgeOf(video) }
        if (sourceBadge != null) {
            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(top = 7.dp, start = 7.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
            ) {
                Text(sourceBadge, color = Color.White, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.W600), maxLines = 1)
            }
        }
        if (showQuick && !sideways) {
            val haptics = rememberHaptics()
            val library by app.graph.library.state.collectAsState()
            val isSaved = remember(library.watchLater, video.id) { library.watchLater.any { it.id == video.id } }
            Column(
                Modifier.align(Alignment.TopEnd).padding(top = 7.dp, end = 7.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(5.dp),
            ) {
                ThumbQuickButton(
                    icon = if (isSaved) OrielIcons.Check else OrielIcons.WatchLater,
                    label = if (isSaved) "Saved to Watch later (hold for playlists)" else "Watch later (hold for playlists)",
                    active = isSaved,
                    onClick = {
                        haptics.play(Haptic.Tap)
                        val saved = app.graph.actions.toggleWatchLater(video)
                        if (saved && HomeSourceMixer.isMixedId(video.id)) HomeSourceMixer.prefetch(app, video)
                        app.notice(if (saved) "Saved to Watch later · Hold to pick playlist" else "Removed from Watch later")
                    },
                    onLongClick = {
                        haptics.play(Haptic.Expand)
                        if (HomeSourceMixer.isMixedId(video.id)) HomeSourceMixer.prefetch(app, video)
                        app.saveTarget = video
                    },
                )
                ThumbQuickButton(
                    icon = OrielIcons.Queue,
                    label = "Add to queue",
                    onClick = {
                        haptics.play(Haptic.Tap)
                        val queuedItem = HomeSourceMixer.resolvedOf(video.id) ?: video
                        app.connection.addToQueue(listOf(queuedItem))
                        if (HomeSourceMixer.isMixedId(video.id)) HomeSourceMixer.prefetch(app, video)
                        app.notice("Added to queue")
                    },
                )
            }
        }
        val resolvingIds by HomeSourceMixer.resolving.collectAsState()
        if (video.id in resolvingIds) {
            Box(
                Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.52f)),
                contentAlignment = Alignment.Center,
            ) { ActivityIndicator(size = 28.dp, color = Color.White) }
        }
        LengthTag(video, Modifier.align(Alignment.BottomStart).padding(start = if (sideways) 9.dp else 11.dp, bottom = if (sideways) 9.dp else 8.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThumbQuickButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    Box(
        Modifier.size(32.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = if (active) 0.72f else 0.56f))
            .border(0.7.dp, Color.White.copy(alpha = if (active) 0.55f else 0.24f), CircleShape)
            .combinedClickable(
                interactionSource = null,
                indication = GlyphPress,
                onClickLabel = label,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(17.dp))
    }
}

/** How long it is, or how much is left of it, over a line of how far in. */
@Composable
private fun LengthTag(video: Video, modifier: Modifier) {
    val seconds = video.durationSec
    val progress = video.progress?.takeIf { it > 0f }
    val text = when {
        video.isLive -> "Live"
        video.isUpcoming -> "Soon"
        seconds == null -> return
        progress != null -> "${((seconds * (1f - progress)) / 60f).roundToInt().coerceAtLeast(1)} min left"
        else -> Format.duration(seconds.toLong())
    }
    val bar = accentOnMedia()
    Box(
        modifier.clip(RoundedCornerShape(7.dp)).background(if (video.isLive) LiveRed else Color.Black.copy(alpha = 0.58f))
            .then(
                if (progress == null) Modifier else Modifier.drawBehind {
                    val h = 2.5.dp.toPx()
                    val inset = 7.dp.toPx()
                    val y = size.height - h - 3.dp.toPx()
                    val w = size.width - inset * 2
                    drawRect(Color.White.copy(alpha = 0.3f), Offset(inset, y), Size(w, h))
                    drawRect(bar, Offset(inset, y), Size(w * progress.coerceIn(0.03f, 1f), h))
                },
            )
            .padding(start = 7.dp, end = 7.dp, top = 2.5.dp, bottom = if (progress == null) 2.5.dp else 8.dp),
    ) { Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium) }
}

/** Shorts side by side as one strip: their pictures touch, a hairline apart, inside one rounded edge. */
@Composable
fun BoxScope.ShortCaption(video: Video) {
    Box(
        Modifier.matchParentSize().drawWithCache {
            val shade = Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.74f), startY = size.height * 0.5f, endY = size.height)
            onDrawBehind { drawRect(shade, Offset(0f, size.height * 0.5f)) }
        },
    )
    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 9.dp, vertical = 9.dp)) {
        Text(video.title, style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp, lineHeight = 16.sp), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
        video.viewsText?.let { Text(it, style = meta(small = true), color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** A row's place in the feed's gutters. */
internal fun Modifier.feedGutter(vertical: Dp = FEED_GAP / 2): Modifier = padding(horizontal = FEED_GAP, vertical = vertical)
