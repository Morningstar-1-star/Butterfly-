package app.oriel.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.oriel.BuildConfig
import app.oriel.ui.AppState
import app.oriel.ui.components.ActionPill
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.SHEET_GUTTER
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SheetLabel
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.SheetUnfold
import app.oriel.ui.components.TextAction
import app.oriel.ui.navigation.SettingsSectionRoute
import app.oriel.update.Release
import app.oriel.update.ReleaseAsset
import app.oriel.update.ReleaseNotes
import app.oriel.update.SemVer
import app.oriel.update.UpdateInstaller
import app.oriel.update.UpdateProblem
import app.oriel.update.UpdateState
import app.oriel.update.UpdateStep
import app.oriel.update.Updates
import app.oriel.util.Format
import kotlinx.coroutines.flow.first

/**
 * Runs updates for the app's frame: the daily check once the UI is up, results as notices,
 * carrying on when the person comes back from "Install unknown apps", starting Android's
 * confirmation, and the sheet when there's something to offer.
 */
@Composable
fun UpdateHost(app: AppState) {
    val context = app.activity
    val updates = Updates.get(context)
    val state by updates.state.collectAsState()
    if (!state.supported) return
    LaunchedEffect(updates) { updates.onAppStart() }
    LaunchedEffect(updates) { 
        updates.notices.collect { n ->
            if (n.news) app.notice(n.text, "What's new") { app.navigate(SettingsSectionRoute(SettingsSection.NEWS.name)) } else app.notice(n.text)
        }
     }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) updates.onResume() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    state.confirm?.let { intent ->
        LaunchedEffect(intent) {
            // Checked by Updates before it got here; started from the activity, as a receiver may not.
            runCatching { context.startActivity(intent) }
            updates.confirmHandled()
        }
    }
    val release = state.available
    val apk = state.apk
    // Never over an alert or a report already open: it waits its turn, then stays.
    var showing by remember { mutableStateOf(false) }
    LaunchedEffect(state.prompt) {
        if (!state.prompt) { showing = false; return@LaunchedEffect }
        snapshotFlow { app.alert == null && app.report == null }.first { it }
        showing = true
    }
    if (showing && release != null && apk != null) {
        UpdateSheet(
            release, apk, BuildConfig.VERSION_NAME, missed(state, release), state.step,
            UpdateActions(
                update = updates::update,
                later = updates::later,
                skip = updates::skip,
                cancel = updates::cancel,
                openSettings = {
                    val room = state.step == UpdateStep.Failed(UpdateProblem.SPACE)
                    runCatching { context.startActivity(if (room) Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS) else UpdateInstaller.permissionIntent(context)) }
                },
                openPage = app::openExternally,
            ),
        )
    }
}

/** The releases between the one installed and the one offered. */
private fun missed(state: UpdateState, offered: Release): List<Release> {
    val installed = SemVer.parse(BuildConfig.VERSION_NAME) ?: return emptyList()
    return ReleaseNotes.between(state.history.releases, installed, offered.semVer, state.betaUpdates).filter { it.version != offered.version }
}

/** What the update sheet's buttons do. */
class UpdateActions(
    /** Downloads it, or installs what's been downloaded. */
    val update: () -> Unit,
    val later: () -> Unit,
    val skip: () -> Unit,
    val cancel: () -> Unit,
    /** Android's settings for what the step waits on: installing apps, or its storage. */
    val openSettings: () -> Unit,
    val openPage: (String) -> Unit,
)

/**
 * The offer of [release] to someone on [installed]: what changed, with [missed] the releases passed
 * over on the way, above what to do next, which stays in view as the notes scroll.
 */
