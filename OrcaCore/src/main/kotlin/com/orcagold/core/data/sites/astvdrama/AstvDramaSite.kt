package com.orcagold.core.data.sites.astvdrama

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.CloudflareGate
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.7 — اسيا تي في دراما — https://astvdrama.net حصراً
 *   (طلب المستخدم الحرفي: «ضف هذا المصدر كما هو ولا تغير الموقع
 *   لموقع اخر ولا تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://astvdrama.net وحدها — دراما آسيوية (كورية/
 *     صينية/تايلاندية/تايوانية/يابانية) وأفلام آسيوية مترجمة
 *     للعربية (قياس 2026-11-12: الموقع يخدم المحتوى لعملاء
 *     المتصفح الحقيقيين بينما يوجّه العملاء البدائيين إلى نطاق
 *     بديل ميت — لذا العبور بالمتصفح الخفي دائماً أولاً).
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من صفحة
 *     العمل نفسها (أزرار السيرفرات/إطاراتها كما يقدمها الموقع)
 *     — لا يُقبل رابط من أي موقع آخر ولا يُضاف سيرفر من عندنا.
 *
 * البنية (قياس 2026-11-12):
 *  - التنقل: «الحلقات الجديدة · قائمة الدراما · الدراما الكورية ·
 *    الصينية · التايلاندية · التايونية · اليابانية · أفلام آسيوية»
 *    — روابط الأقسام تُكتشف من تنقّل الرئيسية نفسها وقت التشغيل
 *    (لا يُخترع مسار من عندنا)
 *  - الأعمال: صفحات ووردبريس (?p={ID} أو مسارات نظيفة)
 *  - البحث: /?s={q} بترقيم &paged={N}
 */
object AstvDramaSite : SiteModule {

    override val id = "astvdrama"
    override val title = "اسيا تي في دراما"
    override val tagline = "اسيا تي في دراما — دراما آسيوية مترجمة"
    override val accentColor = 0xFF5E35B1

    override val category = SiteCategory.GENERAL

    override val browseTabs = listOf(
        BrowseTab("eps", "الحلقات الجديدة"),
        BrowseTab("list", "قائمة الدراما"),
        BrowseTab("korean", "دراما كورية"),
        BrowseTab("chinese", "دراما صينية"),
        BrowseTab("thai", "دراما تايلاندية"),
        BrowseTab("japanese", "دراما يابانية"),
        BrowseTab("movies", "أفلام آسيوية")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://astvdrama.net"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_SERVERS = 12
    private const val MAX_CARDS = 60

    /** مضيف الأصل فقط — أي نطاق آخر يُرفض صراحة (أمر المستخدم) */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host == "astvdrama.net" || host.endsWith(".astvdrama.net")
    }.getOrDefault(false)

