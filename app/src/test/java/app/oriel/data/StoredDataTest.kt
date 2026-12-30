package app.oriel.data

import app.oriel.util.AppJson
import app.oriel.util.Schema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stored data must survive every update: frozen copies of each document as earlier releases
 * wrote it still read, and a bad entry costs only itself.
 * The fixtures under resources/stored are invented.
 */
class StoredDataTest {
    private fun fixture(name: String): JsonObject =
        AppJson.parseToJsonElement(javaClass.classLoader!!.getResource("stored/$name")!!.readText()).jsonObject

    private fun library(doc: JsonObject) = AppJson.decodeFromJsonElement(LibraryState.serializer(), Schema.LIBRARY.read(doc))

    @Test
    fun libraryVersion0Reads() {
        val doc = fixture("library.v0.json")
        assertEquals(0, Schema.LIBRARY.version(doc))
        val s = library(doc)
        assertEquals(listOf("fakeVideo01", "fakeVideo02"), s.liked.map { it.id })
        assertEquals(754, s.liked[0].durationSec)
        assertEquals("Made-up Channel", s.liked[0].channel?.name)
        assertTrue(s.liked[1].isShort)
        assertEquals(setOf("fakeVideo09"), s.dislikedIds)
        assertEquals(0.5f, s.watchLater.single().progress)
        assertEquals("@madeup", s.subscriptions.single().handle)
        assertEquals(listOf(false, true), s.savedPlaylists.map { it.isMix })
        val local = s.localPlaylists.single()
        assertEquals("11111111-2222-3333-4444-555555555555", local.id)
        assertEquals(1760000000000L, local.createdAt)
        assertEquals("fakeVideo01", local.videos.single().id)
        assertEquals(listOf("fakeVideo04", "fakeVideo01"), s.history.map { it.video.id })
        assertEquals(mapOf("fakeVideo04" to 120000L), s.positions)
        assertEquals(2, s.searchHistory.size)
    }

    @Test
    fun settingsVersion0Reads() {
        val doc = fixture("settings.v0.json")
        val (s, partial) = Settings.decode(Schema.SETTINGS.read(doc))
        assertFalse(partial)
        assertEquals(VideoQuality.P1080, s.videoWifi)
        assertEquals(VideoQuality.P480, s.videoCellular)
        assertEquals(AudioQuality.LOW, s.audioQuality)
        assertTrue(s.dataSaver)
        assertEquals(Transport.SABR, s.transport)
        assertFalse(s.autoplay)
        assertEquals(1.25f, s.defaultSpeed)
        assertEquals("de", s.captionLanguage)
        assertEquals(5, s.doubleTapSeekSec)
        assertEquals(setOf("sponsor", "intro"), s.sponsorCategories)
        assertEquals(ThemeMode.DARK, s.theme)
        assertEquals("DE", s.country)
        assertEquals(false, s.telemetry)
        // Not in the old document: today's defaults.
        assertTrue(s.backgroundPlay)
        assertTrue(s.liquidMotion)
        assertTrue(s.preferOriginalAudio)
        assertEquals(Accent.ORIEL, s.accent)
        assertEquals(Wash.SOFT, s.wash)
        assertTrue(s.trueBlack)
        assertEquals(2f, s.holdSpeed)
        assertFalse(s.timeLeft)
    }

    @Test
    fun thePlayersChoicesAreStored() {
        val kept = SettingsState(defaultSpeed = 1.35f, holdSpeed = 2.5f, timeLeft = true)
        assertEquals(kept, Settings.decode(AppJson.parseToJsonElement(Settings.encode(kept)).jsonObject).first)
    }

