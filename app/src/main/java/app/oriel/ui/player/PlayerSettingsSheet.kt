package app.oriel.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import app.oriel.core.stream.ResolvedStream
import app.oriel.core.stream.StreamRequest
import app.oriel.playback.PlayerConnection
import app.oriel.sources.ExternalStreams
import app.oriel.ui.AppState
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.ChipFlow
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.Glyphs
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.LocalUnfolded
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetRow
import app.oriel.ui.components.SheetUnfold
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rowLine
import app.oriel.ui.components.veil
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.screens.collectSlice
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.TilePress
import app.oriel.ui.theme.motion
import app.oriel.util.Format
import java.util.Locale

private val TRANSLATE_TO = listOf("en", "es", "fr", "de", "pt", "it", "hi", "ja", "ko", "zh-Hans", "ar", "ru", "tr", "id")

/** The video's settings: the speed and the quality to hand, a row for each choice that opens in place, and what's on or off. */
@Composable
fun PlayerSettingsSheet(app: AppState, onDismiss: () -> Unit, onPip: () -> Unit) {
    // The captions list may still be waiting on its deferred fetch.
    LaunchedEffect(Unit) { app.watch.wantExtras() }
    PlayerPanel(app, "Video settings", onDismiss) {
        val close = LocalSheetClose.current
        val isLive by app.connection.isLive.collectAsState()
        val picture = rememberPicture(app)
        // Beside a fullscreen picture there's only a phone's short side to fit in.
        val short = opensBeside(app)
        if (!isLive) {
            SpeedSetting(app.connection, short)
            QualitySetting(app.connection, picture, short)
            ServerRow(app, line = true)
        }
        CaptionsRow(app, line = !isLive)
        SoundRow(app.connection)
        SleepRow(app.connection)
        ShareRow(app, isLive, close)
        Toggles(app, short, Modifier.rowLine()) { close { onPip() } }
        picture.info?.takeUnless { isLive }?.let { SheetNote(it, Modifier.padding(bottom = 4.dp)) }
    }
}

/** What a setting is, and where it stands. */
@Composable
private fun Heading(title: String, value: String, quiet: Boolean = false) = Row(Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER), verticalAlignment = Alignment.CenterVertically) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f).semantics { heading() })
    Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), color = if (quiet) quietInk() else MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun SpeedSetting(connection: PlayerConnection, short: Boolean) {
    val speed by connection.speed.collectAsState()
    val ruler = rememberRulerState(speed, apply = { connection.setSpeed(it, remember = false) }, onRest = { connection.setSpeed(it) })
    Heading("Speed", speedLabel(ruler.speed))
    SpeedRuler(ruler, Modifier.padding(horizontal = 8.dp).padding(top = if (short) 4.dp else 8.dp, bottom = if (short) 2.dp else 12.dp), onMedia = LocalIsDark.current)
}

/** What's playing, as far as the sheet needs to say: the heights there are, the one on screen, and the stream itself. */
private class Picture(val playing: Int?, val chosen: Int?, val heights: List<Int>, val info: String?)

@Composable
private fun rememberPicture(app: AppState): Picture {
    val connection = app.connection
    val graph = app.graph
    val current by connection.current.collectAsState()
    val audioOnly by connection.audioOnly.collectAsState()
    val chosen by connection.heightOverride.collectAsState()
    val metered = graph.network.metered.collectAsState().value
    val stream = current?.let { v -> graph.resolver.cached(StreamRequest(v.id, graph.settings.streamQuality(metered), connection.currentHeight())) }
    val heights = stream?.availableHeights?.filter { it >= 144 }?.distinct()?.sortedDescending().orEmpty().ifEmpty { listOf(2160, 1440, 1080, 720, 480, 360, 240, 144) }
    // Auto's ladder: the height is whatever the player has moved to, so it's read off the picture.
    val adaptive = current != null && !audioOnly && connection.currentAdaptive()
    val size by connection.videoSize.collectAsState()
    if (adaptive) return Picture(size.takeIf { it.width > 0 && it.height > 0 }?.let { minOf(it.width, it.height) }, chosen, heights, null)
    return Picture(stream?.video?.height, chosen, heights, stream?.takeUnless { it.isHls || audioOnly && it.video != null }?.let(::streamInfo))
}

