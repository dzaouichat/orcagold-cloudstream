package com.orcagold.core.data.sites.spacepowerfans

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
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.net.URLDecoder

/**
 * ★★★ المصدر 38: سبيس باور فان — https://spacepowerfans.com حصراً
 *   (طلب المستخدم الحرفي 2026-11-11: «ضف هذه المصادر كما هي
 *   https://spacepowerfans.com/ … ولا تغير المواقع لمواقع أخرى ولا
 *   تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://spacepowerfans.com وحدها: الرابط الذي أعطاه
 *     المستخدم بذاته (قياس مباشر 2026-11-11: يرد 200 سليماً بلا
 *     أي تحدي — كل الصفحات بلا كوكيز ولا جلسة).
 *   · لا بديل ولا شبيه ولا خلط: لا يُطلب أي مضيف في الجلب والتحليل
 *     غير الموقع نفسه — بطاقات القوائم والبحث كلها من نطاق
 *     spacepowerfans.com فقط (isOurHost يقبل حصراً).
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من
 *     سكربت data-player-sources في صفحة الحلقة نفسها على
 *     spacepowerfans.com — سيرفرات الموقع الأربعة المقيسة
 *     (Mega/4shared/Ok/Server1) كما هي، ولا يُضاف سيرفر من أي
 *     موقع آخر ولا يُحذف منها شيء.
 *
 * القياس الحي الكامل للقالب (ووردبريس بسمة madar —
 * «سبيس باور فان - لمشاهدة وتحميل حلقات الأنمي المدبلج والمترجم
 * اون لاين» — قياس 2026-11-11):
 *
 *  - الأرشيفات (ترقيم /page/N/ — 24 بطاقة/صفحة):
 *    /anime/ (كل الأعمال) · /episodes/ (أحدث الحلقات) · /movies/
 *    (أفلام — data-type="movie") · /series/ و/cartoon/ (أرشيفان
 *    صغيران بصفحة واحدة) · /version/dubbed/ (مدبلج)
 *  - البحث: /?s={q} — مرسّم من الخادم (قياس «دراغون»: 9 بطاقات)
 *  - بطاقة العمل: article.card > a.card__link[href] + img.card__img[src]
 *    (مصغّر حقيقي لا كسول) + h3.card__title + span.card__meta
 *    («2002 · مدبلج · مستمر») + data-type="anime|movie"
 *  - بطاقة الحلقة: article.card.card--episode → a.card__link إلى
 *    /watch/{slug}/
 *  - صفحة العمل /anime/{slug}/: h1 (الاسم) + og:description (القصة)
 *    + og:image (البوستر) + ol.ep-list > li.ep > a.ep__link[href] مع
 *    span.ep__num (رقم الحلقة) وspan.ep__title («الحلقة 1 : ولادة حلم»)
 *  - صفحة الحلقة /watch/{slug}/: السيرفرات في
 *    <script type="application/json" data-player-sources>:
 *    [{"name":"Mega","links":[{"q":"1080p","url":"https://mega.nz/embed/{H}#{K43}","src":"embed","broken":false}]},
 *     {"name":"4shared","links":[…www.4shared.com/web/embed/file/{id}…]},
 *     {"name":"Ok","links":[…ok.ru/videoembed/{id}…]},
 *     {"name":"Server1","links":[{"q":"1080p","src":"direct","url":"https://www.ccdko80.com/get_video.php?videos=…mp4"}]}]
 *
 * سيرفرات الموقع (المقيسة حصراً — كلها بجوداتها كما يعلنها الموقع):
 *  · Mega (mega.nz): ملفات AES-128-CTR — تُخدَّم عبر واجهة MEGA العامة
 *    (g.api.mega.co.nz ‹a=g› → رابط g مباشر + الحجم) ويُفك تشفيرها
 *    جارياً في المشغّل (MegaCtrDataSource بمفتاح الرابط نفسه —
 *    قياس مخبري مؤكد: ftyp MP4 سليم + سمات «MEGA{"n":"[SpacePowerFan
 *    .com]…» + فك النطاق متطابق مع الفك الكامل عند نفس الإزاحة).
 *  · 4shared (www.4shared.com/web/embed/file/{id}): صفحة التضمين تحمل
 *    <source src="…dcXXX.4shared.com/img/…/preview.mp4"> مباشراً —
 *    تحتاج كوكيز الجلسة (day1host) ومرجع 4shared (قياس: 206
 *    video/mp4 بمدى كامل) — والملف الميت يرد صفحة «not available»
 *    بلا source أصلاً.
 *  · Ok (ok.ru): عائلة مدعومة أصلاً في الموزّع الموحد (مسار WebView).
 *  · Server1 (www.ccdko80.com/get_video.php — src=direct): MP4 مباشر
 *    بمرجع الموقع (قياس: 200 video/mp4 بftyp isom مع مرجع
 *    spacepowerfans.com و403 بدونه).
 */
