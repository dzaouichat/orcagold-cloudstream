package com.orcagold.core.data.sites.taxinema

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.net.URLDecoder

/**
 * ★★ v52 — المصدر 23 (طلب المستخدم 2026-10-28): تاكسي السيما —
 * b.txcima.com (ووردبريس بثيم YourColor/Cimaclub — قياس حي كامل
 * 2026-10-28 بلا أي حماية):
 *
 *  - البطاقات: ul.CimaclubBlocks#FilteringBlocks > div.SMallBloca
 *    [data-id] > a[href][title] فيها:
 *      div.MainDataBlock div.Number (شارة «حلقة N» — للأفلام غائبة
 *      أو تحمل الجودة) + div.BlockThumb img[data-src] (بوستر lazy
 *      347x520) + h2 (العنوان) + li.CategoryItem (التصنيف)
 *  - الأقسام: مسارات الفئات + ترقيم ووردبريس /page/N/ (قياس:
 *    /series/ صفحة 1 فيها 30 بطاقة وصفحة 2 فيها 40 بمحتوى مختلف)
 *  - البحث: /?s={q} (قياس «conan» — بطاقات SMallBloca نفسها)
 *  - المسلسل: /series/{slug}/ — حلقاته بطاقات SMallBloca داخل
 *    الصفحة نفسها (شارة حلقة N في div.Number) وكل حلقة صفحة
 *    مستقلة «مسلسل-{العمل}-الحلقة-{N}»
 *  - صفحة الفيلم/الحلقة: h1 (العنوان) + p.Description (القصة) +
 *    زر «مشاهدة و تحميل» → {slug}/watch/
 *  - صفحة المشاهدة {slug}/watch/: div.ServersTitle ul > li[data-url=
 *    "رابط المضيف"] واسم السيرفر نص li («سيرفر #1»…) + إطار
 *    ServerEmbed يُملأ من data-url
 *  - المضيفون المقيسون (كلهم عائلات الموزّع الموحد): vidmoly.biz ·
 *    uqload.vc · stmruby.com · streamwish.to · vidaraa.cc ·
 *    byseraguci.com (+ روابط تحميل أخت للمشاهدة — تُتجاهل)
 */
object TaxiCimaSite : SiteModule {

    override val id = "taxinema"
    // ★ v54 — 22 بعد حذف سيما ناو بطلب المستخدم وإعادة الترقيم
    override val title = "27 · تاكسي السيما"
    // ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم
    override val tagline = "أفلام ومسلسلات وبرامج"
    override val accentColor = 0xFFE5484D

    override val browseTabs = listOf(
        // ★★★ V1.0.48 — مسارات المسلسلات الحقيقية (قياس حي 2026-11-19)
        BrowseTab("series", "مسلسلات عربية"),
        BrowseTab("series_turkish", "مسلسلات تركية"),
        BrowseTab("series_anime", "مسلسلات أنمي"),
        BrowseTab("series_asian", "مسلسلات آسيوية"),
        BrowseTab("series_indian", "مسلسلات هندية"),
        BrowseTab("foreign", "أفلام أجنبية"),
        BrowseTab("arabic", "أفلام عربية"),
        BrowseTab("turkish", "أفلام تركية"),
        BrowseTab("anime", "أفلام أنمي"),
        BrowseTab("indian", "أفلام هندية"),
        BrowseTab("programs", "برامج")
    )