    /** فحص ظهور البطاقات داخل الصفحة (انتظار JS في المتصفح الخفي) */
    private const val CARDS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'article a[href], .post a[href], h2 a[href], h3 a[href], a[href]').length>0" +
            "}catch(e){return false}})()"

    /** فحص ظهور أزرار السيرفرات في صفحة المشاهدة */
    private const val SERVERS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'iframe[src], [data-embed], [data-watch], video, source').length>0" +
            "}catch(e){return false}})()"

    private suspend fun fetchPage(url: String, waitForJs: String? = null): String =
        CloudflareGate.fetchPage(
            domain = "astvdrama.net",
            siteId = id,
            entryUrl = home(),
            url = url,
            minBody = 4_000,
            waitForJs = waitForJs
        )

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    /** خريطة الأقسام المكتشفة من تنقّل الرئيسية (تُبنى مرة واحدة) */
    @Volatile private var categoryMap: Map<String, String>? = null

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val url = when (tabId) {
                "eps" -> if (page == 1) home() else home() + "page/$page/"
                else -> {
                    val cats = discoverCategories()
                    val catUrl = cats[tabId] ?: return@withContext discoverFail(tabId)
                    if (page == 1) catUrl else catUrl.trimEnd('/') + "/page/$page/"
                }
            }
            val html = fetchPage(url, CARDS_PROBE)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html).take(MAX_CARDS)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    private fun tabLabel(tabId: String) =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    private fun discoverFail(tabId: String): List<CatalogItem> {
        Diag.w(Diag.Cat.PARSE, id,
            "لم يُعثر على قسم «${tabLabel(tabId)}» في تنقّل اسيا دراما — أعرض الحلقات الجديدة")
        return emptyList()
    }

    /** اكتشاف روابط الأقسام من تنقّل الرئيسية (لا يُخترع مسار) */
    private suspend fun discoverCategories(): Map<String, String> {
        categoryMap?.let { return it }
        val html = runCatching { fetchPage(home(), CARDS_PROBE) }.getOrDefault("")
        if (html.isBlank()) return emptyMap()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, String>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (href == home().trimEnd('/')) continue
            val label = a.text().trim()
            when {
                label.contains("قائمة الدراما") && !out.containsKey("list") ->
                    out["list"] = href
                label.contains("كورية") && !out.containsKey("korean") ->
                    out["korean"] = href
                label.contains("الصينية") && !out.containsKey("chinese") ->
                    out["chinese"] = href
                label.contains("التايلاندية") && !out.containsKey("thai") ->
                    out["thai"] = href
                label.contains("اليابانية") && !out.containsKey("japanese") ->
                    out["japanese"] = href
                (label.contains("أفلام") || label.contains("اسيوية") || label.contains("آسيوية")) &&
                    !out.containsKey("movies") -> out["movies"] = href
            }
        }
        categoryMap = out
        return out
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val enc = URLEncoder.encode(q, "UTF-8")
            val url = home() + "?s=$enc" + if (page > 1) "&paged=$page" else ""
            val html = fetchPage(url, CARDS_PROBE)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html)
            Diag.i(Diag.Cat.PARSE, id, "بحث اسيا دراما «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    /**
     * فاكّ بطاقات متعدد الطبقات: بطاقات المقالات الشائعة ثم عناوين
     * h2/h3 ثم مرساة أي رابط عمل داخلي — بطاقات الحلقات تُجمّع في
     * بطاقة عمل واحد (درس إيجي ديد لايف)
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()
        val episodeCards = ArrayList<CatalogItem>()

        fun posterNear(a: org.jsoup.nodes.Element): String? {
            val card = a.closest("article, .post, .card, li, div")
            val img = card?.selectFirst("img") ?: a.selectFirst("img")
            img ?: return null
            return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:data-original").takeIf { it.startsWith("http") }
                ?: img.attr("abs:src").takeIf {
                    it.startsWith("http") && !it.startsWith("data:")
                }
        }

        fun add(href: String, title: String) {
            val h = href.substringBefore("#").trim()
            if (!h.startsWith("http") || !isOurHost(h)) return
            if (h == home().trimEnd('/')) return
            // لا بطاقات لأقسام/تصنيفات/صفحات موقع
            if (h.contains("/category/") || h.contains("/tag/") ||
                h.contains("/page/") || h.endsWith("/feed") ||
                categoryMap?.containsValue(h) == true
            ) return
            if (out.containsKey(h) || title.isBlank()) return
            val isEpisode = title.contains("حلقة") || title.contains("الحلقة")
            val item = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = null,
                type = if (isEpisode) ItemType.EPISODE else ItemType.MOVIE
            )
            if (item.type == ItemType.EPISODE) {
                if (!episodeCards.any { it.url == h }) episodeCards += item
            } else out[h] = item
        }

        // (1) بطاقات المقالات الشائعة
        for (art in doc.select("article, .post, .post-card, .card, .item")) {
            val a = art.selectFirst("h2 a[href], h3 a[href], a[href]") ?: continue
            val title = a.attr("title").trim().ifBlank { a.text().trim() }
                .ifBlank { art.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank()) continue
            add(a.attr("abs:href"), title)
        }
        // (2) عناوين h2/h3 المرتبطة
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("h2 a[href], h3 a[href]")) {
                val title = a.attr("title").trim().ifBlank { a.text().trim() }
                add(a.attr("abs:href"), title)
            }
        }
        // (3) مرساة: أي رابط داخلي بعنوان نصي طويل
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("a[href]")) {
                val title = a.text().trim()
                if (title.length < 8) continue
                add(a.attr("abs:href"), title)
            }
        }
        // بوسترات بطاقات الوسط عند توفرها
        val all = out.values.toList() + groupEpisodeCards(episodeCards)
        return all
    }

    /** تجميع بطاقات الحلقات في بطاقة (عمل) واحدة تفتح أحدث حلقة */
    private fun groupEpisodeCards(cards: List<CatalogItem>): List<CatalogItem> {
        val groups = LinkedHashMap<String, CatalogItem>()
        for (c in cards) {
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
        return groups.values.toList()
    }

    /** اسم العمل من عنوان الحلقة: يُقتطع كل ما بعد مؤشر الحلقة/الموسم */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه|ep\.?)[\s:._-]""", RegexOption.IGNORE_CASE)
            .find(t)?.let { m -> t = t.substring(0, m.range.first) }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:اسيا|آسيا|AsiaDrama|astvdrama|astvd)[^|–-]*\s*$"""), "")
        .replace(Regex("""\s+(اون|أون)\s+لاين$"""), "")
        .replace(Regex("""\s+HD$"""), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات والحلقات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#").substringBefore("?")
            val html = fetchPage(pageUrl, SERVERS_PROBE)
            if (html.isBlank()) {
                return@withContext DetailInfo(item = item, sourcesNote = FETCH_FAIL_NOTE)
            }
            val doc = Jsoup.parse(html, pageUrl)

            val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf { it.length > 1 }
                ?: doc.selectFirst("h1")?.text()?.trim()
                ?: item.title
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }
                ?: doc.selectFirst("img")?.attr("abs:src")
                    ?.takeIf { it.startsWith("http") }
                ?: item.posterUrl
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.length > 20 }

            val servers = collectServers(doc, pageUrl)
            val eps = episodeIndex(doc)

            if (servers.isEmpty() && eps.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    sourcesNote = NO_SERVERS_NOTE
                )
            }
            DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                episodes = eps,
                sources = servers,
                isSeries = eps.isNotEmpty(),
                sourcesNote = if (servers.isEmpty())
                    "اختر حلقة من فهرس الحلقات لعرض سيرفراتها" else null
            )
        }

    /** فهرس الحلقات: روابط حلقات نفس العمل داخل الصفحة (إن وُجدت) */
    private fun episodeIndex(doc: Document): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (href.contains("/category/") || href.contains("/tag/")) continue
            if (out.containsKey(href)) continue
            val text = a.text().trim()
            val num = Regex("""(?:الحلقة|حلقه|ep\.?)\s*([0-9٠-٩]+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.let { digitsOf(it) } ?: continue
            val season = Regex("""(?:الموسم|season)\s*([0-9٠-٩]+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.let { digitsOf(it) }
            out[href] = EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = href,
                season = season
            )
        }
        return out.values.sortedWith(compareBy({ it.season ?: 0 }, { it.number }))
    }

    /**
     * ★★★ السيرفرات — عزل صارم (أمر المستخدم): المصدر الوحيد
     * للقائمة صفحة العمل نفسها بفاكّ متعدد الطبقات:
     * (1) أزرار data-embed/data-watch/data-src (مفاتيح السيرفرات)
     * (2) إطارات iframe للتضمين (لا يوتيوب ولا نطاقاتنا الداخلية)
     * (3) وسائط مشغّل الفيديو المباشرة (video/source/file)
     */
    private fun collectServers(doc: Document, pageUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()

        fun addRaw(raw: String, label: String) {
            var e = raw.trim().substringBefore("#")
            if (e.isBlank()) return
            if (e.startsWith("//")) e = "https:$e"
            if (!e.startsWith("http") || !seen.add(e)) return
            if (e.contains("youtube.com") || e.contains("youtu.be")) return
            out += VideoSource(
                id = "$id:s${out.size}",
                label = label.take(26).ifBlank { "سيرفر ${out.size + 1}" },
                url = e,
                kind = EmbedResolver.kindOf(e),
                note = pageUrl
            )
        }

        // (1) أزرار السيرفرات بمفاتيحها الشائعة
        for (el in doc.select("[data-embed], [data-watch], [data-src], [data-link]")) {
            if (out.size >= MAX_SERVERS) break
            val raw = el.attr("data-embed").ifBlank { el.attr("data-watch") }
                .ifBlank { el.attr("data-src") }
                .ifBlank { el.attr("data-link") }.trim()
            val name = el.selectFirst("span, p, b")?.text()?.trim().orEmpty()
                .ifBlank { el.text().trim() }
            addRaw(raw, name)
        }

        // (2) إطارات التضمين
        for (f in doc.select("iframe[src]")) {
            if (out.size >= MAX_SERVERS) break
            val src = f.attr("abs:src").trim()
            if (src.isBlank()) continue
            if (isOurHost(src)) continue
            val host = runCatching { URI(src).host?.lowercase() }.getOrNull() ?: ""
            addRaw(src, host.removePrefix("www.").substringBefore("."))
        }

        // (3) وسائط مباشرة في المشغل
        if (out.isEmpty()) {
            for (v in doc.select("video source[src], video[src], source[src]")) {
                val src = v.attr("abs:src").trim()
                if (src.startsWith("http")) addRaw(src, "مشاهدة مباشرة")
            }
            if (out.isEmpty()) {
                val body = doc.outerHtml()
                Regex(""""?(?:file|src|url)"?\s*[:=]\s*["']?(https?://[^"'\s<>]+\.(?:m3u8|mp4|mkv)[^"'\s<>]*)""")
                    .findAll(body).map { it.groupValues[1] }
                    .firstOrNull()?.let { addRaw(it, "مشاهدة مباشرة") }
            }
        }
        return out
    }

    private fun digitsOf(s: String): Int? =
        s.map { c ->
            when (c) {
                '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                else -> c
            }
        }.joinToString("").toIntOrNull()

    private const val FETCH_FAIL_NOTE =
        "تعذر فتح هذا العمل في موقع الأصل — أعد المحاولة بعد لحظات"
    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا المصدر حالياً — " +
            "جرّب مصدراً آخر من قائمة المصادر."

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — الموزّع الموحد (كل عائلات مضيفي الموقع مدعومة)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