object SpacepowerfansSite : SiteModule {

    override val id = "spacepowerfans"
    override val title = "53 · سبيس باور فان"
    override val tagline = "سبيس باور فان — أنمي وكرتون مدبلج"
    override val accentColor = 0xFF00695C
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("latest", "أحدث الحلقات"),
        BrowseTab("anime", "الأنمي"),
        BrowseTab("series", "المسلسلات"),
        BrowseTab("cartoon", "الكرتون"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("dubbed", "مدبلج")
    )

    /** مسارات الأرشيفات المقيسة (روابط التصنيف الثابتة في ووردبريس) */
    private val tabPaths = mapOf(
        "latest" to "/episodes",
        "anime" to "/anime",
        "series" to "/series",
        "cartoon" to "/cartoon",
        "movies" to "/movies",
        "dubbed" to "/version/dubbed"
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://spacepowerfans.com"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    /** عاصمة قابلة للتحديث بالقواعد البعيدة عند هجرة الشبكة مستقبلاً */
    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_SERVERS = 16
    private const val MAX_CARDS = 96

    // ═══════════════════════════════════════════════════════════
    // الجلب (مباشر أولاً — الموقع بلا تحدي قياساً — ثم متصفح خفي
    // احتياطاً إن ظهرت حماية مستقبلاً)
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String? {
        val direct = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank()
        ) return direct.body
        val viaBrowser = runCatching {
            WebViewFetch.fetch(AppContext.instance, url)
        }.getOrNull()?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
        return viaBrowser
    }

