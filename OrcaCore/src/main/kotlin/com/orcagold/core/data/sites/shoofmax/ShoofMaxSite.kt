package com.orcagold.core.data.sites.shoofmax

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
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import org.json.JSONArray
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.51 — طلب المستخدم 2026-11-19: «ضف هذا المصدر
 *   https://shoofmax.com/» — شوف ماكس (المصدر 48): مسلسلات
 *   وأفلام عربية (مصرية/سورية/خليجية) مجاناً — قياس حي كامل
 *   لنفس اليوم قبل التنفيذ:
 *
 *   1) الكتالوج AJAX موثّق بلا أي حماية:
 *      GET /genre/filter/{genre}/{page}/{sort} → JSON صفيف (16/صفحة)
 *      genre ∈ {مسلسل, فيلم} (مُرمَّز URL) · sort ∈ {yop, views} ·
 *      معاملات اختيارية country/subgenre — المسلسلات ~9 صفحات
 *      والأفلام ~5 صفحات.
 *
 *   2) البحث: GET /search?q={q} → HTML نتاج /program/{id} روابط
 *      (قياس: «مرايا» → نتائج صحيحة).
 *
 *   3) صفحة العمل /program/{id}?ep=N تحمل البث **مباشراً** في
 *      شيفرة مشغل RadiantMP:
 *        var src = { hls: origin+"/{slug}/[ep{n}/]variant.m3u8", … }
 *      والمسلسل (pepisodes>1) يستخدم مقطع ep{n}/ بينما الفيلم
 *      مباشرة /{slug}/variant.m3u8 — والحلقات عددها من قائمة
 *      select.episode-control-select (option value = رقم الحلقة).
 *
 *   4) CDN بلا أي حماية نهائياً (قياس: master + sub + segment
 *      كلها 200 بلا توكن/مرجع/كوكيز — b-cdn.net عام):
 *      https://shoofmax.b-cdn.net/{slug}/[ep{n}/]variant.m3u8
 *      جودات: 240p/360p/480p/720p.
 *
 *   5) بوستر ثابت قابل للتنبؤ: shoofmax-static.b-cdn.net/v2/img/
 *      program/main/{presbase}-2.jpg (قياس: 200 image/jpeg).
 *
 *   البوستر من og:image ( slug-1.jpg أحياناً) والقصة من og:description
 *   (تحوي: الأبطال | القصة الحقيقية).
 */
object ShoofMaxSite : SiteModule {

    override val id = "shoofmax"
    override val title = "26 · شوف ماكس"
    override val tagline = "مسلسلات وأفلام عربية (مصري ودراما)"
    override val accentColor = 0xFFDE8723L

