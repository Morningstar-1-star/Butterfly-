package app.oriel.ui

import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.roborazziSystemPropertyTaskType

/** Manual captures, including theme variants of behaviour covered by another test. */
internal interface ScreenshotOnly

@OptIn(ExperimentalRoborazziApi::class)
internal val capturingScreenshots: Boolean get() = roborazziSystemPropertyTaskType().isEnabled()

// Artwork is drawn off the main thread. Only image captures need to wait for it.
internal fun waitForArtwork(millis: Long) {
    if (capturingScreenshots) Thread.sleep(millis)
}
