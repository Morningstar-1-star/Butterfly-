package app.oriel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import app.oriel.ui.navigation.Tab
import app.oriel.ui.navigation.tabRoot
import kotlin.math.abs
import kotlinx.coroutines.delay

/** A tab's page: whether it's made, whether it's on screen, and where its [TabStand] is. */
@Stable
internal class TabSeat : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    private var stand: LifecycleOwner? = null

    /** No further than CREATED while the page is away, so what it does over time stops. */
    override val lifecycle: Lifecycle get() = registry
    var on by mutableStateOf(false)
        private set
    var made by mutableStateOf(false)
    var x by mutableFloatStateOf(0f)
    /** Beneath the page it's changing places with: it dims as it drifts. */
    var under by mutableStateOf(false)

    private val follow = LifecycleEventObserver { from, _ -> if (from === stand) to(from.lifecycle.currentState) }

    init { registry.currentState = Lifecycle.State.CREATED }

    private fun to(state: Lifecycle.State) { registry.currentState = maxOf(state, Lifecycle.State.CREATED) }

    fun take(owner: LifecycleOwner) {
        stand?.lifecycle?.removeObserver(follow)
        stand = owner
        made = true
        on = true
        owner.lifecycle.addObserver(follow)
    }

    fun leave(owner: LifecycleOwner) {
        owner.lifecycle.removeObserver(follow)
        if (stand !== owner) return
        stand = null
        on = false
        to(Lifecycle.State.CREATED)
    }
}

/**
 * The tabs' pages, kept once made: switching tabs, or going back to one, shows a page that's
 * already there rather than building it again. Navigation places a [TabStand] for each, and its page goes where that is.
 */
@Stable
internal class TabDeck {
    private val seats = Tab.entries.map { TabSeat() }
    /** The tab over the others, and whether it's over the pages pushed on them too. */
    var top by mutableStateOf<Tab?>(null)
        private set
    var over by mutableStateOf(false)
        private set

    operator fun get(tab: Tab): TabSeat = seats[tab.ordinal]

    /** Two pages change places, [upper] sliding over [lower]. */
    fun turn(upper: NavBackStackEntry, lower: NavBackStackEntry) {
        val tab = upper.tabRoot()
        val beneath = lower.tabRoot()
        top = tab
        over = tab != null && beneath == null
        tab?.let { this[it].under = false }
        beneath?.let { this[it].under = true }
    }
}

/** Where navigation has [tab]'s page. */
@Composable
internal fun TabStand(deck: TabDeck, tab: Tab) {
    val seat = deck[tab]
    val owner = LocalLifecycleOwner.current
    DisposableEffect(seat, owner) {
        seat.take(owner)
        onDispose { seat.leave(owner) }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { seat.x = it.positionInRoot().x })
}

@Composable
internal fun TabPages(deck: TabDeck, dim: Float, drift: Float, page: @Composable (Tab) -> Unit) {
    Box(
        Modifier.fillMaxSize().layout { measurable, constraints ->
            val all = measurable.measure(constraints)
            layout(all.width, all.height) { all.place(0, 0, if (deck.over) 1f else 0f) }
        },
    ) {
        Tab.entries.forEach { tab -> key(tab) { if (deck[tab].made) KeptPage(deck, tab, dim, drift) { page(tab) } } }
    }
}

@Composable
private fun KeptPage(deck: TabDeck, tab: Tab, dim: Float, drift: Float, content: @Composable () -> Unit) {
    val seat = deck[tab]
    val follow: GraphicsLayerScope.() -> Unit = {
        translationX = seat.x
        alpha = if (seat.under && size.width > 0f) 1f - (1f - dim) * (abs(seat.x) / (size.width * drift)).coerceAtMost(1f) else 1f
    }
    Box(
        Modifier.fillMaxSize()
            .layout { measurable, constraints ->
                val it = measurable.measure(constraints)
                // Away, it's measured but not placed: nothing of it is drawn or can be touched.
                layout(it.width, it.height) { if (seat.on) it.placeWithLayer(0, 0, if (deck.top == tab) 1f else 0f, follow) }
            }
            .then(if (seat.on) Modifier else Modifier.clearAndSetSemantics { }),
    ) { CompositionLocalProvider(LocalLifecycleOwner provides seat, content = content) }
}

/** Makes the tabs not opened yet, one at a time, while nothing is being touched or watched. */
@Composable
internal fun MakeTabsAhead(app: AppState, deck: TabDeck) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(app, deck, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(SETTLED_MS)
            while (true) {
                val next = Tab.entries.firstOrNull { !deck[it].made } ?: break
                val quiet = !app.sheet.expanded && System.currentTimeMillis() - app.touchedAt > QUIET_MS
                if (quiet && app.graph.ahead.allowed) deck[next].made = true
                delay(BETWEEN_MS)
            }
        }
    }
}

private const val SETTLED_MS = 3_000L
private const val QUIET_MS = 2_000L
private const val BETWEEN_MS = 1_000L
