package com.orcagold.provider.streamingintegrale
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.sites.SiteRegistry
import com.orcagold.core.data.sites.fluneo.StreamingIntegraleSite
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource
import com.orcagold.core.shim.AppContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
/**
 * ★ موفر كلاودستريم لمصدر «44 · ستريمينغ إنتغرال» من نواة OrcaGold — جسر كامل:
 * الصفحة الرئيسية من تبويبات المصدر الأصلية · البحث · التفاصيل بحلقاتها ·
 * السيرفرات مع الحل النهائي (ResolvedLink) بمروّجات OkHttp الأصلية.
 */
class StreamingintegraleProvider : MainAPI() {
    private val module: SiteModule = StreamingIntegraleSite
    override var mainUrl = "https://streaming-integrale.com"
    override var name = "ستريمينغ إنتغرال"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)
    override var sequentialMainPage = true
    override val mainPage = mainPageOf(
        *module.browseTabs.map { it.id to it.label }.toTypedArray()
    )
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = withContext(Dispatchers.IO) {
            runCatching { SiteRegistry.listSafe(module, request.name, page) }
                .getOrElse { emptyList() }
        }
        return newHomePageResponse(request.name, items.map { it.toSearch() }, false)
    }
    override suspend fun search(query: String): List<SearchResponse> =
        withContext(Dispatchers.IO) {
            runCatching { SiteRegistry.searchSafe(module, query, 1) }
                .getOrElse { emptyList() }
        }.map { it.toSearch() }
    override suspend fun load(url: String): LoadResponse {
        val item = decodeItem(url)
        val info = withContext(Dispatchers.IO) {
            runCatching { module.detail(item) }.getOrNull()
        } ?: throw ErrorLoadingException("تعذر تحميل التفاصيل من المصدر")
        // حلقات المسلسل
        if (info.isSeries) {
            val episodes = info.episodes.map { ep ->
                newEpisode(encodeEp(item, ep.url)) {
                    this.name = ep.label
                    this.season = ep.season
                    this.episode = ep.number
                    this.posterUrl = info.posterUrl ?: item.posterUrl
                }
            }
            return newTvSeriesLoadResponse(item.title, url, TvType.TvSeries, episodes) {
                this.posterUrl = info.posterUrl ?: item.posterUrl
                this.plot = info.plotAr ?: info.plot
            }
        }
        // فيلم
        return newMovieLoadResponse(item.title, url, TvType.Movie, encodeSrc(item)) {
            this.posterUrl = info.posterUrl ?: item.posterUrl
            this.plot = info.plotAr ?: info.plot
        }
    }
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val (itemUrl, srcIdx) = decodePayload(data)
        val item = decodeItem(itemUrl)
        val info = withContext(Dispatchers.IO) {
            runCatching { module.detail(item) }.getOrNull()
        } ?: return false
        val sources: List<VideoSource> = if (info.sources.isNotEmpty()) info.sources else {
            withContext(Dispatchers.IO) {
                runCatching { info.sourcesLoader?.invoke { } }.getOrNull()
            } ?: emptyList()
        }
        var served = 0
        sources.forEach { src ->
            if (srcIdx >= 0 && srcIdx != -1) {
                // فيلم: حلقة واحدة محددة بالفهرس
            }
            val resolved: ResolvedLink = withContext(Dispatchers.IO) {
                runCatching { module.resolve(src) }.getOrNull()
            } ?: return@forEach
            resolved.subtitles.forEach { sub ->
                subtitleCallback(
                    SubtitleFile(sub.language, sub.url)
                )
            }
            callback(
                ExtractorLink(
                    this.name, src.label, resolved.url,
                    resolved.headers["Referer"] ?: "",
                    qualityOf(src.quality),
                    resolved.headers, null,
                    if (resolved.url.contains(".m3u8"))
                        com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
                    else com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                )
            )
            served++
        }
        return served > 0
    }
    private fun qualityOf(q: String?): Int {
        val m = Regex("(\\d{3})[pP]?").find(q ?: "")?.groupValues?.get(1)
        return when (m?.toIntOrNull()) {
            2160 -> Qualities.P2160.value
            1080 -> Qualities.P1080.value
            720 -> Qualities.P720.value
            480 -> Qualities.P480.value
            360 -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }
    // ---------- ترميز/فك عناصر الحمولة ----------
    private fun encodeItem(item: CatalogItem): String =
        java.util.Base64.getUrlEncoder().encodeToString(
            jsonOf(item).toByteArray(Charsets.UTF_8)
        )
    private fun decodeItem(s: String): CatalogItem =
        itemOf(String(java.util.Base64.getUrlDecoder().decode(s), Charsets.UTF_8))
    private fun encodeEp(item: CatalogItem, epUrl: String): String =
        "ep|" + encodeItem(item) + "|" + java.util.Base64.getUrlEncoder()
            .encodeToString(epUrl.toByteArray(Charsets.UTF_8))
    private fun encodeSrc(item: CatalogItem): String = "src|" + encodeItem(item)
    private fun decodePayload(s: String): Pair<String, Int> {
        if (s.startsWith("ep|")) {
            val parts = s.split("|", limit = 3)
            val epUrl = String(java.util.Base64.getUrlDecoder()
                .decode(parts[2]), Charsets.UTF_8)
            return "ep|" + parts[1] + "|" + epUrl to -1
        }
        if (s.startsWith("src|")) return parts1(s) to -1
        return s to -1
    }
    private fun parts1(s: String): String = s.split("|", limit = 3)[1]
    private fun CatalogItem.toSearch(): SearchResponse {
        val isSeries = type == ItemType.SERIES || type == ItemType.EPISODE
        return newMovieSearchResponse(
            title, encodeItem(this),
            if (isSeries) TvType.TvSeries else TvType.Movie
        ) {
            this.posterUrl = posterUrl
        }
    }
}
// ---------- JSON بسيط عبر org.json (متوفر في كلاودستريم وأندرويد) ----------
private fun jsonOf(item: CatalogItem): String {
    val o = org.json.JSONObject()
        .put("siteId", item.siteId)
        .put("title", item.title)
        .put("url", item.url)
        .put("posterUrl", item.posterUrl ?: org.json.JSONObject.NULL)
        .put("type", item.type.name)
        .put("note", item.note ?: org.json.JSONObject.NULL)
        .put("originalTitle", item.originalTitle ?: org.json.JSONObject.NULL)
    return o.toString()
}
private fun itemOf(s: String): CatalogItem {
    val o = org.json.JSONObject(s)
    return CatalogItem(
        siteId = o.optString("siteId"),
        title = o.optString("title"),
        url = o.optString("url"),
        posterUrl = o.optString("posterUrl").takeIf { it.isNotEmpty() && it != "null" },
        type = try { ItemType.valueOf(o.optString("type")) } catch (e: Exception) { ItemType.MOVIE },
        note = o.optString("note").takeIf { it.isNotEmpty() && it != "null" },
        originalTitle = o.optString("originalTitle").takeIf { it.isNotEmpty() && it != "null" }
    )
}