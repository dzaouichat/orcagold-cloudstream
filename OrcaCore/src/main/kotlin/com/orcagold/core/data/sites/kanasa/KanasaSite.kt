package com.orcagold.core.data.sites.kanasa

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ★★★ V1.0.109 — طلب المستخدم 2026-11-26: «ضف هذا المصدر كاملاً
 *   https://kanasastream.online/ ولا تخلط بينه وبين موقع آخر ولا مصدر
 *   آخر ولا سيرفرات أخرى. أريده أن يشغل كل الأعمال الموجودة فيه.
 *   اجلب كل الأقسام الموجودة في هذا الموقع كما هي» — كناسة ستريم (58):
 *   فهرس TMDb كامل (أفلام/مسلسلات/أنمي/عربي/آسيوي/هندي/تركي) بواجهة
 *   JSON نظيفة مقيسة حياً 2026-11-26 من الرمل — عائلة مستقلة بذاتها:
 *
 *  · القوائم:   صفحات HTML عادية /movies /tv /anime /arabic /asian
 *    /hindi /turkish /trending — البطاقات <a href="/m/{id}" title="…">
 *    مع بوستر image.tmdb.org — الترقيم ?page=N (مقيس: popular p3 يغير
 *    المحتوى فعلاً) وصفحات الشعبية /movies/popular?page=N إلخ.
 *  · المواسم:   /tv/{id}?season=N أو fragment /tv/{id}/season/N?fragment=1
 *    → حلقات <a href="/tv/{id}/s/N/e/M">.
 *  · السيرفرات: GET /api/catalog/sources?kind=movie&id=X[&season=S&episode=E]
 *    → candidates[] {cid, ref, hoster, section, check, qualities[]} — أول
 *    رد قد يكون state=partial/refreshing (فحص المضيفين جارٍ) فيُستقصى
 *    حتى state=ok (مقيس: فترة الانتظار ~12-20ث ثم check=ok لكل حي).
 *  · الحل:      GET /api/resolve_one?ref={ref} → {stream_url مباشر mp4/hls,
 *    referer, kind, qualities[]} — والبث يُشترط فيه Referer المضيف
 *    (مقيس: بلا referer 403، معه 206) + UA موبايل أندرويد (هوية WebView).
 *  · البحث:     /search?q=…&page=N بنفس بطاقات القوائم.
 *
 * عزلة صارمة بطلب المستخدم: هذا المصدر لا يستدعي EmbedResolver ولا أي
 * مستخرج مشترك ولا سيرفرات مواقع أخرى — كل سيرفراته من كتالوج الموقع
 * نفسه حصراً، وحلّه إلى البث يتم عبر واجهته هو.
 */
object KanasaSite : SiteModule {

    override val id = "kanasa"
    override val title = "58 · كناسة ستريم"
    override val tagline = "أفلام ومسلسلات وأنمي — ترجمة عربية"
    override val accentColor = 0xFF00B3A4

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + rules.domain.ifBlank { "kanasastream.online" }
    private fun home() = base() + "/"

    // ═══════════════════════════════════════════════════════════
    // الأقسام — كما في الموقع تماماً (طلب المستخدم: «كما هي»)
    // ═══════════════════════════════════════════════════════════