    /**
     * ★★★ V1.0.30 — قياس حي 2026-11-15 (سجل sid9s8x): الموقع هاجر من
     *   txc.txcima.com إلى 1xb.txcima.com بقالب YourColor_2026 — مسارات
     *   الأقسام القديمة كلها ترد 404 (16B). المسارات الجديدة المقيسة:
     *   الأفلام تحت /all-movies/{slug}/ والمسلسلات سلافتها العربية
     *   مباشرة، و/series/ أحدث المسلسلات. البحث ?s= يظل يعمل (يُوجَّه
     *   تلقائياً إلى 1xb) — نتائجه SMallBloca كالأقسام.
     */
    private val tabPaths = mapOf(
        // ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: «الأعمال متكررة
        //   في كل الأقسام والمسلسلات لا تجلب حلقاتها ولا مواسمها» — قياس
        //   حي اليوم: مسار /series/ صار يعرض نفس تغذية الأفلام (42 بطاقة
        //   فيلم) ومسار مسلسلات-اجنبي يحوّل إلى /all-movies/ — بينما
        //   مسارات المسلسلات العربية/التركية/الأنمي/الهندية/الآسيوية
        //   تعرض حلقات مسلسلات حقيقية (بطاقات «مسلسل … الحلقة N»).
        //   أصبحت الأقسام: مسلسلات عربية/تركية/أنمي/آسيوية + الأفلام
        //   كما هي (اجنبي/عربي/تركي/أنمي/هندي/برامج) — لا تكرار بعدها
        "series" to "/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b9%d8%b1%d8%a8%d9%8a/",
        "series_turkish" to "/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a/",
        "series_anime" to "/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d9%86%d9%85%d9%8a/",
        "series_asian" to "/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d8%b3%d9%8a%d9%88%d9%8a/",
        "series_indian" to "/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%87%d9%86%d8%af%d9%8a/",
        "foreign" to "/all-movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a/",
        "arabic" to "/all-movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b9%d8%b1%d8%a8%d9%8a/",
        "turkish" to "/all-movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%aa%d8%b1%d9%83%d9%8a/",
        "anime" to "/all-movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d9%86%d9%85%d9%8a/",
        "indian" to "/all-movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%87%d9%86%d8%af%d9%8a/",
        "programs" to "/%d8%a8%d8%b1%d8%a7%d9%85%d8%ac-%d8%aa%d9%84%d9%81%d8%b2%d9%8a%d9%88%d9%86%d9%8a%d8%a9/"
    )

    // ★ V1.0.30 — القالب الجديد على 1xb.txcima.com (txc يوجِّه إليه) —
    //   بطاقة العمل ما زالت div.SMallBloca (الفاكّ لا يتغير)
    private const val DOMAIN = "1xb.txcima.com"
    private fun base() = "https://$DOMAIN"
    private fun home() = base() + "/"

