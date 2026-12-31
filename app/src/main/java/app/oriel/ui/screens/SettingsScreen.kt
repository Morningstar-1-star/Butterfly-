package app.oriel.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.oriel.AppGraph
import app.oriel.BuildConfig
import app.oriel.R
import app.oriel.data.SettingsState
import app.oriel.ui.AppState
import app.oriel.ui.LocalAppState
import app.oriel.ui.PageWidth
import app.oriel.ui.components.Avatar
import app.oriel.ui.components.GlyphDisc
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.PAGE_GUTTER
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SearchField
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetRow
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.quietInk
import app.oriel.ui.components.rowLine
import app.oriel.sources.SourcesSettingsPane
import app.oriel.ui.navigation.LoginRoute
import app.oriel.ui.navigation.SourcesRoute
import app.oriel.update.Updates
import java.util.Locale

/** Settings' sheets, each opened from its tile. */
enum class SettingsSection(val title: String) {
    QUALITY("Quality"), PLAYBACK("Playback"), COMMUNITY("Skipping"), APPEARANCE("Appearance"),
    PRIVACY("Privacy"), PHONE("This phone"), COUNTRY("Popular in"), LICENCES("Licences"), ABOUT("Butterfly"), NEWS("What's new"), NOTIFICATIONS("Notifications"), SOURCES("Sources"),
}

@Composable
fun SettingsScreen() = SettingsSectionScreen(null)

/** Settings: who's signed in, then a tile per kind of setting ([SettingsHub]). [name] is the sheet it opens with. */
@Composable
fun SettingsSectionScreen(name: String?) {
    val app = LocalAppState.current
    val graph = app.graph
    val s by graph.settings.state.collectAsState()
    val signedIn by graph.account.signedIn.collectAsState()
    val account by graph.account.account.collectAsState()
    val expired by graph.account.sessionExpired.collectAsState()
    val profiles by graph.account.profiles.collectAsState()
    val recent by graph.library.state.collectSlice { l -> l.history.take(6).map { it.video } }
    val rules by graph.notifications.rules.collectAsState()
    val context = LocalContext.current
    val updates = remember(context) { Updates.get(context) }
    val update by updates.state.collectAsState()
    var section by rememberSaveable { mutableStateOf(SettingsSection.entries.firstOrNull { it.name == name }) }

    PageScaffold(title = "Settings", state = rememberPageState(), onBack = app::back, width = PageWidth.Form, largeTitle = false) {
        if (signedIn && expired) item(key = "expired") { SessionExpiredCard(onSignIn = { app.navigate(LoginRoute(reauth = graph.account.active.value.id)) }) }
        item(key = "account") {
            val anchor = remember { AnchorHolder() }
            val others = profiles.any { !it.isGuest }
            when {
                signedIn -> HubAccount(account?.name ?: "Signed in", account?.handle ?: account?.email, "Switch", onClick = { app.openAccounts(anchor.bounds) }) {
                    Avatar(account?.avatar, 54.dp, Modifier.accountsAnchor(anchor), name = account?.name)
                }
                others -> HubAccount("Guest", "On this device only", "Switch", onClick = { app.openAccounts(anchor.bounds) }) { GlyphDisc(OrielIcons.You, 54.dp) }
                else -> HubAccount("Sign in with Google", "Sync likes, subscriptions and playlists", null, onClick = { app.signIn() }) { GlyphDisc(OrielIcons.You, 54.dp) }
            }
        }
        item(key = "tiles") { SettingsHub(s, recent, bellSummary(rules).takeIf { signedIn }) { section = it } }
        item(key = "oriel") {
            val links = listOf<Pair<String, () -> Unit>>(
                "Report a problem" to { app.reportProblem() },
                "Licences" to { section = SettingsSection.LICENCES },
                "About" to { section = SettingsSection.ABOUT },
            )
            val release = update.available?.takeIf { update.supported }
            val first: Pair<String, () -> Unit>? = when {
                release != null -> "Update to ${release.version}" to updates::open
                update.history.unread -> "What's new" to { section = SettingsSection.NEWS }
                else -> null
            }
            HubFooter(listOfNotNull(first) + links, first != null)
        }
    }

    section?.let { shown ->
        // A new sheet for the list of countries, which brings its own scroll.
        key(shown == SettingsSection.COUNTRY) {
            OrielSheet({ section = null }, scrollable = shown != SettingsSection.COUNTRY) { SettingsSheet(shown, SettingsPage(app, s), { section = null }) { section = it } }
        }
    }
}

/** What a sheet of settings works with: the app, the settings as they are, and how to change one. */
internal class SettingsPage(val app: AppState, val s: SettingsState) {
    val graph: AppGraph get() = app.graph
    fun set(t: (SettingsState) -> SettingsState) = graph.settings.update(t)
}

