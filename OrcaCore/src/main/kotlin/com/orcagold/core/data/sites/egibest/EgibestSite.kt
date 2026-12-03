package com.orcagold.core.data.sites.egibest
import com.orcagold.core.shim.Base64Shim

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import com.orcagold.core.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

/**
 * ★ المصدر — جيجي بست egibest.vip (طلب المستخدم V1.0.24 — إضافة صريحة).
 *
 * قياس حي 2026-11-14 (كل المسارات أدناه مقيسة فعلياً):
 *  - المنصة: WordPress بقالب عربي كلاسيكي (قالب «ايجي بست» القديم) —
 *    بلا أي حاجز كلاودفلير من الرملة (كل الصفحات 200 مباشرة).
 *  - البطاقة: <a class="postBlockCol" href="{عمل}" title="{عنوان}">
 *    > div.postBlockColImg > img[src placeholder + data-src البوستر]
 *    + h3.title (نفس نص العنوان). 36 بطاقة/صفحة.
 *  - الأقسام: /category/{a}/ بترقيم ووردبريس /page/N/ (قياس:
 *    /category/series/ يمتد حتى صفحة 122).
 *      movies · movies/افلام-اجنبية · movies/افلام-عربي ·
 *      movies/افلام-تركية · movies/افلام-هندية · movies/افلام-اسيوي ·
 *      movies/افلام-اجنبية-2026 · series · series/مسلسلات-اجنبية ·
 *      series/مسلسلات-عربية · series/مسلسلات-تركية-مترجمة ·
 *      series/مسلسلات-اسيوية · anime · anime/مسلسلات-كرتون ·
 *      anime/افلام-كرتون
 *    (الفئات العربية بترميز URL — تُرسل كما هي.)
 *  - البحث: /?s={q} — يعمل مباشرة (قياس «conan»: نتائج فعلية،
 *    و«عربى»: 18 بطاقة).
 *  - صفحة العمل (فيلم أو حلقة): قائمة سيرفرات
 *    <li onclick="loadIframe(this, '{url}')"> باسم السيرفر في نصه.
 *    url = https://egibest.vip/watch/?url={base64 مشفّر (URL-encoded)}
 *    فكّه → رابط مضيف التضمين الحقيقي.
 *    المضيفون المقيسون: 1vid.xyz · vidmoly.org · bysetayico.com ·
 *    mixdrop.ps — vidmoly وmixdrop مدعومان في EmbedResolver مباشرة،
 *    والبقية تُحل عبر كاشف jwplayer/videojs العام.
 *  - المسلسلات في هذا القالب: كل حلقة عمل مستقل بذاته (روابط
 *    الحلقات الأخوية تظهر في صفحة الحلقة) — نجمعها في detail()
 *    من روابط الأعمال المترابطة في الصفحة نفسها (قياس Agent Carter:
 *    16 رابط حلقة). حلقة الأنمي بلا سيرفرات = سقطت من قائمة الموقع.
 *  - القصة: صفحة العمل تحمل وصفاً عربياً — نأخذه من og:description.
 */
object EgibestSite : SiteModule {

    override val id = "egibest"
    override val title = "11 · جيجي بست"
    override val tagline = "ايجي بست الجديد — أفلام ومسلسلات وأنمي مترجم"
    override val accentColor = 0xFFE5484DL

    private const val DOMAIN = "egibest.vip"
    /** ★ V1.0.26 صيانة: egibest.vip صار يحوّل 301 إلى egy.bet (قياس سجل
     *  sh327yy: كل الأقسام تُجلب 200 لكن 0 عنصراً لأن فاحص النطاق كان
     *  يقبل egibest.vip وحده ويرفض بطاقات egy.bet) — الموقع نفسه بقالبه
     *  نفسه (postBlockCol) على النطاقين كليهما، فالقَبول للنطاقين */
    private val DOMAINS = listOf("egibest.vip", "egy.bet", "egybesttv.net")

    /**
     * ★★★ V1.0.130 — سجل المستخدم s4l26e7 (V1.0.129): كل الأقسام تُجلب
     *   200 بلا أخطاء لكن «0 عنصراً» في كل صف — الموقع هاجر مجدداً إلى
     *   egybesttv.net (قياس حي 2026-12-01: 36 بطاقة postBlockCol سليمة
     *   كل روابطها على النطاق الجديد، والفلتر القديم يرفضها كلها — نفس
     *   نمط هجرتي egibest.vip→egy.bet في V1.0.26). الآن: النطاقات
     *   الثلاثة + نطاق القواعد الحي نفسه (هجرات المستقبل من rules.json
     *   تُقبل تلقائياً بلا انتظار إصدار).
     */
    private fun hrefAccepted(href: String): Boolean {
        if (DOMAINS.any { href.contains(it) }) return true
        val host = runCatching {
            java.net.URI(base()).host?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: return false
        return href.contains(host)
    }
    /** ★★★ V1.0.98 — الموقع هاجر نهائياً إلى egy.bet (قياس 2026-11-25:
     *  egibest.vip يردّ 301 دائماً) — النطاق الحي يُقرأ من rules.json
     *  (أُرسل كdomains هناك) واحتياط الكود صار egy.bet نفسه */
    private val rules get() = com.orcagold.core.data.RulesRepository
        .current(com.orcagold.core.shim.AppContext.instance).site(id)
    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        return if (d.isBlank()) "https://egy.bet"
        else if (d.startsWith("http")) d else "https://$d"
    }
    private fun home() = base() + "/"

