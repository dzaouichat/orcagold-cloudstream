package com.orcagold.core.data.sites.brstej

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.CardGuards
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
 * ★★★ V1.0.30 — المصدر الجديد (طلب المستخدم): برستيج —
 * brstej1.com/home03 (PHP Melody — قالب Prestige/echo — قياس حي
 * ★ V1.0.32: الموقع يحوّل الجهاز إلى المرآة brstej1.site — HOSTS يقبل الاثنين
 * ★ V1.0.33 (طلب المستخدم): قسمان رئيسان — «مسلسلات» prss7-2025&type=series
 *   ببطاقات الأعمال (a.pcg-series-card→series1.php · 167 صفحة) و«أفلام»
 *   movies2-2224&view=all (44 صفحة · 1043 فيلماً) · الحلقات تصاعدياً
 *   (الحلقة 1 أولاً) · البحث بترقيم صفحات · سيرفر hdup400 حزمة packer
 *   تفك إلى m3u8 بمرجس1.hdup400.com (قياس مباشر: 688 مقطعاً سليمة)
 * كامل 2026-11-15 من الخادم مباشرة بلا أي حماية):
 *
 *  - القوائم: cat03.php?cat={slug}&page=N — بطاقة العمل مرساة
 *    جامعة a[href*=video.php?vid=][title] داخل div.thumbnail
 *    ببادئة قالب تختلف بين الصفحات (قياس حي 2026-11-16 من سجل
 *    المستخدم sjgrs09: الرئيسية pgh- والأقسام pcg- وفهرس السلسلة
 *    pds-) — لهذا المحدد الجامع هو المرساة ذات السمات لا الغلاف
 *  - الأقسام المُقاسة من قائمة الموقع نفسه:
 *      مسلسلات عربية (arab8-2025) · اجنبية (english1-2025) ·
 *      تركية (ty9-2025) · هندية (2ind2-2025) · انمي (anmei) ·
 *      اسيوية (asia) · شامية (syy5-2025) ·
 *      افلام اجنبية (aflamajnby3-2024) · عربية (aflam02-2024) ·
 *      انمي (anime1) · هندية (hindi1-moviess) · تركية (turkish3-movies2024) ·
 *      برامج (tv4-2024)
 *  - البحث: search.php?keywords={q} — بطاقات article.prs-card >
 *    h3 > a[href*=video.php?vid=] (النص عنوان الحلقة)
 *  - صفحة الحلقة video.php?vid={id}:
 *      og:title/og:image/og:description للوسوم والقصة؛
 *      زر «عرض جميع الحلقات» href=series1.php?id={sid} يفتح فهرس
 *      الحلقات الكامل (article.pds-episode بأقسام مواسم
 *      section.pds-season#pds-season-{N} — قياس نصيبي وقسمتك:
 *      40 حلقة بموسم واحد)؛
 *  - السيرفرات: embed.php?vid={id} — iframe واحد (قياس: s1.hdup400.com
 *    عائلة packer المعروفة) — مضيف واحد لكل حلقة، وبقية الـiframe
 *    إعلانية (cloudflare) فتُستبعد
 *  - التجميع: عناوين الحلقات «مسلسل X الحلقة N …» تُجمَّع في بطاقة
 *    عمل واحدة (نفس درس إيفا/المصطبة) تفتح أحدث حلقة — الفهرس
 *    الكامل يُجلب من series1.php?id لصفحة الحلقة المرساة
 */
object BrstejSite : SiteModule {

    override val id = "brstej"
    override val title = "29 · برستيج"
    override val tagline = "برستيج — مسلسلات وأفلام"
    override val accentColor = 0xFF9333EA