    override val browseTabs = listOf(
        BrowseTab("trending", "الأكثر رواجاً"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("movies_popular", "أفلام شعبية"),
        BrowseTab("movies_top", "أفلام أعلى تقييماً"),
        BrowseTab("movies_now", "أفلام قيد العرض"),
        BrowseTab("tv", "مسلسلات"),
        BrowseTab("tv_popular", "مسلسلات شعبية"),
        BrowseTab("tv_top", "مسلسلات أعلى تقييماً"),
        BrowseTab("tv_airing", "مسلسلات تُعرض الآن"),
        BrowseTab("anime", "أنمي"),
        BrowseTab("anime_popular", "أنمي شعبية"),
        BrowseTab("anime_season", "أنمي الموسم"),
        BrowseTab("arabic", "عربي"),
        BrowseTab("asian", "آسيوي"),
        BrowseTab("asian_popular", "آسيوي شعبية"),
        BrowseTab("hindi", "هندي"),
        BrowseTab("hindi_latest", "هندي — آخر الإضافات"),
        BrowseTab("turkish", "تركي"),
    )

    /** مسار قسمٍ كما في شريط الموقع — الترتيب نفسه في الشريط */
    private fun pathOf(tabId: String): String = when (tabId) {
        "trending" -> "/trending"
        "movies" -> "/movies"
        "movies_popular" -> "/movies/popular"
        "movies_top" -> "/movies/top-rated"
        "movies_now" -> "/movies/now-playing"
        "tv" -> "/tv"
        "tv_popular" -> "/tv/popular"
        "tv_top" -> "/tv/top-rated"
        "tv_airing" -> "/tv/airing"
        "anime" -> "/anime"
        "anime_popular" -> "/anime/popular"
        "anime_season" -> "/anime/season-popular"
        "arabic" -> "/arabic"
        "asian" -> "/asian"
        "asian_popular" -> "/asian/popular"
        "hindi" -> "/hindi"
        "hindi_latest" -> "/hindi/latest"
        "turkish" -> "/turkish"
        else -> "/movies"
    }

    // ═══════════════════════════════════════════════════════════
    // التحليل: بطاقات القوائم والبحث من HTML
    // ═══════════════════════════════════════════════════════════

    /** بطاقة عمل من <a href="/m/{id}" title="…"> مع البوستر والسنة */
    private fun parseCards(html: String, out: ArrayList<CatalogItem>, seen: MutableSet<String>) {
        // كل بطاقة: <a href="/m/1726" title="Iron Man"> … img src="…w342…"
        // badge year / kind tag — نمط واحد مقيس في كل الأقسام والبحث
        val cardRe = Regex(
            """<a\s+href="(/(?:m|tv)/\d+)"[^>]*title="([^"]*)"[^>]*>(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL
        )
        for (m in cardRe.findAll(html)) {
            val href = m.groupValues[1]
            if (!seen.add(href)) continue
            val title = m.groupValues[2].trim()
            if (title.isEmpty()) continue
            val inner = m.groupValues[3]
            val poster = Regex("""<img[^>]*src="(https?://[^"]+)"""")
                .find(inner)?.groupValues?.get(1)
                ?.replace("/w92/", "/w342/")
                ?.replace("/w300/", "/w342/")
                ?.replace("/w185/", "/w342/")
            val year = Regex("""badge year">(\d{4})<""").find(inner)?.groupValues?.get(1)
            val isMovie = href.startsWith("/m/")
            out.add(
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = home().removeSuffix("/") + href,
                    posterUrl = poster?.takeIf { it.startsWith("http") },
                    type = if (isMovie) ItemType.MOVIE else ItemType.SERIES,
                    note = year
                )
            )
        }
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        val url = base() + pathOf(tabId) + if (page > 1) "?page=$page" else ""
        val r = withContext(Dispatchers.IO) { Http.fetch(url, home()) }
        if (!r.isOk) throw IllegalStateException("قسم $title لم يرد (HTTP ${r.code})")
        val out = ArrayList<CatalogItem>()
        parseCards(r.body, out, HashSet())
        return out
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        val q = query.trim()
        if (q.isEmpty() || page < 1) return emptyList()
        val url = base() + "/search?q=" + URLEncoder.encode(q, "UTF-8") +
            if (page > 1) "&page=$page" else ""
        val r = withContext(Dispatchers.IO) { Http.fetch(url, home()) }
        if (!r.isOk) throw IllegalStateException("بحث $title لم يرد (HTTP ${r.code})")
        val out = ArrayList<CatalogItem>()
        parseCards(r.body, out, HashSet())
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // حلقة مسلسل: /tv/{id}/s/{s}/e/{e} → السيرفرات مباشرة
        val epMatch = Regex("""/tv/(\d+)/s/(\d+)/e/(\d+)$""").find(item.url)
        if (epMatch != null) {
            val (tid, s, e) = epMatch.destructured
            return episodeDetail(item, tid, s, e)
        }

        val r = withContext(Dispatchers.IO) { Http.fetch(item.url, home()) }
        if (!r.isOk) throw IllegalStateException("صفحة العمل لم ترد (HTTP ${r.code})")
        val html = r.body
        val title = Regex("""<h1[^>]*>([^<]+)</h1>""").find(html)?.groupValues?.get(1)?.trim()
            ?: item.title
        val plot = Regex("""<p[^>]*overview[^>]*>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)
            ?.let { clean(it) }?.takeIf { it.length > 10 }
        val poster = Regex("""<img[^>]*src="(https?://image\.tmdb\.org/t/p/[^"]+)"""")
            .find(html)?.groupValues?.get(1)
            ?.replace("/w300/", "/w500/")

        // فيلم: سيرفراته من كتالوج الموقع
        val movieMatch = Regex("""/m/(\d+)$""").find(item.url)
        if (movieMatch != null) {
            val sources = catalogSources(kind = "movie", id = movieMatch.groupValues[1])
            return DetailInfo(
                item = item.copy(title = title),
                plot = plot,
                posterUrl = poster ?: item.posterUrl,
                sources = sources,
                isSeries = false
            )
        }

        // مسلسل/أنمي: الحلقات من كل المواسم (صفحات fragment خفيفة مقيسة)
        val tvMatch = Regex("""/tv/(\d+)$""").find(item.url)
            ?: throw IllegalStateException("رابط عمل غير معروف في $title")
        val tid = tvMatch.groupValues[1]
        val seasons = Regex("""\?season=(\d+)""").findAll(html)
            .map { it.groupValues[1].toInt() }.toSortedSet()
        // الموسم الظاهر في الصفحة نفسها (بلا ؟season) له حلقات دائماً —
        // أضفه إن لم تُذكر المواسم أصلاً (مسلسل بموسم واحد)
        val currentSeason = seasons.firstOrNull() ?: 1

        val episodes = ArrayList<EpisodeRef>()
        for (sNum in seasons.ifEmpty { sortedSetOf(currentSeason) }) {
            val sUrl = if (sNum == currentSeason && seasons.isEmpty()) item.url
            else base() + "/tv/$tid/season/$sNum?fragment=1"
            val sr = withContext(Dispatchers.IO) { Http.fetch(sUrl, home()) }
            if (!sr.isOk) continue
            val epRe = Regex("""href="/tv/$tid/s/$sNum/e/(\d+)"""")
            val nums = epRe.findAll(sr.body).map { it.groupValues[1].toInt() }.toSortedSet()
            for (eNum in nums) {
                episodes.add(
                    EpisodeRef(
                        number = eNum,
                        label = "الحلقة $eNum",
                        url = base() + "/tv/$tid/s/$sNum/e/$eNum",
                        season = sNum
                    )
                )
            }
        }
        if (episodes.isEmpty()) {
            throw IllegalStateException("المسلسل بلا حلقات ظاهرة في $title")
        }
        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster ?: item.posterUrl,
            episodes = episodes,
            sources = emptyList(),
            isSeries = true
        )
    }

    /** تفاصيل حلقة: السيرفرات من كتالوج الموقع للموسم/الحلقة المعطاة */
    private suspend fun episodeDetail(item: CatalogItem, tid: String, s: String, e: String): DetailInfo {
        val sources = catalogSources(kind = "tv", id = tid, season = s, episode = e)
        return DetailInfo(
            item = item,
            plot = null,
            posterUrl = item.posterUrl,
            sources = sources,
            isSeries = true
        )
    }

    // ═══════════════════════════════════════════════════════════
    // كتالوج سيرفرات الموقع — /api/catalog/sources مع استقصاء الفحص
    // ═══════════════════════════════════════════════════════════

    /**
     * جلب سيرفرات عمل/حلقة من واجهة الموقع. الرد الأول غالباً
     * state=partial و check=checking (الموقع يفحص المضيفين خلفياً)
     * — نستقصي حتى اكتمال الفحص (مقيس: 12-20ث) بفواصل قصيرة.
     */
    private suspend fun catalogSources(
        kind: String,
        id: String,
        season: String? = null,
        episode: String? = null
    ): List<VideoSource> {
        val api = buildString {
            append(base()).append("/api/catalog/sources?kind=").append(kind)
            append("&id=").append(id)
            if (season != null) append("&season=").append(season)
            if (episode != null) append("&episode=").append(episode)
        }
        val ref = home()
        var best: JSONArray? = null
        var attempts = 0
        while (attempts < 6) {
            val r = withContext(Dispatchers.IO) { Http.fetch(api, ref) }
            if (!r.isOk || !r.body.trimStart().startsWith("{")) {
                throw IllegalStateException("كتالوج السيرفرات لم يرد (HTTP ${r.code})")
            }
            val root = runCatching { JSONObject(r.body) }.getOrNull()
                ?: throw IllegalStateException("رد كتالوج غير مفهوم")
            val candidates = root.optJSONArray("candidates") ?: JSONArray()
            val state = root.optString("state")
            val checking = (0 until candidates.length()).any { i ->
                candidates.optJSONObject(i)?.optString("check") == "checking"
            }
            val refreshing = root.optBoolean("refreshing")
            if (candidates.length() > 0) best = candidates
            if (state == "ok" && !checking && !refreshing) break
            if (attempts < 5 && (checking || refreshing || state == "partial")) {
                // الفحص جارٍ في الموقع — انتظر ثم استقصِ (مقيس 2-4ث لكل دورة)
                kotlinx.coroutines.delay(3_000L)
            }
            attempts++
        }
        val candidates = best
            ?: throw IllegalStateException("لا سيرفرات لهذا العمل في كتالوج $title")

        val out = ArrayList<VideoSource>()
        for (i in 0 until candidates.length()) {
            val c = candidates.optJSONObject(i) ?: continue
            val refid = c.optString("ref").trim()
            if (refid.isBlank()) continue
            val hoster = c.optString("hoster").trim()
            val check = c.optString("check")
            // السيرفرات الحية فقط — الميت يفشل حله لاحقاً بلا فائدة
            if (check.isNotEmpty() && check != "ok") continue
            val section = c.optString("section").trim()
            val quality = c.optJSONArray("qualities")
                ?.let { q -> (0 until q.length()).mapNotNull { q.optInt(it, 0) }.filter { it > 0 } }
                ?.maxOrNull()?.let { "${it}p" }
            out.add(
                VideoSource(
                    // ★★★ V1.0.109 — سيرفرات هذا المصدر حصراً من كتالوجه:
                    //   عزلة صارمة بطلب المستخدم — لا سيرفرات مواقع أخرى
                    id = "$id:kanasa:$i:$refid",
                    label = if (hoster.isNotBlank()) hoster else "سيرفر ${i + 1}",
                    quality = quality,
                    url = base() + "/api/resolve_one?ref=" + refid,
                    kind = SourceKind.DIRECT,
                    note = refid,
                    priority = if (section == "arabic_subs") 0 else 1
                )
            )
        }
        if (out.isEmpty()) {
            throw IllegalStateException("كل سيرفرات هذا العمل ميتة حالياً في $title — أعد المحاولة")
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — /api/resolve_one → بث مباشر بترويسات مضيفه
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        val r = withContext(Dispatchers.IO) {
            Http.fetch(source.url, home())
        }
        if (!r.isOk || !r.body.trimStart().startsWith("{")) {
            throw IllegalStateException("حل السيرفر لم يرد (HTTP ${r.code})")
        }
        val root = runCatching { JSONObject(r.body) }.getOrNull()
            ?: throw IllegalStateException("رد حل غير مفهوم من $title")
        val stream = root.optString("stream_url").trim()
        if (!stream.startsWith("http")) {
            throw IllegalStateException("السيرفر لم يعط رابط بث — جرّب سيرفراً آخر")
        }
        val referer = root.optString("referer").trim().takeIf { it.startsWith("http") }
        val kindStr = root.optString("kind").lowercase()
        val headers = buildMap {
            // ★★★ القياس الحي: البث يُشترط فيه Referer المضيف (بلاه 403
            //   ومعه 206) + UA موبايل أندرويد — هوية WebView النظامية
            put("User-Agent", Http.androidChromeUa())
            referer?.let { put("Referer", it) }
        }
        return ResolvedLink(
            url = stream,
            headers = headers,
            mediaKind = when {
                kindStr.contains("hls") || stream.contains(".m3u8") -> MediaKind.HLS
                else -> MediaKind.MP4
            },
            ttlSeconds = 3600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** تنظيف نص HTML (كيانات شائعة + وسوم متبقية) */
    private fun clean(s: String): String = s
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&nbsp;", " ")
        .replace(Regex("""<[^>]+>"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
}
