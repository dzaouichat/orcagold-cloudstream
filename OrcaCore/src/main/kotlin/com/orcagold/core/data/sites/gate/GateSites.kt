package com.orcagold.core.data.sites.gate

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder

/**
 * ★★ v52 — المصدران الجديدان (طلب المستخدم 2026-10-28):
 *   المصدر 21: بوابة الأفلام — moviegate.one
 *   المصدر 24: أفلام توب   — aflam.top
 *
 * الموقعان يحملان القالب نفسه حرفياً (قياس حي مباشر 2026-10-28 —
 * ثيم ووردبريس «topcinma» بفئات category وصفحات /watch):
 *
 *  - البطاقات (الفئات/البحث): div.Small--Box > a[href][title] فيها
 *    div.Poster > img[data-src=البوستر][alt=العنوان] + ul.liList
 *    (تصنيف/تقييم IMDb) + h3.title — أفلام فقط (لا مسلسلات بالموقعين)
 *  - الفئات: /category/{slug}/ بترقيم ووردبريس /page/N/ (قياس:
 *    moviegate all-movies صفحة 2 معمورة بمحتوى مختلف)
 *  - البحث: /?s={q} (قياس moviegate «deadpool» 41 بطاقة)
 *  - صفحة الفيلم: {slug}/ — og:title/og:image + قصة الفيلم
 *  - صفحة المشاهدة: {slug}/watch — قائمة السيرفرات:
 *      div.ServersList ul#watch > li[data-watch="رابط المضيف"] مع
 *      span#serverName (اسم السيرفر) — والإطار الفعلي من data-watch
 *  - المضيفون المقيسون (كلهم عائلات معروفة للموزّع الموحد):
 *      luluvdo.com (packer) · bysesukior.com (Byse) ·
 *      doodstream.com (Dood) · mixdrop.to (packer) ·
 *      minochinos.com (VidHide — 301 إلى مرايا دوّارة) ·
 *      savefiles.com (Byse) · firestream.to · streamtape.com ·
 *      ok.ru (WebView)
 */
class GateConfig(
    val id: String,
    val title: String,
    val tagline: String,
    val accentColor: Long,
    val domain: String,
    val tabs: List<Triple<String, String, String>>
) {
    fun tabPath(tabId: String): String? = tabs.firstOrNull { it.first == tabId }?.third
}

open class GateTemplateSite(protected val cfg: GateConfig) : SiteModule {

    override val id = cfg.id
    override val title = cfg.title
    override val tagline = cfg.tagline
    override val accentColor = cfg.accentColor

    override val browseTabs: List<BrowseTab> =
        cfg.tabs.map { BrowseTab(it.first, it.second) }

    private fun base() = "https://" + cfg.domain
    private fun home() = base() + "/"

    private companion object {
        /** أقصى عدد سيرفرات لكل عمل */
        const val MAX_SERVERS = 10
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = cfg.tabPath(tabId) ?: return emptyList()
        val url = if (page <= 1) base() + path
        else base() + path.trimEnd('/') + "/page/$page/"
        return parseCards(fetch(url), url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val url = base() + "/?s=" + URLEncoder.encode(query.trim(), "UTF-8")
        return parseCards(fetch(url), url)
    }

    private suspend fun fetch(url: String): String =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = Http.fetch(url, referer = home())
                if (r.isOk) r.body else ""
            }.getOrDefault("")
        }

    /**
     * بطاقات div.Small--Box: مرساة العمل تحمل href+title والبوستر
     * في img[data-src] (تأجيل تحميل — src فارغ أو حامل placeholder).
     */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (box in doc.select("div.Small--Box")) {
            val a = box.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim().substringBefore("#").trimEnd('/')
            if (!href.startsWith("http")) continue
            if (!href.contains(cfg.domain)) continue
            if (href.contains("/category/") || href.contains("/tag/") ||
                href.contains("/page/") || href.contains("/author/")
            ) continue
            if (out.containsKey(href)) continue
            var title = a.attr("title").trim()
            if (title.isBlank()) title = a.selectFirst("h3.title")?.text()?.trim().orEmpty()
            if (title.isBlank()) title = a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
            if (title.isBlank()) continue
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:data-src")?.takeIf { it.startsWith("http") }
                ?: img?.attr("abs:src")?.takeIf {
                    it.startsWith("http") && !it.contains("load.jpg") && !it.startsWith("data:")
                }
            out[href] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = poster,
                type = ItemType.MOVIE
            )
        }
        return out.values.toList()
    }

    /** تنظيف لاحقة اسم الموقع من العنوان */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("\\s*[|–-]\\s*(مشاهدة|تحميل)\\s*$"), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // صفحة الفيلم — الوسوم + القصة
        val html = fetch(item.url)
        var title = item.title
        var poster: String? = item.posterUrl
        var plot: String? = null
        if (html.isNotBlank()) {
            val doc = Jsoup.parse(html, item.url)
            doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf { it.length > 1 }?.let { title = it }
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }?.let { poster = it }
            plot = doc.selectFirst("div.Contents--Box, div.FilmStory, div.story")
                ?.text()?.trim()?.takeIf { it.length > 20 }
                ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                    ?.trim()?.takeIf { it.length > 20 }
        }

        // صفحة المشاهدة {slug}/watch — قائمة li[data-watch]
        val watchUrl = item.url.trimEnd('/') + "/watch"
        val watchHtml = fetch(watchUrl)
        val sources = collectServers(watchHtml, watchUrl)

        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster,
            sources = sources,
            isSeries = false,
            sourcesNote = if (sources.isEmpty())
                "لا سيرفرات مشاهدة لهذا العمل في موقع المصدر — جرّب عملاً آخر" else null
        )
    }

    /**
     * سيرفرات ul#watch: li[data-watch="رابط المضيف"] واسم السيرفر من
     * span#serverName داخل li نفسها (قياس moviegate: LULU/Byse/DoodStream/
     * MixDrop/… وأسماء أفلام توب كذلك)
     */
    private fun collectServers(html: String, watchUrl: String): List<VideoSource> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, watchUrl)
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (li in doc.select("ul#watch li[data-watch], .ServersList li[data-watch]")) {
            val embed = li.attr("data-watch").trim()
            if (!embed.startsWith("http") || !seen.add(embed)) continue
            val name = li.selectFirst("#serverName, .serverName")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: "سيرفر ${out.size + 1}"
            out += VideoSource(
                id = "${cfg.id}:${out.size}",
                label = "سيرفر ${out.size + 1}",
                quality = name.take(14),
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = watchUrl
            )
            if (out.size >= MAX_SERVERS) break
        }
        // احتياط: إطارات مباشرة إن غابت القائمة (مقاومة تغيّر القالب)
        if (out.isEmpty()) {
            for (f in doc.select("iframe[src]")) {
                val src = f.attr("abs:src").trim().substringBefore("#")
                if (!src.startsWith("http") || !seen.add(src)) continue
                if (src.contains(cfg.domain) || src.contains("youtube.com")) continue
                out += VideoSource(
                    id = "${cfg.id}:${out.size}",
                    label = "سيرفر ${out.size + 1}",
                    url = src,
                    kind = EmbedResolver.kindOf(src),
                    note = watchUrl
                )
                if (out.size >= MAX_SERVERS) break
            }
        }
        return out.sortedBy { embedRank(it.url) }
    }

    /** أفقية المضيفين (الموثوقون أولاً — قياس 2026-10-28) */
    private fun embedRank(embedUrl: String): Int {
        val h = runCatching {
            URI(embedUrl).host?.lowercase()
        }.getOrNull().orEmpty()
        return when {
            h.contains("vidmoly") || h.contains("luluvdo") -> 0
            h.contains("byse") || h.contains("savefiles") -> 1
            h.contains("mixdrop") || h.contains("dood") -> 2
            h.contains("firestream") -> 3
            h.contains("streamtape") -> 4
            h.contains("minochinos") -> 5 // VidHide — ملفاته كثيراً ما تُحذف
            h.contains("ok.ru") || h.contains("voe") -> 90
            else -> 6
        }
    }

    // ═══════════════════════════════════════════════════════════
    // الحل
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}