    /** تبويبات التصفح (كلها مقيسة 200 ببطاقات فعلية) */
    override val browseTabs: List<BrowseTab> = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("foreign_movies", "أفلام أجنبية"),
        BrowseTab("arabic_movies", "أفلام عربي"),
        BrowseTab("turkish_movies", "أفلام تركية"),
        BrowseTab("indian_movies", "أفلام هندية"),
        BrowseTab("asian_movies", "أفلام آسيوي"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("foreign_series", "مسلسلات أجنبية"),
        BrowseTab("arabic_series", "مسلسلات عربية"),
        BrowseTab("turkish_series", "مسلسلات تركية"),
        BrowseTab("anime_series", "أنمي مسلسلات"),
        BrowseTab("anime_movies", "أفلام كرتون"),
    )

    private fun tabPath(tabId: String, page: Int): String {
        val cat = when (tabId) {
            "movies" -> "movies"
            "foreign_movies" -> "movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9"
            "arabic_movies" -> "movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b9%d8%b1%d8%a8%d9%8a"
            "turkish_movies" -> "movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9"
            "indian_movies" -> "movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%87%d9%86%d8%af%d9%8a%d8%a9"
            "asian_movies" -> "movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%b3%d9%8a%d9%88%d9%8a"
            "series" -> "series"
            "foreign_series" -> "series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9"
            "arabic_series" -> "series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b9%d8%b1%d8%a8%d9%8a%d8%a9"
            "turkish_series" -> "series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9-%d9%85%d8%aa%d8%b1%d8%ac%d9%85%d8%a9"
            "anime_series" -> "anime/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%83%d8%b1%d8%aa%d9%88%d9%86"
            "anime_movies" -> "anime/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%83%d8%b1%d8%aa%d9%88%d9%86"
            else -> "movies"
        }
        return if (page > 1) "/category/$cat/page/$page/" else "/category/$cat/"
    }

