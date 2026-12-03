package com.orcagold.core.data.sites.yadlov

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
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

/**
 * ★★ v61 — المصدر 28: يادلاف — yadlov.com (قياس حي 2026-11-10: karadov.com هاجر كلياً إلى yadlov.com — القديم صار صفحة إعلان هجرة بلا بادئة محتوى)
 *
 * موقع فرنسي (أفلام ومسلسلات VF) ببنية مسار بادئة:
 *
 *  - الرئيسية المجردة / صفحة حماية anti-bot بصمة (canvas/webgl) لكن
 *    المحتوى الحقيقي متاح مباشرة عبر بادئة مسار مقيسة: /536cf12/
 *    (البادئة تُستخرج ديناميكياً من رابط الواجهة — حماية خفيفة لا تمنع
 *    الجلب المباشر إطلاقاً: 200 من مراكز البيانات)
 *  - الواجهة الحقيقية: /{prefix}/home/karadov/ — بطاقات
 *    a.trend-card (href=/b/karadov/{id}، العنوان .trend-card-title،
 *    البوستر .trend-card-img من TMDB، السنة/النوع .trend-card-cat)
 *  - التصنيفات: /{prefix}/c/karadov/{cat}/{page} — بترقيم يبدأ من 0
 *    (مقيس: 29=À l'affiche · 1=Action · 2=Animation · 4=Aventure ·
 *    6=Comédie · 7=Drame · 8=Fantastique · 9=Horreur · 10=Policier ·
 *    11=Science-Fiction · 12=Thriller · 26=Documentaire · 3=Spectacle)
 *  - البحث: POST searchword={q} إلى /{prefix}/home/karadov (نموذجا
 *    البحث في الواجهة — القياس: نفس النموذج مرتين)
 *  - صفحة العمل: /{prefix}/b/karadov/{id} — المشغل iframe مباشر:
 *    iframe داخل #film-player بمصدر https://sharecloudy.com/iframe/{sid}
 *    (★ v63 قياس حي: host المشغل هاجر من dotrab.com إلى vromov.com —
 *    vroXXXXXX.vromov.com/files/…m3u8؛ والصفحة بصيغة كائن JS بمفتاح
 *    عارٍ file: "…" لا JSON file": "…")
 *
 *  ★ v63 — إصلاحان مقيسان حياً 2026-10-31:
 *    (1) الـregex القديم كان يشترط اقتباس المفتاح (file": ") فلا يطابق
 *        أبداً صفحة sharecloudy الحقيقية (file: " بلا اقتباس) — سبب فشل
 *        «تعذر استخراج ملف الوسائط». النمط الجديد يقبل الصيغتين.
 *    (2) m3u8 على vromov مقيس يقبل أي مرجع (بلا/يادلاف/شيركلاودي —
 *        200 بالجميع) فالمسار السريع كافٍ؛ والموزّع الموحد ملاذٌ أوسع
 *        (أنماط packer + إنقاذ المتصفح الخفي) لأي مضيف قادم.
 *
 * بوسترات TMDB — كل شيء يعمل من مراكز البيانات بلا أي تحدي.
 */
object YadlovSite : SiteModule {
    override val id = "yadlov"
    override val title = "43 · يادلاف"
    override val tagline = "يادلاف — أفلام ومسلسلات فرنسية VF/VOSTFR"
    override val accentColor = 0xFF7E57C2
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.FRENCH

    override val browseTabs = listOf(
        BrowseTab("home", "الرئيسية"),
        BrowseTab("affiche", "في العرض"),
        BrowseTab("action", "أكشن"),
        BrowseTab("drama", "دراما"),
        BrowseTab("scifi", "خيال علمي"),
        BrowseTab("horror", "رعب"),
        BrowseTab("doc", "وثائقي")
    )

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + rules.domain.ifBlank { "yadlov.com" }

    /** بادئة المسار المقيسة (تُكتشف من الواجهة وتُخبَّأ 10 دقائق) */
    @Volatile
    private var cachedPrefix: String? = null
    @Volatile
    private var prefixAt: Long = 0

