package app.oriel.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import app.oriel.OrielApp
import app.oriel.data.Connection
import app.oriel.ui.AppState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal const val TRY_AGAIN = "Try again"

/** Taps "Try again" for the reader once the connection is back, if the connection is what failed. */
@Composable
internal fun ResumeWhenReached(action: String?, onAction: (() -> Unit)?) {
    if (action != TRY_AGAIN || onAction == null) return
    val app = LocalContext.current.applicationContext as? OrielApp ?: return
    val act by rememberUpdatedState(onAction)
    LaunchedEffect(app) {
        while (true) {
            app.graph.connection.resumed()
            act()
            // Still here, the page didn't take it up.
            delay(5_000)
        }
    }
}

/** Says when the connection has gone and when it's back; a blip is passed over. */
@Composable
internal fun ConnectionNotices(app: AppState) {
    LaunchedEffect(app) {
        var told = Connection.State.ONLINE
        app.graph.connection.state.collectLatest { s ->
            delay(if (s == Connection.State.RECONNECTING) 6_000 else 1_200)
            if (s == told) return@collectLatest
            val text = when (s) {
                Connection.State.OFFLINE -> "You're offline. What's saved is still here."
                Connection.State.RECONNECTING -> if (told == Connection.State.OFFLINE) null else "Weak connection. Still trying."
                Connection.State.ONLINE -> "Back online"
            }
            told = s
            text?.let { app.notice(it) }
        }
    }
}
