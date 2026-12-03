package com.orcagold.core.data.sites.fosta

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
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
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.72 — المصدر 58 (مستقل بذاته — لا يُخلط بأي مصدر آخر
 * ولا بأي سيرفر مشترك): فوستا TV ffosta-tv.lol — قياس حي كامل
 * 2026-11-22 (كل المسارات أدناه مقيسة 200):
 *
 * البنية (PHP Melody بقالب fostatv — بلا أي حماية/تحدي — كل
 * الطلبات 200 مباشرة حتى من مراكز البيانات):
 *  - الرئيسية: / (بطاقات فيلم watch.php?vid={9hex} +
 *    شريط مسلسلات view-serie.php?name={slug})
 *  - القوائم المُقاسة:
 *      /moslslat.php?page=N      → المسلسلات (بطاقات view-serie،
 *                                   مُرقّمة — ص2 مقيسة بمحتوى مختلف)
 *      /newvideos.php             → جديد الأفلام (بطاقات watch.php)
 *      /topvideos.php             → الأكثر مشاهدة
 *      /category.php?cat={slug}   → الأقسام (أفلام عربية، مسلسلات
 *                                   كاملة، مدبلجة…)
 *  - البحث المُقاس: /search.php?keywords={q} —
 *    (schema.org SearchAction يعلن keywords حرفياً؛ صيغة query
 *    ترد 200 بلا نتائج — keywords حصراً)
 *  - بطاقة الفيلم: <a href="watch.php?vid={id}" title="…"> +
 *    img[data-echo="uploads/thumbs/{id}-1.jpg"] (بوستر تأجيلي —
 *    src عنصر echo-lzld.png الافتراضي يجب تجاهله)
 *  - بطاقة المسلسل: <a class="inner" href="/view-serie.php?name=
 *    {slug}" title="…"> + div.seriesThumb div.imgBg[style*=url]
 *    (بوستر خلفية CSS) — وربما نمط قائمة moslslat: بطاقات
 *    pm-video-thumb بعنوان data-echo كذلك
 *  - صفحة المسلسل view-serie.php?name={slug}: حلقات
 *    <a href="watch.php?vid={vid}" title="…الحلقة N…"> (خمسين
 *    خمسين: 15 حلقة مقيسة) — أرقام الحلقات من العنوان العربي
 *  - صفحة المشاهدة watch.php?vid={vid}: غلاف BiBplayer (بوستر
 *    + زر تشغيل) — المشغّل الحقيقي في /play.php?vid={vid} نفسه
 *  - ★ صفحة السيرفرات play.php?vid={vid} (القلب): قائمة
 *    #pm-servers ul.WatchList li[data-embed-url="https://…"]
 *    والاسم المرئي داخل <strong> — المُقاس حياً (فيلم Frostbite):
 *    1vid / Vk / Ok / Vidmoly / Bysesukior / Voe / Okstream /
 *    Mp4plus / Vidoba / Uqload / Mp4upload / Mixdrop / Playmogo
 *    (Hgcloud) — كلها عائلات موزّعنا الموحد (packer/Byse/WebView/
 *    Dood/StreamHG) ما عدا okstream (عائلة POST /dl مثل uqload)
 *    وbysesukior (عائلة Byse SPA — BYSE_HOSTS تغطيها) و1vid/vidoba/
 *    mp4plus (packer مقيس — eval(function(p,a,c,k,e,d) في
 *    الصفحة) وokstream.online (صفحة /dl بform op=embed
 *    file_code — نفس بنية uqload مقيسة في التطبيق)
 *  - إطارات مباشرة إن وُجدت iframe[src] خارجية تُجمع احتياطاً.
 */
object FostaSite : SiteModule {

    override val id = "fosta"
    override val title = "33 · فوستا TV"
    override val tagline = "أفلام ومسلسلات عربية وأجنبية مترجمة"
    override val accentColor = 0xFFE91E63

    override val browseTabs = listOf(
        BrowseTab("movies", "أحدث الأفلام"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("top", "الأكثر مشاهدة"),
        BrowseTab("arabic", "أفلام عربية"),
        BrowseTab("dubbed", "أفلام مدبلجة"),
    )

    private val tabPaths = mapOf(
        "movies" to "/newvideos.php",
        "series" to "/moslslat.php",
        "top" to "/topvideos.php",
        "arabic" to "/category.php?cat=1aflam-3araby",
        "dubbed" to "/category.php?cat=Dubbed-Movies",
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() =
        "https://" + (rules.domain.ifBlank { "ffosta-tv.lol" }).trimEnd('/')
    private fun home() = base() + "/"

    // ═══════════════════════════════════════════════════════════
    //  الجلب (موقع مفتوح — مباشر دائماً، هبوط متصفح احتياطي)
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String {
        val direct = runCatching { Http.fetch(url, referer = home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank()
        ) return direct.body
        return runCatching {
            com.orcagold.core.extract.WebViewFetch.fetch(
                com.orcagold.core.shim.AppContext.instance, url
            )
        }.getOrDefault("")
    }

    // ═══════════════════════════════════════════════════════════
    //  القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            val url = if (page > 1) "${base()}$path&page=$page" else base() + path
            parseCards(fetchPage(url))
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "${base()}/search.php?keywords=$q" +
                if (page > 1) "&page=$page" else ""
            parseCards(fetchPage(url))
        }

    /** فك بطاقات PHP Melody من أي صفحة قائمة/بحث:
     *  بطاقة فيلم: li.col-* > div.thumbnail > div.pm-video-thumb >
     *    a[href*=watch.php][title] + img[data-echo]
     *  بطاقة مسلسل (شريط الشروع أو القوائم): a.inner[href*=view-serie]
     *    + ribbon span (العنوان) + seriesThumb imgBg (بوستر CSS)
     *  وروابط view-serie داخل قوائم moslslat بنمط pm-video-thumb كذلك. */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()

        // (أ) بطاقات القوائم القياسية (thumbnail/pm-video-thumb)
        for (thumb in doc.select("div.pm-video-thumb")) {
            val a = thumb.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim()
            if (href.isBlank()) continue
            val title = a.attr("title").trim().ifBlank {
                a.text().trim()
            }
            if (title.length < 2) continue
            val poster = thumb.selectFirst("img[data-echo]")
                ?.attr("data-echo")?.trim()?.takeIf { it.startsWith("http") }
                ?: thumb.selectFirst("img[data-src]")?.attr("data-src")?.trim()
                    ?.takeIf { it.startsWith("http") }
            if (out.containsKey(href)) continue
            out[href] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                posterUrl = absolutize(poster),
                url = href,
                type = if (href.contains("view-serie")) ItemType.SERIES
                    else if (href.contains("watch.php")) typeFromTitle(title)
                    else ItemType.MOVIE
            )
        }

        // (ب) بطاقات شريط المسلسلات (a.inner + ribbon + imgBg)
        if (out.values.none { it.type == ItemType.SERIES }) {
            for (inner in doc.select("a.inner[href*=view-serie]")) {
                val href = inner.attr("abs:href").trim()
                if (href.isBlank() || out.containsKey(href)) continue
                val title = inner.selectFirst("div.ribbon span")?.text()?.trim()
                    ?: inner.attr("title").trim().ifBlank { inner.text().trim() }
                if (title.length < 2) continue
                val bg = inner.selectFirst("div.imgBg")?.attr("style").orEmpty()
                val poster = Regex("""url\(['"]?([^'")]+)['"]?\)""").find(bg)
                    ?.groupValues?.get(1)?.trim()
                out[href] = CatalogItem(
                    siteId = id,
                    title = cleanTitle(title),
                    posterUrl = absolutize(poster),
                    url = href,
                    type = ItemType.SERIES
                )
            }
        }

        // (ج) احتياط: أي مرساة watch.php/view-serie.php بعنوان
        if (out.isEmpty()) {
            for (a in doc.select("a[href*=watch.php][title], a[href*=view-serie][title]")) {
                val href = a.attr("abs:href").trim()
                val title = a.attr("title").trim()
                if (href.isBlank() || title.length < 3 || out.containsKey(href)) continue
                out[href] = CatalogItem(
                    siteId = id,
                    title = cleanTitle(title),
                    posterUrl = null,
                    url = href,
                    type = if (href.contains("view-serie")) ItemType.SERIES
                        else typeFromTitle(title)
                )
            }
        }
        return out.values.toList()
    }

    /** نوع العمل من نص العنوان العربي («مسلسل …» = مسلسل) */
    private fun typeFromTitle(t: String): ItemType =
        if (t.startsWith("مسلسل") || t.contains("مسلسل ")) ItemType.SERIES
        else ItemType.MOVIE

    /** تنظيف البادئات والأغلفة النصية المكررة في العناوين */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("""^(?:فيلم|مسلسل)\s+"""), "")
        .replace(Regex("""\s+(?:مترجم|مدبلج|كامل|مترجمة|مدبلجة)\s+بجودة\s+عالية\s+.*$"""), "")
        .replace(Regex("""\s+مترجمة?$"""), "")
        .trim()
        .ifBlank { t }

    private fun absolutize(u: String?): String? =
        u?.takeIf { it.isNotBlank() }?.let {
            if (it.startsWith("http")) it
            else runCatching { URI(home()).resolve(it).toString() }.getOrNull()
        }

    // ═══════════════════════════════════════════════════════════
    //  التفاصيل
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#")
            val html = fetchPage(pageUrl)
                ?: throw IllegalStateException("تعذر جلب صفحة العمل — أعد المحاولة")
            val doc = Jsoup.parse(html, home())

            val title = Regex(
                """<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']"""
            ).find(html)?.groupValues?.get(1)?.trim()
                ?: doc.selectFirst("h1.title")?.text()?.trim()
                ?: item.title
            val poster = Regex(
                """<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']"""
            ).find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.startsWith("http") }
                ?: item.posterUrl
            val plot = Regex(
                """<meta[^>]*property=["']og:description["'][^>]*content=["']([^"']+)["']"""
            ).find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.length > 10 }

            // الحلقات — صفحة مسلسل view-serie: a[href*=watch.php][title]
            val eps = LinkedHashMap<String, EpisodeRef>()
            if (pageUrl.contains("view-serie")) {
                for (a in doc.select("a[href*=watch.php][title]")) {
                    val href = a.attr("abs:href").trim()
                    val label = a.attr("title").trim()
                    if (href.isBlank() || label.length < 3) continue
                    if (eps.containsKey(href)) continue
                    val n = Regex("""الحلقة\s*(\d{1,3})""").find(label)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    val s = Regex("""(?:الموسم|Season)\s*(\d{1,2})""", RegexOption.IGNORE_CASE)
                        .find(label)?.groupValues?.get(1)?.toIntOrNull()
                    eps[href] = EpisodeRef(
                        number = n ?: eps.size + 1,
                        label = label.take(70),
                        url = href,
                        season = s
                    )
                }
            }

            // السيرفرات — قلب المصدر: play.php?vid= يحمل قائمة pm-servers
            // li[data-embed-url] بأسماء <strong> المرئية
            val sources = ArrayList<VideoSource>()
            val vid = Regex("""[?&]vid=([A-Za-z0-9]{6,12})""").find(pageUrl)
                ?.groupValues?.get(1)
            if (vid != null) {
                val playHtml = fetchPage("${base()}/play.php?vid=$vid")
                if (playHtml.isNotBlank()) {
                    val pdoc = Jsoup.parse(playHtml, home())
                    for (li in pdoc.select("li[data-embed-url]")) {
                        val emb = li.attr("data-embed-url").trim()
                        if (!emb.startsWith("http")) continue
                        val name = li.selectFirst("strong")?.text()?.trim()
                            ?.ifBlank { null } ?: hostLabel(emb)
                        if (sources.none { it.url == emb }) {
                            sources += VideoSource(
                                id = "$id:play:${sources.size}",
                                label = name,
                                url = emb,
                                kind = EmbedResolver.kindOf(emb),
                                note = pageUrl
                            )
                        }
                    }
                    // احتياط: إطارات مباشرة في play.php
                    for (fr in pdoc.select("iframe[src]")) {
                        val emb = fr.attr("abs:src").trim()
                        if (!emb.startsWith("http") || emb.contains(base()) &&
                            !emb.contains("/play.php")
                        ) continue
                        if (sources.none { it.url == emb }) {
                            sources += VideoSource(
                                id = "$id:ifr:${sources.size}",
                                label = "سيرفر ${sources.size + 1}",
                                url = emb,
                                kind = EmbedResolver.kindOf(emb),
                                note = pageUrl
                            )
                        }
                    }
                }
            }

            // فيلم (بلا play.php — إن فشل جلبه): إطارات watch.php مباشرة
            if (sources.isEmpty()) {
                for (fr in doc.select("iframe[src]")) {
                    val emb = fr.attr("abs:src").trim()
                    if (!emb.startsWith("http")) continue
                    if (sources.none { it.url == emb }) {
                        sources += VideoSource(
                            id = "$id:ifr:${sources.size}",
                            label = hostLabel(emb),
                            url = emb,
                            kind = EmbedResolver.kindOf(emb),
                            note = pageUrl
                        )
                    }
                }
            }

            DetailInfo(
                item = item.copy(title = title, posterUrl = poster ?: item.posterUrl),
                plot = plot,
                posterUrl = poster,
                episodes = eps.values.toList(),
                sources = sources,
                isSeries = eps.isNotEmpty() || item.type == ItemType.SERIES
            )
        }

    /** اسم مضيف من الرابط (احتياط التسمية) */
    private fun hostLabel(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.")?.substringBefore(".") }
            .getOrNull()?.replaceFirstChar { it.uppercase() }
            ?: "سيرفر"

    // ═══════════════════════════════════════════════════════════
    //  الحل — الموزّع الموحد (مصدر مستقل لكن الحل عبر الموزّع
    //  الموحد فقط — لا يُخلط بأي مصدر آخر ولا يتشارك سيرفر معه)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val es = VideoSource(
                id = source.id,
                label = source.label,
                quality = source.quality,
                url = source.url,
                kind = EmbedResolver.kindOf(source.url),
                note = source.note ?: home()
            )
            EmbedResolver.resolve(es, home())
        }
}