    /** ★ V1.0.22 — اكتشاف البادئة من robots.txt أولاً (الموثوق) */
    private suspend fun prefix(): String {
        cachedPrefix?.let { p ->
            if (System.currentTimeMillis() - prefixAt < 600_000L) return p
        }
        var found: String? = null
        withContext(Dispatchers.IO) {
            runCatching {
                val rb = Http.fetch(base() + "/robots.txt").body
                Regex("""Disallow:\s*/([0-9a-f]{5,12})/""").find(rb)?.groupValues?.get(1)
            }.getOrNull()?.let { found = it }
        }
        if (found == null) {
            val r = withContext(Dispatchers.IO) {
                runCatching { Http.fetch(base() + "/") }.getOrNull()
            }
            found = r?.body?.let { html ->
                Regex("""href=["']([0-9a-f]{5,12})["']""").find(html)?.groupValues?.get(1)
            }
        }
        val p = found ?: "e04fae1"
        cachedPrefix = p
        prefixAt = System.currentTimeMillis()
        return p
    }

    private suspend fun section() = "yadlov"

    private suspend fun homePath() = "/${prefix()}/home/yadlov"
    private suspend fun homeUrl() = base() + homePath() + "/"

    /** معرف التصنيف المقيس لكل تبويب */
    private fun catOf(tabId: String): Int = when (tabId) {
        "affiche" -> 29
        "action" -> 1
        "drama" -> 7
        "scifi" -> 11
        "horror" -> 9
        "doc" -> 26
        else -> 0
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        val url = when (tabId) {
            "home" -> {
                if (page > 1) return emptyList()
                homeUrl()
            }
            else -> base() + "/${prefix()}/c/${section()}/${catOf(tabId)}/${page - 1}"
        }
        val r = withContext(Dispatchers.IO) { Http.fetchWithRetry(url, homeUrl()) }
        if (!r.isOk) throw IllegalStateException("تعذر جلب قائمة يادلاف (HTTP ${r.code})")
        return parseCards(r.body)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        // نموذج البحث المقيس: POST searchword إلى مسار الواجهة
        val r = withContext(Dispatchers.IO) {
            Http.postForm(
                homeUrl(),
                mapOf("searchword" to q),
                referer = homeUrl()
            )
        }
        if (!r.isOk) throw IllegalStateException("تعذر البحث في يادلاف (HTTP ${r.code})")
        return parseCards(r.body)
    }

    /** بطاقات a.trend-card / a.film-card (قياس الواجهة والتصنيفات) */
    internal fun parseCards(html: String, baseUri: String = "https://yadlov.com/"): List<CatalogItem> {
        val doc = Jsoup.parse(html, baseUri)
        val anchors = doc.select("a.trend-card[href], a.film-card[href]")
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in anchors) {
            val href = a.absUrl("href").substringBefore("#")
            if (!href.contains("/b/") || out.containsKey(href)) continue
            var title = a.selectFirst(".trend-card-title")?.text()?.trim().orEmpty()
            if (title.isBlank()) title = a.selectFirst(".film-card-title")?.text()?.trim().orEmpty()
            if (title.isBlank()) title = a.attr("title").trim()
            // ★ v75 — بطاقات نتائج بحث يادلاف: العنوان في img alt
            //   (بطاقات film-card نتائج البحث بلا عنوان نصي — قياس حي)
            if (title.isBlank()) title = a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
            title = title.replace(Regex("""\s+"""), " ").trim()
            if (title.isBlank()) continue
            val poster = a.selectFirst("img")?.attr("abs:src")
                ?.takeIf { it.startsWith("http") }
            val note = a.selectFirst(".trend-card-cat")?.text()
                ?.replace(Regex("""\s+"""), " ")?.trim()
                ?.takeIf { it.isNotBlank() }
            val isSeries = note?.contains("Série") == true ||
                title.contains(Regex("""\bS\d+\b|Saison"""))
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = if (isSeries) ItemType.SERIES else ItemType.MOVIE,
                note = note
            )
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val r = withContext(Dispatchers.IO) { Http.fetchWithRetry(item.url, homeUrl()) }
        if (!r.isOk) {
            throw IllegalStateException("تعذر جلب صفحة العمل (HTTP ${r.code}) — ${Http.short(item.url)}")
        }
        val doc = Jsoup.parse(r.body, item.url)

