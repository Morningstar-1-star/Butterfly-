package app.oriel.core

import io.ktor.client.request.get
import app.oriel.core.model.Channel
import app.oriel.core.model.Playlist
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.core.stream.StreamQuality
import app.oriel.core.stream.StreamRequest
import app.oriel.core.stream.StreamResolver
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Hits the real YouTube; runs only with -Plive=true. */
class LiveApiTest {
    private val yt by lazy { YouTube().apply { setLocale("US", "en") } }

    private fun liveTest(block: suspend () -> Unit) = runBlocking { assumeLive(); block() }

    @Test fun topics() = liveTest {
        for (topic in listOf(Topic.MUSIC, Topic.NEWS, Topic.SPORTS, Topic.LIVE)) {
            val feed = yt.topic(topic)
            assertTrue(feed.items.isNotEmpty(), "$topic has items")
            if (topic == Topic.MUSIC) assertTrue(feed.items.filterIsInstance<Video>().any { it.thumbnail != null })
        }
    }

    @Test fun search() = liveTest {
        val page = yt.search("lofi hip hop")
        val videos = page.feed.items.filterIsInstance<Video>()
        assertTrue(videos.any { it.durationSec != null && it.channel?.id != null && it.viewsText != null })
        assertTrue(page.filters.any { it.label == "Videos" && it.params != null })
        val token = assertNotNull(page.feed.continuation)
        val more = yt.searchMore(token)
        assertTrue(more.items.isNotEmpty())

        val channels = yt.search("linus tech tips", page.filters.first { it.label == "Channels" }.params)
        val ch = channels.feed.items.filterIsInstance<Channel>().first()
        assertTrue(ch.subscribersText?.contains("subscriber") == true)
        assertTrue(ch.avatar?.startsWith("https:") == true)

        val chip = page.feed.chips.firstOrNull { !it.selected && it.token != null }
        if (chip != null) {
            val reloaded = yt.searchMore(chip.token!!)
            assertTrue(reloaded.items.isNotEmpty())
        }

        val suggestions = yt.suggestions("minecr")
        assertTrue(suggestions.isNotEmpty() && suggestions.all { it.isNotBlank() })
    }

    @Test fun watchCommentsRelated() = liveTest {
        val page = yt.watch("aV81SqB6HQg")
        assertTrue(page.video.title.isNotBlank())
        assertNotNull(page.video.channel?.id)
        assertNotNull(page.likeCount)
        assertTrue(page.description?.isNotBlank() == true)
        assertTrue(page.chapters.isNotEmpty())
        assertTrue(page.related.isNotEmpty())

        val comments = yt.comments(assertNotNull(page.commentsToken))
        assertTrue(comments.comments.isNotEmpty())
        val withReplies = comments.comments.firstOrNull { it.repliesToken != null }
        if (withReplies != null) {
            val replies = yt.comments(withReplies.repliesToken!!)
            assertTrue(replies.comments.isNotEmpty() && replies.comments.all { it.isReply })
        }
        val more = yt.comments(assertNotNull(comments.continuation))
        assertTrue(more.comments.isNotEmpty())

        val related = yt.relatedMore(assertNotNull(page.relatedContinuation))
        assertTrue(related.items.isNotEmpty())
    }

    @Test fun channelTabs() = liveTest {
        val page = yt.channel("UCXuqSBlHAE6Xw-yeJA0Tunw")
        assertTrue(page.channel.title.isNotBlank())
        assertTrue(page.channel.subscribersText?.contains("subscriber") == true)
        assertTrue(page.feed.shelves.isNotEmpty())

        val videos = yt.channel(page.channel.id, page.tabs.first { it.title == "Videos" }.params)
        val list = videos.feed.items.filterIsInstance<Video>()
        assertTrue(list.isNotEmpty() && list.all { it.durationSec != null || it.isLive || it.isUpcoming })
        val more = yt.more(assertNotNull(videos.feed.continuation))
        assertTrue(more.items.isNotEmpty())
        val popular = videos.feed.chips.firstOrNull { it.title == "Popular" }?.token
        if (popular != null) assertTrue(yt.more(popular).items.isNotEmpty())

        val shorts = yt.channel(page.channel.id, page.tabs.first { it.title == "Shorts" }.params)
        assertEquals(ShelfKind.SHORTS_GRID, shorts.feed.shelves.first().kind)

        val playlists = yt.channel(page.channel.id, page.tabs.first { it.title == "Playlists" }.params)
        val pls = playlists.feed.items.filterIsInstance<Playlist>()
        assertTrue(pls.isNotEmpty())

        page.tabs.firstOrNull { it.title == "Posts" }?.let { tab ->
            val posts = yt.channel(page.channel.id, tab.params).feed.items
            assertTrue(posts.isNotEmpty())
        }
    }

    @Test fun playlist() = liveTest {
        val page = yt.playlist("PLT4ClbJt7VFM")
        assertTrue(page.videos.isNotEmpty())
        val big = yt.playlist("PL8mG-RkN2uTw7PhlnAr4pZZz2QubIbujH")
        assertTrue(big.videos.isNotEmpty())
        val more = yt.more(assertNotNull(big.continuation)).items.filterIsInstance<Video>()
        assertTrue(more.isNotEmpty())
    }

    @Test fun shorts() = liveTest {
        val first = yt.shorts()
        val second = yt.shorts(assertNotNull(first.continuation))
        assertTrue(second.ids.isNotEmpty())
        val info = yt.shortInfo(second.ids.first())
        assertNotNull(info.title)
        assertNotNull(info.channel)
    }

    @Test fun streamsAndCaptions() = liveTest {
        val resolver = StreamResolver(yt)
        val v = resolver.resolve(StreamRequest("dQw4w9WgXcQ", StreamQuality.HIGH, videoHeight = 720))
        assertEquals(720, v.video?.height)
        assertTrue(720 in v.availableHeights)
        assertNotNull(v.playbackUrl)
        val audio = resolver.resolve(StreamRequest("dQw4w9WgXcQ", StreamQuality.HIGH))
        assertTrue(audio.video == null)

        val storyboard = yt.storyboard("dQw4w9WgXcQ")
        assertNotNull(storyboard)
        val frame = storyboard.frameAt(61_000)
        val sheet = yt.http.get(frame.url)
        assertEquals(200, sheet.status.value)
        assertTrue(sheet.headers["Content-Type"].orEmpty().startsWith("image/"))

        val tracks = yt.captionTracks("dQw4w9WgXcQ")
        if (tracks.isNotEmpty()) {
            val cues = yt.captionCues(tracks.first())
            assertTrue(cues.isNotEmpty())
        }
    }
}