private fun streamInfo(st: ResolvedStream): String = listOfNotNull(
    st.video?.let { v -> listOfNotNull(codecName(v.codecs ?: v.mimeType), v.height?.let { "${it}p" }).joinToString(" ") },
    listOfNotNull(codecName(st.codecs ?: st.mimeType), st.bitrate?.let { "${it / 1000} kbps" }).joinToString(" "),
    st.clientName.replace('_', ' ') + if (st.isSabr) " · SABR" else "",
).joinToString(" · ")

@Composable
private fun QualitySetting(connection: PlayerConnection, picture: Picture, short: Boolean) {
    val audioOnly by connection.audioOnly.collectAsState()
    fun choose(height: Int?) { connection.setAudioOnly(false); connection.setHeight(height) }
    Heading("Quality", if (audioOnly) "Sound only" else picture.playing?.let { "${it}p now" }.orEmpty(), quiet = true)
    val inset = PaddingValues(start = SHEET_GUTTER, end = SHEET_GUTTER, top = if (short) 6.dp else 8.dp, bottom = if (short) 10.dp else 14.dp)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(inset), Arrangement.spacedBy(8.dp)) {
        ChoiceChip("Auto", picture.chosen == null && !audioOnly) { choose(null) }
        picture.heights.forEach { h -> ChoiceChip(if (h >= 2160) "4K" else "${h}p", picture.chosen == h && !audioOnly) { choose(h) } }
    }
}