        val title = doc.selectFirst(".film-detail-title")?.text()
            ?.trim()?.takeIf { it.isNotBlank() }
            ?: item.title
        val plot = doc.selectFirst(".film-detail-synopsis")?.text()
            ?.trim()?.takeIf { it.length > 10 }
        val poster = item.posterUrl?.takeIf { it.startsWith("http") }
            ?: doc.selectFirst(".film-detail-poster img")?.attr("abs:src")
                ?.takeIf { it.startsWith("http") }

        // المشغّل: إطار #film-player + أي إطارات مضيف أخرى غير إعلانية
        //  ★ v63 — النوع من الموزّع الموحد دوماً (كان sharecloudy يوسم
        //  HLS خطأً وهو صفحة تضمين يُفكّ لاحقاً — قياس vromov الحي)
        val servers = LinkedHashMap<String, VideoSource>()
        for (frame in doc.select("iframe[src]")) {
            val src = frame.attr("abs:src").trim().substringBefore("#")
            if (!src.startsWith("http")) continue
            if (JwPlayerExtractor.isAdLink(src)) continue
            // إطارات نفس الموقع (تنقل/بحث) ليست مشغلات
            val host = runCatching { java.net.URI(src).host?.lowercase() }.getOrNull().orEmpty()
            if (host.isBlank() || host.endsWith("yadlov.com")) continue
            if (servers.containsKey(src)) continue
            val hostName = host.removePrefix("www.").substringBefore('.')
            servers[src] = VideoSource(
                id = "$id:${servers.size}",
                label = "سيرفر ${servers.size + 1}" +
                    (if (hostName.isNotBlank()) " · $hostName" else ""),
                quality = null,
                url = src,
                kind = EmbedResolver.kindOf(src),
                note = item.url
            )
            if (servers.size >= 8) break
        }
        if (servers.isEmpty()) {
            throw IllegalStateException("لا مشغّلات في صفحة العمل — ${Http.short(item.url)}")
        }
        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster,
            sources = servers.values.toList(),
            isSeries = item.type == ItemType.SERIES
        )
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — sharecloudy: jwplayer بملف m3u8 مكشوف
    // ═══════════════════════════════════════════════════════════

    /**
     * ★ v63 — أنماط استخراج الوسائط من صفحة sharecloudy (قياس vromov
     * الحي): كائن JS بمفتاح عارٍ — `sources: [ { file: "https://vro….m3u8"` —
     * بالصيغتين المقتبسة والعارية، وتخطي روابط الإعلانات.
     */
    internal val mediaFilePatterns = listOf(
        Regex("""sources\s*:\s*\[\s*\{\s*["']?(?:file|src)["']?\s*:\s*["'](https?://[^"']+)"""),
        Regex(""""?file"?\s*[:=]\s*["']?(https?://[^\s"'<>]+\.(?:m3u8|mp4|mkv)[^\s"'<>]*)""")
    )

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        val host = runCatching { java.net.URI(source.url).host?.lowercase() }.getOrNull().orEmpty()
        if (host.contains("sharecloudy") || host.contains("dotrab") ||
            host.contains("vromov")
        ) {
            val r = withContext(Dispatchers.IO) {
                Http.fetchWithRetry(source.url, source.note ?: homeUrl())
            }
            if (r.isOk) {
                for (pat in mediaFilePatterns) {
                    for (m in pat.findAll(r.body)) {
                        val u = m.groupValues[1]
                        if (JwPlayerExtractor.isAdLink(u)) continue
                        // vromov مقيس يقبل أي مرجع — نرسل مرجع صفحة التضمين
                        return JwPlayerExtractor.toLink(u, source.url)
                    }
                }
            }
            // ملاذ الموزّع الموحد: أنماط أوسع (packer/MDCore) + إنقاذ المتصفح الخفي
            return EmbedResolver.resolve(source, source.note ?: homeUrl())
        }
        return EmbedResolver.resolve(source, source.note ?: homeUrl())
    }
}
