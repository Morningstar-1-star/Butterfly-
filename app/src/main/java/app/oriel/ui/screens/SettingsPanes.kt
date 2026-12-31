package app.oriel.ui.screens

import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.oriel.core.extras.SponsorBlock
import app.oriel.data.Accent
import app.oriel.data.AmbientMode
import app.oriel.data.AudioQuality
import app.oriel.data.MiniPlayer
import app.oriel.data.ThemeMode
import app.oriel.data.Transport
import app.oriel.data.VideoQuality
import app.oriel.data.Wash
import app.oriel.ui.AlertAction
import app.oriel.ui.AlertSpec
import app.oriel.ui.components.ChipFlow
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SheetChoice
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetRow
import app.oriel.ui.components.SheetSwitch
import app.oriel.ui.components.drawWash
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rowLine
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.LocalAccent
import app.oriel.ui.theme.LocalIsDark
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.LocalWash
import app.oriel.ui.theme.Sp
import app.oriel.ui.theme.accent
import app.oriel.ui.theme.accentColor
import app.oriel.update.Updates
import app.oriel.util.Format
import coil3.SingletonImageLoader
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun QualitySettings(p: SettingsPage) {
    val s = p.s
    val signedIn by p.graph.account.signedIn.collectAsState()
    val profile by p.graph.account.active.collectAsState()
    SheetChoice("On Wi-Fi", VideoQuality.entries, s.videoWifi, { it.label }, line = false) { v -> p.set { it.copy(videoWifi = v) } }
    SheetChoice("On mobile data", VideoQuality.entries, s.videoCellular, { it.label }) { v -> p.set { it.copy(videoCellular = v) } }
    SheetSwitch("Data saver", s.dataSaver, { v -> p.set { it.copy(dataSaver = v) } }, detail = "Uses less, looks softer")
    SheetChoice("Sound", AudioQuality.entries, s.audioQuality, { it.label }, detail = s.audioQuality.detail) { v -> p.set { it.copy(audioQuality = v) } }
    if (signedIn) SheetSwitch("Premium sound", profile.premiumFormats, { v -> p.graph.account.setPremium(profile.id, v) }, detail = "256 kbps, on Premium accounts")
}

@Composable
internal fun PlaybackSettings(p: SettingsPage) {
    val s = p.s
    SheetSwitch("Autoplay next", s.autoplay, { v -> p.set { it.copy(autoplay = v) } }, line = false)
    SheetSwitch("Resume where I left off", s.resumePlayback, { v -> p.set { it.copy(resumePlayback = v) } })
    SheetChoice("Double tap skips", listOf(5, 10, 15, 20, 30), s.doubleTapSeekSec, { "$it s" }) { v -> p.set { it.copy(doubleTapSeekSec = v) } }
    SheetSwitch("Swipe gestures in full screen", s.sideSwipes, { v -> p.set { it.copy(sideSwipes = v) } }, detail = "Left: brightness · Right: volume · Top: speed")
    SheetSwitch("Force 1.0× speed for music", s.forceMusicNormalSpeed, { v -> p.set { it.copy(forceMusicNormalSpeed = v) } }, detail = "Drops songs to 1.0× and restores your speed on the next video")
    SheetChoice("Ambient mode (video only)", AmbientMode.entries, s.ambientMode, { it.label }) { v -> p.set { it.copy(ambientMode = v) } }
    SheetSwitch("Watch later & Queue on thumbnails", s.showThumbQuickActions, { v -> p.set { it.copy(showThumbQuickActions = v) } }, detail = "Quick icons at top-right (hold Watch later for playlists)")
    SheetSwitch("Scrolling comments (NicoNico)", s.danmakuEnabled, { v -> p.set { it.copy(danmakuEnabled = v) } }, detail = "Overlay YouTube comments sliding across the video")
    SeekbarCustomization(p)
    GeminiKeySetting(p)
    // Changing it outranks a track picked in the player earlier this session.
    SheetSwitch("Original sound over dubs", s.preferOriginalAudio, { v -> p.graph.sessionAudio = null; p.set { it.copy(preferOriginalAudio = v) } })
    SheetSwitch("Captions", s.captions, { v -> p.set { it.copy(captions = v) } })
    CaptionStyle(p)
    SheetSwitch("Keep playing in background", s.backgroundPlay, { v -> p.set { it.copy(backgroundPlay = v) } })
    SheetSwitch("Float when I leave Butterfly", s.autoPip, { v -> p.set { it.copy(autoPip = v) } })
    SheetSwitch(
        "Float inside Butterfly", s.miniPlayer == MiniPlayer.WINDOW, { v -> p.set { it.copy(miniPlayer = if (v) MiniPlayer.WINDOW else MiniPlayer.BAR) } },
        detail = "A small window instead of a bar on the dock",
    )
    SheetSwitch("Ready the next video", s.prefetchNext, { v -> p.set { it.copy(prefetchNext = v) } }, detail = "It starts at once, for a little more data")
}

