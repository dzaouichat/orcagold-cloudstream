package com.orcagold.core.data.sites.fajer

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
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
 * ★★★ V1.0.7 — فجر شو — https://fajer.show حصراً
 *   (طلب المستخدم الحرفي: «ضف هذا المصدر كما هو ولا تغير الموقع
 *   لموقع اخر ولا تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://fajer.show وحدها (قياس مباشر 2026-11-12:
 *     ووردبريس — روابط الأعمال المنشورة على قنوات الموقع الرسمية
 *     نمطها fajer.show/?p={ID} وfajer.show/episodes/{slug}_s{S}_ep{N})
 *     خلف تحدي Cloudflare صارم (403 «لحظة…» لكل جلب مباشر) —
 *     العبور ببوابة كلاودفلير المشتركة (تسخين المتصفح الخفي مرة
 *     واحدة ثم جلب مباشر دائم — نفس درس بلكوم وويت أنمي).
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من صفحة
 *     الحلقة نفسها (أزرار السيرفرات/إطاراتها كما يقدمها الموقع)
 *     — لا يُقبل رابط من أي موقع آخر ولا يُضاف سيرفر من عندنا.
 *
 * البنية (قياس 2026-11-12 من إعلانات الموقع الرسمية وفهرسة
 * محركات البحث):
 *  - الأعمال:    منشورات ووردبريس — /episodes/{slug}_s{S}_ep{N}
 *    (جزء قابل للتكرار -2 لثاني نسخة) و?p={ID} (روابط مباشرة من
 *    منشورات فيسبوك/تيلغرام الرسمية)
 *  - الرئيسية:   صفحة أمامية ثابتة — ★ V1.0.9: /page/N/ ترد 404
 *    (قياس سجل المستخدم 2026-11-12) فالترقيم ?paged=N القياسي
 *  - الأقسام:   /movies/ و/tvshows/ (قياس السجل) — ★ V1.0.9: روابط
 *    أعمالهما بنمط آخر مجهول (لا /episodes/ ولا ?p=) فالفاكّ صار
 *    عاماً (أي رابط داخلي عميق داخل بطاقة بعنوان وصورة)
 *  - البحث:     /?s={q} بترقيم &paged={N} (ووردبريس القياسي)
 *
 * ★★★ V1.0.9 — إصلاحات سجل جهاز المستخدم 2026-11-12:
 *  1. أقسام أفلام/مسلسلات كانت تجلب 0 بطاقة (فاكّ عام الآن)
 *  2. صفحات الحلقات (62-66KB) بلا أي رابط وسائط في HTML الخام —
 *     سيرفر «مشاهدة — مشغل الموقع» يحمّل الصفحة نفسها بالمتصفح
 *     الخفي ويقطف البث الحقيقي من حركة الشبكة (SourceKind.WEBVIEW)
 *  3. البوستر الخاطئ: og:image لصفحات الحلقات يرد صورة أحدث منشور
 *     في الموقع كله لكل الأعمال — بوستر البطاقة صار أولاً + أقرب
 *     سلف يحمل صورة (لا قسم الصفحة كله)
 */
object FajerSite : SiteModule {

    override val id = "fajer"
    override val title = "12 · فجر شو"
    override val tagline = "فجر شو — أفلام ومسلسلات بجودة فائقة"
    override val accentColor = 0xFFE5484D

    override val category = SiteCategory.GENERAL

