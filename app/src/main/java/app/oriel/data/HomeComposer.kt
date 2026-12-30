package app.oriel.data

import app.oriel.core.Topic
import app.oriel.core.YTException
import app.oriel.core.YouTube
import app.oriel.core.model.Chip
import app.oriel.core.model.Feed
import app.oriel.core.model.Item
import app.oriel.core.model.Shelf
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.Video
import app.oriel.util.Format
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A home feed made on the device, for when YouTube won't make one.
 *
 * Signed out (or with watch history paused) YouTube's own home is just "Your
 * YouTube history is off". This builds the equivalent from what the app knows
 * locally: videos to resume, the latest uploads of subscribed channels, what
 * YouTube recommends next to recently watched videos, and topic charts. No
 * account involved, nothing leaves the device but ordinary page requests.
 */
class HomeComposer(private val yt: YouTube, private val library: ActiveLibrary) {
    private val gate = Semaphore(12)

    /** [fresh] fetches channels and topics again rather than reusing what's in memory. */
    suspend fun compose(fresh: Boolean = false): Feed = withContext(Dispatchers.IO) {
        // History and subscriptions are the seeds; composing from a library not yet read gives a bare home.
        library.awaitLoaded()
        val state = library.state.value
        coroutineScope {
            val recent = state.history.map { it.video }.filterNot { it.isShort }.distinctBy { it.id }.take(SEEDS)
            val related = recent.map { seed -> async { limited { yt.watch(seed.id).related.filterIsInstance<Video>() } } }
            val uploads = state.subscriptions.take(CHANNELS).map { ch -> async { limited { yt.channel(ch.id, VIDEOS_TAB, fresh).feed.items.filterIsInstance<Video>().take(4) } } }
            val topics = HOME_TOPICS.map { t -> async { limited { yt.topic(t, fresh) } } }

            val watched = library.watchedIds()
            awaitEnough(uploads + related + topics)
            val uploadLists = uploads.map { it.landed() }
            val relatedLists = related.map { it.landed() }
            val topicResults = topics.map { it.landed() }
            val sources = uploadLists + relatedLists + topicResults
            // Nothing came back at all: an error the feed can show and retry, not a bare home.
            if (sources.isNotEmpty() && sources.all { it == null }) throw IOException("None of the home's sources loaded")
            val fromSubs = newestFirst(uploadLists.filterNotNull())
            val recommended = interleave(relatedLists.filterNotNull()).filterNot { it.id in watched || it.isShort }
            val topicFeeds = topicResults.filterNotNull()
            val topicVideos = interleave(topicFeeds.map { f -> f.items.filterIsInstance<Video>().filterNot { it.isShort } })
            val shorts = topicFeeds.flatMap { f -> f.items.filterIsInstance<Video>().filter { it.isShort } }.distinctBy { it.id }

            val main = (interleave(listOf(fromSubs.take(12), recommended)) + topicVideos).distinctBy { it.id }.filterNot { it.id in watched }
            buildFeed(state, main, shorts)
        }
    }

    private fun buildFeed(state: LibraryState, main: List<Video>, shorts: List<Video>): Feed {
        val shelves = ArrayList<Shelf>()
        val resume = state.history.map { it.video }.filter { state.positions[it.id] != null && !it.isShort }.take(12).map { v ->
            val duration = (v.durationSec ?: 0) * 1000L
            v.copy(progress = if (duration > 0) (state.positions[v.id]!!.toFloat() / duration).coerceIn(0f, 1f) else null)
        }
        if (resume.isNotEmpty()) shelves += Shelf(title = RESUME_TITLE, items = resume, kind = ShelfKind.CAROUSEL)
        shelves += Shelf(items = main.take(4), kind = ShelfKind.FEED)
        if (shorts.isNotEmpty()) shelves += Shelf(title = "Shorts", items = shorts.take(12), kind = ShelfKind.SHORTS)
        shelves += Shelf(items = main.drop(4), kind = ShelfKind.FEED)
        // Paging starts from what the last recommendations didn't come from.
        val next = main.drop(2).filterIndexed { i, _ -> i % 3 == 0 }.map { it.id }.take(HomeSeeds.QUEUED)
        return Feed(shelves = shelves.filter { it.items.isNotEmpty() }, chips = chips(), continuation = HomeSeeds(next, state.history.take(SEEDS).map { it.video.id }).token)
    }