    // ★★★ V1.0.33 — طلب المستخدم: قسمان رئيسان جميلان (مسلسلات كاملة
    //   ببطاقات الأعمال من prss7 · أفلام كلها من view=all) ثم الأقسام
    //   المتخصصة تبقى للاستزادة
    override val browseTabs = listOf(
        BrowseTab("series", "مسلسلات"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("arab_series", "مسلسلات عربية"),
        BrowseTab("english_series", "مسلسلات أجنبية"),
        BrowseTab("turkish_series", "مسلسلات تركية"),
        BrowseTab("shami_series", "مسلسلات شامية"),
        BrowseTab("indian_series", "مسلسلات هندية"),
        BrowseTab("anime_series", "مسلسلات أنمي"),
        BrowseTab("asian_series", "مسلسلات آسيوية"),
        BrowseTab("english_movies", "أفلام أجنبية"),
        BrowseTab("arabic_movies", "أفلام عربية"),
        BrowseTab("anime_movies", "أفلام أنمي"),
        BrowseTab("turkish_movies", "أفلام تركية"),
        BrowseTab("indian_movies", "أفلام هندية"),
        BrowseTab("programs", "برامج")
    )

    /** مسارات الأقسام المقيسة من قائمة الموقع (cat03.php?cat=) */
    private val tabPaths = mapOf(
        "arab_series" to "arab8-2025",
        "english_series" to "english1-2025",
        "turkish_series" to "ty9-2025",
        "shami_series" to "syy5-2025",
        "indian_series" to "2ind2-2025",
        "anime_series" to "anmei",
        "asian_series" to "asia",
        "english_movies" to "aflamajnby3-2024",
        "arabic_movies" to "aflam02-2024",
        "anime_movies" to "anime1",
        "turkish_movies" to "turkish3-movies2024",
        "indian_movies" to "hindi1-moviess",
        "programs" to "tv4-2024"
    )

    // الأفلام قسم جامع مُقاس (movies2-2224) — view=all: كل الأفلام (1043)
    private const val MOVIES_PATH = "movies2-2224"
    // ★ V1.0.33 — فهرس المسلسلات ببطاقات الأعمال (قياس: prss7-2025
    //   بـ167 صفحة — نفس فهرس الموقع الرسمي)
    private const val SERIES_PATH = "prss7-2025"

    // ★ V1.0.36 — صيانة 2026-11-17 (قياس حي): brstej1.com يحوّل إلى
    //   brstej.monster وكل مسارات /home03/ هناك ترجع 404 — القوائم
    //   تُقدَّم من جذر monster مباشرة (cat03.php?cat=prss7-2025 سليمة
    //   بـ9 بطاقات pcg-series-card وmovies2-2224 بـ49 بطاقة video.php)
    // ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: monster صار
    //   يحوّل إلى مرايا brstejj الجديدة (brstejj.lol تعرض القوائم
    //   وbrstejj.bond للبحث) — الجلب كان ينجح (200 · 139KB) لكن كل
    //   بطاقة تحمل نطاق brstejj.lol فترفضها isOurHost صامتاً = «0
    //   عنصر» في كل الأقسام. نضيف عائلة brstejj كاملة (الجذر نفسه
    //   يخدم cat03.php ببطاقات pcg-card حية — قياس مباشر اليوم)
    private const val DOMAIN = "brstejj.lol"
    /** مرايا مقبولة: brstejj.lol الحية + bond/monster والقديمتان (تحويل فقط) */
    private val HOSTS = setOf(
        DOMAIN, "brstejj.bond", "brstej.monster", "brstej1.com", "brstej1.site",
        // ★★★ V1.0.98 — الموقع هاجر إلى hd1.brstej.com (قياس 2026-11-25:
        //   brstejj.lol يرد 301 إليه دائماً) — مقبول ضمن العائلة
        "hd1.brstej.com"
    )
    /** ★★★ V1.0.98 — النطاق الحي من rules.json أولاً (أُرسل domains
     *   هناك)، واحتياط الكود brstejj.lol كما كان */
    private val rules get() = com.orcagold.core.data.RulesRepository
        .current(com.orcagold.core.shim.AppContext.instance).site(id)
    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return "https://$DOMAIN"
        return if (d.startsWith("http")) d else "https://$d"
    }
    private fun home() = base()