    /** مضيف الأصل فقط — أي نطاق آخر يُرفض صراحة (أمر المستخدم) */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host == "spacepowerfans.com" || host.endsWith(".spacepowerfans.com")
    }.getOrDefault(false)

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            if (page < 1) return@withContext emptyList()
            val full = if (page == 1) "$path/" else "$path/page/$page/"
            val html = fetchPage(base() + full) ?: return@withContext emptyList()
            parseCards(html).take(MAX_CARDS)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val url = home() + "?s=" + URLEncoder.encode(q, "UTF-8")
            val html = fetchPage(url) ?: return@withContext emptyList()
            parseCards(html)
        }

    /**
     * بطاقات قالب madar: article.card > a.card__link[href] + img.card__img
     * (قياس: كل الأرشيفات والبحث بنفس النمط — card--poster للأعمال
     * وcard--episode للحلقات وdata-type="movie|anime|…")
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()

        fun add(href: String, title: String, poster: String?, note: String?, type: ItemType) {
            val h = href.substringBefore("#").substringBefore("?").trimEnd('/')
            if (!h.startsWith("http") || !isOurHost(h)) return
            if (h == base() || h == home().trimEnd('/')) return
            if (!h.contains("/anime/") && !h.contains("/watch/")) return
            if (out.containsKey(h) || title.isBlank()) return
            out[h] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = poster,
                type = type,
                note = note?.takeIf { it.isNotBlank() }
            )
        }

        for (art in doc.select("article.card")) {
            val a = art.selectFirst("a.card__link[href]") ?: continue
            val href = a.attr("abs:href")
            val img = art.selectFirst("img")
            val title = art.selectFirst(".card__title")?.text()?.trim().orEmpty()
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
            val meta = art.selectFirst(".card__meta")?.text()?.replace("\t", " ")?.trim()
            val isEpisode = art.hasClass("card--episode") || href.contains("/watch/")
            val type = when {
                isEpisode -> ItemType.EPISODE
                art.attr("data-type") == "movie" -> ItemType.MOVIE
                else -> ItemType.SERIES
            }
            add(href, title, posterOf(img), meta, type)
        }

        // ★ تجميع بطاقات الحلقات في بطاقة (عمل+موسم) واحدة — الأرشيفات
        //   اليومية (episodes) تعرض كل حلقة بطاقة مستقلة (قياس
        //   /episodes/: 24 بطاقة حلقة)
        return groupEpisodeCards(out.values.toList())
    }

    /**
     * تجميع بطاقات الحلقات: «دراغون بول زد كاي الجزء الثاني مدبلج
     * الحلقة 57» تصبح بطاقة «دراغون بول زد كاي — الموسم 2» تفتح أحدث
     * حلقة (صفحتها تحمل السيرفرات مباشرة)
     */
    private fun groupEpisodeCards(cards: List<CatalogItem>): List<CatalogItem> {
        val others = cards.filter { it.type != ItemType.EPISODE }
        val groups = LinkedHashMap<String, CatalogItem>()
        for (c in cards.filter { it.type == ItemType.EPISODE }) {
            val work = workNameOf(c.title)
            if (work.isBlank()) continue
            val sn = TitleCleaner.seasonOf(c.title) ?: seasonFromSlug(c.url) ?: 1
            val key = "$work|$sn"
            if (groups.containsKey(key)) continue
            val label = if (TitleCleaner.seasonOf(c.title) != null || hasSeasonInUrl(c.url))
                "$work — الموسم $sn" else work
            groups[key] = CatalogItem(
                siteId = id,
                title = label,
                url = c.url,
                posterUrl = c.posterUrl,
                type = ItemType.SERIES,
                note = c.note
            )
        }
        return others + groups.values
    }

    /** اسم العمل من عنوان البطاقة: يُقتطع كل ما بعد أول مؤشر موسم/حلقة */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    /** البوستر: src مباشر (لا كسول في هذا القالب — قياس) */
    private fun posterOf(img: Element?): String? {
        img ?: return null
        return img.attr("abs:data-src").takeIf { it.startsWith("http") }
            ?: img.attr("abs:src").takeIf {
                it.startsWith("http") && !it.contains("blank") &&
                    !it.contains("placeholder") && !it.startsWith("data:")
            }
    }

    /** تنظيف اسم الموقع من العناوين */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:سبيس باور|SpacePowerFan)[^|–-]*\s*$"""), "")
        .trim()

    private fun hasSeasonInUrl(url: String): Boolean {
        return url.contains("الموسم-") || url.contains("الجزء-") ||
            Regex("""-s\d+""").containsMatchIn(url)
    }

    /** رقم الموسم من سلافة مفكوكة «…-الجزء-الثاني/ …-s03/» */
    private fun seasonFromSlug(url: String): Int? {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return TitleCleaner.seasonOf(
            dec.trimEnd('/').substringAfterLast('/').replace('-', ' '), null
        )
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات والحلقات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#").substringBefore("?")
            val html = fetchPage(pageUrl)
                ?: return@withContext DetailInfo(
                    item = item,
                    sourcesNote = "تعذر فتح هذا العمل في موقع الأصل — أعد المحاولة"
                )
            val doc = Jsoup.parse(html, pageUrl)
            val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.length > 1 }
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                    ?.takeIf { it.length > 1 }
                ?: item.title
            val poster = coverOf(doc) ?: item.posterUrl
            val plot = plotOf(doc)

            // صفحة العمل /anime/{slug}/: فهرس الحلقات
            if (!pageUrl.contains("/watch/")) {
                val eps = extractEpisodes(doc)
                if (eps.isEmpty()) {
                    return@withContext DetailInfo(
                        item = item.copy(title = cleanTitle(title)),
                        plot = plot,
                        posterUrl = poster,
                        isSeries = false,
                        sourcesNote = "لا حلقات منشورة لهذا العمل بعد في موقع الأصل"
                    )
                }
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    episodes = eps,
                    sources = emptyList(),
                    isSeries = eps.size > 1
                )
            }

            // صفحة الحلقة /watch/{slug}/: السيرفرات من سكربت الموقع نفسه
            val servers = collectServers(html, pageUrl)
            if (servers.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    isSeries = false,
                    sourcesNote = "لا سيرفرات مشاهدة لهذه الحلقة في موقع الأصل — جرّب عملاً آخر"
                )
            }
            DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                episodes = emptyList(),
                sources = servers,
                isSeries = false
            )
        }

    /** بوستر الصفحة: og:image (أوضح مصدر في هذا القالب — قياس) */
    private fun coverOf(doc: Document): String? {
        return doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.startsWith("http") && isOurHost(it) }
    }

    /** القصة: og:description (قياس: وصف العمل كامل نصاً فيه) */
    private fun plotOf(doc: Document): String? {
        return doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.trim()?.takeIf { it.length > 15 }
    }

    /**
     * فهرس الحلقات من صفحة العمل: ol.ep-list > li.ep > a.ep__link[href]
     * مع .ep__num (الرقم) و.ep__title (عنوان الحلقة — «الحلقة 1 : ولادة
     * حلم») — قائمة واحدة لكل عمل (قياس هايكيوو: 23 حلقة)
     */
    private fun extractEpisodes(doc: Document): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        for (li in doc.select(".ep-list li.ep")) {
            val a = li.selectFirst("a.ep__link[href]") ?: continue
            val href = a.attr("abs:href").trim()
                .substringBefore("#").substringBefore("?")
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("/watch/")) continue
            if (out.containsKey(href)) continue
            val num = li.selectFirst(".ep__num")?.text()?.trim()
                ?.let { Regex("""(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                ?: TitleCleaner.episodeOf(li.selectFirst(".ep__title")?.text().orEmpty())
                ?: (out.size + 1)
            val label = li.selectFirst(".ep__title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: "الحلقة $num"
            out[href] = EpisodeRef(
                number = num,
                label = label.take(40),
                url = href,
                season = null
            )
        }
        return out.values.sortedBy { it.number }
    }

    /**
     * ★★★ السيرفرات — عزل صارم (أمر المستخدم: «ولا تخلط سيرفراته
     *   مع موقع اخر»): المصدر الوحيد للقائمة هو سكربت
     *   data-player-sources في صفحة الحلقة نفسها على
     *   spacepowerfans.com — سيرفرات الموقع (Mega/4shared/Ok/Server1)
     *   بجوداتها كما يعلنها، ولا يُضاف سيرفر من أي موقع آخر أبداً.
     */
    private fun collectServers(html: String, pageUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()

        val m = Regex(
            """<script[^>]*type="application/json"[^>]*data-player-sources[^>]*>(.*?)</script>"""
        ).find(html) ?: return out
        val data = runCatching { JSONArray(m.groupValues[1]) }.getOrNull() ?: return out

        for (i in 0 until data.length()) {
            val server = data.optJSONObject(i) ?: continue
            val name = server.optString("name").trim()
            val links = server.optJSONArray("links") ?: continue
            for (j in 0 until links.length()) {
                if (out.size >= MAX_SERVERS) break
                val link = links.optJSONObject(j) ?: continue
                if (link.optBoolean("broken", false)) continue
                val url = link.optString("url").trim()
                if (url.isBlank()) continue
                val q = link.optString("q").trim().takeIf { it.isNotBlank() }
                val label = if (q != null) "$name — $q" else name
                // ★ روابط mega تحمل مفتاح الفك بعد # — تُحفظ كاملة كما هي
                if (!seen.add(url)) continue
                out += VideoSource(
                    id = "$id:s${out.size}",
                    label = label.take(30).ifBlank { "سيرفر ${out.size + 1}" },
                    quality = q,
                    url = url,
                    kind = kindOfServer(url),
                    note = pageUrl
                )
            }
        }
        return out
    }

    /** نوع السيرفر — سيرفرات الموقع نفسه فقط (Mega/4shared تُحلان هنا) */
    private fun kindOfServer(url: String): SourceKind = when {
        url.contains("mega.nz") -> SourceKind.DIRECT
        url.contains("4shared.com") -> SourceKind.DIRECT
        else -> EmbedResolver.kindOf(url) // Ok (ok.ru → WEBVIEW) والباش المباشر
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — سيرفرات الموقع الأربعة كما هي
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val url = source.url
            val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
            when {
                host.contains("mega.nz") -> resolveMega(url)

                host.contains("4shared.com") -> resolve4shared(url)

                // وسائط مباشرة (Server1 — ccdko80.com بمرجع الموقع) — كما هي
                Regex("""\.(mp4|m3u8|mkv)(\?|$)""").containsMatchIn(url) ->
                    ResolvedLink(
                        url = url,
                        headers = mapOf(
                            "User-Agent" to Http.userAgent,
                            "Referer" to home()
                        ),
                        mediaKind = if (url.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                        ttlSeconds = null,
                        resolvedAtEpochMs = System.currentTimeMillis(),
                        canSeek = true
                    )

                else -> EmbedResolver.resolve(source, source.note ?: home())
            }
        }

    /**
     * ★ سيرفر Mega — واجهة MEGA العامة:
     * POST g.api.mega.co.nz/cs?id=0&n={handle} بـ[{"a":"g","p":"{handle}",
     * "g":1,"ssl":1}] يرد [{"s":الحجم,"at":"…","g":"https://…userstorage
     * .mega.co.nz/dl/…"}] — رابط الملف المشفّر AES-128-CTR بمفتاح
     * الرابط (يصل المشغّل عبر megaKeyB64Url فيفكه MegaCtrDataSource
     * جارياً — قياس مخبري مؤكد). الروابط الميتة ترد رمز خطأ (قياس:
     * -16 لملف محذوف) — رسالة عربية واضحة تتجاوز للسيرفر التالي.
     */
    private fun resolveMega(embedUrl: String): ResolvedLink {
        val frag = embedUrl.substringAfter("mega.nz/").substringAfter("embed/", embedUrl)
        val handle = frag.substringBefore("#").trim()
        val key = frag.substringAfter("#", "").trim()
        if (handle.length !in 6..12 || key.length < 40)
            throw IllegalStateException("رابط Mega غير صالح")
        val r = Http.post(
            url = "https://g.api.mega.co.nz/cs?id=0&n=$handle",
            body = """[{"a":"g","p":"$handle","g":1,"ssl":1}]""",
            contentType = "text/plain;charset=UTF-8"
        )
        if (!r.isOk || r.body.isBlank())
            throw IllegalStateException("تعذر الوصول إلى سيرفر Mega — أعد المحاولة")
        val arr = runCatching { JSONArray(r.body) }.getOrNull()
            ?: throw IllegalStateException("استجابة MEGA غير مفهومة")
        if (arr.length() == 0)
            throw IllegalStateException("رابط Mega لم يعد متاحاً — جرّب سيرفراً آخر")
        val obj = arr.optJSONObject(0)
            ?: throw IllegalStateException("ملف Mega محذوف أو منتهي الصلاحية — جرّب سيرفراً آخر")
        val g = obj.optString("g").trim()
        if (g.isBlank())
            throw IllegalStateException("ملف Mega محذوف أو منتهي الصلاحية — جرّب سيرفراً آخر")
        return ResolvedLink(
            url = g,
            headers = mapOf("User-Agent" to Http.userAgent),
            mediaKind = MediaKind.MP4,
            megaKeyB64Url = key,
            // توكن g طويل العمر عملياً — نجدده كل 6 ساعات
            ttlSeconds = 6L * 3_600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /**
     * ★ سيرفر 4shared — صفحة التضمين تحمل <source src="…preview.mp4">
     * مباشراً: زيارة الصفحة أولاً تخزّن كوكيز الجلسة (day1host) في
     * جرة OkHttp المشتركة (يشترك فيها عميل التشغيل) ثم الرابط يخدَّم
     * 206 بمدى كامل بمرجع 4shared (قياس مخبري). الملفات المحذوفة ترد
     * صفحة «not available» بلا <source> — رسالة تتجاوز للسيرفر التالي.
     */
    private fun resolve4shared(embedUrl: String): ResolvedLink {
        val page = Http.fetch(embedUrl, referer = "https://www.4shared.com/")
        if (!page.isOk || page.body.isBlank())
            throw IllegalStateException("تعذر الوصول إلى سيرفر 4shared — أعد المحاولة")
        val src = Regex("""<source[^>]+src="([^"]+)"""").find(page.body)
            ?.groupValues?.get(1)?.trim()
        if (src.isNullOrBlank())
            throw IllegalStateException("الملف لم يعد متاحاً على 4shared — جرّب سيرفراً آخر")
        // فحص حي بنطاق صغير بنفس الجرة (الكوكيز تلحق تلقائياً)
        val probe = Http.fetch(
            src,
            referer = "https://www.4shared.com/",
            extraHeaders = mapOf("Range" to "bytes=0-99")
        )
        if (!probe.isOk)
            throw IllegalStateException("تعذر تشغيل ملف 4shared — جرّب سيرفراً آخر")
        return ResolvedLink(
            url = src,
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to "https://www.4shared.com/"
            ),
            mediaKind = MediaKind.MP4,
            ttlSeconds = 6L * 3_600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }
}