    /**
     * [topic] as a feed of its own rather than YouTube's page of rails: its videos in turn from each
     * rail, its Shorts as a shelf, and what's recommended next to them after that. A topic page
     * with next to nothing on it is filled out by a search for it.
     */
    suspend fun topic(topic: Topic, fresh: Boolean = false): Feed = withContext(Dispatchers.IO) {
        val page = runCatching { yt.topic(topic, fresh) }
        val rails = page.getOrNull()?.shelves.orEmpty().map { it.items.filterIsInstance<Video>() }.toMutableList()
        if (rails.sumOf { it.size } < FEW) {
            val found = runCatching { yt.search(topic.title).feed.items.filterIsInstance<Video>() }
            rails += found.getOrElse { throw page.exceptionOrNull() ?: it }
        }
        val all = interleave(rails).distinctBy { it.id }
        feedOf(all.filterNot { it.isShort }, all.filter { it.isShort })
    }

    /**
     * YouTube's own Home narrowed to [chip]. Its token is only good for the page it came with, and
     * some chips carry none; with nothing to show for it, the chip's words are searched for.
     */
    suspend fun filter(chip: Chip, fresh: Boolean = false): Feed {
        val page = try {
            chip.token?.let { yt.homeFilter(chip.title, it, fresh) } ?: yt.homeFilter(chip.title, "", fresh = true)
        } catch (_: YTException) {
            null
        }
        return page?.takeIf { !it.isEmpty } ?: yt.search(chip.title).feed.copy(chips = emptyList())
    }

    private fun feedOf(main: List<Video>, shorts: List<Video>): Feed {
        val next = main.filterIndexed { i, _ -> i % 4 == 0 }.map { it.id }.take(HomeSeeds.QUEUED)
        val shelves = listOf(
            Shelf(items = main.take(4), kind = ShelfKind.FEED),
            Shelf(title = "Shorts", items = shorts.take(12), kind = ShelfKind.SHORTS),
            Shelf(items = main.drop(4), kind = ShelfKind.FEED),
        )
        return Feed(shelves.filter { it.items.isNotEmpty() }, continuation = HomeSeeds(next, emptyList()).token)
    }

