package com.example.extractor

import android.content.Context
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Slim router covering Butterfly's exact 12 curated sources:
 * Normal (6): MoviesMod, Bilibili, Dailymotion, Archive.org, OlaMovies, Tencent
 * Adult (6): Sextb, Pornhub, xHamster, Eporner, Beeg, SpankBang
 */
object MultiSourceProvider {

    suspend fun getHome(context: Context, providerId: String, limit: Int = 40, page: Int = 1): List<VideoItem> =
        withContext(Dispatchers.IO) {
            runCatching {
                when (providerId.lowercase()) {
                    "moviesmod", "mod" -> MoviesModProvider.getHome(page, limit, context)
                    "dailymotion" -> DailymotionProvider.getHome(limit, page)
                    "bilibili" -> BilibiliProvider.getHomeVideos(page, limit)
                    "olamovies", "ola" -> OlaMoviesProvider.getHome(page, limit, context)
                    "tencent", "vqq", "qq", "wetv" -> TencentProvider.getHome(page, limit)
                    "archiveorg", "archive" -> ArchiveOrgProvider.getHome(page).take(limit)
                    "sextb" -> SextbProvider.getHome(limit, page, context)
                    "pornhub" -> PornhubProvider.getHome(limit, page)
                    "eporner" -> EpornerProvider.getHome(limit, page)
                    "xhamster" -> XHamsterProvider.getHome(limit, page)
                    "spankbang" -> SpankBangProvider.getHome(limit, page)
                    "beeg" -> BeegProvider.getHome(limit, page)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
        }

    suspend fun search(context: Context, providerId: String, query: String, limit: Int = 40, page: Int = 1): List<VideoItem> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext getHome(context, providerId, limit, page)
            runCatching {
                when (providerId.lowercase()) {
                    "moviesmod", "mod" -> MoviesModProvider.search(query, limit, page, context)
                    "dailymotion" -> DailymotionProvider.search(query, limit, page)
                    "bilibili" -> BilibiliProvider.searchBilibili(query, page, limit)
                    "olamovies", "ola" -> OlaMoviesProvider.search(query, limit, page, context)
                    "tencent", "vqq", "qq", "wetv" -> TencentProvider.search(query, limit, page)
                    "archiveorg", "archive" -> ArchiveOrgProvider.search(query, page).take(limit)
                    "sextb" -> SextbProvider.search(query, limit, page, context)
                    "pornhub" -> PornhubProvider.search(query, limit, page)
                    "eporner" -> EpornerProvider.search(query, limit, page)
                    "xhamster" -> XHamsterProvider.search(query, limit, page)
                    "spankbang" -> SpankBangProvider.search(query, limit, page)
                    "beeg" -> BeegProvider.search(query, limit)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
        }
}
