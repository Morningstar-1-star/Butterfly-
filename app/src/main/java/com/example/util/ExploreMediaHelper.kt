package com.example.util

import android.util.Log
import com.example.metadata.JavActor
import com.example.metadata.JavIdParser
import com.example.metadata.JavMetadata
import com.example.metadata.JavMetadataResolver
import com.example.metadata.providers.JavinizerGoMetadataProvider
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object ExploreMediaHelper {

    private val TAG = "ExploreMediaHelper"
    private val TMDB_API_KEY get() = AppConfig.TMDB_API_KEY
    private val TMDB_READ_TOKEN get() = AppConfig.DEFAULT_TMDB_READ_TOKEN
    private val TRAKT_CLIENT_ID get() = AppConfig.DEFAULT_TRAKT_CLIENT_ID
    private val TMDB_IMAGE_BASE = AppConfig.TMDB_IMAGE_BASE_W185
    private val TMDB_BACKDROP_BASE = AppConfig.TMDB_BACKDROP_BASE

    private val client by lazy {
        NetworkManager.scraperClient.newBuilder()
            .connectTimeout(4500, TimeUnit.MILLISECONDS)
            .readTimeout(4500, TimeUnit.MILLISECONDS)
            .build()
    }

    private val cache = ConcurrentHashMap<String, List<ExploreMediaItem>>()
    private val javinizerProvider = JavinizerGoMetadataProvider()

    fun clearCache() {
        cache.clear()
    }

    suspend fun fetchExploreFeed(isAdult: Boolean = false): List<ExploreSection> = withContext(Dispatchers.IO) {
        if (isAdult) {
            return@withContext fetchJavExploreFeed()
        }
        supervisorScope {
            val trendingMoviesDeferred = async { fetchTmdbTrendingMovies() }
            val trendingTvDeferred = async { fetchTmdbTrendingTv() }
            val popularAnimeDeferred = async { fetchTmdbAnimeTrending().ifEmpty { fetchAniListTrendingAnime() } }
            val topRatedMoviesDeferred = async { fetchTmdbTopRatedMovies() }
            val popularMoviesDeferred = async { fetchTmdbPopularMovies() }
            val sciFiDeferred = async { fetchTmdbGenreMovies(878, "Sci-Fi & Cyberpunk") }

            val trendingMovies = try { trendingMoviesDeferred.await().ifEmpty { getCuratedTrendingMovies() } } catch (_: Exception) { getCuratedTrendingMovies() }
            val trendingTv = try { trendingTvDeferred.await().ifEmpty { getCuratedTrendingTv() } } catch (_: Exception) { getCuratedTrendingTv() }
            val popularAnime = try { popularAnimeDeferred.await().ifEmpty { getCuratedTrendingAnime() } } catch (_: Exception) { getCuratedTrendingAnime() }
            val topRatedMovies = try { topRatedMoviesDeferred.await().ifEmpty { getCuratedTopRated() } } catch (_: Exception) { getCuratedTopRated() }
            val popularMovies = try { popularMoviesDeferred.await() } catch (_: Exception) { emptyList() }
            val sciFiMovies = try { sciFiDeferred.await() } catch (_: Exception) { emptyList() }

            val sections = mutableListOf<ExploreSection>()

            if (trendingMovies.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "Popular - Movies",
                        subtitle = "Top trending movies right now",
                        iconName = "movie",
                        items = trendingMovies
                    )
                )
            }

            if (trendingTv.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "Popular - Series",
                        subtitle = "Binge-worthy shows & hit series",
                        iconName = "tv",
                        items = trendingTv
                    )
                )
            }

            val featuredMovies = (topRatedMovies + popularMovies).distinctBy { it.id }.ifEmpty { trendingMovies.reversed() }
            if (featuredMovies.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "Featured - Movies",
                        subtitle = "Curated highlights & blockbusters",
                        iconName = "award",
                        items = featuredMovies
                    )
                )
            }

            val featuredSeries = trendingTv.reversed().ifEmpty { trendingTv }
            if (featuredSeries.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "Featured - Series",
                        subtitle = "Critically acclaimed television",
                        iconName = "fire",
                        items = featuredSeries
                    )
                )
            }

            if (popularAnime.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "Trending Anime Hits",
                        subtitle = "Top airing & seasonal hits • AniList",
                        iconName = "anime",
                        items = popularAnime
                    )
                )
            }

            val fantasySciFi = (sciFiMovies + trendingMovies.filter { it.genres.any { g -> g.contains("Sci-Fi") || g.contains("Fantasy") } }).distinctBy { it.id }
            if (fantasySciFi.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "Fantasy Worlds & Sci-Fi",
                        subtitle = "Epic journeys & mindbending worlds",
                        iconName = "magic",
                        items = fantasySciFi
                    )
                )
            }

            sections
        }
    }

    /**
     * Real JAV Explore feed using Javinizer-Go (with multi-source scrapers configured).
     */
    private suspend fun fetchJavExploreFeed(): List<ExploreSection> = withContext(Dispatchers.IO) {
        val cached = cache["jav_explore_sections"]
        if (!cached.isNullOrEmpty()) {
            return@withContext listOf(
                ExploreSection("🔥 Latest JAV Releases", "Fresh Japanese & Asian adult titles • JAV HD", "movie", cached.take(20)),
                ExploreSection("⭐ Popular & Trending JAV", "Top rated masterpieces & community favorites", "award", getCuratedJavPopular()),
                ExploreSection("✨ Featured Actresses & Idols", "Top adult performers & idol records", "fire", getCuratedActresses()),
                ExploreSection("👑 Uncensored & High-Class", "Caribbeancom, 1Pondo, Heyzo & Premium Studios", "trending", getCuratedUncensored()),
                ExploreSection("🎨 Hentai & Animated 18+", "Adult anime, OVA & doujin hits", "anime", getCuratedHentai())
            )
        }
        supervisorScope {
            val latestDeferred = async {
                val fromJavinizer = try {
                    kotlinx.coroutines.withTimeoutOrNull(1500L) { javinizerProvider.fetchLatestReleases(1, 20) }
                } catch (_: Exception) { null } ?: emptyList()
                if (fromJavinizer.isNotEmpty()) {
                    fromJavinizer.map { mapJavToExploreMediaItem(it) }
                } else {
                    getCuratedJavReleases()
                }
            }

            val popularDeferred = async {
                val fromJavinizer = try {
                    kotlinx.coroutines.withTimeoutOrNull(1500L) { javinizerProvider.fetchPopular(1, 20) }
                } catch (_: Exception) { null } ?: emptyList()
                if (fromJavinizer.isNotEmpty()) {
                    fromJavinizer.map { mapJavToExploreMediaItem(it) }
                } else {
                    getCuratedJavPopular()
                }
            }

            val actressesDeferred = async {
                val list = try {
                    kotlinx.coroutines.withTimeoutOrNull(1500L) { javinizerProvider.fetchActresses(1, 25) }
                } catch (_: Exception) { null } ?: emptyList()
                if (list.isNotEmpty()) {
                    list.map { mapActressToExploreMediaItem(it) }
                } else {
                    getCuratedActresses()
                }
            }

            val uncensoredDeferred = async {
                val list = try {
                    kotlinx.coroutines.withTimeoutOrNull(1500L) { javinizerProvider.searchByCategory("tag", "Uncensored", 1, 15) }
                } catch (_: Exception) { null } ?: emptyList()
                if (list.isNotEmpty()) {
                    list.map { mapJavToExploreMediaItem(it, ExploreMediaType.UNCENSORED) }
                } else {
                    getCuratedUncensored()
                }
            }

            val hentaiDeferred = async {
                val list = try {
                    kotlinx.coroutines.withTimeoutOrNull(1500L) { javinizerProvider.searchByCategory("genre", "Hentai", 1, 15) }
                } catch (_: Exception) { null } ?: emptyList()
                if (list.isNotEmpty()) {
                    list.map { mapJavToExploreMediaItem(it, ExploreMediaType.HENTAI) }
                } else {
                    getCuratedHentai()
                }
            }

            val studiosDeferred = async {
                val studios = try {
                    kotlinx.coroutines.withTimeoutOrNull(1500L) { javinizerProvider.fetchStudios() }
                } catch (_: Exception) { null } ?: emptyList()
                val topStudios = studios.ifEmpty { listOf("S1 NO.1 STYLE", "MOODYZ", "SOD CREATE", "IDEA POCKET", "ATTACKERS", "PRESTIGE", "FALENO STAR", "WANZ FACTORY") }
                topStudios.take(8).map { studioName ->
                    ExploreMediaItem(
                        id = "studio_${studioName.lowercase().replace(" ", "_")}",
                        title = studioName,
                        mediaType = ExploreMediaType.JAV,
                        source = ExploreSource.JAVINIZER,
                        posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
                        backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
                        rating = 9.2,
                        ratingSource = "Javinizer-Go",
                        releaseYear = "Studio",
                        genres = listOf("Maker", "Studio", "Official Label"),
                        overview = "Explore top rated titles, premier actresses and award-winning releases from $studioName.",
                        studio = studioName,
                        tagline = "STUDIO"
                    )
                }
            }

            val latest = try { latestDeferred.await().ifEmpty { getCuratedJavReleases() } } catch (_: Exception) { getCuratedJavReleases() }
            val popular = try { popularDeferred.await().ifEmpty { getCuratedJavPopular() } } catch (_: Exception) { getCuratedJavPopular() }
            val actresses = try { actressesDeferred.await().ifEmpty { getCuratedActresses() } } catch (_: Exception) { getCuratedActresses() }
            val uncensored = try { uncensoredDeferred.await().ifEmpty { getCuratedUncensored() } } catch (_: Exception) { getCuratedUncensored() }
            val hentai = try { hentaiDeferred.await().ifEmpty { getCuratedHentai() } } catch (_: Exception) { getCuratedHentai() }
            val studios = try { studiosDeferred.await() } catch (_: Exception) { emptyList() }

            cache["jav_explore_sections"] = latest

            val sections = mutableListOf<ExploreSection>()

            if (latest.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "🔥 Latest JAV Releases",
                        subtitle = "Fresh Japanese & Asian adult titles • Javinizer Multi-Source",
                        iconName = "movie",
                        items = latest
                    )
                )
            }

            if (popular.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "⭐ Popular & Trending JAV",
                        subtitle = "Top rated masterpieces & community favorites",
                        iconName = "award",
                        items = popular
                    )
                )
            }

            val trailerItems = (latest + popular).distinctBy { it.id }.filter { it.clipsAndTrailers.isNotEmpty() }
            if (trailerItems.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "🎬 Official Trailers & Video Previews",
                        subtitle = "Instant sample playback, trailers & preview clips • JAV HD",
                        iconName = "movie",
                        items = trailerItems
                    )
                )
            }

            if (actresses.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "✨ Featured Actresses & Idols",
                        subtitle = "Top adult performers, debut stars & biographical records",
                        iconName = "fire",
                        items = actresses
                    )
                )
            }

            if (uncensored.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "👑 Uncensored & High-Class",
                        subtitle = "Caribbeancom, 1Pondo, Heyzo & Premium Studios",
                        iconName = "trending",
                        items = uncensored
                    )
                )
            }

            if (hentai.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "🎨 Hentai & Animated 18+",
                        subtitle = "Adult anime, OVA & doujin hits",
                        iconName = "anime",
                        items = hentai
                    )
                )
            }

            if (studios.isNotEmpty()) {
                sections.add(
                    ExploreSection(
                        title = "🏢 Top Studios & Makers",
                        subtitle = "S1, SOD, Moodyz, IdeaPocket, Attackers, Prestige",
                        iconName = "magic",
                        items = studios
                    )
                )
            }

            sections
        }
    }

    fun getInstantInitialFeed(isAdult: Boolean = false): List<ExploreSection> {
        if (isAdult) {
            return listOf(
                ExploreSection(
                    title = "🔥 Latest JAV Releases",
                    subtitle = "Fresh Japanese & Asian adult titles • Javinizer Multi-Source",
                    iconName = "movie",
                    items = getCuratedJavReleases()
                ),
                ExploreSection(
                    title = "⭐ Popular & Trending JAV",
                    subtitle = "Top rated masterpieces & community favorites",
                    iconName = "award",
                    items = getCuratedJavPopular()
                ),
                ExploreSection(
                    title = "🎬 Official Trailers & Video Previews",
                    subtitle = "Instant sample playback, trailers & preview clips • JAV HD",
                    iconName = "movie",
                    items = (getCuratedJavReleases() + getCuratedJavPopular()).distinctBy { it.id }
                ),
                ExploreSection(
                    title = "✨ Featured Actresses & Idols",
                    subtitle = "Top adult performers & debut stars",
                    iconName = "fire",
                    items = getCuratedActresses()
                ),
                ExploreSection(
                    title = "👑 Uncensored & High-Class",
                    subtitle = "Caribbeancom, 1Pondo, Heyzo & Premium Studios",
                    iconName = "trending",
                    items = getCuratedUncensored()
                ),
                ExploreSection(
                    title = "🎨 Hentai & Animated 18+",
                    subtitle = "Adult anime, OVA & doujin hits",
                    iconName = "anime",
                    items = getCuratedHentai()
                )
            )
        }

        val movies = getCuratedMovies()
        val tv = getCuratedTv()
        val anime = getCuratedTrendingAnime()
        return listOf(
            ExploreSection(
                title = "Popular - Movies",
                subtitle = "Top trending movies right now",
                iconName = "movie",
                items = movies
            ),
            ExploreSection(
                title = "Popular - Series",
                subtitle = "Binge-worthy shows & hit series",
                iconName = "tv",
                items = tv
            ),
            ExploreSection(
                title = "Featured - Movies",
                subtitle = "Curated highlights & blockbusters",
                iconName = "award",
                items = movies.reversed()
            ),
            ExploreSection(
                title = "Featured - Series",
                subtitle = "Critically acclaimed television",
                iconName = "fire",
                items = tv.reversed()
            ),
            ExploreSection(
                title = "Trending Anime Hits",
                subtitle = "Top airing & seasonal hits",
                iconName = "anime",
                items = anime
            ),
            ExploreSection(
                title = "Fantasy Worlds & Sci-Fi",
                subtitle = "Epic journeys & mindbending worlds",
                iconName = "magic",
                items = (movies.filter { it.genres.any { g -> g.contains("Sci-Fi") || g.contains("Fantasy") || g.contains("Adventure") } } + tv.filter { it.genres.any { g -> g.contains("Fantasy") || g.contains("Sci-Fi") } }).distinctBy { it.id }
            )
        )
    }

    suspend fun searchAll(query: String, isAdult: Boolean = false): List<ExploreMediaItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        if (isAdult) {
            return@withContext searchJav(query)
        }
        supervisorScope {
            val tmdbDeferred = async { searchTmdb(query) }
            val animeDeferred = async { searchAniListAnime(query) }
            val jikanDeferred = async { searchJikanAnime(query) }

            val tmdbResults = try { tmdbDeferred.await() } catch (e: Exception) { emptyList() }
            val animeResults = try { animeDeferred.await() } catch (e: Exception) { emptyList() }
            val jikanResults = try { jikanDeferred.await() } catch (e: Exception) { emptyList() }

            val combined = (tmdbResults + animeResults + jikanResults)
                .distinctBy { "${it.mediaType}_${it.title.lowercase().trim()}" }
                .sortedByDescending { it.rating }

            combined
        }
    }

    private suspend fun searchJav(query: String): List<ExploreMediaItem> = withContext(Dispatchers.IO) {
        val cleanQ = query.trim()
        val parsedCode = JavIdParser.parse(cleanQ)
        if (parsedCode != null) {
            val direct = JavMetadataResolver.resolve(parsedCode)
            if (direct != null) return@withContext listOf(mapJavToExploreMediaItem(direct))
        }

        supervisorScope {
            val javinizerDeferred = async {
                try { javinizerProvider.search(cleanQ).map { mapJavToExploreMediaItem(it) } } catch (_: Exception) { emptyList() }
            }
            val resolverDeferred = async {
                try { JavMetadataResolver.search(cleanQ).map { mapJavToExploreMediaItem(it) } } catch (_: Exception) { emptyList() }
            }
            val actressesDeferred = async {
                try {
                    val act = javinizerProvider.getActressMetadata(cleanQ)
                    if (act != null) listOf(mapActressToExploreMediaItem(act)) else emptyList()
                } catch (_: Exception) { emptyList() }
            }

            val javinizerResults = javinizerDeferred.await()
            val resolverResults = resolverDeferred.await()
            val actressResults = actressesDeferred.await()

            (javinizerResults + resolverResults + actressResults)
                .distinctBy { it.id }
                .sortedByDescending { it.rating }
        }
    }

    suspend fun fetchTrendingSearchTopics(isAdult: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        if (isAdult) {
            return@withContext listOf(
                "Yua Mikami",
                "Eimi Fukada",
                "Kana Momonogi",
                "Saika Kawakita",
                "Karen Kaede",
                "SSIS",
                "IPX",
                "MIDV",
                "MIDE",
                "STARS",
                "PRED",
                "Uncensored",
                "Hentai",
                "S1 NO.1 STYLE",
                "MOODYZ"
            )
        }
        try {
            val topics = mutableListOf<String>()
            val movies = try { fetchTmdbTrendingMovies() } catch (e: Exception) { emptyList() }
            val tv = try { fetchTmdbTrendingTv() } catch (e: Exception) { emptyList() }
            val anime = try { fetchAniListTrendingAnime() } catch (e: Exception) { emptyList() }

            movies.take(6).forEach { if (it.title.isNotBlank()) topics.add(it.title.trim()) }
            tv.take(6).forEach { if (it.title.isNotBlank()) topics.add(it.title.trim()) }
            anime.take(4).forEach { if (it.title.isNotBlank()) topics.add(it.title.trim()) }

            if (topics.isNotEmpty()) {
                topics.distinct().take(12)
            } else {
                getCuratedTrendingTopics()
            }
        } catch (e: Exception) {
            getCuratedTrendingTopics()
        }
    }

    fun getCuratedTrendingTopics(): List<String> = listOf(
        "Toy Story 5",
        "Mutiny",
        "Spider-Man: Brand New Day",
        "Lanterns",
        "Reacher",
        "Silo",
        "Deadpool & Wolverine",
        "Dune: Part Two",
        "Stranger Things",
        "Arcane",
        "Solo Leveling",
        "House of the Dragon"
    )

    suspend fun fetchCategoryItems(mediaType: ExploreMediaType, isAdult: Boolean = false): List<ExploreMediaItem> = withContext(Dispatchers.IO) {
        if (isAdult) {
            return@withContext when (mediaType) {
                ExploreMediaType.UNCENSORED -> {
                    val fromJav = try { javinizerProvider.searchByCategory("tag", "Uncensored", 1, 30) } catch (_: Exception) { emptyList() }
                    if (fromJav.isNotEmpty()) fromJav.map { mapJavToExploreMediaItem(it, ExploreMediaType.UNCENSORED) } else getCuratedUncensored()
                }
                ExploreMediaType.HENTAI -> {
                    val fromJav = try { javinizerProvider.searchByCategory("genre", "Hentai", 1, 30) } catch (_: Exception) { emptyList() }
                    if (fromJav.isNotEmpty()) fromJav.map { mapJavToExploreMediaItem(it, ExploreMediaType.HENTAI) } else getCuratedHentai()
                }
                ExploreMediaType.ACTRESSES -> {
                    val fromJav = try { javinizerProvider.fetchActresses(1, 30) } catch (_: Exception) { emptyList() }
                    if (fromJav.isNotEmpty()) fromJav.map { mapActressToExploreMediaItem(it) } else getCuratedActresses()
                }
                else -> {
                    val fromJav = try { javinizerProvider.fetchLatestReleases(1, 30) } catch (_: Exception) { emptyList() }
                    if (fromJav.isNotEmpty()) fromJav.map { mapJavToExploreMediaItem(it) } else getCuratedJavReleases()
                }
            }
        }
        when (mediaType) {
            ExploreMediaType.MOVIE -> {
                val trending = fetchTmdbTrendingMovies()
                val popular = fetchTmdbPopularMovies()
                (trending + popular).distinctBy { it.id }
            }
            ExploreMediaType.TV -> {
                val trending = fetchTmdbTrendingTv()
                val popular = fetchTmdbPopularTv()
                (trending + popular).distinctBy { it.id }
            }
            ExploreMediaType.ANIME -> {
                val tmdbAnime = fetchTmdbAnimeTrending()
                val aniList = fetchAniListTrendingAnime()
                val jikan = fetchJikanTopAnime()
                (tmdbAnime + aniList + jikan).distinctBy { it.title.lowercase().trim() }
            }
            else -> {
                val allFeed = fetchExploreFeed(false)
                allFeed.flatMap { it.items }.distinctBy { it.id }
            }
        }
    }

    // ==================== JAV MAPPING HELPERS ====================

    fun mapJavToExploreMediaItem(jav: JavMetadata, defaultType: ExploreMediaType = ExploreMediaType.JAV): ExploreMediaItem {
        val code = jav.code.ifBlank { jav.id }
        val displayTitle = if (jav.title.isNotBlank() && jav.title != code) jav.title else "[$code] JAV Release"
        
        val contentId = if (code.isNotBlank()) JavIdParser.toDmmContentId(code) else "ssis00834"
        val initialLetter = contentId.firstOrNull()?.lowercaseChar() ?: 's'
        val subThree = if (contentId.length >= 3) contentId.substring(0, 3) else contentId
        val defaultDmmSampleUrl = "https://cc3001.dmm.co.jp/litevideo/freepv/$initialLetter/$subThree/$contentId/${contentId}_dmb_w.mp4"
        val sampleVideo = if (!jav.sampleVideoUrl.isNullOrBlank()) jav.sampleVideoUrl else defaultDmmSampleUrl

        val trailerClip = listOf(
            MediaClipItem(
                id = "${code}_trailer",
                name = "$code Official Sample Preview",
                type = "Trailer",
                site = "JAV",
                key = sampleVideo,
                thumbnailUrl = jav.coverUrl ?: jav.thumbUrl ?: "https://pics.dmm.co.jp/mono/movie/adult/$contentId/${contentId}pl.jpg"
            )
        )

        return ExploreMediaItem(
            id = "jav_${code}",
            title = displayTitle,
            originalTitle = jav.originalTitle ?: code,
            mediaType = defaultType,
            source = ExploreSource.JAVINIZER,
            posterUrl = jav.thumbUrl ?: jav.coverUrl,
            backdropUrl = jav.coverUrl ?: jav.thumbUrl ?: jav.previewImages.firstOrNull(),
            rating = if (jav.rating != null && jav.rating > 0f) jav.rating.toDouble() else 8.6,
            ratingSource = jav.providerSource.ifBlank { "Javinizer-Go" },
            releaseYear = jav.year ?: jav.releaseDate?.take(4) ?: "2025",
            genres = jav.genres.ifEmpty { listOf("JAV", "Drama") },
            overview = jav.plotOverview ?: "[$code] Starring ${jav.cast.joinToString { it.name }.ifBlank { "Top Japanese Actresses" }}. Produced by ${jav.studio ?: jav.label ?: "Premier Japanese Studio"}.",
            studio = jav.studio ?: jav.label,
            director = jav.director,
            tagline = code,
            productionCompanies = listOfNotNull(jav.studio, jav.label).distinct(),
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            releaseDateFull = jav.releaseDate ?: jav.year,
            runtimeText = if (jav.durationMinutes != null && jav.durationMinutes > 0) "${jav.durationMinutes} min" else "120 min",
            cast = jav.cast.map { it.toCastMember() },
            screenshots = jav.previewImages,
            clipsAndTrailers = trailerClip,
            relatedContent = emptyList()
        )
    }

    fun mapActressToExploreMediaItem(actor: JavActor): ExploreMediaItem {
        val bioDetails = mutableListOf<String>()
        if (!actor.cupSize.isNullOrBlank()) bioDetails.add("Cup: ${actor.cupSize}")
        if (actor.heightCm != null && actor.heightCm > 0) bioDetails.add("${actor.heightCm}cm")
        if (!actor.birthday.isNullOrBlank()) bioDetails.add("Born: ${actor.birthday}")

        return ExploreMediaItem(
            id = "actress_${actor.name.lowercase().replace(" ", "_")}",
            title = actor.name,
            originalTitle = actor.originalName ?: actor.romajiName,
            mediaType = ExploreMediaType.ACTRESSES,
            source = ExploreSource.JAVINIZER,
            posterUrl = actor.avatarUrl,
            backdropUrl = actor.avatarUrl,
            rating = 9.5,
            ratingSource = "Javinizer-Go",
            releaseYear = if (!actor.cupSize.isNullOrBlank()) "Cup ${actor.cupSize}" else "Actress",
            genres = listOf("Actress", "JAV Idol", if (!actor.cupSize.isNullOrBlank()) "Cup ${actor.cupSize}" else "Star"),
            overview = "Explore filmography, studio releases and top rated appearances starring ${actor.name} (${actor.originalName ?: "Japanese Actress"}). ${bioDetails.joinToString(" • ")}",
            tagline = actor.name,
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            cast = listOf(actor.toCastMember())
        )
    }

    private suspend fun fetchFallbackJavCodes(codes: List<String>, type: ExploreMediaType = ExploreMediaType.JAV): List<ExploreMediaItem> = supervisorScope {
        val deferreds = codes.map { code ->
            async {
                val meta = try { JavMetadataResolver.resolve(code) } catch (_: Exception) { null }
                if (meta != null) mapJavToExploreMediaItem(meta, type) else null
            }
        }
        deferreds.awaitAll().filterNotNull()
    }

    private fun getCuratedJavReleases(): List<ExploreMediaItem> = listOf(
        ExploreMediaItem(
            id = "jav_SSIS-834",
            title = "[SSIS-834] Yua Mikami Ultimate Sensual Premium Collection",
            originalTitle = "三上悠亜 プレミアムコレクション",
            mediaType = ExploreMediaType.JAV,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
            rating = 9.4,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("Idol", "Beautiful Girl", "Drama", "Exclusive"),
            overview = "Top-selling masterpiece featuring the legendary idol Yua Mikami in high-definition cinematography.",
            studio = "S1 NO.1 STYLE",
            director = "TOHJIRO",
            tagline = "SSIS-834",
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            runtimeText = "150 min",
            cast = listOf(CastMember("Yua Mikami", "Cup: F", "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg")),
            screenshots = listOf(
                "https://pics.dmm.co.jp/digital/video/ssis00834/ssis00834jp-1.jpg",
                "https://pics.dmm.co.jp/digital/video/ssis00834/ssis00834jp-2.jpg",
                "https://pics.dmm.co.jp/digital/video/ssis00834/ssis00834jp-3.jpg"
            )
        ),
        ExploreMediaItem(
            id = "jav_IPX-912",
            title = "[IPX-912] Kana Momonogi Irresistible Seduction & Secret Room",
            originalTitle = "桃乃木かな 秘密の寝室",
            mediaType = ExploreMediaType.JAV,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg",
            rating = 9.1,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("Slender", "Creampie", "Cosplay", "IdeaPocket"),
            overview = "Kana Momonogi delivers an unforgettable performance filled with emotion, passion and elegance.",
            studio = "IDEA POCKET",
            director = "ZACK",
            tagline = "IPX-912",
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            runtimeText = "140 min",
            cast = listOf(CastMember("Kana Momonogi", "Cup: F", "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg")),
            screenshots = listOf(
                "https://pics.dmm.co.jp/digital/video/ipx00912/ipx00912jp-1.jpg",
                "https://pics.dmm.co.jp/digital/video/ipx00912/ipx00912jp-2.jpg"
            )
        ),
        ExploreMediaItem(
            id = "jav_MIDV-240",
            title = "[MIDV-240] Eimi Fukada The Ultimate Temptation In Office",
            originalTitle = "深田えいみ 誘惑のオフィス",
            mediaType = ExploreMediaType.JAV,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/midv00240/midv00240pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/midv00240/midv00240pl.jpg",
            rating = 9.3,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("OL", "Glasses", "Big Tits", "MOODYZ"),
            overview = "Eimi Fukada stars in this top-ranked office romance and sensual drama.",
            studio = "MOODYZ",
            tagline = "MIDV-240",
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            runtimeText = "160 min",
            cast = listOf(CastMember("Eimi Fukada", "Cup: F", "https://pics.dmm.co.jp/mono/movie/adult/midv00240/midv00240pl.jpg"))
        ),
        ExploreMediaItem(
            id = "jav_STARS-888",
            title = "[STARS-888] Saika Kawakita Pure White Angel Debut Special",
            originalTitle = "河北彩花 純白の天使",
            mediaType = ExploreMediaType.JAV,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/stars00888/stars00888pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/stars00888/stars00888pl.jpg",
            rating = 9.6,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("Idol", "Debut", "Beautiful Girl", "SOD Create"),
            overview = "Saika Kawakita captivates audiences worldwide with unmatched beauty and grace.",
            studio = "SOD CREATE",
            tagline = "STARS-888",
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            runtimeText = "180 min",
            cast = listOf(CastMember("Saika Kawakita", "Cup: E", "https://pics.dmm.co.jp/mono/movie/adult/stars00888/stars00888pl.jpg"))
        )
    )

    private fun getCuratedJavPopular(): List<ExploreMediaItem> = listOf(
        ExploreMediaItem(
            id = "jav_PRED-450",
            title = "[PRED-450] Minami Aizawa Queen of Sensuality",
            originalTitle = "相沢みなみ 官能の女王",
            mediaType = ExploreMediaType.JAV,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/pred00450/pred00450pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/pred00450/pred00450pl.jpg",
            rating = 9.2,
            ratingSource = "Javinizer-Go",
            releaseYear = "2023",
            genres = listOf("Exclusive", "Drama", "PREMIUM"),
            overview = "Minami Aizawa in her acclaimed award-winning performance.",
            studio = "PREMIUM",
            tagline = "PRED-450",
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            cast = listOf(CastMember("Minami Aizawa", "Cup: D", "https://pics.dmm.co.jp/mono/movie/adult/pred00450/pred00450pl.jpg"))
        ),
        ExploreMediaItem(
            id = "jav_JUL-980",
            title = "[JUL-980] Tsukasa Aoi Married Woman Next Door",
            originalTitle = "葵つかさ 隣の若妻",
            mediaType = ExploreMediaType.JAV,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/jul00980/jul00980pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/jul00980/jul00980pl.jpg",
            rating = 9.0,
            ratingSource = "Javinizer-Go",
            releaseYear = "2023",
            genres = listOf("Married Woman", "Affair", "Madonna"),
            overview = "Tsukasa Aoi stars in a passionate tale of forbidden romance.",
            studio = "MADONNA",
            tagline = "JUL-980",
            certification = "18+ / Adults Only",
            originCountry = "JP",
            originalLanguage = "JA",
            cast = listOf(CastMember("Tsukasa Aoi", "Cup: E", "https://pics.dmm.co.jp/mono/movie/adult/jul00980/jul00980pl.jpg"))
        )
    )

    private fun getCuratedActresses(): List<ExploreMediaItem> = listOf(
        ExploreMediaItem(
            id = "actress_yua_mikami",
            title = "Yua Mikami",
            originalTitle = "三上悠亜",
            mediaType = ExploreMediaType.ACTRESSES,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
            rating = 9.8,
            ratingSource = "Javinizer-Go",
            releaseYear = "Cup F",
            genres = listOf("Actress", "S1 Exclusive", "Idol"),
            overview = "Legendary former SKE48 idol and reigning queen of Japanese adult cinema.",
            tagline = "Yua Mikami",
            certification = "18+ / Adults Only",
            cast = listOf(CastMember("Yua Mikami", "Cup: F", "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg"))
        ),
        ExploreMediaItem(
            id = "actress_eimi_fukada",
            title = "Eimi Fukada",
            originalTitle = "深田えいみ",
            mediaType = ExploreMediaType.ACTRESSES,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/midv00240/midv00240pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/midv00240/midv00240pl.jpg",
            rating = 9.7,
            ratingSource = "Javinizer-Go",
            releaseYear = "Cup F",
            genres = listOf("Actress", "MOODYZ", "Cosplay"),
            overview = "Top-tier actress and social media sensation renowned for her energetic performances.",
            tagline = "Eimi Fukada",
            certification = "18+ / Adults Only",
            cast = listOf(CastMember("Eimi Fukada", "Cup: F", "https://pics.dmm.co.jp/mono/movie/adult/midv00240/midv00240pl.jpg"))
        ),
        ExploreMediaItem(
            id = "actress_saika_kawakita",
            title = "Saika Kawakita",
            originalTitle = "河北彩花",
            mediaType = ExploreMediaType.ACTRESSES,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/stars00888/stars00888pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/stars00888/stars00888pl.jpg",
            rating = 9.9,
            ratingSource = "Javinizer-Go",
            releaseYear = "Cup E",
            genres = listOf("Actress", "S1 / SOD Star", "Idol"),
            overview = "Global JAV ambassador and award winner celebrated for her immaculate beauty.",
            tagline = "Saika Kawakita",
            certification = "18+ / Adults Only",
            cast = listOf(CastMember("Saika Kawakita", "Cup: E", "https://pics.dmm.co.jp/mono/movie/adult/stars00888/stars00888pl.jpg"))
        ),
        ExploreMediaItem(
            id = "actress_kana_momonogi",
            title = "Kana Momonogi",
            originalTitle = "桃乃木かな",
            mediaType = ExploreMediaType.ACTRESSES,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg",
            rating = 9.6,
            ratingSource = "Javinizer-Go",
            releaseYear = "Cup F",
            genres = listOf("Actress", "IdeaPocket Exclusive", "Cute"),
            overview = "Beloved IdeaPocket exclusive actress with huge global following.",
            tagline = "Kana Momonogi",
            certification = "18+ / Adults Only",
            cast = listOf(CastMember("Kana Momonogi", "Cup: F", "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg"))
        )
    )

    private fun getCuratedUncensored(): List<ExploreMediaItem> = listOf(
        ExploreMediaItem(
            id = "jav_1pondo-120124_001",
            title = "[1Pondo] 120124_001 Luxury Uncensored Suite Special",
            originalTitle = "一本道 プレミアム無修正",
            mediaType = ExploreMediaType.UNCENSORED,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ssis00834/ssis00834pl.jpg",
            rating = 9.3,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("Uncensored", "1Pondo", "High Definition", "Raw"),
            overview = "Official 1Pondo uncensored 4K master release.",
            studio = "1Pondo",
            tagline = "1pondo-120124_001",
            certification = "18+ / Adults Only"
        ),
        ExploreMediaItem(
            id = "jav_caribbeancom-120124-001",
            title = "[Caribbeancom] 120124-001 Beach Resort Uncensored Romance",
            originalTitle = "カリビアンコム プレミアム",
            mediaType = ExploreMediaType.UNCENSORED,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg",
            backdropUrl = "https://pics.dmm.co.jp/mono/movie/adult/ipx00912/ipx00912pl.jpg",
            rating = 9.2,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("Uncensored", "Caribbeancom", "Resort"),
            overview = "Official Caribbeancom luxury release with direct uncompressed audio.",
            studio = "Caribbeancom",
            tagline = "caribbeancom-120124-001",
            certification = "18+ / Adults Only"
        )
    )

    private fun getCuratedHentai(): List<ExploreMediaItem> = listOf(
        ExploreMediaItem(
            id = "jav_HENTAI-001",
            title = "[Hentai OVA] Fantasy World Secret Encounter Ep 1",
            originalTitle = "異世界ハーレム アニメ",
            mediaType = ExploreMediaType.HENTAI,
            source = ExploreSource.JAVINIZER,
            posterUrl = "https://image.tmdb.org/t/p/w185/7W41gOP4Ae32ZFGA0bbsQDw7LZa.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/original/7W41gOP4Ae32ZFGA0bbsQDw7LZa.jpg",
            rating = 9.0,
            ratingSource = "Javinizer-Go",
            releaseYear = "2024",
            genres = listOf("Hentai", "Anime 18+", "Fantasy", "OVA"),
            overview = "High-definition Japanese animated adult OVA series with rich plot and artwork.",
            studio = "Pink Pineapple",
            tagline = "HENTAI-001",
            certification = "18+ / Adults Only"
        )
    )

    // ==================== TMDB INTEGRATION ====================

    private fun fetchTmdbTrendingMovies(): List<ExploreMediaItem> {
        val cacheKey = "tmdb_trending_movies"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/trending/movie/week?api_key=$TMDB_API_KEY"
        val list = parseTmdbList(url, ExploreMediaType.MOVIE)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun fetchTmdbPopularMovies(): List<ExploreMediaItem> {
        val cacheKey = "tmdb_popular_movies"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/movie/popular?api_key=$TMDB_API_KEY"
        val list = parseTmdbList(url, ExploreMediaType.MOVIE)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun fetchTmdbTopRatedMovies(): List<ExploreMediaItem> {
        val cacheKey = "tmdb_top_rated_movies"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/movie/top_rated?api_key=$TMDB_API_KEY"
        val list = parseTmdbList(url, ExploreMediaType.MOVIE)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun fetchTmdbTrendingTv(): List<ExploreMediaItem> {
        val cacheKey = "tmdb_trending_tv"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/trending/tv/week?api_key=$TMDB_API_KEY"
        val list = parseTmdbList(url, ExploreMediaType.TV)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun fetchTmdbPopularTv(): List<ExploreMediaItem> {
        val cacheKey = "tmdb_popular_tv"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/tv/popular?api_key=$TMDB_API_KEY"
        val list = parseTmdbList(url, ExploreMediaType.TV)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun fetchTmdbAnimeTrending(): List<ExploreMediaItem> {
        val cacheKey = "tmdb_anime_trending"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY&with_genres=16&with_original_language=ja&sort_by=popularity.desc"
        val list = parseTmdbList(url, ExploreMediaType.ANIME)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun searchTmdb(query: String): List<ExploreMediaItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.themoviedb.org/3/search/multi?api_key=$TMDB_API_KEY&query=$encoded"
        return parseTmdbMultiSearch(url)
    }

    private fun parseTmdbList(url: String, defaultType: ExploreMediaType): List<ExploreMediaItem> {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .header("Authorization", "Bearer $TMDB_READ_TOKEN")
                .header("Accept", "application/json")
                .build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: return emptyList()
            val json = JSONObject(body)
            val results = json.optJSONArray("results") ?: return emptyList()

            val list = mutableListOf<ExploreMediaItem>()
            for (i in 0 until results.length()) {
                val item = results.getJSONObject(i)
                val id = item.optInt("id", 0)
                if (id <= 0) continue

                val title = item.optString("title").ifBlank { item.optString("name") }
                if (title.isBlank()) continue

                val originalTitle = item.optString("original_title").ifBlank { item.optString("original_name") }
                val posterPath = item.optString("poster_path").takeIf { it.isNotBlank() }
                val backdropPath = item.optString("backdrop_path").takeIf { it.isNotBlank() }
                val posterUrl = posterPath?.let { "$TMDB_IMAGE_BASE$it" }
                val backdropUrl = backdropPath?.let { "$TMDB_BACKDROP_BASE$it" }
                val voteAvg = item.optDouble("vote_average", 0.0)
                val releaseDate = item.optString("release_date").ifBlank { item.optString("first_air_date") }
                val year = releaseDate.take(4)
                val overview = item.optString("overview")
                val genreIds = item.optJSONArray("genre_ids")
                val genres = mapGenreIds(genreIds)

                val mediaType = if (item.has("title")) ExploreMediaType.MOVIE else defaultType

                list.add(
                    ExploreMediaItem(
                        id = if (mediaType == ExploreMediaType.MOVIE) "movie_$id" else "tv_$id",
                        title = title,
                        originalTitle = originalTitle,
                        mediaType = mediaType,
                        source = ExploreSource.TMDB,
                        posterUrl = posterUrl,
                        backdropUrl = backdropUrl,
                        rating = voteAvg,
                        ratingSource = "TMDB",
                        releaseYear = year,
                        genres = genres,
                        overview = overview,
                        tmdbId = id.toString()
                    )
                )
            }
            return list
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching TMDB list from $url", e)
            return emptyList()
        }
    }

    private fun parseTmdbMultiSearch(url: String): List<ExploreMediaItem> {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .header("Authorization", "Bearer $TMDB_READ_TOKEN")
                .header("Accept", "application/json")
                .build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: return emptyList()
            val json = JSONObject(body)
            val results = json.optJSONArray("results") ?: return emptyList()

            val list = mutableListOf<ExploreMediaItem>()
            for (i in 0 until results.length()) {
                val item = results.getJSONObject(i)
                val mediaTypeStr = item.optString("media_type")
                if (mediaTypeStr != "movie" && mediaTypeStr != "tv") continue

                val id = item.optInt("id", 0)
                if (id <= 0) continue

                val title = item.optString("title").ifBlank { item.optString("name") }
                if (title.isBlank()) continue

                val posterPath = item.optString("poster_path").takeIf { it.isNotBlank() }
                val backdropPath = item.optString("backdrop_path").takeIf { it.isNotBlank() }
                val posterUrl = posterPath?.let { "$TMDB_IMAGE_BASE$it" }
                val backdropUrl = backdropPath?.let { "$TMDB_BACKDROP_BASE$it" }
                val voteAvg = item.optDouble("vote_average", 0.0)
                val releaseDate = item.optString("release_date").ifBlank { item.optString("first_air_date") }
                val year = releaseDate.take(4)
                val overview = item.optString("overview")
                val genres = mapGenreIds(item.optJSONArray("genre_ids"))

                val type = if (mediaTypeStr == "movie") ExploreMediaType.MOVIE else ExploreMediaType.TV

                list.add(
                    ExploreMediaItem(
                        id = "${mediaTypeStr}_$id",
                        title = title,
                        mediaType = type,
                        source = ExploreSource.TMDB,
                        posterUrl = posterUrl,
                        backdropUrl = backdropUrl,
                        rating = voteAvg,
                        ratingSource = "TMDB",
                        releaseYear = year,
                        genres = genres,
                        overview = overview,
                        tmdbId = id.toString()
                    )
                )
            }
            return list
        } catch (e: Exception) {
            Log.e(TAG, "Error in TMDB multi search", e)
            return emptyList()
        }
    }

    private fun mapGenreIds(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val map = mapOf(
            28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy",
            80 to "Crime", 99 to "Documentary", 18 to "Drama", 10751 to "Family",
            14 to "Fantasy", 36 to "History", 27 to "Horror", 10402 to "Music",
            9648 to "Mystery", 10749 to "Romance", 878 to "Sci-Fi", 10770 to "TV Movie",
            53 to "Thriller", 10752 to "War", 37 to "Western", 10759 to "Action & Adventure",
            10765 to "Sci-Fi & Fantasy", 10768 to "War & Politics"
        )
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val id = arr.optInt(i)
            map[id]?.let { list.add(it) }
        }
        return list
    }

    // ==================== ANILIST (GRAPHQL) INTEGRATION ====================

    private fun fetchAniListTrendingAnime(): List<ExploreMediaItem> {
        val cacheKey = "anilist_trending_anime"
        cache[cacheKey]?.let { return it }

        val query = """
            query {
              Page(page: 1, perPage: 25) {
                media(sort: TRENDING_DESC, type: ANIME, isAdult: false) {
                  id
                  idMal
                  title {
                    romaji
                    english
                    native
                  }
                  coverImage {
                    extraLarge
                    large
                  }
                  bannerImage
                  averageScore
                  format
                  episodes
                  genres
                  description(asHtml: false)
                  seasonYear
                  trailer {
                    id
                    site
                  }
                  studios(isMain: true) {
                    nodes {
                      name
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val list = executeAniListQuery(query)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun searchAniListAnime(queryStr: String): List<ExploreMediaItem> {
        val sanitized = queryStr.replace("\"", "\\\"")
        val query = """
            query {
              Page(page: 1, perPage: 20) {
                media(search: "$sanitized", type: ANIME, isAdult: false) {
                  id
                  idMal
                  title {
                    romaji
                    english
                  }
                  coverImage {
                    extraLarge
                    large
                  }
                  bannerImage
                  averageScore
                  format
                  episodes
                  genres
                  description(asHtml: false)
                  seasonYear
                  trailer {
                    id
                    site
                  }
                }
              }
            }
        """.trimIndent()
        return executeAniListQuery(query)
    }

    private fun executeAniListQuery(graphqlQuery: String): List<ExploreMediaItem> {
        try {
            val bodyJson = JSONObject()
            bodyJson.put("query", graphqlQuery)

            val reqBody = bodyJson.toString().toRequestBody("application/json".toMediaTypeOrNull())
            val req = Request.Builder()
                .url("https://graphql.anilist.co")
                .post(reqBody)
                .header("User-Agent", "Mozilla/5.0")
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: return emptyList()
            val json = JSONObject(body)
            val mediaArr = json.optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media") ?: return emptyList()

            val list = mutableListOf<ExploreMediaItem>()
            for (i in 0 until mediaArr.length()) {
                val media = mediaArr.getJSONObject(i)
                val id = media.optInt("id", 0)
                if (id <= 0) continue

                val titleObj = media.optJSONObject("title")
                val english = titleObj?.optString("english")?.takeIf { it.isNotBlank() && it != "null" }
                val romaji = titleObj?.optString("romaji")?.takeIf { it.isNotBlank() && it != "null" }
                val nativeTitle = titleObj?.optString("native")?.takeIf { it.isNotBlank() && it != "null" }
                val title = english ?: romaji ?: nativeTitle ?: "Anime #$id"

                val coverObj = media.optJSONObject("coverImage")
                val posterUrl = coverObj?.optString("extraLarge")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: coverObj?.optString("large")
                val bannerUrl = media.optString("bannerImage").takeIf { it.isNotBlank() && it != "null" } ?: posterUrl

                val avgScore = media.optInt("averageScore", 0)
                val ratingDouble = if (avgScore > 0) avgScore / 10.0 else 0.0
                val episodes = media.optInt("episodes", 0).takeIf { it > 0 }
                val year = media.optInt("seasonYear", 0).takeIf { it > 0 }?.toString() ?: "2024"
                val desc = media.optString("description").replace(Regex("<.*?>"), "").trim()

                val genresArr = media.optJSONArray("genres")
                val genres = mutableListOf<String>()
                if (genresArr != null) {
                    for (g in 0 until genresArr.length()) {
                        genres.add(genresArr.optString(g))
                    }
                }

                val studioName = media.optJSONObject("studios")?.optJSONArray("nodes")?.optJSONObject(0)?.optString("name")
                val trailerId = media.optJSONObject("trailer")?.let { tr ->
                    if (tr.optString("site").equals("youtube", ignoreCase = true)) tr.optString("id") else null
                }

                list.add(
                    ExploreMediaItem(
                        id = "anime_anilist_$id",
                        title = title,
                        originalTitle = romaji ?: nativeTitle,
                        mediaType = ExploreMediaType.ANIME,
                        source = ExploreSource.ANILIST,
                        posterUrl = posterUrl,
                        backdropUrl = bannerUrl,
                        rating = ratingDouble,
                        ratingSource = "AniList",
                        releaseYear = year,
                        genres = genres,
                        overview = desc,
                        episodesCount = episodes,
                        studio = studioName,
                        trailerYoutubeId = trailerId
                    )
                )
            }
            return list
        } catch (e: Exception) {
            Log.e(TAG, "Error executing AniList query", e)
            return emptyList()
        }
    }

    // ==================== JIKAN (MYANIMELIST) INTEGRATION ====================

    private fun fetchJikanTopAnime(): List<ExploreMediaItem> {
        val cacheKey = "jikan_top_anime"
        cache[cacheKey]?.let { return it }

        val url = "https://api.jikan.moe/v4/top/anime?limit=25"
        val list = parseJikanList(url)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    private fun searchJikanAnime(query: String): List<ExploreMediaItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.jikan.moe/v4/anime?q=$encoded&limit=20"
        return parseJikanList(url)
    }

    private fun parseJikanList(url: String): List<ExploreMediaItem> {
        try {
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: return emptyList()
            val json = JSONObject(body)
            val dataArr = json.optJSONArray("data") ?: return emptyList()

            val list = mutableListOf<ExploreMediaItem>()
            for (i in 0 until dataArr.length()) {
                val anime = dataArr.getJSONObject(i)
                val malId = anime.optInt("mal_id", 0)
                if (malId <= 0) continue

                val title = anime.optString("title_english").takeIf { it.isNotBlank() && it != "null" }
                    ?: anime.optString("title")
                val originalTitle = anime.optString("title_japanese").takeIf { it.isNotBlank() && it != "null" }

                val imagesObj = anime.optJSONObject("images")
                val jpgObj = imagesObj?.optJSONObject("jpg")
                val posterUrl = jpgObj?.optString("large_image_url") ?: jpgObj?.optString("image_url")

                val score = anime.optDouble("score", 8.8)
                val year = anime.optInt("year", 0).takeIf { it > 0 }?.toString() ?: "2024"
                val episodes = anime.optInt("episodes", 0).takeIf { it > 0 }
                val synopsis = anime.optString("synopsis").replace(Regex("\\[Written by.*?\\]"), "").trim()
                val status = anime.optString("status")

                val genresArr = anime.optJSONArray("genres")
                val genres = mutableListOf<String>()
                if (genresArr != null) {
                    for (g in 0 until genresArr.length()) {
                        val gObj = genresArr.optJSONObject(g)
                        gObj?.optString("name")?.let { genres.add(it) }
                    }
                }

                val studio = anime.optJSONArray("studios")?.optJSONObject(0)?.optString("name")
                val trailerYtId = anime.optJSONObject("trailer")?.optString("youtube_id")?.takeIf { it.isNotBlank() && it != "null" }

                list.add(
                    ExploreMediaItem(
                        id = "anime_jikan_$malId",
                        title = title,
                        originalTitle = originalTitle,
                        mediaType = ExploreMediaType.ANIME,
                        source = ExploreSource.JIKAN,
                        posterUrl = posterUrl,
                        backdropUrl = posterUrl,
                        rating = score,
                        ratingSource = "MAL",
                        releaseYear = year,
                        genres = genres,
                        overview = synopsis,
                        episodesCount = episodes,
                        status = status,
                        studio = studio,
                        trailerYoutubeId = trailerYtId
                    )
                )
            }
            return list
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching Jikan list from $url", e)
            return emptyList()
        }
    }

    // ==================== FULL MEDIA DETAILS RESOLVER ====================

    suspend fun resolveFullMediaDetails(item: ExploreMediaItem, isAdult: Boolean = false): ExploreMediaItem = withContext(Dispatchers.IO) {
        try {
            // 1. JAV / Javinizer Resolution
            if (item.source == ExploreSource.JAVINIZER || item.mediaType == ExploreMediaType.JAV || item.mediaType == ExploreMediaType.UNCENSORED || item.mediaType == ExploreMediaType.HENTAI || item.id.startsWith("jav_") || isAdult) {
                val parsedCode = JavIdParser.parse(item.id) ?: JavIdParser.parse(item.title) ?: item.tagline ?: item.id.removePrefix("jav_")
                if (parsedCode != null && parsedCode.isNotBlank()) {
                    val javMeta = JavMetadataResolver.resolve(parsedCode)
                    if (javMeta != null) {
                        val mapped = mapJavToExploreMediaItem(javMeta, item.mediaType)
                        // Fetch related items from same studio or actress
                        val relatedJav = try {
                            val studio = javMeta.studio ?: javMeta.label
                            if (!studio.isNullOrBlank()) {
                                javinizerProvider.searchByCategory("studio", studio, 1, 8)
                                    .filter { it.code != javMeta.code }
                                    .map { mapJavToExploreMediaItem(it) }
                            } else emptyList()
                        } catch (_: Exception) { emptyList() }

                        return@withContext mapped.copy(
                            relatedContent = if (relatedJav.isNotEmpty()) relatedJav else mapped.relatedContent
                        )
                    }
                }
            }

            // 2. Actress Profile Resolution
            if (item.mediaType == ExploreMediaType.ACTRESSES || item.id.startsWith("actress_")) {
                val actressName = item.tagline ?: item.title
                val actressMeta = try { javinizerProvider.getActressMetadata(actressName) } catch (_: Exception) { null }
                val relatedMovies = try {
                    javinizerProvider.searchByCategory("actress", actressName, 1, 10).map { mapJavToExploreMediaItem(it) }
                } catch (_: Exception) { emptyList() }

                if (actressMeta != null) {
                    val mapped = mapActressToExploreMediaItem(actressMeta)
                    return@withContext mapped.copy(
                        relatedContent = relatedMovies
                    )
                } else if (relatedMovies.isNotEmpty()) {
                    return@withContext item.copy(relatedContent = relatedMovies)
                }
                return@withContext item
            }

            // 3. TMDB Resolution
            if (item.source == ExploreSource.TMDB || item.tmdbId != null || (!item.id.startsWith("anime_") && item.id.contains("_"))) {
                val tmdbId = item.tmdbId ?: item.id.substringAfter("_")
                val typeStr = if (item.mediaType == ExploreMediaType.TV) "tv" else "movie"
                val detailUrl = "https://api.themoviedb.org/3/$typeStr/$tmdbId?api_key=$TMDB_API_KEY&append_to_response=credits,videos,images,reviews,recommendations,similar,external_ids"

                val req = Request.Builder()
                    .url(detailUrl)
                    .header("User-Agent", "Mozilla/5.0")
                    .header("Authorization", "Bearer $TMDB_READ_TOKEN")
                    .header("Accept", "application/json")
                    .build()
                val resp = client.newCall(req).execute()
                val body = resp.body?.string()
                if (body != null) {
                    val json = JSONObject(body)
                    val imdbId = json.optJSONObject("external_ids")?.optString("imdb_id")?.takeIf { it.isNotBlank() }
                    val tagline = json.optString("tagline").takeIf { it.isNotBlank() }

                    // Runtime
                    val runtimeMins = if (item.mediaType == ExploreMediaType.MOVIE) {
                        json.optInt("runtime", 0)
                    } else {
                        json.optJSONArray("episode_run_time")?.optInt(0, 0) ?: 0
                    }
                    val runtimeText = if (runtimeMins > 0) {
                        val hours = runtimeMins / 60
                        val mins = runtimeMins % 60
                        if (hours > 0) "${hours}h ${mins}m" else "${mins}m"
                    } else null

                    // Director & Writer
                    var director: String? = null
                    var writer: String? = null
                    val crewArr = json.optJSONObject("credits")?.optJSONArray("crew")
                    if (crewArr != null) {
                        val directors = mutableListOf<String>()
                        val writers = mutableListOf<String>()
                        for (cr in 0 until crewArr.length()) {
                            val cObj = crewArr.getJSONObject(cr)
                            val job = cObj.optString("job")
                            val cName = cObj.optString("name")
                            if (cName.isNotBlank()) {
                                if (job.equals("Director", ignoreCase = true) || job.equals("Creator", ignoreCase = true)) {
                                    if (cName !in directors) directors.add(cName)
                                } else if (job.equals("Writer", ignoreCase = true) || job.equals("Screenplay", ignoreCase = true) || job.equals("Author", ignoreCase = true)) {
                                    if (cName !in writers) writers.add(cName)
                                }
                            }
                        }
                        if (directors.isNotEmpty()) director = directors.take(2).joinToString(", ")
                        if (writers.isNotEmpty()) writer = writers.take(2).joinToString(", ")
                    }
                    if (director.isNullOrBlank() && json.has("created_by")) {
                        director = json.optJSONArray("created_by")?.optJSONObject(0)?.optString("name")
                    }

                    // Production Companies
                    val prodList = mutableListOf<String>()
                    val prodArr = json.optJSONArray("production_companies")
                    if (prodArr != null) {
                        for (p in 0 until minOf(prodArr.length(), 6)) {
                            val pName = prodArr.getJSONObject(p).optString("name")
                            if (pName.isNotBlank()) prodList.add(pName)
                        }
                    }

                    // Certification / Rating
                    var certification: String? = null
                    val releaseDatesResults = json.optJSONObject("release_dates")?.optJSONArray("results")
                    if (releaseDatesResults != null) {
                        for (i in 0 until releaseDatesResults.length()) {
                            val rdObj = releaseDatesResults.getJSONObject(i)
                            if (rdObj.optString("iso_3166_1") == "US") {
                                val certs = rdObj.optJSONArray("release_dates")
                                if (certs != null && certs.length() > 0) {
                                    val certStr = certs.getJSONObject(0).optString("certification")
                                    if (certStr.isNotBlank()) {
                                        certification = certStr
                                        break
                                    }
                                }
                            }
                        }
                    }
                    if (certification == null && item.mediaType == ExploreMediaType.TV) {
                        val contentRatings = json.optJSONObject("content_ratings")?.optJSONArray("results")
                        if (contentRatings != null) {
                            for (i in 0 until contentRatings.length()) {
                                val crObj = contentRatings.getJSONObject(i)
                                if (crObj.optString("iso_3166_1") == "US") {
                                    certification = crObj.optString("rating").takeIf { it.isNotBlank() }
                                    break
                                }
                            }
                        }
                    }

                    val originCountry = json.optJSONArray("origin_country")?.optString(0)?.takeIf { it.isNotBlank() }
                        ?: json.optJSONArray("production_countries")?.optJSONObject(0)?.optString("iso_3166_1")?.takeIf { it.isNotBlank() }
                        ?: "US"
                    val originalLanguage = json.optString("original_language").uppercase().takeIf { it.isNotBlank() } ?: "EN"
                    val releaseDateFull = json.optString("release_date").ifBlank { json.optString("first_air_date") }.takeIf { it.isNotBlank() }
                    val status = json.optString("status").takeIf { it.isNotBlank() } ?: "Released"

                    // Credits / Cast
                    val castList = mutableListOf<CastMember>()
                    val castArr = json.optJSONObject("credits")?.optJSONArray("cast")
                    if (castArr != null) {
                        for (c in 0 until minOf(castArr.length(), 18)) {
                            val castObj = castArr.getJSONObject(c)
                            val name = castObj.optString("name")
                            val character = castObj.optString("character")
                            val profilePath = castObj.optString("profile_path").takeIf { it.isNotBlank() }
                            val avatar = profilePath?.let { "$TMDB_IMAGE_BASE$it" }
                            val personId = castObj.optInt("id", 0).takeIf { it > 0 }
                            castList.add(CastMember(name = name, role = character, avatarUrl = avatar, personId = personId))
                        }
                    }

                    // Videos / Trailers / Clips
                    val clipsList = mutableListOf<MediaClipItem>()
                    var trailerKey: String? = item.trailerYoutubeId
                    val videoResults = json.optJSONObject("videos")?.optJSONArray("results")
                    if (videoResults != null) {
                        for (v in 0 until videoResults.length()) {
                            val vidObj = videoResults.getJSONObject(v)
                            val site = vidObj.optString("site", "YouTube")
                            val type = vidObj.optString("type", "Trailer")
                            val key = vidObj.optString("key", "")
                            val name = vidObj.optString("name", "Clip")
                            val vidId = vidObj.optString("id", "")

                            if (key.isNotBlank()) {
                                val thumb = "https://i.ytimg.com/vi/$key/hqdefault.jpg"
                                clipsList.add(
                                    MediaClipItem(
                                        id = vidId.ifBlank { key },
                                        name = name,
                                        type = type,
                                        site = site,
                                        key = key,
                                        thumbnailUrl = thumb
                                    )
                                )
                                if (trailerKey == null && (type.equals("Trailer", ignoreCase = true) || type.equals("Teaser", ignoreCase = true))) {
                                    trailerKey = key
                                }
                            }
                        }
                    }

                    // Screenshots / Backdrops
                    val screenshots = mutableListOf<String>()
                    val backdropsArr = json.optJSONObject("images")?.optJSONArray("backdrops")
                    if (backdropsArr != null) {
                        for (b in 0 until minOf(backdropsArr.length(), 12)) {
                            val bObj = backdropsArr.getJSONObject(b)
                            val fPath = bObj.optString("file_path", "")
                            if (fPath.isNotBlank()) {
                                screenshots.add("$TMDB_BACKDROP_BASE$fPath")
                            }
                        }
                    }

                    // User Reviews & Comments from IMDb / TMDB
                    val reviewsList = mutableListOf<MediaReviewItem>()
                    val reviewsArr = json.optJSONObject("reviews")?.optJSONArray("results")
                    if (reviewsArr != null) {
                        for (r in 0 until minOf(reviewsArr.length(), 8)) {
                            val rObj = reviewsArr.getJSONObject(r)
                            val author = rObj.optString("author", "User")
                            val content = rObj.optString("content", "").trim()
                            val rId = rObj.optString("id", "")
                            val createdAt = rObj.optString("created_at", "").take(10)
                            val authorDetails = rObj.optJSONObject("author_details")
                            val rawRating = authorDetails?.optDouble("rating", -1.0) ?: -1.0
                            val rating = if (rawRating > 0) rawRating else null
                            val avatarPath = authorDetails?.optString("avatar_path", "")
                            val avatarUrl = when {
                                avatarPath.isNullOrBlank() -> null
                                avatarPath.startsWith("/http") -> avatarPath.substring(1)
                                avatarPath.startsWith("http") -> avatarPath
                                else -> "$TMDB_IMAGE_BASE$avatarPath"
                            }

                            if (content.isNotBlank()) {
                                reviewsList.add(
                                    MediaReviewItem(
                                        id = rId,
                                        author = author,
                                        authorAvatarUrl = avatarUrl,
                                        rating = rating,
                                        content = content,
                                        createdAt = createdAt,
                                        source = "IMDb / TMDB"
                                    )
                                )
                            }
                        }
                    }

                    // Related & Recommended Content
                    val relatedList = mutableListOf<ExploreMediaItem>()
                    val recsArr = json.optJSONObject("recommendations")?.optJSONArray("results")
                        ?: json.optJSONObject("similar")?.optJSONArray("results")
                    if (recsArr != null) {
                        for (rc in 0 until minOf(recsArr.length(), 10)) {
                            val rcObj = recsArr.getJSONObject(rc)
                            val rcId = rcObj.optInt("id", 0)
                            if (rcId <= 0) continue
                            val rcTitle = rcObj.optString("title").ifBlank { rcObj.optString("name") }
                            if (rcTitle.isBlank()) continue
                            val rcPoster = rcObj.optString("poster_path").takeIf { it.isNotBlank() }?.let { "$TMDB_IMAGE_BASE$it" }
                            val rcBackdrop = rcObj.optString("backdrop_path").takeIf { it.isNotBlank() }?.let { "$TMDB_BACKDROP_BASE$it" }
                            val rcRating = rcObj.optDouble("vote_average", 0.0)
                            val rcYear = rcObj.optString("release_date").ifBlank { rcObj.optString("first_air_date") }.take(4)
                            val rcType = if (item.mediaType == ExploreMediaType.TV) ExploreMediaType.TV else ExploreMediaType.MOVIE

                            relatedList.add(
                                ExploreMediaItem(
                                    id = "${if (rcType == ExploreMediaType.TV) "tv" else "movie"}_$rcId",
                                    title = rcTitle,
                                    mediaType = rcType,
                                    source = ExploreSource.TMDB,
                                    posterUrl = rcPoster,
                                    backdropUrl = rcBackdrop,
                                    rating = rcRating,
                                    ratingSource = "TMDB",
                                    releaseYear = rcYear,
                                    overview = rcObj.optString("overview"),
                                    tmdbId = rcId.toString()
                                )
                            )
                        }
                    }

                    return@withContext item.copy(
                        imdbId = imdbId ?: item.imdbId,
                        tagline = tagline ?: item.tagline,
                        runtimeText = runtimeText ?: item.runtimeText,
                        director = director ?: item.director,
                        writer = writer ?: item.writer,
                        productionCompanies = prodList.ifEmpty { item.productionCompanies },
                        certification = certification ?: item.certification ?: if (item.mediaType == ExploreMediaType.MOVIE) "PG-13" else "TV-MA",
                        originCountry = originCountry,
                        originalLanguage = originalLanguage,
                        releaseDateFull = releaseDateFull ?: item.releaseDateFull ?: item.releaseYear,
                        status = status,
                        cast = castList.ifEmpty { item.cast },
                        trailerYoutubeId = trailerKey ?: item.trailerYoutubeId,
                        screenshots = screenshots.ifEmpty { item.screenshots },
                        clipsAndTrailers = clipsList.ifEmpty { item.clipsAndTrailers },
                        reviews = reviewsList.ifEmpty { item.reviews },
                        relatedContent = relatedList.ifEmpty { item.relatedContent }
                    )
                }
            } else if (item.source == ExploreSource.ANILIST || item.id.contains("anilist")) {
                // AniList detailed query
                val aniListId = item.id.substringAfterLast("_").toIntOrNull()
                if (aniListId != null) {
                    val query = """
                        query {
                          Media(id: $aniListId) {
                            id
                            idMal
                            description(asHtml: false)
                            episodes
                            duration
                            status
                            genres
                            averageScore
                            bannerImage
                            trailer {
                              id
                              site
                            }
                            studios(isMain: true) {
                              nodes {
                                name
                              }
                            }
                            characters(perPage: 12) {
                              edges {
                                role
                                node {
                                  name { full }
                                  image { medium }
                                }
                              }
                            }
                            reviews(perPage: 6, sort: [RATING_DESC]) {
                              nodes {
                                id
                                summary
                                body(asHtml: false)
                                score
                                createdAt
                                user {
                                  name
                                  avatar { medium }
                                }
                              }
                            }
                            recommendations(perPage: 8, sort: [RATING_DESC]) {
                              nodes {
                                mediaRecommendation {
                                  id
                                  title { english romaji }
                                  coverImage { large }
                                  averageScore
                                  seasonYear
                                  episodes
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent()

                    val bodyJson = JSONObject()
                    bodyJson.put("query", query)
                    val req = Request.Builder()
                        .url("https://graphql.anilist.co")
                        .post(bodyJson.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                        .header("User-Agent", "Mozilla/5.0")
                        .build()
                    val resp = client.newCall(req).execute()
                    val body = resp.body?.string()
                    if (body != null) {
                        val mediaObj = JSONObject(body).optJSONObject("data")?.optJSONObject("Media")
                        if (mediaObj != null) {
                            val durationMins = mediaObj.optInt("duration", 0)
                            val durationText = if (durationMins > 0) "${durationMins}m / ep" else null
                            val studio = mediaObj.optJSONObject("studios")?.optJSONArray("nodes")?.optJSONObject(0)?.optString("name")
                            val trailerId = mediaObj.optJSONObject("trailer")?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
                            val banner = mediaObj.optString("bannerImage").takeIf { it.isNotBlank() && it != "null" }

                            // Characters / Cast
                            val castList = mutableListOf<CastMember>()
                            val charEdges = mediaObj.optJSONObject("characters")?.optJSONArray("edges")
                            if (charEdges != null) {
                                for (c in 0 until charEdges.length()) {
                                    val edge = charEdges.getJSONObject(c)
                                    val charName = edge.optJSONObject("node")?.optJSONObject("name")?.optString("full") ?: ""
                                    val role = edge.optString("role", "Main")
                                    val img = edge.optJSONObject("node")?.optJSONObject("image")?.optString("medium")
                                    if (charName.isNotBlank()) {
                                        castList.add(CastMember(name = charName, role = role, avatarUrl = img))
                                    }
                                }
                            }

                            // Reviews
                            val reviewsList = mutableListOf<MediaReviewItem>()
                            val reviewNodes = mediaObj.optJSONObject("reviews")?.optJSONArray("nodes")
                            if (reviewNodes != null) {
                                for (rv in 0 until reviewNodes.length()) {
                                    val rNode = reviewNodes.getJSONObject(rv)
                                    val rId = rNode.optInt("id", 0).toString()
                                    val userObj = rNode.optJSONObject("user")
                                    val author = userObj?.optString("name", "AniList User") ?: "AniList User"
                                    val avatar = userObj?.optJSONObject("avatar")?.optString("medium")
                                    val score = rNode.optInt("score", 0).toDouble() / 10.0
                                    val summary = rNode.optString("summary", "")
                                    val rBody = rNode.optString("body", "").trim()
                                    val fullContent = if (summary.isNotBlank()) "$summary\n\n$rBody" else rBody

                                    reviewsList.add(
                                        MediaReviewItem(
                                            id = rId,
                                            author = author,
                                            authorAvatarUrl = avatar,
                                            rating = if (score > 0) score else null,
                                            content = fullContent.take(1200),
                                            source = "AniList"
                                        )
                                    )
                                }
                            }

                            // Recommendations
                            val recsList = mutableListOf<ExploreMediaItem>()
                            val recNodes = mediaObj.optJSONObject("recommendations")?.optJSONArray("nodes")
                            if (recNodes != null) {
                                for (rc in 0 until recNodes.length()) {
                                    val rMedia = recNodes.getJSONObject(rc).optJSONObject("mediaRecommendation") ?: continue
                                    val recId = rMedia.optInt("id", 0)
                                    if (recId <= 0) continue
                                    val titleObj = rMedia.optJSONObject("title")
                                    val recTitle = titleObj?.optString("english")?.takeIf { it.isNotBlank() && it != "null" }
                                        ?: titleObj?.optString("romaji") ?: "Anime #$recId"
                                    val recPoster = rMedia.optJSONObject("coverImage")?.optString("large")
                                    val recScore = rMedia.optInt("averageScore", 0).toDouble() / 10.0
                                    val recYear = rMedia.optInt("seasonYear", 0).takeIf { it > 0 }?.toString() ?: "2024"
                                    val eps = rMedia.optInt("episodes", 0).takeIf { it > 0 }

                                    recsList.add(
                                        ExploreMediaItem(
                                            id = "anime_anilist_$recId",
                                            title = recTitle,
                                            mediaType = ExploreMediaType.ANIME,
                                            source = ExploreSource.ANILIST,
                                            posterUrl = recPoster,
                                            rating = recScore,
                                            ratingSource = "AniList",
                                            releaseYear = recYear,
                                            episodesCount = eps
                                        )
                                    )
                                }
                            }

                            // Clips / Trailer
                            val clips = mutableListOf<MediaClipItem>()
                            if (!trailerId.isNullOrBlank()) {
                                clips.add(
                                    MediaClipItem(
                                        id = trailerId,
                                        name = "${item.title} - Official Trailer",
                                        type = "Trailer",
                                        site = "YouTube",
                                        key = trailerId,
                                        thumbnailUrl = "https://i.ytimg.com/vi/$trailerId/hqdefault.jpg"
                                    )
                                )
                            }

                            return@withContext item.copy(
                                runtimeText = durationText ?: item.runtimeText,
                                studio = studio ?: item.studio,
                                trailerYoutubeId = trailerId ?: item.trailerYoutubeId,
                                backdropUrl = banner ?: item.backdropUrl,
                                cast = castList.ifEmpty { item.cast },
                                reviews = reviewsList.ifEmpty { item.reviews },
                                relatedContent = recsList.ifEmpty { item.relatedContent },
                                clipsAndTrailers = clips.ifEmpty { item.clipsAndTrailers },
                                screenshots = if (!banner.isNullOrBlank()) listOf(banner) else item.screenshots
                            )
                        }
                    }
                }
            } else if (item.source == ExploreSource.JIKAN || item.id.contains("jikan")) {
                // Jikan / MyAnimeList reviews & pictures
                val malId = item.id.substringAfterLast("_").toIntOrNull()
                if (malId != null) {
                    val reviewsUrl = "https://api.jikan.moe/v4/anime/$malId/reviews"
                    val reviewsReq = Request.Builder().url(reviewsUrl).header("User-Agent", "Mozilla/5.0").build()
                    val rResp = client.newCall(reviewsReq).execute()
                    val rBody = rResp.body?.string()
                    val reviewsList = mutableListOf<MediaReviewItem>()
                    if (rBody != null) {
                        val rArr = JSONObject(rBody).optJSONArray("data")
                        if (rArr != null) {
                            for (rv in 0 until minOf(rArr.length(), 6)) {
                                val rvObj = rArr.getJSONObject(rv)
                                val userObj = rvObj.optJSONObject("user")
                                val author = userObj?.optString("username", "MAL Reviewer") ?: "MAL Reviewer"
                                val avatar = userObj?.optJSONObject("images")?.optJSONObject("jpg")?.optString("image_url")
                                val score = rvObj.optDouble("score", 0.0)
                                val reviewText = rvObj.optString("review", "").trim()

                                if (reviewText.isNotBlank()) {
                                    reviewsList.add(
                                        MediaReviewItem(
                                            id = "mal_rv_$rv",
                                            author = author,
                                            authorAvatarUrl = avatar,
                                            rating = if (score > 0) score else null,
                                            content = reviewText.take(1200),
                                            source = "MyAnimeList"
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // Screenshots / Pictures from Jikan
                    val picsUrl = "https://api.jikan.moe/v4/anime/$malId/pictures"
                    val picsReq = Request.Builder().url(picsUrl).header("User-Agent", "Mozilla/5.0").build()
                    val pResp = client.newCall(picsReq).execute()
                    val pBody = pResp.body?.string()
                    val screenshots = mutableListOf<String>()
                    if (pBody != null) {
                        val pArr = JSONObject(pBody).optJSONArray("data")
                        if (pArr != null) {
                            for (p in 0 until minOf(pArr.length(), 8)) {
                                val pObj = pArr.getJSONObject(p)
                                val jpgObj = pObj.optJSONObject("jpg")
                                val pUrl = jpgObj?.optString("large_image_url") ?: jpgObj?.optString("image_url")
                                if (!pUrl.isNullOrBlank()) screenshots.add(pUrl)
                            }
                        }
                    }

                    return@withContext item.copy(
                        reviews = reviewsList.ifEmpty { item.reviews },
                        screenshots = screenshots.ifEmpty { item.screenshots }
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resolving full media details", e)
        }
        item
    }

    // ==================== CURATED OFFLINE / INSTANT FALLBACKS ====================

    private fun getCuratedMovies(): List<ExploreMediaItem> {
        return listOf(
            ExploreMediaItem(
                id = "movie_1386315",
                title = "The Runner",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/uxCaBoYXsDC4A0SqTm3SISj0OwK.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/ziXF8wIBguHNCeplNthUlDTCZP8.jpg",
                rating = 8.0,
                ratingSource = "IMDb",
                releaseYear = "2026",
                releaseDateFull = "2026 September 3",
                runtimeText = "1h 50m",
                certification = "PG-13",
                director = "Jonathan Goldstein, John Francis Daley",
                writer = "John Francis Daley, Jonathan Goldstein",
                productionCompanies = listOf("Skydance Media", "Maximum Effort", "Apple Studios"),
                originCountry = "US",
                originalLanguage = "EN",
                status = "Released",
                genres = listOf("Action", "Comedy", "Adventure"),
                overview = "When a surveillance plane crashes on a remote island, a seasoned Navy investigator and an unorthodox cop must rely on each other to survive an assault from ruthless operatives who will stop at nothing to recover top-secret technology.",
                studio = "Apple Studios / Skydance",
                tmdbId = "1386315",
                imdbId = "tt1386315"
            ),
            ExploreMediaItem(
                id = "movie_1204680",
                title = "Coyote vs. Acme",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/orkLtdgMGiO9rTVMqJ1kKwrnup1.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/l9mFW9HQnAZ4r1ChZJHoOT3jaal.jpg",
                rating = 8.4,
                ratingSource = "IMDb",
                releaseYear = "2026",
                releaseDateFull = "2026 May 22",
                runtimeText = "1h 45m",
                certification = "PG",
                director = "Dave Green",
                writer = "James Gunn, Jeremy Slater",
                productionCompanies = listOf("Warner Bros. Pictures"),
                originCountry = "US",
                originalLanguage = "EN",
                status = "Completed",
                genres = listOf("Animation", "Comedy", "Family"),
                overview = "Wile E. Coyote takes the Acme Corporation to court when its defective products fail him once too often.",
                studio = "Warner Bros.",
                tmdbId = "1204680"
            ),
            ExploreMediaItem(
                id = "movie_860508",
                title = "The Whisper Man",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/6UqflU8Qqkz7Dq4swJPqs0ZJjY4.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/xSJJQeAp9GBFmiKusysTRG6jQjt.jpg",
                rating = 6.6,
                ratingSource = "IMDb",
                releaseYear = "2026",
                runtimeText = "1h 48m",
                certification = "R",
                director = "Anthony Russo, Joe Russo",
                genres = listOf("Thriller", "Crime", "Mystery"),
                overview = "A detective investigates chilling disappearances linked to an infamous serial killer whose whispered warnings haunt a town.",
                studio = "AGBO",
                tmdbId = "860508"
            ),
            ExploreMediaItem(
                id = "movie_1288445",
                title = "Mutiny",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/pu2VxGlpGwffOx292w18b1tv96j.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/qDa0fqDqIBCovRp975RvtGPcuN3.jpg",
                rating = 7.2,
                ratingSource = "IMDb",
                releaseYear = "2026",
                runtimeText = "1h 55m",
                certification = "PG-13",
                genres = listOf("Action", "Thriller"),
                overview = "After his billionaire industrialist boss is murdered in front of him, an undercover agent is framed for the crime.",
                director = "Jean-François Richet",
                studio = "Lionsgate",
                tmdbId = "1288445"
            ),
            ExploreMediaItem(
                id = "movie_1480574",
                title = "Just Play Dead",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/glALx6QaIgw1u4joXsnfHTjWi6D.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/tieojVpH6eW44JQOQEWnf8t4khG.jpg",
                rating = 7.1,
                ratingSource = "IMDb",
                releaseYear = "2026",
                runtimeText = "1h 40m",
                certification = "PG-13",
                genres = listOf("Drama", "Mystery"),
                overview = "A suspenseful psychological journey into the heart of an enigmatic thriller.",
                tmdbId = "1480574"
            ),
            ExploreMediaItem(
                id = "movie_1423191",
                title = "Resident Evil",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/qku2uWSoJ9amQV5MWo1Eek29iji.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/ddfXMkaPViSrg0P5aoYGFMc58x2.jpg",
                rating = 6.9,
                ratingSource = "IMDb",
                releaseYear = "2026",
                genres = listOf("Action", "Horror", "Sci-Fi"),
                overview = "Survivors navigate a zombie-infested city in search of a cure and a way out.",
                studio = "Sony Pictures",
                tmdbId = "1423191"
            ),
            ExploreMediaItem(
                id = "movie_969681",
                title = "Spider-Man: Brand New Day",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/bjiS5ipwxb9JFy3XRRN4OAilSeX.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/qeQJx07rK2xm8SD2sJxFKhE7gs0.jpg",
                rating = 8.5,
                ratingSource = "IMDb",
                releaseYear = "2026",
                genres = listOf("Action", "Adventure", "Sci-Fi"),
                overview = "Peter Parker balances his college life while confronting new threats sweeping across New York City.",
                studio = "Marvel Studios",
                tmdbId = "969681"
            ),
            ExploreMediaItem(
                id = "movie_693134",
                title = "Dune: Part Two",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/1pdfLvkbY9ohJlCjQH2CZjjYVvJ.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/xOMo8BRK7PfcJv9JCnx7s520QIq.jpg",
                rating = 8.6,
                ratingSource = "IMDb",
                releaseYear = "2024",
                genres = listOf("Sci-Fi", "Adventure", "Action"),
                overview = "Paul Atreides unites with Chani and the Fremen while seeking revenge against the conspirators who destroyed his family.",
                studio = "Warner Bros. Pictures",
                tmdbId = "693134",
                imdbId = "tt15239678"
            ),
            ExploreMediaItem(
                id = "movie_872585",
                title = "Oppenheimer",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/8Gxv8gSFCU0XGDykEGv7zR1n2ua.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/rLb2cwF3Pazuxaj0sRXQ037tGI1.jpg",
                rating = 8.9,
                ratingSource = "IMDb",
                releaseYear = "2023",
                genres = listOf("Drama", "History", "Biography"),
                overview = "The story of J. Robert Oppenheimer’s role in the development of the atomic bomb during World War II.",
                studio = "Universal Pictures",
                tmdbId = "872585",
                imdbId = "tt15398776"
            ),
            ExploreMediaItem(
                id = "movie_533535",
                title = "Deadpool & Wolverine",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/8cdWjvZQUExUUTzyp4t6EDMubfO.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/yDHYTfA3R0jFYba16jBB1ef8oIt.jpg",
                rating = 8.0,
                ratingSource = "TMDB",
                releaseYear = "2024",
                genres = listOf("Action", "Comedy", "Sci-Fi"),
                overview = "A listless Wade Wilson toils away in civilian life until a global threat pushes him into teaming up with Wolverine.",
                studio = "Marvel Studios",
                tmdbId = "533535",
                imdbId = "tt6263850"
            ),
            ExploreMediaItem(
                id = "movie_157336",
                title = "Interstellar",
                mediaType = ExploreMediaType.MOVIE,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/gEU2QniE6E77NI6lCU6MxlNBvIx.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/xJHokMbljvjADYdit5fK5VQsXEG.jpg",
                rating = 8.7,
                ratingSource = "IMDb",
                releaseYear = "2014",
                genres = listOf("Adventure", "Drama", "Sci-Fi"),
                overview = "A team of explorers travel through a wormhole in space in an attempt to ensure humanity's survival.",
                studio = "Paramount Pictures",
                tmdbId = "157336",
                imdbId = "tt0816692"
            )
        )
    }

    private fun getCuratedTv(): List<ExploreMediaItem> {
        return listOf(
            ExploreMediaItem(
                id = "tv_125988",
                title = "Silo",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/gMYZZvnkVNTqSVnVCphWbPXwWwb.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/uTWhbLc7Bj4qNSdW3ZvZKL8cOHv.jpg",
                rating = 8.2,
                ratingSource = "IMDb",
                releaseYear = "2023",
                genres = listOf("Sci-Fi", "Drama", "Mystery"),
                overview = "In a ruined and toxic future, thousands live in a giant silo deep underground governed by strict regulations.",
                studio = "AMC Studios",
                episodesCount = 30,
                tmdbId = "125988",
                imdbId = "tt14688458"
            ),
            ExploreMediaItem(
                id = "tv_95350",
                title = "Lanterns",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/gpC7h43xPMEV3goYMQShfJbTtLq.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/wJjnJbVUwPz0GADAgpFt9nWtzUu.jpg",
                rating = 8.3,
                ratingSource = "IMDb",
                releaseYear = "2026",
                genres = listOf("Sci-Fi", "Action", "Mystery"),
                overview = "Intergalactic cops John Stewart and Hal Jordan investigate a dark mystery on Earth.",
                studio = "DC Studios",
                episodesCount = 8,
                tmdbId = "95350"
            ),
            ExploreMediaItem(
                id = "tv_236235",
                title = "The Gentlemen",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/tw3tzfXaSpmUZIB8ZNqNEGzMBCy.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/yG1wltFmkX5c5ocACKfpX0tp3SY.jpg",
                rating = 8.1,
                ratingSource = "IMDb",
                releaseYear = "2024",
                runtimeText = "50m / ep",
                certification = "TV-MA",
                director = "Guy Ritchie",
                genres = listOf("Action", "Comedy", "Crime"),
                overview = "When aristocratic Eddie inherits the family estate, he discovers that it's home to an enormous weed empire.",
                studio = "Netflix",
                episodesCount = 16,
                tmdbId = "236235"
            ),
            ExploreMediaItem(
                id = "tv_108978",
                title = "Reacher",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/f1VCQIG2iCyOookdgOzwtUpwWC0.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/pF0qkRsrHkdYadPWY9AMeFZfcwk.jpg",
                rating = 8.1,
                ratingSource = "IMDb",
                releaseYear = "2022",
                genres = listOf("Action", "Crime", "Drama"),
                overview = "Jack Reacher, a veteran military police investigator, enters civilian life travelling from town to town.",
                studio = "Amazon Studios",
                episodesCount = 32,
                tmdbId = "108978",
                imdbId = "tt9288030"
            ),
            ExploreMediaItem(
                id = "tv_113962",
                title = "Lioness",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/rzpHPSEgPTpRs8EHbygwsOw7jC0.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/4NBYDOnEjAzyuP7CMkD5s7fs44K.jpg",
                rating = 7.9,
                ratingSource = "IMDb",
                releaseYear = "2023",
                genres = listOf("Action", "Drama", "Thriller"),
                overview = "Joe attempts to balance her personal and professional life as the tip of the CIA's spear in the war on terror.",
                studio = "Paramount+",
                episodesCount = 16,
                tmdbId = "113962"
            ),
            ExploreMediaItem(
                id = "tv_30984",
                title = "Bleach",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/2EewmxXe72ogD0EaWM8gqa0ccIw.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/o0NsbcIvsllg6CJX0FBFY8wWbsn.jpg",
                rating = 8.4,
                ratingSource = "TMDB",
                releaseYear = "2004",
                genres = listOf("Animation", "Action", "Adventure"),
                overview = "High school student Ichigo Kurosaki gains the powers of a Soul Reaper and defends humanity from evil spirits.",
                studio = "Pierrot",
                episodesCount = 366,
                tmdbId = "30984"
            ),
            ExploreMediaItem(
                id = "tv_37854",
                title = "One Piece",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/dB4EDhre2dsC2kxYDavyKWqLQwi.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/2rmK7mnchw9Xr3XdiTFSxTTLXqv.jpg",
                rating = 8.8,
                ratingSource = "IMDb",
                releaseYear = "1999",
                genres = listOf("Animation", "Action", "Adventure"),
                overview = "Monkey D. Luffy sets sail with his crew to find the legendary treasure One Piece and become the Pirate King.",
                studio = "Toei Animation",
                episodesCount = 1100,
                tmdbId = "37854"
            ),
            ExploreMediaItem(
                id = "tv_1399",
                title = "Game of Thrones",
                mediaType = ExploreMediaType.TV,
                source = ExploreSource.TMDB,
                posterUrl = "https://image.tmdb.org/t/p/w185/1XS1oqL89opfnbLl8WnZY1O1uJx.jpg",
                backdropUrl = "https://image.tmdb.org/t/p/w780/2OMB0ynKlyIenMJWI2Dy9IWT4c.jpg",
                rating = 9.2,
                ratingSource = "IMDb",
                releaseYear = "2011",
                genres = listOf("Sci-Fi & Fantasy", "Drama", "Action"),
                overview = "Nine noble families fight for control over the lands of Westeros.",
                studio = "HBO Max",
                episodesCount = 73,
                tmdbId = "1399",
                imdbId = "tt0944947"
            )
        )
    }

    fun fetchTmdbGenreMovies(genreId: Int, categoryName: String): List<ExploreMediaItem> {
        val cacheKey = "tmdb_genre_$genreId"
        cache[cacheKey]?.let { return it }

        val url = "https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY&with_genres=$genreId&sort_by=popularity.desc&vote_count.gte=100"
        val list = parseTmdbList(url, ExploreMediaType.MOVIE)
        if (list.isNotEmpty()) cache[cacheKey] = list
        return list
    }

    fun getCuratedTrendingMovies(): List<ExploreMediaItem> = getCuratedMovies()
    fun getCuratedTrendingTv(): List<ExploreMediaItem> = getCuratedTv()
    fun getCuratedTopRated(): List<ExploreMediaItem> = getCuratedMovies()

    fun getCuratedTrendingAnime(): List<ExploreMediaItem> = listOf(
        ExploreMediaItem(
            id = "anime_45857",
            title = "REBORN!",
            originalTitle = "Katekyo Hitman Reborn!",
            mediaType = ExploreMediaType.ANIME,
            source = ExploreSource.TMDB,
            posterUrl = "https://image.tmdb.org/t/p/w185/ewYjHmmyxIaM3heRO0eZaOA6xo2.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w780/3wztM15Bq7TX3Kc8IzApqsOQQjK.jpg",
            rating = 8.2,
            ratingSource = "TMDB",
            releaseYear = "2006",
            genres = listOf("Animation", "Action", "Comedy"),
            overview = "Tsunayoshi Sawada is a loser at everything until baby hitman Reborn arrives to train him to become the next Vongola family boss.",
            episodesCount = 203,
            studio = "Artland",
            tmdbId = "45857"
        ),
        ExploreMediaItem(
            id = "anime_65733",
            title = "Doraemon",
            originalTitle = "Doraemon",
            mediaType = ExploreMediaType.ANIME,
            source = ExploreSource.TMDB,
            posterUrl = "https://image.tmdb.org/t/p/w185/9ZN1P32SHviL3SV51qLivxycvcx.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w780/c2oiRa7V3bQzof4wVGzLXtWJ5QU.jpg",
            rating = 8.1,
            ratingSource = "TMDB",
            releaseYear = "2005",
            genres = listOf("Animation", "Comedy", "Kids"),
            overview = "The adventures of a robotic cat from the 22nd century and his kindhearted but clumsy young friend Nobita.",
            episodesCount = 1000,
            studio = "Shin-Ei Animation",
            tmdbId = "65733"
        ),
        ExploreMediaItem(
            id = "anime_94664",
            title = "Mushoku Tensei: Jobless Reincarnation",
            originalTitle = "Mushoku Tensei: Isekai Ittara Honki Dasu",
            mediaType = ExploreMediaType.ANIME,
            source = ExploreSource.TMDB,
            posterUrl = "https://image.tmdb.org/t/p/w185/gLKOYIMyKlUHW0SVdskhgf9C0yy.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w780/j9fRIimor0AMFJR9kjZubXcABzZ.jpg",
            rating = 8.5,
            ratingSource = "TMDB",
            releaseYear = "2021",
            genres = listOf("Animation", "Action", "Adventure", "Fantasy"),
            overview = "A 34-year-old shut-in dies and is reincarnated into a fantasy realm as Rudeus Greyrat, resolved to live life to the fullest.",
            episodesCount = 48,
            studio = "Studio Bind",
            tmdbId = "94664"
        ),
        ExploreMediaItem(
            id = "anime_30984",
            title = "Bleach: Thousand-Year Blood War",
            originalTitle = "Bleach: Sennen Kessen-hen",
            mediaType = ExploreMediaType.ANIME,
            source = ExploreSource.TMDB,
            posterUrl = "https://image.tmdb.org/t/p/w185/2EewmxXe72ogD0EaWM8gqa0ccIw.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w780/o0NsbcIvsllg6CJX0FBFY8wWbsn.jpg",
            rating = 8.8,
            ratingSource = "TMDB",
            releaseYear = "2022",
            genres = listOf("Animation", "Action", "Adventure"),
            overview = "The peace is suddenly broken when warning sirens blare through the Soul Society as an ancient Quincy army invades.",
            episodesCount = 26,
            studio = "Pierrot",
            tmdbId = "30984"
        ),
        ExploreMediaItem(
            id = "anime_30983",
            title = "Detective Conan",
            originalTitle = "Meitantei Conan",
            mediaType = ExploreMediaType.ANIME,
            source = ExploreSource.TMDB,
            posterUrl = "https://image.tmdb.org/t/p/w185/rRIEFvHRy01OYzmXQBbGeW0Qilc.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w780/z67lpMtm8YGykJO4p89meuNMvj8.jpg",
            rating = 8.3,
            ratingSource = "TMDB",
            releaseYear = "1996",
            genres = listOf("Animation", "Mystery", "Crime"),
            overview = "The cases of a brilliant high school detective transformed into an elementary school child by a mysterious poison.",
            episodesCount = 1100,
            studio = "TMS Entertainment",
            tmdbId = "30983"
        ),
        ExploreMediaItem(
            id = "anime_890",
            title = "Neon Genesis Evangelion",
            originalTitle = "Shinseiki Evangelion",
            mediaType = ExploreMediaType.ANIME,
            source = ExploreSource.TMDB,
            posterUrl = "https://image.tmdb.org/t/p/w185/y2ah9t0navXyIvoHg1uIbIHO3tt.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w780/2NNKYsWXoO9w8fMctWX7utqyh95.jpg",
            rating = 8.5,
            ratingSource = "TMDB",
            releaseYear = "1995",
            genres = listOf("Animation", "Sci-Fi", "Drama"),
            overview = "Teenagers pilot giant bio-machines to protect humanity from mysterious monstrous beings known as Angels.",
            episodesCount = 26,
            studio = "Gainax",
            tmdbId = "890"
        )
    )

    private fun getCuratedAnime(): List<ExploreMediaItem> = getCuratedTrendingAnime()
}