@Composable
private fun ColumnScope.SettingsSheet(section: SettingsSection, page: SettingsPage, close: () -> Unit, go: (SettingsSection) -> Unit) {
    val title = if (section == SettingsSection.SOURCES) "Sources" else section.title
    SheetTitle(title, onBack = if (section == SettingsSection.COUNTRY) ({ go(SettingsSection.PHONE) }) else null)
    when (section) {
        SettingsSection.QUALITY -> QualitySettings(page)
        SettingsSection.PLAYBACK -> PlaybackSettings(page)
        SettingsSection.COMMUNITY -> CommunitySettings(page)
        SettingsSection.APPEARANCE -> AppearanceSettings(page)
        SettingsSection.PRIVACY -> PrivacySettings(page)
        SettingsSection.PHONE -> PhoneSettings(page, { go(SettingsSection.NEWS) }) { go(SettingsSection.COUNTRY) }
        SettingsSection.COUNTRY -> Countries(page) { go(SettingsSection.PHONE) }
        SettingsSection.LICENCES -> LICENCES.forEachIndexed { i, l -> LicenceRow(l, line = i > 0) }
        SettingsSection.ABOUT -> AboutOriel(page.app) { go(SettingsSection.NEWS) }
        SettingsSection.NEWS -> WhatsNew(page.app)
        SettingsSection.NOTIFICATIONS -> NotificationSettings(page)
        SettingsSection.SOURCES -> {
            SheetRow(
                "Browse Sources",
                { close(); page.app.navigate(SourcesRoute) },
                detail = "Dailymotion, Bilibili, OlaMovies, Tencent, Archive.org, Sextb, Hstream…",
                line = false,
            )
            SourcesSettingsPane(page.graph.sourcesConfig, page.graph.mediaServer, onClose = close)
        }
    }
}

@Composable
private fun LicenceRow(l: Licensed, line: Boolean) = Row(Modifier.rowLine(line).fillMaxWidth().padding(horizontal = SHEET_GUTTER, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text(l.name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W500))
        l.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quietInk()) }
    }
    Text(l.licence, style = MaterialTheme.typography.bodyMedium, color = quietInk(), textAlign = TextAlign.End, modifier = Modifier.padding(start = 14.dp).widthIn(max = 150.dp))
}

@Composable
private fun AboutOriel(app: AppState, news: () -> Unit) {
    Row(Modifier.padding(horizontal = SHEET_GUTTER).padding(top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        AppMark(64.dp)
        Column(Modifier.padding(start = 16.dp)) {
            // Credit required by NOTICE (GPL-3.0 section 7(b)); forks must keep it.
            Text("Made by khush2003", style = MaterialTheme.typography.titleMedium)
            Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium, color = quietInk())
        }
    }
    SheetNote("$COPYRIGHT. Free software under the GNU GPL v3; see Licences. Not affiliated with or endorsed by YouTube or Google.")
    SheetActions(listOf("What's new" to news, "Source code" to { app.openExternally(SOURCE_URL) }))
}

/** The app's own icon, drawn from the launcher's layers. */
@Composable
private fun AppMark(size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.23f)), contentAlignment = Alignment.Center) {
        // The layers are 108 dp with the mark in the middle 72, as adaptive icons are: shown at 1.5x.
        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(size * 1.5f))
    }
}

/** Every country to be shown what's popular in, with a field to find one by. */
@Composable
private fun ColumnScope.Countries(p: SettingsPage, done: () -> Unit) {
    var query by remember { mutableStateOf("") }
    // Each name worked out once: sorting by a fresh Locale per comparison stalls the tap.
    val names = remember { Locale.getISOCountries().associateWith(::countryName) }
    val all = remember { listOf<String?>(null) + names.keys.sortedBy { names[it] } }
    fun label(code: String?) = code?.let { names[it] } ?: "Automatic"
    val shown = remember(query) { if (query.isBlank()) all else all.filter { label(it).contains(query.trim(), ignoreCase = true) } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = all.indexOf(p.s.country).coerceAtLeast(0))
    SearchField(
        query, { query = it }, { }, Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        placeholder = "Search", shape = CircleShape, fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
    )
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
        items(shown.size, key = { shown[it].orEmpty() }, contentType = { "country" }) { i ->
            val code = shown[i]
            SheetRow(
                label(code), { p.set { it.copy(country = code) }; p.graph.applyLocale(); done() }, line = i > 0,
                trailing = if (code == p.s.country) ({ Icon(OrielIcons.Check, "Chosen", Modifier.size(18.dp)) }) else null,
            )
        }
    }
}

internal fun countryName(code: String): String = Locale.Builder().setRegion(code).build().displayCountry

private const val COPYRIGHT = "Butterfly v2 © 2026 · Built on Oriel © 2026 khush2003"
private const val SOURCE_URL = "https://github.com/Morningstar-1-star/Butterfly-"

private class Licensed(val name: String, val note: String?, val licence: String)

private val LICENCES = listOf(
    Licensed("Butterfly", "Multi-source integration & fast-start tuning", "GPL-3.0"),
    Licensed("Oriel", "© 2026 khush2003 — UI, liquid glass & player", "GPL-3.0 only, with attribution terms (NOTICE)"),
    Licensed("Litube", "StartupHls playlist ordering & fast-start reference", "GPL-3.0"),
    Licensed("BitChord", "Interface design and components", "GPL-3.0"),
    Licensed("InnerTubeX", "Stream resolution", "GPL-3.0"),
    Licensed("Echo-Music, Convx", "Glass and overscroll, via BitChord", "GPL-3.0"),
    Licensed("Kyant0 backdrop", "Liquid glass, © 2025 Kyant0", "Apache-2.0"),
    Licensed("AndroidX, Jetpack Compose, Media3", null, "Apache-2.0"),
    Licensed("Coil", null, "Apache-2.0"),
    Licensed("Ktor", null, "Apache-2.0"),
    Licensed("kotlinx.serialization, kotlinx.coroutines", null, "Apache-2.0"),
    Licensed("OkHttp", null, "Apache-2.0"),
    Licensed("quickjs-kt", "With QuickJS (MIT), via InnerTubeX", "Apache-2.0"),
    Licensed("Hanken Grotesk typeface", "© 2021 The Hanken Grotesk Project Authors", "OFL-1.1"),
    Licensed("Inter typeface", "© 2016 The Inter Project Authors", "OFL-1.1"),
    Licensed("SponsorBlock data", null, "CC BY-NC-SA 4.0"),
)
