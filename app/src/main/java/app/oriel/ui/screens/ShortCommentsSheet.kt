package app.oriel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import app.oriel.core.model.ShortInfo
import app.oriel.ui.AppState
import app.oriel.ui.LocalWindowLayout
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.player.CommentList
import app.oriel.ui.player.CommentsModel
import app.oriel.ui.player.PanelHeader

/** A Short's comments, over it while it loops. */
@Composable
internal fun ShortCommentsSheet(app: AppState, info: ShortInfo, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val model = remember(info.id) { CommentsModel(app.graph.yt, scope).also { it.load(info.commentsToken) } }
    val height = LocalWindowLayout.current.height * 0.62f
    OrielSheet(onDismiss, scrollable = false, maxHeight = height) {
        val close = LocalSheetClose.current
        // Back closes the open replies; without any it closes the sheet.
        BackHandler(enabled = model.state.collectAsState().value.thread != null) { model.closeReplies() }
        Column(Modifier.fillMaxWidth().height(height)) {
            PanelHeader("Comments", info.commentsCount) { close {} }
            CommentList(app, model, rememberPageState(), info.channel?.name)
        }
    }
}