    /** تبويبات: مسلسلات وأفلام + رائج (ترتيب المشاهدة) */
    override val browseTabs = listOf(
        BrowseTab("series", "مسلسلات"),
        BrowseTab("series_views", "مسلسلات رائجة"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("movies_views", "أفلام رائجة"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "shoofmax.com" })

    /** CDN البث الثابت (قياس: بلا توكن ولا مرجع) */
    private const val CDN = "https://shoofmax.b-cdn.net"
    /** CDN الصور الثابت */
    private const val STATIC = "https://shoofmax-static.b-cdn.net/v2/img/program/main"

    /** حد أقصى احترازي لعدد الحلقات في عمل واحد */
    private const val MAX_EPISODES = 400

    private val GENRE_SERIES = "مسلسل"
    private val GENRE_MOVIE = "فيلم"

    // ═══════════════════════════════════════════════════════════
    // الكتالوج — صفحات الأقسام HTML
    // ★★★ V1.0.99 — الموقع هجر واجهة /genre/filter JSON تماماً (ترد
    //   مصفوفة فارغة [] دائماً — قياس 2026-11-25). القوائم تُقدَّم
    //   الآن من صفحات الأقسام العامة: /genre/مسلسل و/genre/فيلم —
    //   بطاقاتها <ul class="synchronous-page-content"><li><a href=
    //   "/program/{id}?title=…&ep=1">العنوان</a></li>… (92 مسلسلاً
    //   و67 فيلماً) بلا بوسترات؛ البوستر يُجلب من og:image عند فتح
    //   التفاصيل. لا ترقيم: الصفحة تُظهر الكتالوج كاملاً.
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val genrePath = when (tabId) {
            "series", "series_views" -> "/genre/" + URLEncoder.encode(GENRE_SERIES, "UTF-8")
            "movies", "movies_views" -> "/genre/" + URLEncoder.encode(GENRE_MOVIE, "UTF-8")
            else -> return emptyList()
        }
        val url = "${base()}$genrePath"
        val r = Http.fetchWithRetry(url, referer = "${base()}/")
        if (!r.isOk) return emptyList()
        val doc = Jsoup.parse(r.body, url)
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("ul.synchronous-page-content a[href*=\"/program/\"]")) {
            val href = a.absUrl("href").substringBefore('#').substringBefore('&')
            if (!href.contains("/program/") || out.containsKey(href)) continue
            val title = a.text().trim().ifBlank { a.attr("title").trim() }
            if (title.isBlank()) continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = null, // يُجلب من og:image في التفاصيل
                type = ItemType.MOVIE // يُحدَّد من عدد الحلقات في التفاصيل
            )
        }
        // «رائج» = نفس الكتالوج (ترتيب المشاهدة لم تعد الواجهة تعيده —
        // الترتيب الافتراضي للصفحة بدل الفرز الميت)
        return out.values.toList()
    }

    /** بوستر CDN الثابت القابل للتنبؤ من presbase */
    private fun posterOf(presbase: String): String? =
        presbase.takeIf { it.isNotBlank() }?.let { "$STATIC/${it}-2.jpg" }

    // ═══════════════════════════════════════════════════════════
    // البحث — GET /search?q= (HTML) ← روابط /program
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        val q = query.trim()
        if (q.isEmpty() || page > 1) return emptyList()
        val url = "${base()}/search?q=" + URLEncoder.encode(q, "UTF-8")
        val r = Http.fetchWithRetry(url, referer = "${base()}/")
        if (!r.isOk) return emptyList()
        val doc = Jsoup.parse(r.body, url)
        val out = LinkedHashMap<String, CatalogItem>()
        // روابط نتائج البحث: a[href^=/program/{id}]
        for (a in doc.select("a[href*=\"/program/\"]")) {
            val href = a.absUrl("href").substringBefore('#').substringBefore('&')
            if (!href.contains("/program/") || out.containsKey(href)) continue
            val title = a.text().trim()
                .ifBlank { a.attr("title").trim() }
            if (title.isBlank()) continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = null, // يُجلب من og:image في التفاصيل
                type = ItemType.MOVIE // يُحدَّد من الحلقات في التفاصيل
            )
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — الحلقات من select + البث من شيفرة مشغل RadiantMP
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val r = Http.fetchWithRetry(item.url, referer = "${base()}/")
        if (!r.isOk) {
            throw IllegalStateException("تعذر جلب صفحة العمل من شوف ماكس — أعد المحاولة")
        }
        val html = r.body
        val doc = Jsoup.parse(html, item.url)

        // 1) الحلقات — قائمة select الحلقات (option value = رقم)
        val episodes = ArrayList<EpisodeRef>()
        val select = doc.selectFirst("select.episode-control-select")
        if (select != null) {
            for (opt in select.select("option")) {
                val num = opt.attr("value").trim().toIntOrNull() ?: continue
                if (num < 1 || episodes.size >= MAX_EPISODES) continue
                episodes += EpisodeRef(
                    number = num,
                    label = "الحلقة $num",
                    url = "${base()}/program/${pidOf(item.url)}?ep=$num"
                )
            }
        }
        episodes.sortBy { it.number }

        // 2) البث — src.hls من شيفرة المشغل: {cdn}/{slug}/[ep{n}/]variant.m3u8
        //    (الصفحة نفسها لحلقة محددة ?ep=N تحمل src هذه الحلقة)
        val sources = extractSources(html, item.url)

        val isSeries = episodes.size > 1
        val plot = doc.selectFirst("meta[property=og:description]")
            ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
        val poster = doc.selectFirst("meta[property=og:image]")
            ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
            ?: item.posterUrl

        if (sources.isEmpty()) {
            throw IllegalStateException(
                "الصفحة لا تحتوي مشغلاً — قد يكون العمل غير متاح حالياً في شوف ماكس"
            )
        }

        return DetailInfo(
            item = item.copy(type = if (isSeries) ItemType.SERIES else ItemType.MOVIE),
            plot = plot,
            posterUrl = poster,
            episodes = episodes,
            sources = sources,
            isSeries = isSeries
        )
    }

    /** رقم العمل من رابطه /program/{id}… */
    private fun pidOf(url: String): String =
        url.substringAfter("/program/", "").substringBefore('?').substringBefore('&').trim()

    /**
     * استخراج رابط HLS من شيفرة المشغل:
     *   var origin_link = "https://shoofmax.b-cdn.net";
     *   var src = { hls: origin_link+"/{slug}/ep{n}/variant.m3u8", …
     * المسار النسبي يُستخرج ويلتصق بـCDN (يتيح تجاهل تعبير origin_link
     * المتغير) — ويرتّب المرشّحين: hls الأصلي ثم backup.
     */
    private fun extractSources(html: String, pageUrl: String): List<VideoSource> {
        val out = LinkedHashMap<String, VideoSource>()
        // كل تعبير hls: origin_link+"/path/variant.m3u8" أو backup_origin_link+"/…"
        val hlsRegex = Regex(
            """hls:\s*(?:origin_link|backup_origin_link)\s*\+\s*"(/[^"]+\.m3u8)""""
        )
        for (m in hlsRegex.findAll(html)) {
            val path = m.groupValues[1]
            if (path.isBlank() || out.containsKey(path)) continue
            // استبعاد تعبير الرندِششن الديناميكي (casting — لا يتطابق أصلاً
            // لأنه ينتهي بـ index.m3u8 وليس variant.m3u8، س نفحصه احترازاً)
            if (!path.endsWith("variant.m3u8")) continue
            val first = !out.values.any()
            out[path] = VideoSource(
                id = "shoofmax-${path.hashCode()}",
                label = if (first) "شوف ماكس · HD" else "شوف ماكس · نسخة احتياطية",
                quality = "720p",
                url = CDN + path,
                kind = SourceKind.HLS,
                priority = 0
            )
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // الحل — HLS نهائي جاهز بلا أي معالجة (قياس: 200 بلا توكن)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val url = source.url
            if (!url.startsWith("http") || !url.endsWith(".m3u8")) {
                throw IllegalStateException("رابط شوف ماكس تالف — جرّب سيرفراً آخر")
            }
            // فحص حي سريع: master يجب أن يرد 200 (بلا توكن أصلاً —
            // قياس: رفض 404 يعني العمل حُذف من CDN)
            val probe = runCatching {
                Http.probeAlive(url, referer = null)
            }.getOrDefault(false)
            if (!probe) {
                throw IllegalStateException(
                    "هذا المقطع لم يعد متاحاً على CDN شوف ماكس — جرّب عملاً آخر"
                )
            }
            val link = ResolvedLink(
                url = url,
                // قياس: بلا أي هيدرات مطلوبة — السلسلة كاملة 200 مجاناً
                headers = mapOf("User-Agent" to Http.userAgent),
                mediaKind = MediaKind.HLS,
                // روابط CDN ثابتة (ليست توكنات مؤقتة) — صلاحية طويلة
                ttlSeconds = 6 * 3600L,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
            Diag.i(
                Diag.Cat.VIDEO, id,
                "حُلّ «${source.label}» ← ${Diag.hostDisplay(url)} (HLS)",
                "المصدر: $url"
            )
            link
        }
}