private val SEEKBAR_COLORS = listOf(
    "White" to 0L,
    "Red" to 0xFFFF2D55L,
    "Cyan" to 0xFF00E5FFL,
    "Gold" to 0xFFFFD60AL,
    "Mint" to 0xFF34C759L,
    "Pink" to 0xFFFF66C4L,
    "Purple" to 0xFFBF5AF2L,
)

@Composable
private fun GeminiKeySetting(p: SettingsPage) {
    var draft by remember(p.s.geminiApiKey) { mutableStateOf(p.s.geminiApiKey) }
    Column(Modifier.rowLine().fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("AI Q&A Gemini key (optional)", style = MaterialTheme.typography.bodyLarge)
        Text("Leave blank for free on-device summary & transcript Q&A.", style = MaterialTheme.typography.bodySmall, color = quietInk())
        androidx.compose.material3.OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = { Text("AIza…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("Save key", selected = false) { p.set { it.copy(geminiApiKey = draft.trim()) }; p.app.notice("Gemini key saved") }
            if (p.s.geminiApiKey.isNotBlank()) ChoiceChip("Clear", selected = false) { draft = ""; p.set { it.copy(geminiApiKey = "") } }
        }
    }
}

@Composable
private fun SeekbarCustomization(p: SettingsPage) {
    val s = p.s
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            p.set { it.copy(seekbarThumbUri = uri.toString()) }
        }
    }
    Column(Modifier.rowLine().fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Seekbar colour", style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SEEKBAR_COLORS.forEach { (label, argb) ->
                val c = if (argb == 0L) Color.White else Color(argb)
                val selected = s.seekbarColor == argb
                Box(
                    Modifier.size(28.dp).clip(CircleShape)
                        .background(c)
                        .border(if (selected) 2.5.dp else 1.dp, if (selected) accent() else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .selectable(selected, role = Role.RadioButton) { p.set { it.copy(seekbarColor = argb) } }
                        .semantics { contentDescription = label },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(if (s.seekbarThumbUri == null) "Pick thumb image" else "Change thumb image", s.seekbarThumbUri != null) {
                picker.launch(arrayOf("image/*"))
            }
            if (s.seekbarThumbUri != null) {
                ChoiceChip("Reset thumb", false) { p.set { it.copy(seekbarThumbUri = null) } }
            }
        }
    }
}

@Composable
internal fun CommunitySettings(p: SettingsPage) {
    val s = p.s
    SheetSwitch("Skip parts of videos", s.sponsorBlock, { v -> p.set { it.copy(sponsorBlock = v) } }, detail = "Marked by the SponsorBlock community", line = false)
    val reduce = LocalReduceAnimation.current
    AnimatedVisibility(
        s.sponsorBlock,
        enter = if (reduce) fadeIn() else expandVertically(Sp.Page.spec()) + fadeIn(),
        exit = if (reduce) fadeOut() else shrinkVertically(Sp.Page.spec()) + fadeOut(),
    ) {
        ChipFlow(Modifier.padding(horizontal = SHEET_GUTTER).padding(top = 2.dp, bottom = 14.dp)) {
            SponsorBlock.DEFAULT_CATEGORIES.plus(listOf("preview", "filler")).forEach { c ->
                val on = c in s.sponsorCategories
                ChoiceChip(SponsorBlock.label(c), on, multi = true) { p.set { st -> st.copy(sponsorCategories = if (on) st.sponsorCategories - c else st.sponsorCategories + c) } }
            }
        }
    }
    SheetSwitch("Show dislike counts", s.returnDislike, { v -> p.set { it.copy(returnDislike = v) } }, detail = "Estimated by Return YouTube Dislike")
    SheetNote("SponsorBlock is asked by the first 4 characters of a hash of the video's id. Return YouTube Dislike receives the id.")
}