    override val browseTabs = listOf(
        BrowseTab("latest", "أحدث الأعمال"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://fajer.show"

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
        host == "fajer.show" || host.endsWith(".fajer.show")
    }.getOrDefault(false)

    /** رابط عمل معروف البنية: حلقة أو منشور مباشر */
    private fun isKnownWorkUrl(url: String): Boolean =
        url.contains("/episodes/") || Regex("""[?&]p=\d+""").containsMatchIn(url)

    /** مسار الرابط (بلا جذر ولا استعلام) */
    private fun pathOf(url: String): String = runCatching {
        URI(url).path.orEmpty().trim('/')
    }.getOrDefault("")

    /** روابط الأرشيف نفسها — ليست أعمالاً (تنقّل الموقع) */
    private fun isArchiveUrl(url: String): Boolean {
        val p = pathOf(url)
        return p.isEmpty() || p == "movies" || p == "tvshows" || p == "episodes"
    }

    /** مقاطع مسار ليست أعمالاً أبداً (بنية ووردبريس القياسية) */
    private val NON_WORK_SEGMENTS = setOf(
        "category", "series-category", "tag", "tags", "author", "page",
        "feed", "wp-content", "wp-includes", "wp-admin", "wp-login",
        "wp-json", "xmlrpc.php", "comments", "comment", "login", "register",
        "search", "dmca", "privacy-policy", "wp-sitemap", "amp", "go", "out"
    )

    /** ملفات ثابتة/اجتماعيات ليست أعمالاً */
    private val NON_URL_HINTS = listOf(
        "?s=", "&s=", "javascript:", "mailto:", "tel:", "t.me/", "telegram.me",
        "facebook.com", "twitter.com", "x.com/", "instagram.com", "youtube.com",
        "youtu.be", "whatsapp.com", "tiktok.com"
    )

    /**
     * ★★★ V1.0.9 — رابط عمل محتمل داخل بطاقة: قياس سجل جهاز المستخدم
     * 2026-11-12: أقسام /movies/ و/tvshows/ ترد 200 بصفحات ممتلئة (71-75KB)
     * لكن بلا أي رابط /episodes/ أو ?p= — روابط أعمالها بنمط آخر مجهول
     * (قالب ووردبريس مخصص). الفاكّ العام: أي رابط داخلي عميق ليس
     * أرشيفاً ولا تنقّلاً ولا ملفاً — ما دام داخل بطاقة بعنوان وصورة.
     */
    private fun isPlausibleCardUrl(url: String): Boolean {
        if (!isOurHost(url)) return false
        if (isArchiveUrl(url)) return false
        if (NON_URL_HINTS.any { url.contains(it) }) return false
        val path = pathOf(url)
        if (path.isEmpty()) return false
        val segs = path.split('/').filter { it.isNotBlank() }
        if (segs.isEmpty() || segs.size > 3) return false
        if (segs.any { it.lowercase() in NON_WORK_SEGMENTS }) return false
        val last = segs.last()
        if (last.length < 3) return false
        if (Regex("""\.(jpg|jpeg|png|gif|webp|svg|css|js|ico|woff2?|pdf)$""",
                RegexOption.IGNORE_CASE).containsMatchIn(last)) return false
        return true
    }

    /** فحص ظهور البطاقات داخل الصفحة (انتظار JS في المتصفح الخفي) */
    private const val CARDS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'article a[href], .post a[href], h2 a[href], h3 a[href]').length>0" +
            "}catch(e){return false}})()"