    /**
     * Waits for all of [sources], or, past [SOON_MS], only until a third of them have something:
     * the slowest channel shouldn't decide when Home opens.
     */
    private suspend fun awaitEnough(sources: List<Deferred<Any?>>) {
        if (withTimeoutOrNull(SOON_MS) { sources.awaitAll() } != null) return
        while (sources.any { !it.isCompleted } && sources.count { it.landed() != null } * 3 < sources.size) delay(POLL_MS)
        sources.forEach { it.cancel() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Deferred<T?>.landed(): T? = if (isCompleted && !isCancelled) getCompleted() else null

    /** The page after [token]: what YouTube recommends next to videos further down the list, so the home doesn't end. */
    suspend fun more(token: String): Feed = withContext(Dispatchers.IO) {
        val seeds = HomeSeeds.read(token)
        val pages = coroutineScope { seeds.now.map { id -> async { limited { yt.watch(id).related.filterIsInstance<Video>().filterNot { it.isShort } } } }.awaitAll() }
        if (seeds.now.isNotEmpty() && pages.all { it == null }) throw IOException("None of the page's sources loaded")
        val watched = library.watchedIds()
        val items = interleave(pages.filterNotNull()).distinctBy { it.id }.filterNot { it.id in watched }
        Feed(shelves = listOf(Shelf(items = items, kind = ShelfKind.FEED)), continuation = seeds.after(items.map { it.id }).token)
    }

    /** One source, given [REQUEST_TIMEOUT_MS] once it's let through: a slow or failed one is left out rather than holding up the home. */
    private suspend fun <T> limited(block: suspend () -> T): T? = gate.withPermit {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Channels' uploads merged newest first. Upload ages are only readable in English ("3 days
     * ago"); in any other language the channels' own lists, each already newest first, take turns.
     */
    private fun newestFirst(perChannel: List<List<Video>>): List<Video> {
        val all = perChannel.flatten()
        val ages = all.map { Format.ageSeconds(it.publishedText) }
        return if (ages.any { it != null }) all.zip(ages).sortedBy { it.second ?: Long.MAX_VALUE }.map { it.first } else interleave(perChannel)
    }

    /** Round-robin, so no one source dominates the top of the feed. */
    private fun <T : Item> interleave(lists: List<List<T>>): List<T> {
        val out = ArrayList<T>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) lists.forEach { list -> list.getOrNull(i)?.let(out::add) }
        return out
    }

    companion object {
        /** The shelf of videos to pick up again: watched by definition, so never filtered as watched. */
        const val RESUME_TITLE = "Continue watching"
        private const val SEEDS = 6
        /** A continuation made here ([more]) rather than by YouTube starts with this. */
        const val MORE = HomeSeeds.PREFIX
        private const val CHANNELS = 16
        private const val REQUEST_TIMEOUT_MS = 6_000L
        private const val SOON_MS = 1_500L
        private const val POLL_MS = 40L
        /** Fewer videos than this isn't a feed. */
        private const val FEW = 12
        /** The Videos tab of a channel, newest first. */
        const val VIDEOS_TAB = "EgZ2aWRlb3PyBgQKAjoA"
        private val HOME_TOPICS = listOf(Topic.MUSIC, Topic.GAMING, Topic.NEWS, Topic.SPORTS)

        const val TOPIC_PREFIX = "topic:"

        /** "All" plus YouTube's topic destinations, as the home chips. */
        fun chips(selected: String? = null): List<Chip> =
            listOf(Chip("All", selected = selected == null)) +
                Topic.entries.map { Chip(it.title, token = TOPIC_PREFIX + it.name, selected = selected == it.name) }

        /** From here a progress bar means watched, not "continue watching": the last stretch is credits. */
        const val WATCHED_FRACTION = 0.9f

        /**
         * [feed] without what was watched here. A partial progress bar is YouTube's own "continue
         * watching" and stays; one at its end goes. Emptied shelves go.
         */
        fun dropWatched(feed: Feed, watched: Set<String>): Feed = filterVideos(feed) { v ->
            val progress = v.progress
            if (progress != null) progress < WATCHED_FRACTION else v.id !in watched
        }

        /**
         * [feed] with each video listed once, where it first appears: YouTube repeats a video across
         * shelves and from one page of recommendations to the next.
         */
        fun dropRepeats(feed: Feed): Feed {
            val listed = HashSet<String>()
            return filterVideos(feed) { listed.add(it.id) }
        }

        /** [feed] with the videos [keep] says to; the same feed when it keeps them all. [RESUME_TITLE]'s shelf is left alone. */
        private inline fun filterVideos(feed: Feed, keep: (Video) -> Boolean): Feed {
            var changed = false
            val shelves = feed.shelves.mapNotNull { shelf ->
                if (shelf.title == RESUME_TITLE) return@mapNotNull shelf
                val kept = shelf.items.filter { it !is Video || keep(it) }
                if (kept.size == shelf.items.size) shelf else { changed = true; if (kept.isEmpty()) null else shelf.copy(items = kept) }
            }
            return if (changed) feed.copy(shelves = shelves) else feed
        }

        fun topicOf(chip: Chip): Topic? = chip.token?.takeIf { it.startsWith(TOPIC_PREFIX) }?.removePrefix(TOPIC_PREFIX)?.let { n -> Topic.entries.firstOrNull { it.name == n } }
    }
}

/**
 * Where a home made here goes on from: the videos whose recommendations come next ([queued]),
 * and those already [used], so it doesn't circle. Written as the feed's continuation [token].
 */
internal class HomeSeeds(private val queued: List<String>, private val used: List<String>) {
    val now: List<String> get() = queued.take(PER_PAGE)
    val token: String? get() = if (queued.isEmpty()) null else PREFIX + queued.joinToString(",") + ";" + used.joinToString(",")

    /** The seeds once [now]'s page came back with [items]. */
    fun after(items: List<String>): HomeSeeds {
        val done = (used + now).takeLast(KEPT)
        return HomeSeeds((queued.drop(PER_PAGE) + items.filterIndexed { i, _ -> i % 5 == 0 }).distinct().filterNot { it in done }.take(QUEUED), done)
    }

    companion object {
        const val PREFIX = "composed:"
        const val QUEUED = 12
        private const val PER_PAGE = 3
        private const val KEPT = 60

        fun read(token: String): HomeSeeds {
            val parts = token.removePrefix(PREFIX).split(';').map { part -> part.split(',').filter { it.isNotEmpty() } }
            return HomeSeeds(parts[0], parts.getOrElse(1) { emptyList() })
        }
    }
}