@Composable
fun UpdateSheet(release: Release, apk: ReleaseAsset, installed: String, missed: List<Release>, step: UpdateStep, actions: UpdateActions) {
    // Swiped away or closed is "Later"; it also stops a download.
    OrielSheet(onDismiss = actions.later, scrollable = false, maxHeight = 720.dp) {
        SheetTitle("Butterfly ${release.version}")
        SheetNote(listOfNotNull("Beta".takeIf { release.prerelease }, "You have $installed", Format.bytes(apk.size)).joinToString(" · "))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            val lines = remember(release) { ReleaseNotes.parse(release.notes) }
            val brief = remember(lines) { ReleaseNotes.brief(lines) }
            var whole by rememberSaveable(release.version) { mutableStateOf(false) }
            if (whole || lines.isEmpty()) Notes(release, Modifier.padding(horizontal = SHEET_GUTTER, vertical = 6.dp))
            else Notes(brief, Modifier.padding(horizontal = SHEET_GUTTER, vertical = 6.dp))
            SheetActions(
                listOfNotNull(
                    if (!whole && brief.size < lines.size) "Show all" to { whole = true } else null,
                    "Open on GitHub" to { actions.openPage(release.page) },
                ),
            )
            if (missed.isNotEmpty()) {
                SheetLabel("Also new since $installed")
                missed.forEachIndexed { i, r -> SheetUnfold(r.version, releaseDate(r).orEmpty(), line = i > 0) { Notes(r) } }
            }
        }
        Spacer(Modifier.height(14.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = SHEET_GUTTER), horizontalAlignment = Alignment.CenterHorizontally) { NextStep(step, release.page, actions) }
    }
}

@Composable
private fun NextStep(step: UpdateStep, page: String, actions: UpdateActions) {
    val close = LocalSheetClose.current
    when (step) {
        UpdateStep.Offer -> {
            ActionPill("Download", null, actions.update, Modifier.fillMaxWidth(), filled = true)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextAction("Later", { close {} })
                TextAction("Skip this version", { close(actions.skip) })
            }
        }
        is UpdateStep.Downloading -> {
            Status("Downloading… ${Format.bytes(step.read)} of ${Format.bytes(step.total)}")
            Spacer(Modifier.height(10.dp))
            ProgressBar(step.fraction)
            Spacer(Modifier.height(14.dp))
            ActionPill("Cancel", null, actions.cancel, Modifier.fillMaxWidth())
        }
        UpdateStep.Verifying -> Working("Verifying…")
        UpdateStep.Ready -> {
            Status("Ready to install", primary = true)
            Status("Downloaded, and checked to be Butterfly's own.")
            Spacer(Modifier.height(14.dp))
            ActionPill("Install", null, actions.update, Modifier.fillMaxWidth(), filled = true)
            Spacer(Modifier.height(6.dp))
            TextAction("Later", { close {} })
        }
        UpdateStep.Installing -> Working("Waiting for Android to install it…")
        UpdateStep.NeedsPermission -> {
            Status("To install its own updates, Butterfly needs Android's permission to install apps. Turn on Allow from this source, then come back.")
            Spacer(Modifier.height(14.dp))
            ActionPill("Open Settings", null, actions.openSettings, Modifier.fillMaxWidth(), filled = true)
            Spacer(Modifier.height(6.dp))
            TextAction("Later", { close {} })
        }
        is UpdateStep.Failed -> Failed(step.problem, page, actions)
    }
}

@Composable
private fun Failed(problem: UpdateProblem, page: String, actions: UpdateActions) {
    val close = LocalSheetClose.current
    Status(problem.title, primary = true)
    Spacer(Modifier.height(4.dp))
    Status(problem.detail)
    Spacer(Modifier.height(14.dp))
    // Trying again can't make the file the right one, so that isn't offered.
    if (problem == UpdateProblem.UNVERIFIED) {
        ActionPill("Open on GitHub", null, { actions.openPage(page) }, Modifier.fillMaxWidth(), filled = true)
        Spacer(Modifier.height(6.dp))
        TextAction("Later", { close {} })
        return
    }
    ActionPill("Try again", null, actions.update, Modifier.fillMaxWidth(), filled = true)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        if (problem == UpdateProblem.SPACE) TextAction("Free up space", actions.openSettings)
        TextAction("Later", { close {} })
    }
}

@Composable
private fun Status(text: String, primary: Boolean = false) {
    Text(
        text,
        style = if (primary) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
        color = if (primary) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Working(text: String) {
    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        ActivityIndicator()
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** A thin capsule filling with primary, as iOS's progress view. */
@Composable
private fun ProgressBar(fraction: Float) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val fill = MaterialTheme.colorScheme.primary
    val progress by rememberUpdatedState(fraction)
    Box(
        Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(track)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }
            .drawBehind {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(fill, size = Size(size.width * progress, size.height), cornerRadius = r)
            },
    )
}