    private const val MAX_CARDS = 90
    private const val MAX_SERVERS = 8

    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host in HOSTS || HOSTS.any { host.endsWith(".$it") }
    }.getOrDefault(false)

    private suspend fun fetchPage(url: String): String =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = Http.fetch(url, referer = base())
                if (r.isOk) r.body else ""
            }.getOrDefault("")
        }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            // ★★★ V1.0.33 — طلب المستخدم: قسمان جميلان بدل الأقسام
            //   المتكررة — (قياس 2026-11-16):
            //   «أفلام» = movies2-2224&view=all — 1043 فيلماً بـ44 صفحة
            //   (24 بطاقة/صفحة — بطاقات pmc-card كاملة)
            //   «مسلسلات» = prss7-2025&type=series — بطاقات أعمال
            //   a.pcg-series-card[href*=series1.php?id=][title] (15/صفحة
            //   بـ167 صفحة) — عمل كامل ببطاقته بدل حلقات متفرقة مكررة
            when (tabId) {
                "movies" -> {
                    val url = "${base()}/cat03.php?cat=$MOVIES_PATH&view=all" +
                        if (page == 1) "" else "&page=$page"
                    groupCards(parseCards(fetchPage(url))).take(MAX_CARDS)
                }
                "series" -> {
                    val url = "${base()}/cat03.php?cat=$SERIES_PATH&type=series&page=$page"
                    parseSeriesCards(fetchPage(url))
                }
                else -> {
                    val cat = tabPaths[tabId] ?: return@withContext emptyList()
                    val url = if (page == 1) "${base()}/cat03.php?cat=$cat"
                    else "${base()}/cat03.php?cat=$cat&page=$page"
                    groupCards(parseCards(fetchPage(url))).take(MAX_CARDS)
                }
            }
        }

    /**
     * ★ V1.0.33 — بطاقات الأعمال من فهرس المسلسلات prss7: مرساة
     * a.pcg-series-card تحمل href=series1.php?id={sid} و@title اسم
     * العمل والبوستر img داخلها (قياس: 15 عملاً بالصفحة) — بطاقة
     * العمل تفتح فهرس حلقاته كاملاً من detail()
     */
    private fun parseSeriesCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a.pcg-series-card[href*=series1.php?id=]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("series1.php?id=")) continue
            var title = a.attr("title").trim()
            if (title.isBlank()) {
                title = a.selectFirst(".pcg-series-name")?.text()?.trim().orEmpty()
            }
            if (title.isBlank() || title.length < 2) continue
            if (out.containsKey(href)) continue
            val img = a.selectFirst("img[src]")
            val poster = img?.attr("abs:src")?.takeIf {
                it.startsWith("http") && (it.contains("/thumbs/") || it.contains("/articles/"))
            } ?: img?.attr("src")?.takeIf { it.startsWith("http") }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = ItemType.SERIES
            )
        }
        return out.values.toList()
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            // ★ V1.0.33 — البحث بترقيم صفحات (قياس 2026-11-16: «نصيب»
            //   15 نتيجة/صفحة وpage=2 تعمل — الكود القديم كان يقطع كل
            //   ما بعد الصفحة الأولى فظهر البحث «ناقصاً»)
            val url = base() + "/search.php?keywords=" +
                URLEncoder.encode(q, "UTF-8") +
                if (page == 1) "" else "&page=$page"
            groupCards(parseSearchCards(fetchPage(url)))
        }

    /**
     * ★ V1.0.31 — بطاقات القوائم بالمحدد الجامع المقيس: مرساة
     * a[href*=video.php?vid=] موجودة في كل قوالب الصفحات، والعنوان
     * في إحدى السمات الثلاث حسب القالب (قياس حي 2026-11-16 من سجل
     * المستخدم sjgrs09): المسلسلات @title (pcg-) · الأفلام
     * aria-label أو img alt (pmc-) · فهرس السلسلة @title (pds-) —
     * الاعتماد على غلاف pgh- وحده كان يفوّت صفحات الأقسام كلها
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a[href*=video.php?vid=]")) {
            val title = anchorTitle(a) ?: continue
            // الغلاف أقرب آب div.thumbnail (pcg-/pgh-) إن وجد — للبوستر
            val wrapper = a.parents().firstOrNull {
                it.tagName() == "div" && it.className().contains("thumbnail")
            } ?: a.parent() ?: a
            addCard(out, a.attr("abs:href"), title, wrapper)
        }
        return out.values.toList()
    }

    /** العنوان المقيس: title ثم aria-label ثم img[alt] ثم نص المرساة
     *  ★ V1.0.34 — نص المرساة صار يُرفض إن كان رقماً/مدةً خالصة (قياس
     *    بطاقات البحث prs-card: span.prs-duration «45:47» + span.prs-episode
     *    «22» داخل مرساة الصورة → «45:4722» عنواناً للعمل بدل h3 الحقيقي) */
    private fun anchorTitle(a: org.jsoup.nodes.Element): String? {
        a.attr("title").trim().takeIf { it.length >= 3 }?.let { return it }
        a.attr("aria-label").trim().takeIf { it.length >= 3 }?.let { return it }
        a.selectFirst("img[alt]")?.attr("alt")?.trim()
            ?.takeIf { it.length >= 3 && it != "alt" && !it.equals("برستيج", true) }?.let { return it }
        val t = a.text().trim().takeIf { it.length >= 3 } ?: return null
        // نص رقمي/مدة خالصة (45:47 · 22 · 45:4722) ليس عنواناً أبداً
        if (t.matches(Regex("""[\d:.,\s]{3,20}"""))) return null
        // «برستيج» اسم الموقع ليس عنوان عمل
        if (t.equals("برستيج", true)) return null
        return t
    }

    /** بطاقات البحث: article.prs-card — h3 > a نصه العنوان */
    private fun parseSearchCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        // مسار القوائم أولاً إن وجد (توحيد القوالب)
        parseCards(html).forEach { out[it.url] = it }
        for (art in doc.select("article.prs-card")) {
            val a = art.selectFirst("h3 a[href*=video.php?vid=]")
                ?: art.selectFirst("a[href*=video.php?vid=]") ?: continue
            // ★ V1.0.34 — نص h3 هو العنوان الحقيقي؛ مرساة الصورة تحمل
            //   spans المدة/الرقم فتنتج «45:4722» (قياس بطاقة قسمة وحب)
            val h3 = art.selectFirst("h3")?.text()?.trim()?.takeIf { it.length >= 5 }
            val t = h3 ?: anchorTitle(a)
            addCard(out, a.attr("abs:href"), t ?: "", art)
        }
        return out.values.toList()
    }

    private fun addCard(
        out: LinkedHashMap<String, CatalogItem>,
        href: String,
        titleText: String,
        card: org.jsoup.nodes.Element
    ) {
        val h = href.substringBefore("#").trim()
        if (!h.startsWith("http") || !isOurHost(h)) return
        if (!h.contains("video.php?vid=")) return
        if (out.containsKey(h)) return
        var title = titleText.trim()
        if (title.isBlank()) {
            title = card.selectFirst("h3, .pgh-simple-title")?.text()?.trim().orEmpty()
        }
        if (title.isBlank() || title.length < 3) return
        if (CardGuards.isNavTitle(title) || CardGuards.isNavUrl(h)) return
        // البوستر: img داخل الغلاف — uploads/thumbs (الأقسام) أو
        // uploads/articles (فهرس السلسلة pds-) كلاهما مُقاس
        val img = card.selectFirst("img[src]")
        val poster = img?.attr("abs:src")?.takeIf {
            it.startsWith("http") && (it.contains("/thumbs/") || it.contains("/articles/"))
        } ?: img?.attr("src")?.takeIf { it.startsWith("http") }
        out[h] = CatalogItem(
            siteId = id,
            title = cleanTitle(title),
            url = h,
            posterUrl = poster,
            type = typeOf(title)
        )
    }

    /** النوع من العنوان: «مسلسل/حلقة» = حلقة، ما عداه فيلم */
    private fun typeOf(title: String): ItemType = when {
        title.contains("مسلسل") && title.contains("حلقة") -> ItemType.EPISODE
        title.contains("مسلسل") -> ItemType.EPISODE
        else -> ItemType.MOVIE
    }

    /** بادئة «مشاهدة» تُقتلع من العناوين */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("^\\s*مشاهدة\\s+"), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // ★ V1.0.30 — تجميع الحلقات في بطاقة عمل واحدة
    // ═══════════════════════════════════════════════════════════

    /** اسم العمل من عنوان الحلقة — يُقتطع عند أول مؤشر حلقة/موسم */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        t = Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|فصل)[\s:._-]""").find(t)?.let { m ->
            t.substring(0, m.range.first)
        } ?: t
        for (p in listOf("مسلسل ", "انمي ", "فيلم ")) {
            if (t.startsWith(p)) { t = t.removePrefix(p).trim(); break }
        }
        // لواحق الجودة/الترجمة
        t = Regex("""\s+(?:مترجم|مترجمة|مدبلج|مدبلجة|كامل|HD|hd)\s*$""").replace(t, "")
        return TitleCleaner.cleanTitle(t).trim()
    }

    /** الأفلام مستقلة والحلقات مجموعة باسم العمل — تفتح أحدث حلقة */
    private fun groupCards(cards: List<CatalogItem>): List<CatalogItem> {
        val others = cards.filter { it.type != ItemType.EPISODE }
        val groups = LinkedHashMap<String, CatalogItem>()
        for (c in cards.filter { it.type == ItemType.EPISODE }) {
            val work = workNameOf(c.title)
            if (work.isBlank()) continue
            if (groups.containsKey(work)) continue
            groups[work] = CatalogItem(
                siteId = id,
                title = work,
                url = c.url,
                posterUrl = c.posterUrl,
                type = ItemType.SERIES
            )
        }
        return others + groups.values
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = fetchPage(item.url)
            if (html.isBlank()) {
                return@withContext DetailInfo(
                    item = item,
                    sourcesNote = "تعذر فتح هذا العمل في موقع برستيج — أعد المحاولة"
                )
            }
            val doc = Jsoup.parse(html, item.url)

            val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?.trim()?.takeIf { it.length > 1 } ?: item.title
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.trim()?.takeIf { it.length > 15 }

            // ★ V1.0.33 — بطاقة العمل (series1.php) تفتح فهرس حلقاتها
            //   مباشرة (قياس: أقسام pds-season/article.pds-episode)
            if (item.url.contains("series1.php?id=")) {
                val episodes = extractEpisodes(html)
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    episodes = episodes,
                    sources = emptyList(),
                    isSeries = episodes.isNotEmpty(),
                    sourcesNote = when {
                        episodes.isNotEmpty() ->
                            "اختر حلقة من فهرس الحلقات لعرض سيرفراتها"
                        else -> "لا حلقات منشورة لهذا العمل بعد في موقع برستيج"
                    }
                )
            }

            // فهرس الحلقات: زر «عرض جميع الحلقات» → series1.php?id=
            // (بطاقات الحلقات الكاملة للعمل — قياس نصيبي وقسمتك: 41 حلقة)
            val seriesAll = doc.selectFirst("a.pwr-series-all")?.attr("abs:href")
                ?.takeIf { it.contains("series1.php?id=") }
            val episodes = if (seriesAll != null) {
                extractEpisodes(fetchPage(seriesAll))
            } else emptyList()

            // السيرفرات: embed.php?vid= — iframe الوسائط (بقية
            // الإطارات إعلانية فتُستبعد)
            val sources = collectServers(item.url)

            if (episodes.isEmpty() && sources.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    isSeries = false,
                    sourcesNote = "لا سيرفرات مشاهدة لهذا العمل في موقع برستيج — جرّب عملاً آخر"
                )
            }

            DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                episodes = episodes,
                sources = sources,
                isSeries = episodes.isNotEmpty(),
                sourcesNote = when {
                    sources.isNotEmpty() -> null
                    episodes.isNotEmpty() ->
                        "اختر حلقة من فهرس الحلقات لعرض سيرفراتها"
                    else -> null
                }
            )
        }

    /**
     * ★ V1.0.31 — حلقات صفحة series1.php: أقسام مواسم
     * section.pds-season#pds-season-{N} (الموسم من المعرف مباشرة —
     * أصدق من تخمين العنوان) وكل حلقة article.pds-episode >
     * h4 > a[href*=video.php?vid=][title] (قياس نصيبي وقسمتك:
     * 40 حلقة بموسم واحد) — مع احتياط المرساة الجامعة للقوالب الأخرى
     */
    private fun extractEpisodes(html: String): List<EpisodeRef> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, EpisodeRef>()

        fun seasonOfSection(sec: org.jsoup.nodes.Element?): Int? =
            sec?.id()?.substringAfter("pds-season-", "")?.toIntOrNull()

        // (1) مقيس: أقسام المواسم
        val seasons = doc.select("section.pds-season")
        for (sec in seasons) {
            val secNum = seasonOfSection(sec)
            for (art in sec.select("article.pds-episode")) {
                val a = art.selectFirst("h4 a[href*=video.php?vid=]")
                    ?: art.selectFirst("a[href*=video.php?vid=]") ?: continue
                putEpisode(out, a, secNum)
            }
        }
        // (2) احتياط: مرساة جامعة بلا أقسام مواسم (قوالب أخرى)
        if (out.isEmpty()) {
            for (a in doc.select("a[href*=video.php?vid=]")) {
                if (anchorTitle(a) == null) continue
                putEpisode(out, a, null)
            }
        }
        return out.values.sortedWith(compareBy({ it.season ?: 1 }, { it.number }))
    }

    private fun putEpisode(
        out: LinkedHashMap<String, EpisodeRef>,
        a: org.jsoup.nodes.Element,
        forcedSeason: Int?
    ) {
        val href = a.attr("abs:href").substringBefore("#").trim()
        if (!href.startsWith("http") || !isOurHost(href)) return
        if (!href.contains("video.php?vid=")) return
        if (out.containsKey(href)) return
        val title = anchorTitle(a) ?: return
        val num = TitleCleaner.episodeOf(title, href) ?: (out.size + 1)
        val sn = forcedSeason ?: TitleCleaner.seasonOf(title)
        out[href] = EpisodeRef(
            number = num,
            label = "الحلقة $num",
            url = href,
            season = sn
        )
    }

    /**
     * سيرفرات embed.php?vid={id}: إطار الوسائط الوحيد — مضيفو
     * الإعلانات (cloudflareinsights وsmcps) يُستبعدون قياساً
     */
    private suspend fun collectServers(pageUrl: String): List<VideoSource> {
        val vid = pageUrl.substringAfter("vid=", "").substringBefore("&")
        if (vid.isBlank()) return emptyList()
        val embedHtml = fetchPage(base() + "/embed.php?vid=$vid")
        if (embedHtml.isBlank()) return emptyList()
        val doc = Jsoup.parse(embedHtml, base())
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (f in doc.select("iframe[src]")) {
            val src = f.attr("abs:src").trim().substringBefore("#")
            if (!src.startsWith("http") || !seen.add(src)) continue
            if (isOurHost(src)) continue
            // مضيفو التحليلات/الإعلانات ليسوا سيرفرات وسائط
            val h = runCatching { URI(src).host?.lowercase() }.getOrNull() ?: ""
            if (h.contains("cloudflareinsights") || h.contains("googletag") ||
                h.contains("doubleclick") || h.contains("al5sm") ||
                h.contains("llvpn") || h.endsWith("min.js")
            ) continue
            out += VideoSource(
                id = "$id:${out.size}",
                label = "سيرفر ${out.size + 1}",
                url = src,
                kind = EmbedResolver.kindOf(src),
                note = pageUrl
            )
            if (out.size >= MAX_SERVERS) break
        }
        return out
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: base())
}