    // ═══════════════════════════════════════════════════════════
    // الجلب
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String? = withContext(Dispatchers.IO) {
        val r = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        r?.takeIf { it.isOk && it.body.isNotBlank() }?.body
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val url = base() + tabPath(tabId, page)
            val html = fetchPage(url) ?: return@withContext emptyList()
            parseCards(Jsoup.parse(html, url), url)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1 || query.isBlank()) return@withContext emptyList()
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val url = base() + "/?s=$q"
            val html = fetchPage(url) ?: return@withContext emptyList()
            parseCards(Jsoup.parse(html, url), url)
        }

    /** البطاقات: a.postBlockCol (قياس) — النوع من نمط المسار */
    private fun parseCards(doc: Document, pageUrl: String): List<CatalogItem> {
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a.postBlockCol[href]")) {
            val href = a.attr("abs:href").ifBlank { a.attr("href") }
            // ★★★ V1.0.130 — قبول نطاق الهجرة الجديد (قياس: كل البطاقات
            //   وروابط الحلقات egybesttv.net — انظر hrefAccepted)
            if (!hrefAccepted(href)) continue
            val title = a.attr("title").trim()
                .ifBlank { a.selectFirst("h3.title")?.text()?.trim().orEmpty() }
            if (title.isBlank()) continue
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:data-src").takeIf { !it.isNullOrBlank() }
                ?: img?.attr("abs:src").takeIf { !it.isNullOrBlank() && !it.contains("src-default") }
            val type = typeOf(href, title)
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = type,
                note = null
            )
        }
        return out.values.toList()
    }

    /** النوع من المسار/العنوان (قياس مسارات الموقع) */
    private fun typeOf(url: String, title: String): ItemType {
        val dec = runCatching {
            java.net.URLDecoder.decode(url, "UTF-8")
        }.getOrDefault(url)
        return when {
            dec.contains("%d8%a7%d9%86%d9%85%d9%8a") || dec.contains("انمي") -> if (title.contains("الحلقة")) ItemType.EPISODE else ItemType.SERIES
            title.contains("الحلقة") -> ItemType.EPISODE
            title.contains("مسلسل") || title.contains("برنامج") -> ItemType.SERIES
            else -> ItemType.MOVIE
        }
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = fetchPage(item.url) ?: return@withContext DetailInfo(item)
            val doc = Jsoup.parse(html, item.url)

            val plot = doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.trim().takeIf { !it.isNullOrBlank() }
            val poster = doc.selectFirst("meta[property=og:image]")
                ?.attr("content")?.trim().takeIf { !it.isNullOrBlank() }
                ?: item.posterUrl

            // السيرفرات: li مع onclick="loadIframe(this, '{gate}')"
            val sources = mutableListOf<VideoSource>()
            for ((i, li) in doc.select("#watch-servers-list li").withIndex()) {
                val onclick = li.attr("onclick")
                val m = Regex("""loadIframe\(this,\s*['"]([^'"]+)['"]\)""").find(onclick)
                    ?: continue
                val gate = m.groupValues[1]
                val embed = decodeGate(gate) ?: continue
                val name = li.text().trim().ifBlank { "سيرفر ${i + 1}" }
                sources.add(
                    VideoSource(
                        id = "$id-src$i",
                        label = name,
                        quality = null,
                        url = embed,
                        kind = EmbedResolver.kindOf(embed),
                        note = gate   // بوابة الموقع نفسه كمرجع
                    )
                )
            }

            // الحلقات الأخوية (قياس Agent Carter: 16 رابط حلقة في صفحة الحلقة)
            val episodes = if (item.type == ItemType.EPISODE || item.title.contains("الحلقة")) {
                siblingEpisodes(doc, item)
            } else emptyList()

            DetailInfo(
                item = item,
                plot = plot,
                plotAr = plot,
                posterUrl = poster,
                episodes = episodes,
                sources = sources,
                isSeries = episodes.isNotEmpty()
            )
        }

    /** حلقات أخوية من روابط الأعمال المترابطة في الصفحة نفسها */
    private fun siblingEpisodes(doc: Document, item: CatalogItem): List<EpisodeRef> {
        // جذر عملنا: مساره بلا «الحلقة-N»
        val myRoot = Regex("""^(.*?)(?:-|%d8%a7%d9%84%d8%ad%d9%84%d9%82%d8%a9)""").find(item.url)?.groupValues?.get(1) ?: item.url
        val seen = LinkedHashMap<Int, EpisodeRef>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href")
            // ★★★ V1.0.130 — قبول نطاق الهجرة الجديد (قياس: كل البطاقات
            //   وروابط الحلقات egybesttv.net — انظر hrefAccepted)
            if (!hrefAccepted(href)) continue
            val dec = runCatching { java.net.URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
            if (!dec.contains("الحلقة")) continue
            if (!dec.startsWith(myRoot)) continue
            val num = Regex("""الحلقة[-_\s]*(\d+)""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            // رقم الموسم إن وُجد في المسار
            val season = Regex("""الموسم[-_\s]*ال?([a-z]+|[0-9]+)""").find(dec)?.groupValues?.get(1)
                ?.let { arabicNumeral(it) }
            val title = a.attr("title").trim().ifBlank { a.text().trim() }
            seen[num] = EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = href,
                season = season
            )
        }
        return seen.values.sortedBy { it.number }
    }

    /** تحويل الأرقام العربية إلى لاتينية (الأول/الثانية…) — الموسم عادة نصي هنا */
    private fun arabicNumeral(s: String): Int? {
        val map = mapOf(
            "الاول" to 1, "الاولى" to 1, "الأول" to 1, "الأولى" to 1, "1" to 1,
            "الثاني" to 2, "الثانية" to 2, "2" to 2,
            "الثالث" to 3, "الثالثة" to 3, "3" to 3,
            "الرابع" to 4, "الرابعة" to 4, "4" to 4,
            "الخامس" to 5, "الخامسة" to 5, "5" to 5,
            "السادس" to 6, "السادسة" to 6, "6" to 6,
            "السابع" to 7, "السابعة" to 7, "7" to 7,
            "الثامن" to 8, "الثامنة" to 8, "8" to 8,
            "التاسع" to 9, "التاسعة" to 9, "9" to 9,
            "العاشر" to 10, "العاشرة" to 10, "10" to 10,
        )
        return map[s]
    }

    /** فك بوابة /watch/?url={base64} → رابط المضيف الحقيقي (قياس) */
    private fun decodeGate(gate: String): String? {
        // ★ V1.0.26 صيانة: البوابة url-encoded (قياس egy.bet: «…%3D») — كان
        //   يُفك base64 على النص المشفّر للرابط فيفشل — تُفك عناوين URL أولاً
        val raw = java.net.URLDecoder.decode(gate, "UTF-8")
        val enc = raw.substringAfter("url=").takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            String(Base64Shim.decodeUrlSafe(enc), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.startsWith("http") }
            ?: runCatching {
                String(Base64Shim.decode(enc), Charsets.UTF_8)
            }.getOrNull()?.takeIf { it.startsWith("http") }
    }

    // ═══════════════════════════════════════════════════════════
    // الحل
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