@Composable
internal fun AppearanceSettings(p: SettingsPage) {
    val s = p.s
    Row(Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER).padding(top = 4.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM).forEach { mode -> ThemeCard(mode, selected = s.theme == mode, modifier = Modifier.weight(1f)) { p.set { it.copy(theme = mode) } } }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER - 6.dp).padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Accent.entries.forEach { a -> AccentSwatch(a, selected = s.accent == a) { p.set { it.copy(accent = a) } } }
    }
    SheetSwitch("True black", s.trueBlack, { v -> p.set { it.copy(trueBlack = v) } })
    SheetSwitch("Hide Shorts (use Explore tab)", s.hideShorts, { v -> p.set { it.copy(hideShorts = v) } }, detail = "Hides Shorts from feeds and replaces the Shorts tab with Explore & Sources")
    SheetChoice("Light behind pages", Wash.entries, s.wash, { it.label }) { v -> p.set { it.copy(wash = v) } }
    SheetSwitch("Solid surfaces", s.reduceBlur, { v -> p.set { it.copy(reduceBlur = v) } }, detail = "Turns the glass off")
    SheetSwitch(
        "Liquid glass", s.liquidGlass && !s.reduceBlur, { v -> p.set { it.copy(liquidGlass = v) } },
        detail = if (s.reduceBlur) "Off with solid surfaces" else "Bends what's behind it; off, it only blurs", enabled = !s.reduceBlur,
    )
    SheetSwitch("Reduce motion", s.reduceAnimation, { v -> p.set { it.copy(reduceAnimation = v) } })
    SheetSwitch(
        "Liquid motion", s.liquidMotion && !s.reduceAnimation, { v -> p.set { it.copy(liquidMotion = v) } },
        detail = if (s.reduceAnimation) "Off with reduced motion" else "Controls stretch and settle like drops", enabled = !s.reduceAnimation,
    )
    SheetSwitch("Highest refresh rate", s.highRefreshRate, { v -> p.set { it.copy(highRefreshRate = v) } })
}

/** A theme as a small picture of the app in it: a page, a card and a bar; System is Modifier.weight(1f) of each. */
@Composable
private fun ThemeCard(mode: ThemeMode, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val ring = accent()
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).selectable(selected, role = Role.RadioButton) { haptics.play(Haptic.Select); onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.56f)
                .border(if (selected) 2.5.dp else 1.dp, if (selected) ring else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                .padding(if (selected) 5.dp else 1.dp).clip(RoundedCornerShape(if (selected) 11.dp else 15.dp)),
        ) {
            when (mode) {
                ThemeMode.DARK -> MiniApp(dark = true)
                ThemeMode.LIGHT -> MiniApp(dark = false)
                ThemeMode.SYSTEM -> Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) { MiniApp(dark = false) }
                    Box(Modifier.weight(1f)) { MiniApp(dark = true) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(mode.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 1f else 0.58f))
        Spacer(Modifier.height(2.dp))
    }
}

/** The app in miniature, in the accent and backdrop chosen now: its wash, two tiles, a pane and the tab bar. */
@Composable
private fun MiniApp(dark: Boolean) {
    val page = if (dark) Color.Black else Color(0xFFEDEDF2)
    val glass = if (dark) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.85f)
    val ink = if (dark) Color.White else Color.Black
    val accent = accentColor(LocalAccent.current, dark)
    val wash = LocalWash.current
    Column(Modifier.fillMaxSize().background(page).drawBehind { drawWash(accent, dark, wash) }.padding(7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.padding(top = 2.dp, bottom = 1.dp).fillMaxWidth(0.5f).height(5.dp).clip(CircleShape).background(ink.copy(alpha = 0.85f)))
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(2) { i ->
                Box(Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(6.dp)).background(glass).padding(4.dp), contentAlignment = Alignment.TopEnd) {
                    Box(Modifier.size(11.dp, 6.dp).clip(CircleShape).background(if (i == 0) accent else ink.copy(alpha = 0.18f)))
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1.3f).clip(RoundedCornerShape(6.dp)).background(glass))
        Box(Modifier.padding(top = 1.dp).fillMaxWidth().height(10.dp).clip(CircleShape).background(glass))
    }
}

@Composable
private fun AccentSwatch(option: Accent, selected: Boolean, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val colour = accentColor(option, LocalIsDark.current)
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .selectable(selected, role = Role.RadioButton) { haptics.play(Haptic.Select); onClick() }
            .semantics { contentDescription = option.label },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(40.dp).border(2.5.dp, colour, CircleShape))
        Box(Modifier.size(if (selected) 28.dp else 32.dp).clip(CircleShape).background(colour).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
    }
}