    @Test
    fun settingsVersion1StartsLiquidOnceMore() {
        val (s, partial) = Settings.decode(Schema.SETTINGS.read(fixture("settings.v1.json")))
        assertFalse(partial)
        assertTrue(s.liquidGlass)
        assertTrue(s.liquidMotion)
        assertEquals(ThemeMode.LIGHT, s.theme)
        // Turned off since, it stays off.
        val off = AppJson.parseToJsonElement(Settings.encode(s.copy(liquidMotion = false))).jsonObject
        assertFalse(Settings.decode(Schema.SETTINGS.read(off)).first.liquidMotion)
    }

    @Test
    fun theAccentIsStoredByName() {
        val doc = AppJson.parseToJsonElement(Settings.encode(SettingsState(accent = Accent.BLUE))).jsonObject
        assertEquals(JsonPrimitive("BLUE"), doc["accent"])
        assertEquals(Accent.BLUE, Settings.decode(doc).first.accent)
        // An accent this version doesn't know (written by a later one) falls back rather than failing the read.
        val (s, _) = Settings.decode(AppJson.parseToJsonElement("""{"accent": "ULTRAVIOLET", "theme": "LIGHT"}""").jsonObject)
        assertEquals(Accent.ORIEL, s.accent)
        assertEquals(ThemeMode.LIGHT, s.theme)
    }

    @Test
    fun aBadItemDropsOnlyItself() {
        val doc = AppJson.parseToJsonElement(
            """
            {"liked": [
                {"id": "goodVideo01", "title": "Fine"},
                {"id": "badVideo001", "title": "Wrong type", "durationSec": {"not": "a number"}},
                {"id": "badVideo002"},
                {"id": "goodVideo02", "title": "Also fine"}
            ],
            "history": [{"video": {"id": "goodVideo03", "title": "Kept"}, "watchedAt": 5}, {"video": "nope", "watchedAt": 6}],
            "searchHistory": ["kept"]}
            """,
        ).jsonObject
        val s = library(doc)
        assertEquals(listOf("goodVideo01", "goodVideo02"), s.liked.map { it.id })
        assertEquals(listOf("goodVideo03"), s.history.map { it.video.id })
        assertEquals(listOf("kept"), s.searchHistory)
    }

    @Test
    fun writingDocumentsPreservesVersionsAndExplicitValues() {
        val playlist = LocalPlaylist(name = "Mine")
        val state = LibraryState(localPlaylists = listOf(playlist))
        val written = Schema.LIBRARY.write(AppJson.encodeToJsonElement(LibraryState.serializer(), state).jsonObject)
        assertEquals(playlist, library(written).localPlaylists.single())
        assertEquals(Schema.LIBRARY.current, written[Schema.KEY]!!.jsonPrimitive.int)
        // The key isn't part of the model.
        assertNull(Schema.LIBRARY.read(written)[Schema.KEY])
        val defaults = SettingsState()
        val settings = AppJson.parseToJsonElement(Settings.encode(defaults)).jsonObject
        assertEquals(Schema.SETTINGS.current, settings[Schema.KEY]!!.jsonPrimitive.int)
        assertEquals(JsonPrimitive(defaults.audioQuality.name), settings["audioQuality"])
        assertEquals(JsonPrimitive(defaults.autoplay), settings["autoplay"])
    }

    @Test
    fun corruptSettingsKeepWhatReads() {
        val doc = AppJson.parseToJsonElement("""{"telemetry": true, "autoplay": "sometimes", "theme": "LIGHT", "doubleTapSeekSec": [1]}""").jsonObject
        val (s, partial) = Settings.decode(doc)
        assertTrue(partial)
        assertEquals(true, s.telemetry)
        assertEquals(ThemeMode.LIGHT, s.theme)
        assertEquals(SettingsState().autoplay, s.autoplay)
        assertEquals(SettingsState().doubleTapSeekSec, s.doubleTapSeekSec)
    }

    @Test
    fun anUnreadableTelemetryAnswerIsNotAskedAgain() {
        val (s, _) = Settings.decode(AppJson.parseToJsonElement("""{"telemetry": {"x": 1}}""").jsonObject)
        assertEquals(false, s.telemetry)
    }
}
