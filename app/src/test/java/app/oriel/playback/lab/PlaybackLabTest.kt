package app.oriel.playback.lab

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.playback.MediaItems
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Measures playback over every network in [Nets] at 1×, 2× and 3×, on Auto's ladder (`abr`), on the
 * fixed-quality streams that play when no ladder is offered (`av`) and at a height picked by hand (`pick`), and writes the table to `app/build/lab/<label>.tsv`. Asserts nothing.
 * Opt-in, as it takes real time: `-Plab=<label>`; `-PlabOnly=abr/collapse` narrows it.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class PlaybackLabTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @Test
    fun measure() {
        val label = System.getProperty("oriel.lab") ?: "false"
        assumeTrue("lab run (-Plab=<label>)", label != "false")
        val only = System.getProperty("oriel.labOnly")?.split(',').orEmpty()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val results = when (only.singleOrNull()) {
            "drop" -> LabRun.run(context, drops(offsets = false), DROP_MS)
            "offsets" -> LabRun.run(context, drops(offsets = true), DROP_MS)
            else -> standard(only).chunked(Nets.ALL.size).flatMap { LabRun.run(context, it, WALL_MS) }
        }
        val table = (listOf(Result.HEADER) + results.map { it.row() }).joinToString("\n")
        println(table)
        File("build/lab").apply { mkdirs() }.resolve("$label.tsv").writeText(table + "\n")
    }

    private fun standard(only: List<String>) = buildList {
        for (auto in listOf(true, false)) for (path in listOf(MediaItems.KIND_ABR, MediaItems.KIND_AV)) for (speed in listOf(1f, 2f, 3f)) {
            addAll(Nets.ALL.map { Scenario(it, speed, path, auto) }.filter { s -> only.isEmpty() || only.any { it in s.name } })
        }
    }

    private fun drops(offsets: Boolean) = buildList {
        fun addCases(speed: Float, pulse: Boolean, offset: Int = 0) {
            add(Nets.drop(MediaItems.KIND_ABR, speed, pulse, offsetMs = offset))
            add(Nets.drop(MediaItems.KIND_AV, speed, pulse, offsetMs = offset))
            add(Nets.drop(MediaItems.KIND_AV, speed, pulse, sound = true, offsetMs = offset))
        }
        if (offsets) {
            for (offset in 0 until 1_000 step 180) addCases(2f, true, offset)
        } else {
            for (speed in listOf(1.35f, 1.7f, 2f)) for (pulse in listOf(true, false)) addCases(speed, pulse)
        }
    }

    private companion object {
        const val DROP_MS = 21_000L
        const val WALL_MS = 75_000L
    }
}