@Composable
private fun ServerRow(app: AppState, line: Boolean) {
    val watch by app.watch.state.collectAsState()
    val video = watch.video ?: return
    if (!ExternalStreams.isExternalId(video.id)) return
    val entry = remember(video.id) { ExternalStreams.lookup(ExternalStreams.tokenOf(video.id)) } ?: return
    if (entry.altStreams.size <= 1) return
    val open = LocalUnfolded.current
    val currentLabel = entry.sourceName.substringBefore(" ·").ifBlank { "Auto" }
    SheetUnfold("Server", currentLabel, line = line, icon = OrielIcons.Globe) {
        ChipFlow {
            entry.altStreams.forEach { st ->
                val isCurrent = st.url == entry.url
                val durText = st.durationSec?.takeIf { it > 0 }?.let { d ->
                    val label = Format.duration(d.toLong())
                    if (d <= 300) " · $label (Clip)" else " · $label"
                }.orEmpty()
                ChoiceChip("${st.server} · ${st.quality}$durText", selected = isCurrent) {
                    open.value = null
                    if (!isCurrent) {
                        val switched = ExternalStreams.register(
                            url = st.url,
                            title = entry.title,
                            sourceName = "${st.server} · ${st.quality}",
                            isHls = st.isHls,
                            headers = st.headers,
                            thumbnail = entry.thumbnail,
                            audioUrl = st.audioUrl,
                            providerId = entry.providerId,
                            sourceLink = entry.sourceLink,
                            channelName = st.channelName ?: entry.channelName,
                            channelAvatar = st.channelAvatar ?: entry.channelAvatar,
                            description = st.description ?: entry.description,
                            viewsText = st.viewsText ?: entry.viewsText,
                            likesText = st.likesText ?: entry.likesText,
                            publishedText = st.publishedText ?: entry.publishedText,
                            durationSec = st.durationSec ?: entry.durationSec,
                            tags = st.tags.ifEmpty { entry.tags },
                            cast = st.cast.ifEmpty { entry.cast },
                            dislikesText = st.dislikesText ?: entry.dislikesText,
                            previewThumbnails = st.previewThumbnails.ifEmpty { entry.previewThumbnails },
                            rawTitle = entry.rawTitle,
                            altStreams = entry.altStreams,
                            heatmap = st.heatmap.ifEmpty { entry.heatmap },
                        )
                        app.openVideo(switched)
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptionsRow(app: AppState, line: Boolean) {
    val captions by app.watch.captions.collectAsState()
    val watch by app.watch.state.collectAsState()
    val subSearching by app.watch.subSearching.collectAsState()
    val lastSubQuery by app.watch.lastSubQuery.collectAsState()
    val lastSubError by app.watch.lastSubError.collectAsState()
    val settings = app.graph.settings
    val open = LocalUnfolded.current
    val isExternal = ExternalStreams.isExternalId(watch.video?.id)
    val hasSubtitleCat = captions.tracks.any { it.name.startsWith("SubtitleCat") }

    if (captions.tracks.isEmpty() && !isExternal) {
        return SheetRow("Captions", {}, value = "None", line = line, enabled = false, icon = OrielIcons.Captions)
    }

    val language = captions.translateTo?.let { Locale.forLanguageTag(it).displayLanguage }
    val summary = when {
        subSearching -> "Searching…"
        captions.tracks.isEmpty() -> "Find CC"
        else -> language ?: captions.selected?.name ?: "Off"
    }
    SheetUnfold("Captions", summary, line = line, icon = OrielIcons.Captions) {
        var translating by remember { mutableStateOf(false) }
        var searching by remember(watch.video?.id) { mutableStateOf(captions.tracks.isEmpty() && isExternal) }
        var draft by remember(lastSubQuery) { mutableStateOf(lastSubQuery) }
        fun pick(change: () -> Unit) { change(); open.value = null }
        BackHandler(translating || (searching && captions.tracks.isNotEmpty())) {
            translating = false
            searching = false
        }
        when {
            translating -> Column {
                ChipFlow {
                    ChoiceChip("Back to captions", false) { translating = false }
                    TRANSLATE_TO.forEach { lang ->
                        ChoiceChip(Locale.forLanguageTag(lang).displayLanguage, captions.translateTo == lang) {
                            pick { (captions.selected ?: captions.tracks.firstOrNull { !it.isAuto } ?: captions.tracks.first()).let { app.watch.selectCaptions(it, lang) } }
                        }
                    }
                }
                Text("Machine translation by YouTube.", style = MaterialTheme.typography.labelMedium, color = quietInk(), modifier = Modifier.padding(top = 10.dp))
            }
            searching && isExternal -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("Code or title (e.g. CAWD-797)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    ActionPill(if (subSearching) "…" else "Find", null, onClick = {
                        app.watch.searchExternalSubtitles(draft)
                    })
                }
                lastSubError?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = quietInk())
                }
                if (captions.tracks.isNotEmpty()) {
                    ChipFlow {
                        ChoiceChip("Back to tracks", false) { searching = false }
                        captions.tracks.forEach { t ->
                            ChoiceChip(t.name.removePrefix("SubtitleCat · "), captions.selected == t) {
                                pick { app.watch.selectCaptions(t) }
                            }
                        }
                    }
                }
            }
            else -> ChipFlow {
                ChoiceChip("Off", captions.selected == null) { pick { app.watch.selectCaptions(null); settings.update { it.copy(captions = false) } } }
                captions.tracks.forEach { t ->
                    val label = if (t.name.startsWith("SubtitleCat · ")) t.name.removePrefix("SubtitleCat · ") else t.name
                    ChoiceChip(label, captions.selected == t && captions.translateTo == null) {
                        pick { app.watch.selectCaptions(t); settings.update { it.copy(captions = true, captionLanguage = t.languageCode) } }
                    }
                }
                if (isExternal) {
                    ChoiceChip("Search SubtitleCat…", false) { searching = true }
                } else if (!hasSubtitleCat) {
                    ChoiceChip("Translate…", captions.translateTo != null) { translating = true }
                }
            }
        }
    }
}

/** Only a dubbed video has a choice of sound. */
@Composable
private fun SoundRow(connection: PlayerConnection) {
    val tracks by connection.audioTracks.collectAsState()
    val open = LocalUnfolded.current
    if (tracks.size < 2) return
    SheetUnfold("Sound", tracks.firstOrNull { it.selected }?.name ?: "Original", icon = OrielIcons.Language) {
        Column {
            ChipFlow { tracks.forEach { t -> ChoiceChip(t.name, t.selected) { connection.selectAudioTrack(t); open.value = null } } }
            Text(
                "Videos after this one start in the same language when they have it.", style = MaterialTheme.typography.labelMedium, color = quietInk(),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun SleepRow(connection: PlayerConnection) {
    val sleepAt by connection.sleepAt.collectAsState()
    val atEnd by connection.sleepAtEnd.collectAsState()
    val open = LocalUnfolded.current
    val value = when {
        atEnd -> "End of video"
        else -> sleepAt?.let { "${(it - System.currentTimeMillis()) / 60_000 + 1} min left" } ?: "Off"
    }
    SheetUnfold("Sleep timer", value, icon = OrielIcons.Sleep) {
        ChipFlow {
            ChoiceChip("Off", sleepAt == null && !atEnd) { connection.cancelSleepTimer(); open.value = null }
            listOf(15, 30, 45, 60, 90).forEach { m -> ChoiceChip("$m min", false) { connection.setSleepTimer(m); open.value = null } }
            ChoiceChip("End of video", atEnd) { connection.sleepAtEndOfVideo(); open.value = null }
        }
    }
}

@Composable
private fun ShareRow(app: AppState, isLive: Boolean, close: (() -> Unit) -> Unit) {
    val video by app.connection.current.collectAsState()
    // As it opened: the moment worth sharing was the one that opened it.
    val at = remember(video?.id) { if (isLive) 0L else app.connection.position() }
    val item = video ?: return
    SheetRow(if (at >= 1000) "Share from ${Format.durationMs(at)}" else "Share", { close { app.share(item, at) } }, icon = OrielIcons.Share)
}

@Composable
private fun Toggles(app: AppState, short: Boolean, modifier: Modifier, onPip: () -> Unit) {
    val connection = app.connection
    val audioOnly by connection.audioOnly.collectAsState()
    val repeat by connection.repeat.collectAsState()
    val autoplay by app.graph.settings.state.collectSlice { it.autoplay }
    val danmaku by app.graph.settings.state.collectSlice { it.danmakuEnabled }
    val canFloat = remember { supportsPip(app.activity) }
    Row(modifier.fillMaxWidth().padding(start = SHEET_GUTTER - 6.dp, end = SHEET_GUTTER - 6.dp, top = if (short) 11.dp else 18.dp, bottom = if (short) 4.dp else 14.dp)) {
        val each = Modifier.weight(1f)
        val disc = if (short) 44.dp else 52.dp
        RoundToggle(OrielIcons.AudioOnly, "Audio", audioOnly, disc, each) { connection.setAudioOnly(!audioOnly) }
        RoundToggle(Glyphs.LoopOne, "Loop", repeat == Player.REPEAT_MODE_ONE, disc, each) { connection.toggleLoop() }
        RoundToggle(OrielIcons.Comments, "Scroll", danmaku, disc, each) { app.graph.settings.update { it.copy(danmakuEnabled = !danmaku) } }
        RoundToggle(OrielIcons.Autoplay, "Autoplay", autoplay, disc, each) { app.graph.settings.update { it.copy(autoplay = !autoplay) } }
        if (canFloat) RoundToggle(OrielIcons.Pip, "Float", null, disc, each, onPip)
    }
}

/** A round button over its name: filled with the page's ink while it's on. [on] is null for one that only acts. */
@Composable
private fun RoundToggle(icon: ImageVector, label: String, on: Boolean?, disc: Dp, modifier: Modifier, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val fill = animateFloatAsState(if (on == true) 1f else 0f, motion(Sp.Snappy.unit), label = "toggle")
    val ink = MaterialTheme.colorScheme.onSurface
    val rest = veil()
    val tap = { haptics.play(if (on == null) Haptic.Tap else if (on) Haptic.ToggleOff else Haptic.ToggleOn); onClick() }
    Column(
        modifier.then(
            if (on == null) Modifier.clickable(null, TilePress, role = Role.Button, onClick = tap)
            else Modifier.toggleable(on, null, TilePress, role = Role.Switch) { tap() },
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(disc).drawBehind {
                drawCircle(rest)
                drawCircle(ink, radius = size.minDimension / 2 * (0.6f + 0.4f * fill.value), alpha = fill.value.coerceIn(0f, 1f))
            },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = if (on == true) MaterialTheme.colorScheme.surface else ink, modifier = Modifier.size(24.dp)) }
        Text(label, style = MaterialTheme.typography.labelMedium, color = quietInk(), textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(top = 7.dp))
    }
}

private fun codecName(codec: String?): String? {
    val c = codec?.lowercase() ?: return null
    return when {
        "vp09" in c || "vp9" in c -> "VP9"
        "av01" in c -> "AV1"
        "avc" in c -> "H.264"
        "opus" in c -> "Opus"
        "mp4a" in c || "aac" in c -> "AAC"
        else -> c.substringAfter('/').substringBefore(';').uppercase()
    }
}
