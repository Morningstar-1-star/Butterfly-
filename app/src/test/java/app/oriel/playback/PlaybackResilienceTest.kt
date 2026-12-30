package app.oriel.playback

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oriel.playback.lab.LabRun
import app.oriel.playback.lab.Net
import app.oriel.playback.lab.Nets
import app.oriel.playback.lab.Result
import app.oriel.playback.lab.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Bad networks and how a video opens, played for real over shaped networks
 * ([app.oriel.playback.lab]): the app's own player parts, an invented video, half a minute of real
 * time for all of them side by side. The limits are several times what the player takes.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class PlaybackResilienceTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @Test
    fun badNetworksLowerTheQualityRatherThanFreeze() {
        val collapse = Net("collapse", { if (it < COLLAPSE_AT_MS) 12_000_000 else 400_000 })
        // The first segment needs 3.3 s of transfer, independent of how long the test JVM takes to start.
        var slowAtMs = 0L
        val slowSecond = Net("slowSecond", { now ->
            if (slowAtMs == 0L) slowAtMs = now + 4_000
            if (now < slowAtMs) 6_800_000 else 600_000
        })
        val results = LabRun.run(
            ApplicationProvider.getApplicationContext(),
            listOf(
                Scenario(collapse, 2f, MediaItems.KIND_ABR),
                Scenario(Nets.SLOW, 1f, MediaItems.KIND_ABR),
                Scenario(Nets.SLOW, 1f, MediaItems.KIND_AV),
                Scenario(Nets.BURSTY, 1f, MediaItems.KIND_AV),
                Scenario(Nets.LOSSY, 1f, MediaItems.KIND_ABR, auto = false),
                Scenario(Nets.LOSSY, 2f, MediaItems.KIND_ABR),
                Scenario(Nets.BURSTY, 2f, MediaItems.KIND_AV),
                Scenario(slowSecond, 3f, MediaItems.KIND_AV, auto = false),
                Scenario(Nets.LATENCY, 2f, MediaItems.KIND_AV),
                Scenario(Nets.LATENCY, 3f, MediaItems.KIND_AV, auto = false),
                Scenario(Nets.FAST, 4f, MediaItems.KIND_AV, auto = false),
                Scenario(collapse, 1f, MediaItems.KIND_ABR, auto = false),
                Scenario(Nets.FAST, 1f, MediaItems.KIND_ABR),
                Scenario(collapse, 2f, MediaItems.KIND_AV, auto = false),
                Scenario(Nets.OUTAGE, 2f, MediaItems.KIND_AV, auto = false),
                Nets.drop(MediaItems.KIND_ABR, 1.35f),
                Nets.drop(MediaItems.KIND_AV, 1.7f),
                Nets.drop(MediaItems.KIND_AV, 2f, sound = true),
                Scenario(Nets.FAST, 2f, MediaItems.KIND_AV),
            ),
            WALL_MS,
        ).associateBy { it.scenario.name }

        checkOpenings(results)
        for (name in listOf("abr/pulse/1.35x", "av/pulse/1.7x", "av/pulse-audio/2.0x")) {
            val result = results.getValue(name)
            assertTrue(result.row(), result.errors == 0 && result.playedMs > 15_000 && result.lastHeight() in 1..360)
            assertTrue(result.row(), result.stalls == 0 && result.restarts == 0)
            assertTrue(result.row(), (result.firstFrameMs ?: Long.MAX_VALUE) < 5_000)
        }
        val files = results.getValue("av/fast/2.0x")
        assertTrue(files.row(), files.errors == 0 && files.stalls == 0 && files.heights().take(3).contains(1080))
        val outage = results.getValue("pick-av/outage/2.0x")
        assertTrue(outage.row(), outage.stalls == 0 && outage.errors == 0 && outage.playedMs > 40_000)

        // A segment begun on the fast line was caught by the slow one: given up for a lower rung, not waited out for a minute.
        val caught = results.getValue("abr/collapse/2.0x")
        assertTrue("a collapse at 2× stalled ${caught.stallMs} ms: ${caught.timeline}", caught.stallMs < 3_000)
        assertTrue("and went on at a lower rung: ${caught.timeline}", caught.lastHeight() in 1 until 720)

        // An estimate remembered from a better network: the first segment is small, and one that crawls is asked for again.
        val slow = results.getValue("abr/slow/1.0x")
        assertTrue("a slow line took ${slow.firstFrameMs} ms to start", (slow.firstFrameMs ?: Long.MAX_VALUE) < 6_000)
        assertTrue("and stalled ${slow.stallMs} ms: ${slow.timeline}", slow.stallMs < 3_000)

        val fallback = results.getValue("av/slow/1.0x")
        assertTrue("Auto without a ladder took ${fallback.firstFrameMs} ms to start", (fallback.firstFrameMs ?: Long.MAX_VALUE) < 12_000)
        assertTrue("and stalled ${fallback.stallMs} ms: ${fallback.timeline}", fallback.stallMs < 3_000)
        assertTrue("and stepped down: ${fallback.timeline}", fallback.lastHeight() in 1 until 1080)
        assertEquals("a single restart when the lower file is ready", 1, fallback.restarts)

        // A height above the ladder's, picked by hand, plays them too, and steps down the same way.
        val above = results.getValue("pick-av/collapse/2.0x")
        assertEquals("a picked height wasn't what played on a line that carries it: ${above.timeline}", 1080, above.heights().first())
        assertTrue("a height picked above the ladder stalled ${above.stallMs} ms: ${above.timeline}", above.stallMs < 3_000)
        assertTrue("and the UI is told less is showing", above.struggling && above.lastHeight() < 1080)

        // A height picked by hand is held while the line carries it, and gives way rather than freeze.
        assertTrue("Auto is never told off", results.values.none { it.scenario.auto && it.struggling })
        val picked = results.getValue("pick/collapse/1.0x")
        assertEquals("a picked height wasn't what played on a line that carries it: ${picked.timeline}", 1080, picked.heights().first())
        assertTrue("a picked height stalled ${picked.stallMs} ms: ${picked.timeline}", picked.stallMs < 3_000)
        assertTrue("and the UI is told less is showing", picked.struggling && picked.lastHeight() < 1080)

        // A good line never seen before opens a rung under its best, and is on that by the second segment.
        val fast = results.getValue("abr/fast/1.0x")
        assertTrue("a fast line took ${fast.firstFrameMs} ms to start", (fast.firstFrameMs ?: Long.MAX_VALUE) < 3_000)
        assertTrue("and showed ${fast.timeline}", fast.heights().first() >= 720 && fast.heights().drop(1).all { it == 1080 })
    }

    private fun checkOpenings(results: Map<String, Result>) {
        for (name in listOf("av/bursty/1.0x", "av/bursty/2.0x", "pick/lossy/1.0x", "abr/lossy/2.0x")) {
            val result = results.getValue(name)
            assertTrue(result.row(), result.errors == 0 && result.playedMs > 20_000 && result.stalls == 0)
        }
        val second = results.getValue("pick-av/slowSecond/3.0x")
        assertEquals("a slow second segment discarded the opening: ${second.row()}", 0, second.restarts)
        assertTrue(second.row(), second.errors == 0 && second.stalls == 0 && second.playedMs > 30_000)
        val fast = results.getValue("pick-av/fast/4.0x")
        assertTrue("4× on a fast line: ${fast.row()}", fast.heights().firstOrNull() == 1080 && fast.stallMs == 0L)
        for (name in listOf("av/latency/2.0x", "pick-av/latency/3.0x")) {
            val result = results.getValue(name)
            assertTrue(result.row(), result.errors == 0 && result.playedMs > 30_000 && result.stallMs < 5_000)
        }
    }

    private fun Result.heights() = timeline.split(' ').mapNotNull { it.toIntOrNull() }

    private fun Result.lastHeight() = timeline.split(' ').mapNotNull { it.toIntOrNull() }.lastOrNull() ?: 0

    private companion object {
        const val COLLAPSE_AT_MS = 8_000L
        const val WALL_MS = 30_000L
    }
}
