package app.oriel.ui.screens

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.oriel.core.model.ShortInfo
import app.oriel.core.model.Video
import app.oriel.ui.LocalAppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.components.Glyphs
import app.oriel.ui.components.LocalAmbient
import app.oriel.ui.components.MessageState
import app.oriel.ui.components.PillAction
import app.oriel.ui.components.RemoteImage
import app.oriel.ui.components.ShortCaption
import app.oriel.ui.components.feedItem
import app.oriel.ui.components.feedPinch
import app.oriel.ui.components.longPressMenuClickable
import app.oriel.ui.components.rememberFeedPinch
import app.oriel.ui.components.shimmer
import app.oriel.ui.fullBleed
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.navigation.Tab
import app.oriel.ui.theme.CardPress
import app.oriel.ui.theme.LocalReduceAnimation
import app.oriel.ui.theme.OriginCapture
import app.oriel.util.Thumbnails
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

private val HAIR = 1.dp

/** The Shorts tab: the sequence as a wall of posters, edge to edge. A tap opens one, and the rest follow it. */
@Composable
fun ShortsGridScreen() {
    val app = LocalAppState.current
    val profile by app.graph.account.active.collectAsState()
    val model: ShortsModel = viewModel(key = "shorts-grid:${profile.id}") { ShortsModel(app.graph, null) }
    val ids by model.ids.collectAsState()
    val infos by model.info.collectAsState()
    val error by model.error.collectAsState()
    val refreshing by model.refreshing.collectAsState()
    var large by rememberSaveable { mutableStateOf(false) }
    val wide = LocalWindowLayout.current.wide
    val columns = when { wide -> if (large) 4 else 6; large -> 2; else -> 3 }
    val pinch = rememberFeedPinch()
    val reduce = LocalReduceAnimation.current
    val haptics = rememberHaptics()
    fun turn(by: Int): Boolean {
        if (large == by > 0) return false
        large = by > 0
        haptics.play(Haptic.Select)
        pinch.arrive(by, reduce)
        return true
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(1_200)
            try { app.shorts.make(); awaitCancellation() } finally { app.shorts.drop() }
        }
    }
    val rows = remember(ids, columns) { ids.chunked(columns) }
    CompositionLocalProvider(
        LocalPinnedBar provides PinnedBar(list = Modifier.feedPinch(pinch, ::turn)),
        LocalAmbient provides ids.firstOrNull()?.let { Thumbnails.short(Video(it, "", isShort = true)) },
    ) {
        PageScaffold(
            title = "Shorts", state = rememberPageState(), tab = Tab.SHORTS, refreshing = refreshing, onRefresh = model::refresh, onNearEnd = model::loadMore,
            largeTitle = false,
            actions = { PillAction(if (large) Glyphs.LayoutLarge else Glyphs.LayoutCompact, if (large) "Smaller pictures" else "Larger pictures") { turn(if (large) -1 else 1) } },
        ) {
            when {
                ids.isEmpty() && error != null -> item(key = "error", contentType = "message") { MessageState(error!!, action = "Try again", onAction = model::retry) }
                ids.isEmpty() -> items(4, key = { "sk$it" }, contentType = { "skeleton" }) { Wall(columns) { repeat(columns) { Box(Modifier.weight(1f).aspectRatio(POSTER).shimmer()) } } }
                else -> items(rows, key = { it.first() }, contentType = { "row" }) { row ->
                    Wall(columns, feedItem()) {
                        row.forEach { id -> Poster(id, infos[id], ids, model, Modifier.weight(1f)) }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

private const val POSTER = 9f / 16f

@Composable
private fun Wall(columns: Int, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fullBleed().fillMaxWidth().padding(bottom = HAIR), horizontalArrangement = Arrangement.spacedBy(if (columns > 1) HAIR else 0.dp), content = content)

@Composable
private fun Poster(id: String, info: ShortInfo?, feed: List<String>, model: ShortsModel, modifier: Modifier) {
    val app = LocalAppState.current
    val origin = remember { OriginCapture() }
    val video = remember(id, info) { Video(id, info?.title.orEmpty(), channel = info?.channel, viewsText = info?.likeCount?.let { "$it likes" }, isShort = true) }
    val url = remember(id) { Thumbnails.short(video) }
    origin.art = url
    // Asked for once it has stayed on screen, so flinging past asks for nothing.
    LaunchedEffect(id) { if (info == null) { delay(350); model.loadInfo(id) } }
    CompositionLocalProvider(LocalIndication provides CardPress) {
        Box(
            modifier.aspectRatio(POSTER).then(origin.modifier)
                .longPressMenuClickable(
                    onClick = { origin.record(); app.openShort(video, feed = feed) }, onLongClick = { app.showMenu(video) },
                    onPress = { app.press(video) },
                )
                .semantics { if (info == null) contentDescription = "Short" },
        ) {
            RemoteImage(url, Modifier.fillMaxSize(), RectangleShape, border = false)
            if (info != null) ShortCaption(video)
        }
    }
}
