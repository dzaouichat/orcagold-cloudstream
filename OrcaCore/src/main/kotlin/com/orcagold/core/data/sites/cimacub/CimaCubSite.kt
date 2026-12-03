package com.orcagold.core.data.sites.cimacub

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * ★★ v61 — المصدر 30: سيما كلوب — w.cimacub.com (قياس حي 2026-10-31)
 *
 * ووردبريس بثيم cimaclub — البنية المقيسة بالكامل بـ curl مباشر (200 بلا
 * أي تحدي من مراكز البيانات):
 *
 *  - البطاقات: a.recent--block و a.Small--Box — العنوان من سمة title أو
 *    h2 داخل inner--title، والبوستر img[data-src] (lazy)، والفئة من
 *    li.category
 *  - الرئيسية: أقسام متعددة (أحدث + مسلسلات + أنمي…)
 *  - الفئات: /category/{slug}/ بترقيم /page/N/ حقيقي — سلاجات مقيسة:
 *    افلام-اجنبي / مسلسلات-اجنبي / مسلسلات-انمي
 *  - البحث: /?s={q} — نتائج خادمية بنفس بطاقات recent--block (قياس
 *    «good»: 31 بطاقة)
 *  - صفحة المشاهدة: {رابط-العمل}/watch — ★ قائمة السيرفرات الخادمية
 *    المباشرة: ul#watch li[data-watch] حيث data-watch = رابط المضيف
 *    الكامل (قياس Doctor X ح2: 11 سيرفراً — doodstream×3 · cybervynx×2 ·
 *    mixdrop×6 — كلها عائلات معروفة للموزّع الموحد DOOD/PACKER)
 *    وiframe المشغل .WatchIframe يُملأ من data-watch نفسه عند النقر
 *  - حلقات المسلسلات أعمال مستقلة بروابطها الخاصة (قالب الحلقة
 *    المستقلة) — لا حاجة لفك المواسم عبر Ajaxt
 */
object CimaCubSite : SiteModule {
    override val id = "cimacub"
    override val title = "10 · سيما كوب"
    override val tagline = "سيما كلوب — أفلام ومسلسلات وأنمي"
    override val accentColor = 0xFF29B0EF

    override val browseTabs = listOf(
        BrowseTab("home", "الرئيسية"),
        BrowseTab("movies", "أفلام أجنبية"),
        BrowseTab("series", "مسلسلات أجنبية"),
        BrowseTab("anime", "مسلسلات أنمي")
    )

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + rules.domain.ifBlank { "w.cimacub.com" }
    private fun home() = base() + "/"

    /** مسار الفئة لكل تبويب (سلاجات مقيسة من تنقل الموقع) */
    private fun tabPath(tabId: String): String = when (tabId) {
        "movies" -> "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a/"
        "series" -> "/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a/"
        "anime" -> "/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d9%86%d9%85%d9%8a/"
        else -> "/"
    }

    /** النوع من الرابط/العنوان (روابط المحتوى تحمل كلمة النوع عربية) */
    private fun typeOf(url: String, title: String): ItemType {
        val hay = "$url $title"
        return when {
            hay.contains("مسلسل") && (hay.contains("حلقة") || hay.contains("الحلقة")) -> ItemType.EPISODE
            hay.contains("مسلسل") || hay.contains("برنامج") -> ItemType.SERIES
            hay.contains("انمي") || hay.contains("أنمي") || hay.contains("كرتون") -> {
                if (hay.contains("حلقة")) ItemType.EPISODE else ItemType.MOVIE
            }
            hay.contains("فيلم") || hay.contains("مسرحية") -> ItemType.MOVIE
            hay.contains("الحلقة") || hay.contains("حلقة") -> ItemType.EPISODE
            else -> ItemType.MOVIE
        }
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        // الرئيسية صفحة واحدة بلا ترقيم؛ الفئات مرقّمة /page/N/
        val url = if (tabId == "home") {
            if (page > 1) return emptyList()
            home()
        } else {
            base() + tabPath(tabId) + (if (page > 1) "page/$page/" else "")
        }
        val r = withContext(Dispatchers.IO) { Http.fetchWithRetry(url, home()) }
        if (!r.isOk) throw IllegalStateException("تعذر جلب قائمة سيما كلوب (HTTP ${r.code})")
        return parseCards(r.body)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val url = home() + "?s=" + URLEncoder.encode(q, "UTF-8")
        val r = withContext(Dispatchers.IO) { Http.fetchWithRetry(url, home()) }
        if (!r.isOk) throw IllegalStateException("تعذر البحث في سيما كلوب (HTTP ${r.code})")
        return parseCards(r.body)
    }

