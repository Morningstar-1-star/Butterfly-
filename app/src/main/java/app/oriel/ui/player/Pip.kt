package app.oriel.ui.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.media3.common.VideoSize
import app.oriel.R
import app.oriel.playback.PlayerConnection

/** Picture-in-picture parameters for the playing video's shape. */
fun pipParams(size: VideoSize, autoEnter: Boolean, sourceRect: Rect? = null): PictureInPictureParams {
    val w = size.width.takeIf { it > 0 } ?: 16
    val h = size.height.takeIf { it > 0 } ?: 9
    // Just inside Android's 1:2.39 to 2.39:1: a Rational on the limit after rounding is rejected.
    val ratio = (w.toFloat() / h).coerceIn(0.42f, 2.38f)
    val builder = PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
    sourceRect?.let(builder::setSourceRectHint)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setAutoEnterEnabled(autoEnter)
        builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
}

fun supportsPip(activity: Activity): Boolean = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

fun enterPip(activity: Activity, size: VideoSize): Boolean =
    supportsPip(activity) && runCatching { activity.enterPictureInPictureMode(pipParams(size, autoEnter = false)) }.getOrDefault(false)

/**
 * The buttons on Android's picture-in-picture window: sound only, play or pause, next. An app's own
 * buttons replace the ones Android draws from the media session, and three is all it promises room for.
 */
class PipActions(private val activity: Activity, private val connection: PlayerConnection, private val onSoundOnly: () -> Unit) : BroadcastReceiver() {
    fun register() {
        val filter = IntentFilter().apply { listOf(SOUND_ONLY, PLAY_PAUSE, NEXT).forEach(::addAction) }
        ContextCompat.registerReceiver(activity, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun unregister() = activity.unregisterReceiver(this)

    /** Leaves the window's shape and auto-enter as they were: Android merges only what is set. */
    fun show(playing: Boolean, hasNext: Boolean) {
        val actions = listOf(
            action(SOUND_ONLY, R.drawable.ic_pip_sound, "Play sound only"),
            if (playing) action(PLAY_PAUSE, R.drawable.ic_pip_pause, "Pause") else action(PLAY_PAUSE, R.drawable.ic_pip_play, "Play"),
            action(NEXT, R.drawable.ic_pip_next, "Next").apply { isEnabled = hasNext },
        )
        runCatching { activity.setPictureInPictureParams(PictureInPictureParams.Builder().setActions(actions).build()) }
    }

    private fun action(name: String, @DrawableRes icon: Int, label: String): RemoteAction {
        val intent = Intent(name).setPackage(activity.packageName)
        return RemoteAction(Icon.createWithResource(activity, icon), label, label, PendingIntent.getBroadcast(activity, 0, intent, PendingIntent.FLAG_IMMUTABLE))
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            SOUND_ONLY -> onSoundOnly()
            PLAY_PAUSE -> connection.togglePlay()
            NEXT -> connection.next()
        }
    }

    internal companion object {
        const val SOUND_ONLY = "app.oriel.pip.SOUND_ONLY"
        const val PLAY_PAUSE = "app.oriel.pip.PLAY_PAUSE"
        const val NEXT = "app.oriel.pip.NEXT"
    }
}