    /** فحص ظهور أزرار السيرفرات في صفحة المشاهدة */
    private const val SERVERS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'iframe[src], [data-embed], [data-watch], video, source').length>0" +
            "}catch(e){return false}})()"

    private suspend fun fetchPage(url: String, waitForJs: String? = null): String =
        CloudflareGate.fetchPage(
            domain = "fajer.show",
            siteId = id,
            entryUrl = home(),
            url = url,
            minBody = 6_000,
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
                // ★★★ V1.0.9 — الرئيسية صفحة ووردبريس ثابتة: قياس السجل
                //   2026-11-12: /page/2/ ترد 404 — الترقيم القياسي
                //   لصفحة أمامية ثابتة هو ?paged=N (ونتيجة مكررة توقف
                //   الترقيم تلقائياً في BrowseViewModel)
                "latest" -> if (page == 1) home() else home() + "?paged=$page"
                "movies", "series" -> {
                    val cats = discoverCategories()
                    val catUrl = cats[tabId] ?: return@withContext discoverFail(tabId)
                    if (page == 1) catUrl else catUrl.trimEnd('/') + "/page/$page/"
                }
                else -> return@withContext emptyList()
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
            "لم يُعثر على قسم «${tabLabel(tabId)}» في تنقّل فجر شو — أعرض الأحدث")
        return emptyList()
    }

    /** اكتشاف روابط الأقسام من تنقّل الرئيسية (لا يُخترع مسار) —
     *  ★★★ V1.0.9: أقصر مسار يفوز (أرشيف القسم الأصلي لا تصنيف
     *  فرعي مثل «مسلسلات رمضان») واحتياط ثابت بالمسارين المقيسين */
    private suspend fun discoverCategories(): Map<String, String> {
        categoryMap?.let { if (it.isNotEmpty()) return it }
        val html = runCatching { fetchPage(home(), CARDS_PROBE) }.getOrDefault("")
        val out = LinkedHashMap<String, String>()
        if (html.isNotBlank()) {
            val doc = Jsoup.parse(html, home())
            val movies = LinkedHashMap<String, String>()
            val series = LinkedHashMap<String, String>()
            for (a in doc.select("a[href]")) {
                val href = a.attr("abs:href").substringBefore("#").trim()
                if (!href.startsWith("http") || !isOurHost(href)) continue
                if (href == home().trimEnd('/')) continue
                val label = a.text().trim()
                if (label.isBlank()) continue
                if (label.contains("أفلام")) movies[href] = label
                else if (label.contains("مسلسل")) series[href] = label
            }
            // أقصر مسار = أرشيف القسم الأصلي (قياس: /movies/ قبل /category/..)
            movies.minByOrNull { pathOf(it.key).length }?.let { out["movies"] = it.key }
            series.minByOrNull { pathOf(it.key).length }?.let { out["series"] = it.key }
        }
        // احتياط مقيس: مسارا القسمين الثابتان في القالب
        out.putIfAbsent("movies", home() + "movies/")
        out.putIfAbsent("series", home() + "tvshows/")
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
            val cards = parseCards(html, searchMode = true)
            Diag.i(Diag.Cat.PARSE, id, "بحث فجر شو «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            // ★★★ V1.0.13 — بصمة تشخيصية للبحث الفارغ (قياس سجل 11-12
            //   21:54: «المدينة البعيدة» ردّ 200 بـ 52.8KB لكن 0 نتيجة —
            //   لا سبيل لتمييز «لا نتائج فعلاً» عن «بنية نتائج غير مفهومة»
            //   بلا هذه البصمة): تعداد عناصر القوالب وعينة روابط داخلية
            if (cards.isEmpty()) {
                runCatching {
                    val doc = Jsoup.parse(html, home())
                    val links = doc.select("a[href]").mapNotNull {
                        it.attr("abs:href").substringBefore("#").trim()
                            .takeIf { h -> h.startsWith("http") && isOurHost(h) && isPlausibleCardUrl(h) }
                    }.distinct()
                    Diag.w(Diag.Cat.PARSE, id,
                        "بصمة بحث فارغ «$q»: article=${doc.select("article").size} · " +
                            "h2=${doc.select("h2").size} · h3=${doc.select("h3").size} · " +
                            "روابط داخلية=${doc.select("a[href]").size}",
                        "روابط أعمال محتملة: " +
                            (links.take(3).joinToString(" · ") { Http.short(it) }
                                .ifBlank { "لا شيء" }))
                }
            }
            cards
        }

    /**
     * ★★★ V1.0.9 — فاكّ بطاقات متعدد الطبقات:
     * (1) بطاقات المقالات/العودات الشائعة — أي رابط داخلي عميق مقبول
     *     (بنية أعمال القالب مجهولة النمط — قياس السجل: أقسام أفلام/
     *     مسلسلات ممتلئة بلا أي رابط /episodes/ أو ?p=)
     * (2) عناوين h2/h3 المرتبطة
     * (3) مراسي نصية: روابط الأعمال المعروفة (/episodes/ و?p=) فقط —
     *     ثم أي مرساة داخل بطاقة تحمل صورة (بوستر)
     * بطاقات الحلقات تُجمّع في بطاقة عمل واحد (درس إيجي ديد لايف)
     * ★★★ V1.0.13 — searchMode: نتائج بحث ووردبريس قد تكون نصية بلا
     *   مقالات ولا صور (قياس سجل 11-12 21:54: 200 بـ 52.8KB لكن 0
     *   نتيجة) — طبقة إنقاذ إضافية تقبل أي رابط عمل محتمل بعنوان
     *   وافٍ حتى بلا بوستر
     */
    private fun parseCards(html: String, searchMode: Boolean = false): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()
        val episodeCards = ArrayList<CatalogItem>()

        // ★★★ V1.0.9 — أقرب سلف يحمل صورة = البطاقة نفسها. الطريقة
        //   القديمة (closest("div")) كانت تتسلق إلى قسم الصفحة كله
        //   فتُعيد أول صورة في الصفحة لكل بطاقة — قياس سجل المستخدم:
        //   كل الأعمال ظهرت ببوستر أحدث منشور نفسه (Worod_Wa_Zonob)
        fun posterNear(el: org.jsoup.nodes.Element?): String? {
            el ?: return null
            var node: org.jsoup.nodes.Element? = el
            var hops = 0
            while (node != null && hops < 6 &&
                node.tagName() !in setOf("body", "html")
            ) {
                val img = node.selectFirst("img")
                if (img != null) {
                    return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                        ?: img.attr("abs:data-original").takeIf { it.startsWith("http") }
                        ?: img.attr("abs:data-lazy-src").takeIf { it.startsWith("http") }
                        ?: img.attr("abs:src").takeIf {
                            it.startsWith("http") && !it.startsWith("data:")
                        }
                }
                node = node.parent()
                hops++
            }
            return null
        }

        fun add(href: String, title: String, poster: String?, genericOk: Boolean) {
            val h = href.substringBefore("#").trim()
            if (!h.startsWith("http") || !isOurHost(h) || title.isBlank()) return
            if (!isKnownWorkUrl(h) && !(genericOk && isPlausibleCardUrl(h))) return
            if (out.containsKey(h)) return
            val isEpisode = h.contains("/episodes/") ||
                title.contains("حلقة") || title.contains("الحلقة")
            val type = when {
                isEpisode -> ItemType.EPISODE
                title.contains("مسلسل") || title.contains("انمي") ||
                    title.contains("أنمي") -> ItemType.SERIES
                else -> ItemType.MOVIE
            }
            val item = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = poster,
                type = type
            )
            if (item.type == ItemType.EPISODE) {
                if (!episodeCards.any { it.url == h }) episodeCards += item
            } else out[h] = item
        }

        // (1) بطاقات المقالات الشائعة في قوالب ووردبريس
        for (art in doc.select("article, .post, .post-card, .card")) {
            val a = art.selectFirst("h2 a[href], h3 a[href], a[href]") ?: continue
            val title = a.attr("title").trim().ifBlank { a.text().trim() }
                .ifBlank { art.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank()) continue
            add(a.attr("abs:href"), title, posterNear(a), genericOk = true)
        }
        // (2) عناوين h2/h3 المرتبطة (طبقة الإنقاذ)
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("h2 a[href], h3 a[href]")) {
                val title = a.attr("title").trim().ifBlank { a.text().trim() }
                add(a.attr("abs:href"), title, posterNear(a), genericOk = true)
            }
        }
        // (3) مرساة أخيرة: أعمال معروفة بأي شكل + أي مرساة داخل
        //     بطاقة تحمل بوستراً (قالب مخصص بلا article/h2)
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("a[href]")) {
                val href = a.attr("abs:href")
                val title = a.attr("title").trim().ifBlank { a.text().trim() }
                val poster = posterNear(a)
                if (isKnownWorkUrl(href) && title.length >= 6) {
                    add(href, title, poster, genericOk = false)
                } else if (poster != null && title.length >= 6) {
                    add(href, title, poster, genericOk = true)
                }
            }
        }
        // ★★★ V1.0.13 — (4) إنقاذ نتائج البحث النصية: قوالب نتائج البحث
        //   قد تعرض عناوين مرتبطة بلا مقالات ولا صور — أي رابط داخلي
        //   عميق مقبول بعنوان وافٍ يُقبل (روابط التنقل والأرشيف مستبعدة
        //   أصلاً في isPlausibleCardUrl)
        if (searchMode && out.size + episodeCards.size < 4) {
            for (a in doc.select("a[href]")) {
                val href = a.attr("abs:href").substringBefore("#").trim()
                val title = a.attr("title").trim().ifBlank { a.text().trim() }
                if (title.length >= 6 && isPlausibleCardUrl(href)) {
                    add(href, title, posterNear(a), genericOk = true)
                }
            }
        }
        return out.values.toList() + groupEpisodeCards(episodeCards)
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
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:فجر شو|فجر|fajer|Fajer)[^|–-]*\s*$"""), "")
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
            // ★★★ V1.0.9 — بوستر البطاقة أولاً: قياس سجل المستخدم
            //   2026-11-12: og:image لصفحات الحلقات يرد صورة أحدث منشور
            //   في الموقع كله (Worod_Wa_Zonob لكل الأعمال!) — بوستر
            //   البطاقة المستخرج من صفحة القائمة هو بوستر العمل نفسه
            val poster = item.posterUrl
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.takeIf { it.startsWith("http") }
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.length > 20 }

            // ★★★ V1.0.12 — صفحة عرض مسلسل (/tvshows/): قياس سجل 11-12
            //   19:20 على «طالع نازل»: 0 حلقة → قُرئت فيلماً (مسلسل:
            //   false) وعُرض فيها سيرفر «مشغل الموقع» على صفحة الأرشيف
            //   نفسها — بلا أي مشغل — ففشل الحل 35ث بمهلة. الآن: مسلسل
            //   دائماً، ولا سيرفر صفحة عرض للأرشيف إطلاقاً
            val isTvShowPage = pathOf(pageUrl).startsWith("tvshows")
            val servers = collectServers(doc, pageUrl, allowPageServer = !isTvShowPage)
            // فهرس الحلقات من روابط نفس العمل في الصفحة إن وُجدت
            val eps = episodeIndex(doc, title, pageUrl)

            if (servers.isEmpty() && eps.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    isSeries = isTvShowPage,
                    sourcesNote = if (isTvShowPage)
                        "لم تُنشر حلقات هذا المسلسل بعد في هذا المصدر — عد لاحقاً"
                    else NO_SERVERS_NOTE
                )
            }
            DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                episodes = eps,
                sources = servers,
                isSeries = eps.isNotEmpty() || isTvShowPage,
                sourcesNote = when {
                    servers.isNotEmpty() -> null
                    eps.isNotEmpty() -> "اختر حلقة من فهرس الحلقات لعرض سيرفراتها"
                    else -> if (isTvShowPage)
                        "لم تُنشر حلقات هذا المسلسل بعد في هذا المصدر — عد لاحقاً"
                    else NO_SERVERS_NOTE
                }
            )
        }

    /** فهرس الحلقات: روابط حلقات العمل نفسه داخل الصفحة (إن وُجدت)
     *  ★★★ V1.0.10 — مرساة سلافة الصفحة (قياس سجل 11-12 19:20:
     *  صفحة عرض «طالع نازل» /tvshows/tale3_nazel/ ردّت 0 حلقة لأن
     *  الفلتر القديم يقارن العنوان العربي «طالع نازل: الحب اللي كان»
     *  بسلافة الرابط اللاتينية tale3_nazel فترفضها كلها) — الآن رأس
     *  سلافة الصفحة نفسها (tale3_nazel من tvshows/tale3_nazel أو
     *  hatha_al-ba7ar من episodes/hatha_al-ba7ar_s01_ep37) يطابق
     *  رؤوس روابط الحلقات مباشرة: أي حلقة بنفس الرأس هي نفس العمل */
    private fun episodeIndex(doc: Document, pageTitle: String, pageUrl: String): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        val work = workNameOf(pageTitle)
        // ★ مرساة السلافة: رأس مسار الصفحة بلا موسم/حلقة
        val pageSlug = pathOf(pageUrl).substringAfterLast('/')
        val pageHead = pageSlug.substringBefore("_s").ifBlank { pageSlug }
        val slugAnchor = pageHead.length > 2 && !pageHead.contains("الحلقة")
        // ★★★ V1.0.12 — سلافة مطّردة: الشرطات والسطريات سواء (قياس سجل
        //   11-12 19:20: «طالع نازل» /tvshows/tale3_nazel/ ردّت 0 حلقة
        //   بينما أعمال أخرى تُفهرس سليمة — رؤوس حلقاتها قد تكتب
        //   tale3-nazel أو tale3_nazel2 فتفلت من المساواة الحرفية)
        val norm: (String) -> String = { s ->
            s.lowercase().replace(Regex("[-_]"), "")
        }
        val pageHeadN = norm(pageHead)
        fun headMatches(head: String): Boolean {
            if (slugAnchor && head == pageHead) return true
            if (!slugAnchor) return false
            val h = norm(head)
            if (h.length > 4 && pageHeadN.length > 4 &&
                (h.startsWith(pageHeadN) || pageHeadN.startsWith(h))
            ) return true
            return false
        }
        // ★★★ V1.0.12 — جولة أولى بالمطابقة المتسامحة ثم إحصاء رؤوس
        //   الصفحة كلها: صفحة عرض مسلسل تُفهرِس حلقات عمل واحد — إن لم
        //   تطابق مرساتُها رأسَ الصفحة لكنها كلها برأس واحد ف هي فهرس
        //   هذا العمل (قالب الموقع غيّر تسمية السلافة بين العمل وحلقاته)
        data class EpLink(val href: String, val head: String, val num: Int, val season: Int?)
        val candidates = ArrayList<EpLink>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("/episodes/")) continue
            val slug = href.substringAfterLast("/")
            val head = slug.substringBefore("_s")
            val num = Regex("""_ep(\d+)""").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""(?:الحلقة|حلقه)\s*([0-9٠-٩]+)""").find(a.text())
                    ?.groupValues?.get(1)?.let { digitsOf(it) }
                ?: continue
            val season = Regex("""_s(\d+)""").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""_s(\d+)""").find(pageSlug)?.groupValues?.get(1)?.toIntOrNull()
            candidates += EpLink(href, head, num, season)
        }
        var chosen = candidates.filter { headMatches(it.head) }
        // ★★★ V1.0.12 — مطابقة العنوان القديمة بقائمة المرشحين (لا روابط
        //   الصفحة كلها — كانت تلتقط أعمالاً شقيقة من قسم «ذات صلة»)
        if (chosen.isEmpty() && work.isNotBlank()) {
            val workLatin = work.lowercase().replace(Regex("\\s+"), "-")
            val workArabic = work
            chosen = candidates.filter {
                it.head == workLatin || it.head.length <= 2 ||
                    it.href.substringAfterLast("/").contains(workArabic.take(10))
            }
        }
        // ★★★ V1.0.12 — قاعدة الرأس الواحد: كل حلقات الصفحة برأس سلافة
        //   واحد = فهرس هذا العمل حتى لو خالف رأس الصفحة نفسها
        if (chosen.isEmpty() && candidates.isNotEmpty()) {
            val heads = candidates.map { it.head }.distinct()
            if (heads.size == 1) chosen = candidates
        }
        for (c in chosen) {
            if (out.containsKey(c.href)) continue
            out[c.href] = EpisodeRef(
                number = c.num,
                label = "الحلقة ${c.num}",
                url = c.href,
                season = c.season
            )
        }
        // ★★★ V1.0.12 — تشخيص الفهرس الفارغ: يعينات روابط الحلقات
        //   الموجودة فعلاً في الصفحة تُسجَّل في السجل المتقدم — إن تكرر
        //   الفشل يكشف السجل القادم بنية الموقع الحقيقية فوراً
        if (out.isEmpty() && candidates.isNotEmpty()) {
            val sample = candidates.take(3).joinToString(" · ") { it.href.substringAfterLast('/') }
            Diag.w(Diag.Cat.PARSE, id,
                "فهرس الحلقات فارغ — روابط حلقات في الصفحة لا تطابق رأس العمل «$pageHead»",
                "عينات: $sample · إجمالي روابط الحلقات: ${candidates.size}")
        }
        return out.values.sortedWith(compareBy({ it.season ?: 0 }, { it.number }))
    }

    /**
     * ★★★ السيرفرات — عزل صارم (أمر المستخدم): المصدر الوحيد
     * للقائمة صفحة الحلقة نفسها بفاكّ متعدد الطبقات:
     * (1) أزرار data-embed/data-watch/… (مفاتيح السيرفرات — V1.0.9:
     *     مفاتيح أوسع: data-url/data-video/data-file/data-player/
     *     data-server/data-litespeed-src)
     * (2) إطارات iframe للتضمين بما فيها الكسولة (data-src بلا src —
     *     لا إطار التريلر يوتيوب ولا إطارات الموقع الداخلية)
     * (3) وسائط مشغّل الفيديو المباشرة (video/source/file)
     * (4) ★★★ V1.0.9 — سيرفر «مشغل الموقع» عبر المتصفح الخفي: قياس
     *     سجل جهاز المستخدم 2026-11-12: صفحات الحلقات (62-66KB) لا
     *     تحمل أي رابط وسائط في HTML الخام بينما الحلقات تُشاهد في
     *     المتصفح — المشغل يُبنى بجافاسكربت وقت التشغيل. الموزّع
     *     الموحد يحمّل الصفحة نفسها في المتصفح الخفي ويقطف البث
     *     الحقيقي من حركة الشبكة (نفس آلية Voe/Filemoon/ok.ru
     *     المدعومة أصلاً في EmbedResolver — SourceKind.WEBVIEW)
     */
    private fun collectServers(
        doc: Document,
        pageUrl: String,
        allowPageServer: Boolean = true
    ): List<VideoSource> {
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

        // (1) أزرار السيرفرات بمفاتيحها الشائعة (مفاتيح V1.0.9 أوسع)
        for (el in doc.select(
            "[data-embed], [data-watch], [data-src], [data-link], " +
                "[data-url], [data-video], [data-file], [data-player], " +
                "[data-server], [data-litespeed-src]"
        )) {
            if (out.size >= MAX_SERVERS) break
            val raw = el.attr("data-embed").ifBlank { el.attr("data-watch") }
                .ifBlank { el.attr("data-src") }
                .ifBlank { el.attr("data-link") }
                .ifBlank { el.attr("data-url") }
                .ifBlank { el.attr("data-video") }
                .ifBlank { el.attr("data-file") }
                .ifBlank { el.attr("data-player") }
                .ifBlank { el.attr("data-server") }
                .ifBlank { el.attr("data-litespeed-src") }.trim()
            val name = el.selectFirst("span, p, b")?.text()?.trim().orEmpty()
                .ifBlank { el.text().trim() }
            addRaw(raw, name)
        }

        // (2) إطارات التضمين — بما فيها الكسولة (data-src) — لا يوتيوب
        //     ولا نطاقاتنا الداخلية
        for (f in doc.select("iframe[src], iframe[data-src]")) {
            if (out.size >= MAX_SERVERS) break
            val src = f.attr("abs:src").trim()
                .ifBlank { f.attr("abs:data-src").trim() }
            if (src.isBlank()) continue
            if (isOurHost(src)) continue
            val host = runCatching { URI(src).host?.lowercase() }.getOrNull() ?: ""
            addRaw(src, host.removePrefix("www.").substringBefore("."))
        }

        // (3) وسائط مباشرة في المشغل (video/source أو file:)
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

        // (4) ★★★ V1.0.9 — مشغل الموقع عبر المتصفح الخفي: البث
        //     يُقطف من حركة الشبكة بعد تشغيل جافاسكربت الصفحة نفسها
        //     ★★★ V1.0.12 — بلا سيرفر صفحة عرض لصفحات أرشيف tvshows
        //     (قياس 19:20: صفحة بلا مشغل أضاعت 35ث في مهلة فشل)
        if (out.isEmpty() && allowPageServer) {
            out += VideoSource(
                id = "$id:page",
                label = "مشاهدة — مشغل الموقع",
                url = pageUrl,
                kind = SourceKind.WEBVIEW,
                note = pageUrl
            )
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