@Composable
internal fun PrivacySettings(p: SettingsPage) {
    val s = p.s
    val app = p.app
    val graph = p.graph
    val signedIn by graph.account.signedIn.collectAsState()
    val syncing by graph.account.syncing.collectAsState()
    SheetSwitch("Pause watch history", s.pauseHistory, { v -> p.set { it.copy(pauseHistory = v) } }, line = false)
    SheetSwitch("Pause search history", s.pauseSearchHistory, { v -> p.set { it.copy(pauseSearchHistory = v) } })
    if (graph.telemetry.available) SheetSwitch(
        "Share anonymous usage", s.telemetry == true, { v -> p.set { it.copy(telemetry = v) } },
        detail = "Counts like app opens and crashes. Never what you watch or search",
    )
    if (signedIn) SheetRow("Sync library now", { syncLibrary(app) }, value = if (syncing) "Syncing…" else null, enabled = !syncing)
    val clear = listOf<Pair<String, () -> Unit>>(
        "Clear history" to {
            app.alert = AlertSpec("Clear watch history?", "This clears history and resume positions on this device.", listOf(
                AlertAction("Cancel"),
                AlertAction("Clear", destructive = true) { graph.library.clearHistory(); app.notice("History cleared") },
            ))
        },
        "Clear searches" to {
            app.alert = AlertSpec("Clear search history?", "This clears the searches Butterfly remembers on this device.", listOf(
                AlertAction("Cancel"),
                AlertAction("Clear", destructive = true) { graph.library.clearSearches(); app.notice("Search history cleared") },
            ))
        },
    )
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { delay(3000); sure = false } }
    val out = if (sure) "Tap again to sign out" else "Sign out"
    Row(Modifier.fillMaxWidth().rowLine()) {
        val leave = { if (sure) app.scope.launch { graph.account.signOut(keepLibrary = true) } else sure = true }
        SheetActions(if (signedIn) clear + (out to { leave() }) else clear)
    }
}

/** What's kept on the phone, and where and in what language it says it is. [country] opens the list of countries. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun PhoneSettings(p: SettingsPage, news: () -> Unit, country: () -> Unit) {
    val s = p.s
    val graph = p.graph
    val context = LocalContext.current
    var held by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { held = withContext(Dispatchers.IO) { runCatching { graph.caches.stream.cacheSpace }.getOrNull() } }
    val langs = listOf<String?>(null, "en", "es", "pt", "fr", "de", "it", "nl", "pl", "tr", "ru", "uk", "ar", "hi", "bn", "id", "vi", "th", "ja", "ko", "zh-Hans", "zh-Hant")
    SheetChoice(
        "Video cache", listOf(256, 512, 1024, 2048, 4096), s.streamCacheMb, ::cacheLabel, detail = held?.let { "${Format.bytes(it)} in use. A new size starts with the next launch" },
        line = false,
    ) { v -> p.set { it.copy(streamCacheMb = v) } }
    SheetSwitch("Keep queue between visits", s.persistQueue, { v -> p.set { it.copy(persistQueue = v) } })
    SheetRow("Popular in", country, value = s.country?.let(::countryName) ?: "Automatic", trailing = { Icon(OrielIcons.Chevron, null, tint = quietInk(), modifier = Modifier.size(13.dp)) })
    SheetChoice("Language", langs, s.language, { it?.let { l -> Locale.forLanguageTag(l).displayName } ?: "Automatic" }) { v -> p.set { it.copy(language = v) }; graph.applyLocale() }
    SheetChoice("Video delivery", Transport.entries, s.transport, { it.label }, detail = s.transport.detail) { v -> p.set { it.copy(transport = v) } }
    SheetRow("What's new", news)
    UpdateRows()
    Row(Modifier.fillMaxWidth().rowLine()) {
        SheetActions(listOf("Clear caches" to {
            p.app.alert = AlertSpec("Clear caches?", "Played videos, pages and images are fetched again as they're needed. Your library and history stay.", listOf(
                AlertAction("Cancel"),
                AlertAction("Clear", destructive = true) {
                    p.app.scope.launch {
                        withContext(Dispatchers.IO) {
                            graph.caches.clearStreamCache()
                            graph.pages.clear()
                            SingletonImageLoader.get(context).let { it.memoryCache?.clear(); it.diskCache?.clear() }
                        }
                        graph.yt.clearCache()
                        held = 0
                        p.app.notice("Caches cleared")
                    }
                },
            ))
        }))
    }
}

internal fun cacheLabel(mb: Int): String = if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"

/** Updates, where this build has them: a check goes to Oriel's GitHub page with the app's version alone. */
@Composable
private fun UpdateRows() {
    val context = LocalContext.current
    val updates = remember(context) { Updates.get(context) }
    val update by updates.state.collectAsState()
    if (!update.supported) return
    update.available?.let { r -> SheetRow("Update to ${r.version}", updates::open) }
    SheetRow(
        "Check for updates", updates::checkNow,
        detail = if (update.lastChecked > 0) "Checked ${DateUtils.getRelativeTimeSpanString(update.lastChecked, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}" else null,
        value = if (update.checking) "Checking…" else null, enabled = !update.checking,
    )
    SheetSwitch("Check once a day", update.autoCheck, updates::setAutoCheck)
    SheetSwitch("Beta updates", update.betaUpdates, updates::setBetaUpdates)
}
