package app.oriel.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.oriel.core.model.Channel
import app.oriel.core.model.ChannelRef
import app.oriel.core.model.ShortInfo
import app.oriel.core.model.ShortSound
import app.oriel.ui.AppState
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.RollingCount
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.player.pressClickable
import app.oriel.ui.theme.motion

/** How far the words stand over the dock, for the line of time under them. */
internal val WORDS_LIFT = 24.dp
private val TITLE_LINE = 22.sp
private const val OPEN_LINES = 8

/** The dark the words read against, rising out of nothing over the picture to the foot of the page. */
internal fun Modifier.shortShade(): Modifier = drawBehind {
    val rise = 72.dp.toPx()
    val shade = Brush.verticalGradient(
        0f to Color.Transparent, 0.5f to Color.Black.copy(alpha = 0.38f), 1f to Color.Black.copy(alpha = 0.6f), startY = -rise, endY = size.height,
    )
    drawRect(shade, Offset(0f, -rise), Size(size.width, size.height + rise))
}

private val SHADOW = Shadow(Color.Black.copy(alpha = 0.45f), blurRadius = 8f)

/** Who made it, the sound it uses and what it's called: a line of title, and a tap for the rest. */
@Composable
internal fun ShortWords(app: AppState, info: ShortInfo, active: Boolean, subscribed: Set<String>, onSound: (ShortSound) -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                info.channel?.let { Maker(app, it, subscribed, Modifier.weight(1f, fill = false)) }
            }
            info.sound?.let { Sound(it, onSound) }
        }
        info.title?.let { Title(app, it, active) }
    }
}

@Composable
private fun Maker(app: AppState, channel: ChannelRef, subscribed: Set<String>, modifier: Modifier) {
    Row(
        modifier.heightIn(min = 44.dp).pressClickable(enabled = channel.id != null, onClickLabel = "Open the channel") { app.openChannel(channel.id!!) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(channel.avatar, 30.dp, name = channel.name)
        Spacer(Modifier.width(10.dp))
        Text(channel.name, style = MaterialTheme.typography.titleSmall.copy(shadow = SHADOW), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    channel.id?.let { cid ->
        val sub = cid in subscribed
        Box(
            Modifier.heightIn(min = 44.dp).pressClickable(haptic = if (sub) Haptic.ToggleOff else Haptic.ToggleOn) {
                app.toggleSubscribe(Channel(cid, channel.name, channel.avatar, verified = channel.verified))
            }.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val ring = Modifier.border(1.dp, Color.White.copy(alpha = if (sub) 0.3f else 0.7f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 5.dp)
            key(cid) { RollingCount(if (sub) "Following" else "Follow", Color.White.copy(alpha = if (sub) 0.7f else 1f), ring) }
        }
    }
}

@Composable
private fun Sound(sound: ShortSound, onSound: (ShortSound) -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).pressClickable(onClickLabel = "Shorts with this sound") { onSound(sound) }, contentAlignment = Alignment.CenterEnd) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.16f)).padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(OrielIcons.Sound, null, tint = Color.White, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                sound.title, style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1,
                modifier = Modifier.widthIn(max = 84.dp).basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1_200),
            )
        }
    }
}

@Composable
private fun Title(app: AppState, title: String, active: Boolean) {
    var open by remember(title, active) { mutableStateOf(false) }
    // Only ever turned on: the plain line it changes to may just fit where the links didn't.
    var long by remember(title) { mutableStateOf(false) }
    val linked = rememberTitle(app, title)
    val style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = TITLE_LINE, shadow = SHADOW)
    Text(
        // Cut short, the whole line opens it, hashtags included.
        if (long && !open) AnnotatedString(title) else linked,
        style = style, color = Color.White, maxLines = if (open) OPEN_LINES else 1, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!open && it.hasVisualOverflow) long = true },
        modifier = Modifier.fillMaxWidth()
            .pressClickable(enabled = long, onClickLabel = if (open) "Show less" else "Show the whole title") { open = !open }
            .animateContentSize(motion(spring(dampingRatio = 0.9f, stiffness = 500f))),
    )
}

/** [title] with its hashtags as links, as on YouTube: each opens a search for it. */
@Composable
private fun rememberTitle(app: AppState, title: String): AnnotatedString {
    val haptics = rememberHaptics()
    return remember(title) {
        buildAnnotatedString {
            var last = 0
            val style = TextLinkStyles(SpanStyle(fontWeight = FontWeight.W700))
            HASHTAG.findAll(title).forEach { m ->
                append(title.substring(last, m.range.first))
                withLink(LinkAnnotation.Clickable(m.value, style) { haptics.play(Haptic.Tap); app.search(m.value) }) { append(m.value) }
                last = m.range.last + 1
            }
            append(title.substring(last))
        }
    }
}

private val HASHTAG = Regex("""#[\p{L}\p{N}_]+""")
