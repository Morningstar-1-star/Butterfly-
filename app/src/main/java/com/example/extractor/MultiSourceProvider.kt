package com.example.extractor

import android.content.Context
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Slim router covering Butterfly's 14 requested sources only:
 * Normal (5): Dailymotion, Bilibili, OlaMovies, Tencent Video, Archive.org
 * Adult + Hentai (9): Sextb, Pornhub, Eporner, xHamster, NoodleMagazine, SpankBang, Beeg, Rule34, Hstream
 */
object MultiSourceProvider {

    suspend fun getHome(context: Context, providerId: String, limit: Int = 24, page: Int = 1): List<VideoItem> =
        withContext(Dispatchers.IO) {
            runCatching {
                when (providerId.lowercase()) {
                    "dailymotion" -> DailymotionProvider.getHome(limit, page)
                    "bilibili" -> BilibiliProvider.getHomeVideos(page, limit)
                    "olamovies", "ola" -> OlaMoviesProvider.getHome(page, limit, context)
                    "tencent", "vqq", "qq", "wetv" -> TencentProvider.getHome(page, limit)
                    "archiveorg", "archive" -> ArchiveOrgProvider.getHome(page).take(limit)
                    "sextb" -> SextbProvider.getHome(limit, page, context)
                    "pornhub" -> PornhubProvider.getHome(limit, page)
                    "eporner" -> EpornerProvider.getHome(limit, page)
                    "xhamster" -> XHamsterProvider.getHome(limit, page)
                    "noodlemagazine", "noodlemag" -> NoodleMagazineProvider.getHome(limit, page)
                    "spankbang" -> SpankBangProvider.getHome(limit, page)
                    "beeg" -> BeegProvider.getHome(limit, page)
                    "rule34video", "rule34" -> Rule34VideoProvider.getHome(limit, page)
                    "hstream" -> HstreamProvider.getHome(limit, page)
                    "hanime1", "hanime" -> Hanime1Provider.getHome(page, limit)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
        }

    suspend fun search(context: Context, providerId: String, query: String, limit: Int = 24, page: Int = 1): List<VideoItem> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext getHome(context, providerId, limit, page)
            runCatching {
                when (providerId.lowercase()) {
                    "dailymotion" -> DailymotionProvider.search(query, limit, page)
                    "bilibili" -> BilibiliProvider.searchBilibili(query, page, limit)
                    "olamovies", "ola" -> OlaMoviesProvider.search(query, limit, page, context)
                    "tencent", "vqq", "qq", "wetv" -> TencentProvider.search(query, limit, page)
                    "archiveorg", "archive" -> ArchiveOrgProvider.search(query, page).take(limit)
                    "sextb" -> SextbProvider.search(query, limit, page, context)
                    "pornhub" -> PornhubProvider.search(query, limit, page)
                    "eporner" -> EpornerProvider.search(query, limit, page)
                    "xhamster" -> XHamsterProvider.search(query, limit, page)
                    "noodlemagazine", "noodlemag" -> NoodleMagazineProvider.search(query, limit, page)
                    "spankbang" -> SpankBangProvider.search(query, limit, page)
                    "beeg" -> BeegProvider.search(query, limit)
                    "rule34video", "rule34" -> Rule34VideoProvider.search(query, limit, page)
                    "hstream" -> HstreamProvider.search(query, limit, page)
                    "hanime1", "hanime" -> Hanime1Provider.search(query, page, limit)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
        }
}