/** ★ المصدر 20 — بوابة الأفلام moviegate.one (قياس 2026-10-28)
 *  ★ v54 — 20 بعد حذف سيما ناو وإعادة الترقيم + الاسم مُخفي بطلب المستخدم */
object MovieGateSite : GateTemplateSite(
    GateConfig(
        id = "moviegate",
        title = "بوابة الأفلام (احتياطي)",
        tagline = "أفلام مترجمة بكل الجودات",
        accentColor = 0xFF00B4FF,
        domain = "moviegate.one",
        tabs = listOf(
            Triple("foreign", "أفلام أجنبية", "/category/movis/all-movies/"),
            Triple("indian", "أفلام هندية", "/category/movis/indian-movies/"),
            Triple("asian", "أفلام آسيوية", "/category/movis/asian-movies/"),
            Triple("turkish", "أفلام تركية", "/category/movis/turkish-movies/"),
            Triple("dubbed", "أفلام مدبلجة", "/category/movis/dubbed-movies/"),
            Triple("animation", "أنيميشن", "/category/cartoon-animation/")
        )
    )
)

/** ★ المصدر 23 — أفلام توب aflam.top (قالب topcinma نفسه — قياس 2026-10-28)
 *  ★ v54 — 23 بعد حذف سيما ناو وإعادة الترقيم + الاسم مُخفي بطلب المستخدم */
object AflamTopSite : GateTemplateSite(
    GateConfig(
        id = "aflamtop",
        title = "6 · أفلام توب",
        tagline = "أفلام مترجمة وعربية",
        accentColor = 0xFFFF6D00,
        domain = "aflam.top",
        tabs = listOf(
            Triple("foreign", "أفلام أجنبية", "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9/"),
            Triple("arabic", "أفلام عربية", "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b9%d8%b1%d8%a8%d9%8a%d8%a9/"),
            Triple("indian", "أفلام هندية", "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%87%d9%86%d8%af%d9%8a%d8%a9/"),
            // ★ v73 — حُذف قسم «أفلام آسيوية» بطلب المستخدم («اخفي الافلام
            //   الأسيوية من المصدر 23») — قياس 2026-11-07: قسم واحد فعلي
            //   بثلاثة سلاغ مرادفة (افلام-اسيوية/asian-movies) كله هنا
            Triple("turkish", "أفلام تركية", "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9/"),
            Triple("animation", "الانيميشن", "/category/%d8%a7%d9%84%d8%a7%d9%86%d9%8a%d9%85%d9%8a%d8%b4%d9%86/"),
            Triple("dubbed", "مدبلجة", "/category/%d9%85%d9%84%d8%aa%d9%8a%d9%85%d9%8a%d8%af%d9%8a%d8%a7-%d9%85%d8%af%d8%a8%d9%84%d8%ac%d8%a9/")
        )
    )
)