    /** بطاقات a.recent--block / a.Small--Box (قياس الصفحات الخادمية) */
    internal fun parseCards(html: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, home())
        val anchors = doc.select("a.recent--block[href], a.Small--Box[href]")
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in anchors) {
            val href = a.absUrl("href").substringBefore("#").trimEnd('/')
            if (!href.startsWith("http") ||
                href == base() ||
                out.containsKey(href)
            ) continue
            var title = a.attr("title").trim()
            if (title.isBlank()) title = a.selectFirst("inner--title h2")?.text()?.trim().orEmpty()
            if (title.isBlank()) title = a.selectFirst("h2")?.text()?.trim().orEmpty()
            title = title.replace(Regex("""\s+"""), " ").trim()
            if (title.isBlank()) continue
            // نظّف بادئة «مشاهدة» الطويلة من العنوان الظاهر
            val display = title.removePrefix("مشاهدة ").trim()
            val poster = a.selectFirst("img")?.let { img ->
                img.attr("abs:data-src").takeIf { it.startsWith("http") }
                    ?: img.attr("abs:src").takeIf { it.startsWith("http") }
            }
            out[href] = CatalogItem(
                siteId = id,
                title = display.ifBlank { title },
                url = href,
                posterUrl = poster,
                type = typeOf(href, title)
            )
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // ★ صفحة السيرفرات الخادمية: {رابط-العمل}/watch (قياس حي — ul#watch
        //   li[data-watch] في HTML الخام نفسه بلا أي جافاسكريبت)
        val watchUrl = item.url.trimEnd('/') + "/watch"
        val r = withContext(Dispatchers.IO) { Http.fetchWithRetry(watchUrl, home()) }
        if (!r.isOk) {
            throw IllegalStateException("تعذر جلب صفحة المشاهدة (HTTP ${r.code}) — ${Http.short(watchUrl)}")
        }
        val doc = Jsoup.parse(r.body, watchUrl)

        // ★★ v62 — إصلاح «يظهر اسم سيما كلوب بدل اسم العمل» (لوغ بناء 61:
        //   العنوان «سيما كلوب» لكل الأعمال!): ثيم cimaclub يضع ★ وسمين
        //   og:title في الصفحة — الأول اسم الموقع والثاني عنوان العمل
        //   الحقيقي (قياس GoodFellas وDoctor X) — selectFirst كان يلتقط
        //   الأول دائماً — نختار الأطول الآن ثم سلسلة بدائل (h1 ثم <title>)
        val title = doc.select("meta[property=og:title]").asSequence()
            .mapNotNull { it.attr("content").trim().takeIf { c -> c.length > 1 } }
            .maxByOrNull { it.length }
            ?.let { cleanDetailTitle(it) }
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.length > 1 }
            ?: doc.title().substringBefore("|").trim().takeIf { it.length > 1 }
            ?: item.title
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.trim()?.takeIf { it.length > 10 }
        val poster = item.posterUrl?.takeIf { it.startsWith("http") }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }

        // قائمة السيرفرات: li[data-watch] — رابط المضيف كامل في السمة
        val servers = LinkedHashMap<String, VideoSource>()
        for (li in doc.select("ul#watch li[data-watch], li[data-watch]")) {
            val embed = li.attr("data-watch").trim()
            if (!embed.startsWith("http") || servers.containsKey(embed)) continue
            val hostName = runCatching {
                java.net.URI(embed).host?.removePrefix("www.")?.substringBefore('.')
            }.getOrNull().orEmpty()
            val label = "سيرفر ${servers.size + 1}" +
                (if (hostName.isNotBlank()) " · $hostName" else "")
            servers[embed] = VideoSource(
                id = "$id:${servers.size}",
                label = label,
                quality = null,
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = watchUrl
            )
            if (servers.size >= 14) break
        }
        if (servers.isEmpty()) {
            throw IllegalStateException(
                "لا سيرفرات مشاهدة في صفحة العمل — قد يكون العمل قديماً أو محذوفاً من الموقع"
            )
        }
        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster,
            sources = servers.values.toList(),
            // ★ v62 — حلقات الأنمي والبطاقات الحلقية تُصنّف مسلسلية (كانت
            //   تظهر «فيلماً» رغم عنوانها «الحلقة N» — قياس لوغ بناء 61)
            isSeries = title.contains("مسلسل") || title.contains("برنامج") ||
                (title.contains("حلقة") &&
                    (title.contains("انمي") || title.contains("أنمي"))) ||
                item.type == ItemType.EPISODE
        )
    }

    /** ★ v62 — ينظف عنوان التفاصيل من زوائد الثيم (مشاهدة/اونلاين) */
    private fun cleanDetailTitle(raw: String): String {
        val cleaned = raw
            .replace(Regex("""\s+"""), " ")
            .trim()
            .removePrefix("مشاهدة ")
            .replace(Regex("""\s*(اونلاين|أونلاين)\s*$"""), "")
            .trim()
        return cleaned.ifBlank { raw.trim() }
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