    private const val MAX_SERVERS = 10
    private const val MAX_CARDS = 90

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = tabPaths[tabId] ?: return emptyList()
        val url = if (page <= 1) base() + path
        else base() + path.trimEnd('/') + "/page/$page/"
        return parseCards(fetchPage(url), url).take(MAX_CARDS)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val url = base() + "/?s=" + URLEncoder.encode(query.trim(), "UTF-8")
        return parseCards(fetchPage(url), url)
    }

    private suspend fun fetchPage(url: String): String =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = Http.fetch(url, referer = home())
                // ★ v53 — الأعمال المحذوفة تُحوَّل إلى /signup/ (قياس حي
                //   2026-10-28: حلقة The Traitors Telugu من لوغ بناء 52 —
                //   رد 200 بصفحة تسجيل فُسّرت خطأً كتفاصيل للعمل وعنوانها
                //   «Taxi Elcima» اسم الموقع!) — صفحة فارغة = لا تفاصيل
                if (r.isOk && !r.finalUrl.contains("/signup")) r.body else ""
            }.getOrDefault("")
        }

    /**
     * بطاقات SMallBloca: مرساة العمل تحمل href+title والبوستر في
     * img[data-src] والعنوان كذلك في h2 — النوع من المسار:
     * /series/ مسلسل، و«الحلقة-N» في المسار حلقة، وما عداهما فيلم.
     */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        // ★★★ V1.0.48 — بطاقات الحلقات تُركن جانباً (سجل snr1di5:
        //   «المسلسلات لا تجلب حلقاتها ولا مواسمها» — أقسام المسلسلات
        //   تعرض كل حلقة بطاقة مستقلة فتظهر الحلقات مبعثرة؛ الآن تُجمع
        //   حلقات العمل الواحد في بطاقة مسلسل واحدة تفتح صفحته وتستخرج
        //   حلقاته كاملة من صفحة الحلقة نفسها (روابط الحلقات الشقيقة
        //   موجودة في كل صفحة حلقة))
        val episodeCards = ArrayList<CatalogItem>()
        for (block in doc.select("div.SMallBloca")) {
            val a = block.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim().substringBefore("#").trimEnd('/')
            if (!href.startsWith("http") || !href.contains("txcima.com")) continue
            if (href.endsWith("/series") || href.endsWith("/series/")) continue
            if (out.containsKey(href)) continue
            var title = a.attr("title").trim()
            if (title.isBlank()) title = block.selectFirst("h2")?.text()?.trim().orEmpty()
            if (title.isBlank()) title = a.selectFirst("h2")?.text()?.trim().orEmpty()
            if (title.isBlank()) continue
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:data-src")?.takeIf { it.startsWith("http") }
                ?: img?.attr("abs:src")?.takeIf {
                    it.startsWith("http") && !it.startsWith("data:")
                }
            val card = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = poster,
                type = typeOf(href)
            )
            if (card.type == ItemType.EPISODE) {
                if (episodeCards.none { it.url == href }) episodeCards += card
            } else {
                out[href] = card
            }
        }
        // تجميع الحلقات في بطاقة مسلسل واحدة لكل عمل
        val works = LinkedHashMap<String, CatalogItem>()
        for (c in episodeCards) {
            val work = workNameOf(c.title)
            if (work.isBlank()) continue
            if (!works.containsKey(work)) {
                works[work] = c.copy(
                    title = work,
                    type = ItemType.SERIES
                )
            }
        }
        return out.values.toList() + works.values.toList()
    }

    /** ★★★ V1.0.48 — اسم العمل من عنوان الحلقة (يُقتطع عند مؤشر الحلقة/الموسم) */
    private fun workNameOf(title: String): String {
        var t = com.orcagold.core.data.TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return com.orcagold.core.data.TitleCleaner.cleanTitle(t).trim()
    }

    /** لاحقة «| تاكسي السيما» تنظف من العناوين */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("\\s*[|–-]\\s*تاكسي السيما\\s*$"), "")
        .trim()

    private fun typeOf(url: String): ItemType {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return when {
            dec.contains("/series/") -> ItemType.SERIES
            Regex("""الحلقة[-_(\s]*\d""").containsMatchIn(dec) -> ItemType.EPISODE
            dec.contains("مسلسل") -> ItemType.EPISODE
            else -> ItemType.MOVIE
        }
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val html = fetchPage(item.url)
        if (html.isBlank()) {
            // ★ v53 — يشمل الأعمال المحذوفة (تحويل /signup/) — رسالة صادقة
            return DetailInfo(
                item = item,
                sourcesNote = "هذا العمل لم يعد متاحاً في موقع المصدر (حُذف أو أُوقف) — جرّب عملاً آخر"
            )
        }
        val doc = Jsoup.parse(html, item.url)

        // الوسوم: العنوان من h1 ثم og:title — والقصة p.Description
        var title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.length > 1 } ?: item.title
        // ★ v53 — حارس العنوان موسّع: كان مطابقة تامة تفوت الصيغة
        //   المزدوجة «Taxi Elcima تاكسىالسيما» (قياس لوغ بناء 52)
        if (title.contains("Taxi Elcima") || title.contains("تاكسي السيما")) title = item.title
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.startsWith("http") } ?: item.posterUrl
        val plot = doc.selectFirst("p.Description")?.text()?.trim()
            ?.takeIf { it.length > 10 }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.trim()?.takeIf { it.length > 10 }

        // مسلسل؟ حلقاته بطاقات SMallBloca في صفحته (شارة حلقة N)
        if (item.type == ItemType.SERIES || item.url.contains("/series/")) {
            val episodes = extractEpisodes(doc, item.url)
            if (episodes.isNotEmpty()) {
                return DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    episodes = episodes,
                    isSeries = true
                )
            }
            // مسلسل بلا حلقات بعد — سيرفرات الصفحة إن وجدت وإلا ملاحظة
            val sources = collectServers(item.url, html)
            return if (sources.isNotEmpty()) {
                DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot, posterUrl = poster,
                    sources = sources, isSeries = false
                )
            } else DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot, posterUrl = poster, isSeries = true,
                sourcesNote = "لم تُرفع حلقات هذا العمل بعد في موقع المصدر — جرّب لاحقاً"
            )
        }

        // فيلم/حلقة: السيرفرات من صفحة {slug}/watch/
        val sources = collectServers(item.url, html)
        return DetailInfo(
            item = item.copy(title = cleanTitle(title)),
            plot = plot,
            posterUrl = poster,
            sources = sources,
            isSeries = false,
            sourcesNote = if (sources.isEmpty())
                "لا سيرفرات مشاهدة لهذا العمل في موقع المصدر — جرّب عملاً آخر" else null
        )
    }

    /**
     * حلقات المسلسل: بطاقات SMallBloca داخل صفحة السلسلة — رقم
     * الحلقة من شارة div.Number (em «حلقة» + span الرقم) ثم من
     * مسار الحلقة «الحلقة-N» (بأي ترميز).
     */
    private fun extractEpisodes(doc: org.jsoup.nodes.Document, seriesUrl: String): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        val core = coreSlug(seriesUrl)
        for (block in doc.select("div.SMallBloca")) {
            val a = block.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim().substringBefore("#").trimEnd('/')
            if (!href.startsWith("http") || !href.contains("txcima.com")) continue
            if (href == seriesUrl.trimEnd('/')) continue
            val dec = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
            // حلقات العمل نفسه فقط: مسارها يحمل «الحلقة» واسم العمل
            if (!Regex("""الحلقة[-_(\s]*\d""").containsMatchIn(dec)) continue
            if (core.length > 3 && !dec.contains(core)) continue
            if (out.containsKey(href)) continue
            val num = a.selectFirst("div.Number span")?.text()?.trim()?.toIntOrNull()
                ?: a.selectFirst("div.Number")?.text()?.trim()
                    ?.let { Regex("""(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                ?: Regex("""الحلقة[-_(\s]*(\d+)""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
                ?: (out.size + 1)
            out[href] = EpisodeRef(number = num, label = "الحلقة $num", url = href)
        }
        return out.values.sortedBy { it.number }
    }

    /** السلافة الجوهرية لاسم العمل (أطول مقطع حرفي بالسلافة) */
    private fun coreSlug(url: String): String {
        val slug = url.trimEnd('/').substringAfterLast('/')
        val dec = runCatching { URLDecoder.decode(slug, "UTF-8") }.getOrDefault(slug)
        return dec.replace(Regex("""[-_]?(الحلقة|الموسم|مترجم?|مدبلج)[-_\d]*.*$"""), "")
            .replace(Regex("""^\d+[-_]"""), "")
            .trim()
    }

    /**
     * سيرفرات {slug}/watch/: li[data-url] بأسمائها النصية
     * («سيرفر #1») — قياس 2026-10-28 (vidmoly/uqload/stmruby/
     * streamwish/vidaraa/byseraguci). روابط التحميل ul الأخت
     * تُتجاهل (المشاهدة تكفي).
     */
    private suspend fun collectServers(pageUrl: String, pageHtml: String): List<VideoSource> {
        val watchUrl = pageUrl.trimEnd('/') + "/watch/"
        val watchHtml = fetchPage(watchUrl)
        val html = watchHtml.ifBlank { pageHtml }
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, watchUrl)
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        // (1) قائمة السيرفرات li[data-url]
        for (li in doc.select(".ServersTitle li[data-url], ul li[data-url]")) {
            // ★ v73 — قياس 2026-11-07: الصفحات الحديثة تحمل كل سيرفراتها
            //   ببروتوكول نسبي //host/path — كانت تُسقط كلها بالفحص أدناه
            //   فيخسر العمل 5/6 سيرفراته (قياس «علي كارا») — نطبّعها إلى https
            var embed = li.attr("data-url").trim()
            if (embed.startsWith("//")) embed = "https:$embed"
            if (!embed.startsWith("http") || !seen.add(embed)) continue
            val name = li.text().trim().ifBlank { "سيرفر ${out.size + 1}" }
            out += VideoSource(
                id = "$id:${out.size}",
                label = "سيرفر ${out.size + 1}",
                quality = name.take(12),
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = watchUrl
            )
            if (out.size >= MAX_SERVERS) break
        }
        // (2) احتياط: إطار المشغل الممتلئ في الصفحة (إن كانت watch نفسها)
        if (out.isEmpty()) {
            for (f in doc.select(".ServerEmbed iframe[src], iframe[src]")) {
                val src = f.attr("abs:src").trim().substringBefore("#")
                if (!src.startsWith("http") || !seen.add(src)) continue
                if (src.contains("txcima.com")) continue
                out += VideoSource(
                    id = "$id:${out.size}",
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
            h.contains("vidmoly") -> 0
            h.contains("byse") -> 1
            h.contains("streamwish") -> 2
            h.contains("stmruby") || h.contains("streamruby") -> 3
            h.contains("vidara") -> 4
            h.contains("uqload") -> 5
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
