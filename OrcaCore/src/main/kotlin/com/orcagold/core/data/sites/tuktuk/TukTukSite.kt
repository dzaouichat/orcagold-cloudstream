package com.orcagold.core.data.sites.tuktuk
import com.orcagold.core.shim.Base64Shim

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
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ★ السيرفر 10 — توك توك سينما (tuktukhd.com) — v2.4.3
 *
 * أفلام ومسلسلات (أجنبية/تركية/آسيوية) وأنمي — ووردبريس بقالب
 * TukTukCinema3 (كل القياسات 200 مباشرة بلا أي حماية — 2026-10-07).
 *
 * البنية الحية المُقاسة بالكامل:
 *  - البطاقات: div.Block--Item > a[href][title] فيها
 *    div.Poster--Block img[src] (بوستر 500x750 webp) +
 *    span.Ribbon (مدبلج/مترجم) + div.Block--Info h2.title +
 *    ul.Genres li (تصنيفات).
 *  - الأقسام:
 *      أفلام            = /category/movies-2/
 *      مسلسلات أجنبية   = /sercat/مسلسلات-اجنبي/
 *      مسلسلات تركية    = /sercat/مسلسلات-تركي/
 *      مسلسلات آسيوية   = /sercat/مسلسلات-أسيوي/
 *      قائمة الأنمي     = /sercat/قائمة-الانمي/
 *      الجديد           = /recent/   (خليط حلقات/أفلام/مسلسلات)
 *  - الترقيم: /page/N/ القياسي لكل الأقسام (قياس ص2 = 30 بطاقة).
 *  - البحث: /?s={q} (قياس: بطاقات Block--Item).
 *  - المسلسل = /series/{slug}/: قسم SeriesSeasons (بطاقات
 *    SeriesPosterCard لكل موسم → /series/الموسم-N-{slug}/) وقسم
 *    SeriesEpisodes (شبكة a.SeriesEpisodeCard لحلقات الموسم الأخير،
 *    ترقيم <strong>N</strong> داخل div.SeriesEpisodeNumber أو من
 *    الرابط «الحلقة-N») + ترقيم /page/N/ للمسلسل نفسه وللمواسم
 *    (getMoreByScroll — نسحب الصفحات حتى الفراغ).
 *  - صفحة الفيلم/الحلقة: iframe#main-video-frame[data-crypt] =
 *    base64 → مشغل megatuktuk.store/iframe/{code} (نسخة megamax
 *    كاملة: نفس version ونفس بروتوكول Inertia partial — قياس:
 *    3 جودات × 9 مرايا: earnvids(lolololu)/Firestream/vidara/
 *    doodstream(playmogo)/upnshare(tuktuk.upns.one)/mixdrop/byse/
 *    lulustream/streamtape).
 *    + سيرفر VIP واحد (data-link مشفر بشيفرة خاصة بالموقع — يُتخطى).
 *  - سيرفرات التحميل go.php?u=base64 → share4max.org (تحميل فقط —
 *    تُتخطى؛ مرايا المشاهدة تغني عنها).
 *
 * حل المضيفين (كلها عبر الموزّع الموحد + مساران خاصان):
 *  1) megatuktuk.store (نسخة megamax) → Inertia partial → مرايا
 *     الجودات (نفس بروتوكول السيرفرين 7 و9 — يعمل بلا مرجع — قياس).
 *  2) tuktuk.upns.one/{id} → نفس عائلة upns في risto/lodynet:
 *     GET /api/v1/video?id= → هيكس AES-128-CBC بنفس المفتاح والIV
 *     الثابتين → cfNative = HLS (720p/1080p — قياس فك ناجح).
 *  3) البقية عبر EmbedResolver: playmogo (DOOD)، streamtape،
 *     firestream، vidaraa (VIDARA)، lulustream/mixdrop (PACKER)،
 *     lolololu (واجهة earnvids → PACKER افتراضي)، byseraguci (SPA —
 *     يفشل ويتخطاه المشغل تلقائياً).
 */
object TukTukSite : SiteModule {

    private const val TAG = "TUKTUK"

    override val id = "tuktuk"
    override val title = "4 · توك توك سينما"
    override val tagline = "أفلام ومسلسلات وأنمي مترجمة"
    override val accentColor = 0xFF53C3FF

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("foreign", "مسلسلات أجنبية"),
        BrowseTab("turkish", "مسلسلات تركية"),
        BrowseTab("asian", "مسلسلات آسيوية"),
        BrowseTab("anime", "أنمي"),
        BrowseTab("recent", "الجديد"),
    )

    /** تعريف تبويب: مسار القسم (V1.0.36 — قياس حي 2026-11-17 على tukcima.com:
     *  القوائم صارت /category/... بدل /sercat/ وmovies-2)
     *  ★★★ v2.5.0 (2026-11-30 — سجل المستخدم s36q1li على tuktukcinemas.com):
     *  النطاق استقر على tuktukcinemas.com وبنيته صارت: الأفلام تحت
     *  ‎/category/movies-2/افلام-اجنبي‏ و(قياس البحث الحي على صفحات الموقع
     *  نفسها) والمسلسلات الأجنبية/الآسيوية تحت ‎/sercat/‏ والمسلسلات
     *  التركية تحت ‎/category/series-1/‏ والأنمي تحت ‎/category/anime-6/‏ —
     *  المسارات القديمة /category/movies/ و/category/series/‏ لا وجود لها
     *  على النطاق الجديد فكانت تبويبات الأفلام والأجنبي والتركي والآسيوي
     *  والأنمي تعود فارغة بينما الرئيسية تعمل */
    private val tabs = mapOf(
        "movies" to "/category/movies-2/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a/",
        "foreign" to "/sercat/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a3%d8%ac%d9%86%d8%a8%d9%8a/",
        "turkish" to "/category/series-1/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a/",
        "asian" to "/sercat/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a3%d8%b3%d9%8a%d9%88%d9%8a/",
        "anime" to "/category/anime-6/%d8%a7%d9%86%d9%85%d9%8a-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/",
        "recent" to "/recent/",
    )

    /** أقصى صفحات حلقات المسلسل/الموسم (سحب كامل عبر getMoreByScroll) */
    private const val MAX_EP_PAGES = 12

    /** سقف قائمة السيرفرات في صفحة المشاهدة */
    private const val SOURCES_CAP = 16

    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في توك توك سينما حالياً — " +
            "جرّب سيرفراً آخر من القائمة الرئيسية."

    /** مضيفون موتى تاريخياً — لا طلبات عبثية */
    private val DEAD_HOSTS = listOf(
        "openload", "vev.io", "streamango", "vidup.io", "thevideo.me",
        "vidoza", "rapidvideo"
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    // ★ V1.0.37 — أمر المستخدم 2026-11-18: النطاق الأساسي هو
    //   tuktukcinemas.com حصراً (يعبر تحدي CF داخل التطبيق عبر بوابة
    //   WebView) — tukcima.com مرآة احتياطية يقبلها مرشّح المضيف
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "tuktukcinemas.com" }).trimEnd('/')

    // =====================================================================
    //  القوائم والبحث
    // =====================================================================

    // =====================================================================
    // الجلب — ★★★ V1.0.8 صيانة شاملة: الموقع انتقل خلف تحدي
    // Cloudflare (قياس 2026-11-12: قوائمه وبحثه يردان 403 «Just a
    // moment…» للجلب المباشر) — الجلب الصادق أولاً كالعادة وعند
    // التحدي عبور المتصفح الخفي الذي يحل ويثبّت كوكيز الجلسة
    // فتُكمل الطلبات اللاحقة مباشرة (نمط فايف تي في v44 نفسه).
    // =====================================================================

    private suspend fun fetchPage(url: String): String {
        val direct = runCatching { Http.fetch(url, referer = base() + "/") }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank()
        ) return direct.body
        return runCatching {
            com.orcagold.core.extract.WebViewFetch.fetch(
                com.orcagold.core.shim.AppContext.instance, url
            )
        }.getOrDefault("")
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabs[tabId] ?: return@withContext emptyList()
            val url = if (page <= 1) base() + path
            else base() + path.trimEnd('/') + "/page/$page/"
            val html = fetchPage(url)
            val items = parseCards(html)
                        items
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = URLEncoder.encode(query, "UTF-8")
            val url = if (page <= 1) base() + "/?s=" + q
            else base() + "/page/$page/?s=" + q
            val html = fetchPage(url)
            parseCards(html).also {
                            }
        }

    /** فك بطاقات div.Block--Item من أي صفحة قائمة/بحث */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("div.Block--Item > a")) {
            val href = a.attr("abs:href").trim()
            if (href.isBlank() || !isOurHost(href)) continue
            val title = clean(a.attr("title"))
                .ifBlank { clean(a.selectFirst("h2.title")?.text()) }
                .ifBlank { clean(a.selectFirst("h3")?.text()) }
            if (title.isBlank()) continue
            // البوستر: data-src أولاً (صفحات sercat تستخدم src=no.png
            // كعنصر نائب مع data-src الحقيقي — قياس)، وإلا src القياسي
            val img = a.selectFirst("div.Poster--Block img")
            val poster = img?.attr("abs:data-src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("abs:src")?.takeIf { it.isNotBlank() }
            val ribbon = clean(a.selectFirst("span.Ribbon")?.text())
            val dec = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
            val type = when {
                dec.contains("/series/") -> ItemType.SERIES
                dec.contains("الحلقة-") || title.contains("الحلقة") -> ItemType.EPISODE
                else -> ItemType.MOVIE
            }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = type,
                note = ribbon.ifBlank { null }
            )
        }
        return out.values.toList()
    }

    private fun clean(s: String?): String =
        (s ?: "").replace("\uFEFF", "").replace(Regex("\\s+"), " ").trim()

    /**
     * ★ v45 — مضيف بطاقة توك توك: الموقع دوّار الدومينات (tuktukhd.com
     * حول 301 إلى tuktukcinemas.com بقياس حي 2026-10-26) والمرشّح
     * القديم كان يقبل tuktukhd.com حرفياً فيُسقط كل البطاقات بعد
     * التحويل. القبول الآن لأي مضيف يحمل كلمة tuktuk (القديم والجديد
     * وأي مرآة قادمة) أو يطابق عاصمة القواعد الحالية — بلا أي تخمين.
     */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        // ★ V1.0.36 — tukcima.com النطاق الجديد لا يحمل كلمة tuktuk —
        //   تُضاف كلمة tukcima لقائمة الكلمات المقبولة مع عاصمة القواعد
        host.contains("tuktuk") || host.contains("tukcima") || host == runCatching {
            URI(base()).host?.lowercase()
        }.getOrNull()
    }.getOrDefault(false)

    // =====================================================================
    //  صفحة التفاصيل
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            when {
                // مسلسل أو موسم (صفحة /series/ تسرد حلقاته ومواسمه)
                item.url.contains("/series/") -> seriesDetail(item)
                // حلقة أو فيلم — صفحة مشاهدة جاهزة
                else -> watchDetail(item)
            }
        }

    private fun readMeta(doc: Document): Triple<String, String?, String?> {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: doc.title().substringBefore("- توك توك").trim()
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        return Triple(title, poster, plot)
    }

    /**
     * صفحة مسلسل/موسم:
     *  - الموسم (الرابط يحوي «الموسم-») → حلقاته مباشرة (بسحب كل صفحاتها).
     *  - المسلسل متعدد المواسم (قسم SeriesSeasons) → قائمة مواسمه،
     *    والموسم بدوره يفتح كمسلسل بحلقاته (نفس منطق السيرفر 7).
     *  - المسلسل الأحادي (أنمي غالباً) → حلقاته مباشرة.
     */
    private suspend fun seriesDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = fetchPage(item.url)
            if (html.isBlank()) {
                                return@withContext DetailInfo(item = item, isSeries = true)
            }
            val doc = Jsoup.parse(html, item.url)
            val (metaTitle, poster, plot) = readMeta(doc)
            val isSeason = runCatching {
                URLDecoder.decode(item.url, "UTF-8").contains("الموسم-")
            }.getOrDefault(false)

            // مواسم المسلسل (لغير صفحات المواسم)
            val seasons = mutableListOf<EpisodeRef>()
            if (!isSeason) {
                val seen = mutableSetOf<String>()
                for (a in doc.select("section.SeriesSeasons div.SeriesPosterCard a[href]")) {
                    val href = a.attr("abs:href").trim()
                    if (href.isBlank() || !href.contains("/series/") || !seen.add(href)) continue
                    val label = clean(a.selectFirst("h3")?.text())
                        .ifBlank { clean(a.attr("title")) }
                    if (label.isBlank()) continue
                    val num = Regex("""الموسم\s*(\d+)""").find(label)
                        ?.groupValues?.get(1)?.toIntOrNull() ?: seasons.size + 1
                    seasons += EpisodeRef(number = num, label = label.take(30), url = href)
                }
            }

            // ★ v41 — حلقات مباشرة أولاً: صفحة مسلسل بموسم واحد (قياس حي
            //   The Drop: بطاقة موسم واحدة + قسم SeriesEpisodes بحلقات
            //   1-7 الفعلية) — القديم كان يحذف الحلقات متى وُجدت مواسم
            //   فيرى المستخدم «الموسم 1» حلقةً وحيدة بلا سيرفرات
            val inline = pullEpisodes(item.url, doc)
            val finalEpisodes = when {
                inline.isNotEmpty() && seasons.size <= 1 -> inline.map { e ->
                    e.copy(season = seasons.firstOrNull()?.number ?: seasonNumFromUrl(e.url))
                }
                seasons.isNotEmpty() -> seasons
                else -> inline
            }

            val range = finalEpisodes.map { it.number }.filter { it > 0 }
                .takeIf { it.isNotEmpty() }?.let { "${it.min()}..${it.max()}" }
                        DetailInfo(
                item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
                plot = plot,
                posterUrl = poster ?: item.posterUrl,
                episodes = finalEpisodes,
                sources = emptyList(),
                isSeries = true
            )
        }

    /**
     * كل حلقات صفحة مسلسل/موسم: الصفحة الأولى + تتبع /page/N/ حتى
     * الفراغ (سحب كامل — الحلقات معروضة تنازلياً بالموقع فنرتبها
     * تصاعدياً كما في بقية السيرفرات).
     */
    private suspend fun pullEpisodes(firstUrl: String, firstDoc: Document? = null): List<EpisodeRef> {
        val byUrl = LinkedHashMap<String, EpisodeRef>()
        var page = 0
        var url = firstUrl
        while (page < MAX_EP_PAGES) {
            val doc = if (page == 0 && firstDoc != null) {
                firstDoc
            } else {
                val html = fetchPage(url)
                if (html.isBlank()) break
                Jsoup.parse(html, url)
            }
            var added = 0
            for (a in doc.select("section.SeriesEpisodes a.SeriesEpisodeCard[href]")) {
                val href = a.attr("abs:href").trim()
                if (href.isBlank() || !isOurHost(href)) continue
                if (byUrl.containsKey(href)) continue
                val num = a.selectFirst("div.SeriesEpisodeNumber strong")
                    ?.text()?.trim()?.toIntOrNull()
                    ?: epNumFromUrl(href)
                    ?: (byUrl.size + 1)
                byUrl[href] = EpisodeRef(number = num, label = "الحلقة $num", url = href)
                added++
            }
            page++
            if (added == 0) break
            url = firstUrl.trimEnd('/') + "/page/${page + 1}/"
        }
        return byUrl.values.sortedBy { it.number }
    }

    /** رقم الحلقة من الرابط «…-الحلقة-N-…» (بأي ترميز) */
    private fun epNumFromUrl(href: String): Int? {
        val dec = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
        return Regex("""الحلقة[-_(\s]*(\d+)""").find(dec)
            ?.groupValues?.get(1)?.toIntOrNull()
    }

    /** ★ v41→v43 — رقم الموسم من رابط الحلقة «…-الموسم-الاول-…» أو «الموسم-1» */
    private fun seasonNumFromUrl(href: String): Int? {
        val dec = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
        Regex("""الموسم[-_(\s]*(\d+)""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
            ?.let { return it }
        return ordinalNum(
            Regex("""الموسم[-_(\s]*(ال\w+)""").find(dec)?.groupValues?.get(1)
        )
    }

    /** ★ v41→v43 — ترتيبية عربية بخريطة أزواج (كانت قائمة مسطّحة
     *  بindex+1 فتعطي «الأول»=2 و«الثاني»=5 زوراً — علة كامنة
     *  كشفتها محاكاة v43 وحُسمت بالأزواج) */
    private val ORDINALS = mapOf(
        "الاول" to 1, "الأول" to 1, "الاولي" to 1, "الأولي" to 1,
        "الاولى" to 1, "الأولى" to 1,
        "الثاني" to 2, "الثانية" to 2, "الثالث" to 3, "الثالثة" to 3,
        "الرابع" to 4, "الرابعة" to 4, "الخامس" to 5, "الخامسة" to 5,
        "السادس" to 6, "السادسة" to 6, "السابع" to 7, "السابعة" to 7,
        "الثامن" to 8, "الثامنة" to 8, "التاسع" to 9, "التاسعة" to 9,
        "العاشر" to 10, "العاشرة" to 10
    )

    private fun ordinalNum(w: String?): Int? = w?.let { ORDINALS[it] }

    /**
     * صفحة فيلم/حلقة: iframe data-crypt (base64 → megatuktuk =
     * نسخة megamax) يتوسّع لمرايا جوداته؛ سيرفر VIP المشفر يُتخطى
     * ويُحصى للتشخيص.
     */
    private suspend fun watchDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = runCatching {
                fetchPage(item.url).takeIf { it.isNotBlank() && !Http.isChallenge(it) } ?: ""
            }.getOrDefault("")
            if (html.isBlank()) {
                                return@withContext DetailInfo(item = item)
            }
            val doc = Jsoup.parse(html, item.url)
            val (metaTitle, poster, plot) = readMeta(doc)

            // المشغل الرئيسي — data-crypt (إطار الإعلان يحمل
            // data-trailer-src فلا يُصاب بـ data-crypt — قياس)
            val crypt = Regex("""data-crypt="([A-Za-z0-9+/=]+)"""")
                .find(html)?.groupValues?.get(1)
            val mainEmbed = crypt?.let { b64(it) }.orEmpty()
            var vipCount = 0
            val mirrors = mutableListOf<VideoSource>()
            val direct = mutableListOf<VideoSource>()

            if (mainEmbed.isBlank()) {
                // ★★★ V1.0.37 — صيانة 2026-11-18: بنية السيرفرات الجديدة
                //   (قياس حي على tukcima/tuktukcinemas): صفحة /watch/ تسرد
                //   السيرفرات مباشرة مكشوفة في li[data-link] (doodstream/
                //   mixdrop/streamtape…) — لا data-crypt بعد الآن. تُقرأ
                //   كلها فوراً؛ li الفارغ بلا data-link هو VIP ويُحصى.
                for (li in doc.select("li[data-link]")) {
                    if (direct.size + mirrors.size >= SOURCES_CAP) break
                    val link = li.attr("data-link").trim()
                        .substringBefore("#")
                    if (!link.startsWith("http")) continue
                    val host = runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty()
                    if (host.isBlank()) continue
                    if (DEAD_HOSTS.any { host.contains(it) }) continue
                    val label = li.selectFirst("span")?.text()?.trim().orEmpty()
                        .ifBlank { host.removePrefix("www.").substringBefore(".") }
                    direct += VideoSource(
                        id = "tk-dl-${direct.size}",
                        label = label.take(26),
                        url = link,
                        kind = EmbedResolver.kindOf(link),
                        note = base() + "/watch/"
                    )
                }
                vipCount = Regex("""<li\s+class="server--item(?![^"]*data-link)""")
                    .findAll(html).count()
            } else {
                val host = runCatching { URI(mainEmbed).host?.lowercase() }.getOrNull().orEmpty()
                // ★ v1.0.8 — نطاقات megamax/ميغاتكتك تتقلب (قياس حي:
                // تحوّل من megamax.me إلى q7v3k8m2p1.top) فيكفينا توقيع
                // المسار /iframe/ — بروتوكول Inertia نفسه على أي نطاق دوّار.
                val inertia = if (host.contains("megatuktuk") ||
                    host.contains("megamax") || mainEmbed.contains("/iframe/")
                ) megamaxMirrors(mainEmbed) else emptyList()
                if (inertia.isNotEmpty()) {
                    val embedOrigin = runCatching {
                        val u = URI(mainEmbed)
                        (u.scheme ?: "https") + "://" + u.host + "/"
                    }.getOrDefault("https://$host/")
                    // يتوسّع إلى مرايا الجودات (نفس بروتوكول السيرفرين 7 و9)
                    for (m in inertia) {
                        mirrors += VideoSource(
                            id = "tk-m-${m.driver}-${m.quality}",
                            label = "${m.quality} · ${m.driverName}",
                            quality = m.quality,
                            url = m.link,
                            kind = EmbedResolver.kindOf(m.link),
                            note = embedOrigin
                        )
                    }
                } else when {
                    host.contains(".upns.") -> direct += VideoSource(
                        id = "tk-upns",
                        label = "TukTuk Player",
                        url = mainEmbed,
                        kind = SourceKind.HLS,
                        note = base() + "/"
                    )
                    else -> direct += VideoSource(
                        id = "tk-main",
                        label = "المشغل الرئيسي",
                        url = mainEmbed,
                        kind = EmbedResolver.kindOf(mainEmbed),
                        note = base() + "/"
                    )
                }
                // سيرفرات data-link المشفرة (VIP) — تُحصى للتشخيص فقط
                vipCount = Regex("""<li\s+data-link="[^"]*"[^>]*class="server--item""")
                    .findAll(html).count()
            }

            // الأفضلية: مشغل الموقع ثم المرايا المرتبة
            val sources = (
                direct + mirrors.sortedBy { m -> mirrorRank(m.url) }
                ).filter { src ->
                    val h = runCatching { URI(src.url).host?.lowercase() }.getOrNull().orEmpty()
                    h.isNotEmpty() && DEAD_HOSTS.none { h.contains(it) }
                }.distinctBy { it.url }.take(SOURCES_CAP)

            val sourcesNote = when {
                sources.isNotEmpty() -> null
                vipCount > 0 ->
                    "سيرفرات المشاهدة لهذا العمل محجوزة لمشتركي VIP في توك توك سينما " +
                        "والموقع لا يعرض لها مشغلاً حراً — جرّب عملاً آخر أو سيرفراً آخر."
                else -> NO_SERVERS_NOTE
            }
                        DetailInfo(
                item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
                plot = plot,
                posterUrl = poster ?: item.posterUrl,
                episodes = emptyList(),
                sources = sources,
                isSeries = false,
                sourcesNote = sourcesNote
            )
        }

    private fun b64(s: String): String = runCatching {
        if (s.isBlank()) return ""
        val padded = s + "=".repeat((-s.length) % 4)
        String(Base64Shim.decode(padded), Charsets.UTF_8).trim()
    }.getOrDefault("")

    // =====================================================================
    //  megatuktuk (نسخة megamax) — Inertia partial reload
    // =====================================================================

    private data class Mirror(
        val quality: String,
        val driver: String,
        val driverName: String,
        val link: String
    )

    /** اسم عرضي أنيق لكل مضيف */
    private fun driverName(driver: String): String = when (driver.lowercase()) {
        "uqload" -> "Uqload"
        "vidmoly" -> "Vidmoly"
        "streamhg", "streamwish" -> "StreamHG"
        "lulustream", "lulu" -> "Lulu"
        "mixdrop" -> "MixDrop"
        "doodstream", "dood" -> "Dood"
        "vidara" -> "Vidara"
        "earnvids", "vidhide" -> "VidHide"
        "firestream" -> "FireStream"
        "streamruby" -> "StreamRuby" // ★ v43 — مضيف جديد ظهر بقياس 2026-10-22
        "upnshare", "upns" -> "TukTuk Player"
        "byse" -> "Byse"
        "voe" -> "Voe"
        "streamtape" -> "StreamTape"
        else -> driver.replaceFirstChar { it.uppercase() }.take(12)
    }

    /** أولوية المضيفين — الأكثر موثوقية أولاً (قياسات 2026-10) */
    private fun driverPriority(driver: String): Int = when (driver.lowercase()) {
        "vidmoly" -> 0
        "streamhg", "streamwish" -> 1
        "vidhide", "earnvids", "lulustream", "lulu" -> 2
        "upnshare", "upns" -> 3
        "vidara" -> 4
        "streamruby" -> 5 // ★ v43 — مضيف جديد (stmruby.com — قياس 2026-10-22)
        "streamtape" -> 6
        "firestream" -> 7
        "doodstream", "dood" -> 8
        "uqload" -> 9
        "mixdrop" -> 10
        "byse" -> 11
        "voe" -> 12
        else -> 13
    }

    private fun mirrorRank(link: String): Int =
        runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty().let { host ->
            when {
                host.contains("vidmoly") -> 0
                host.contains("upns.") -> 1
                host.contains("streamwish") || host.contains("hgcloud") -> 2
                host.contains("vidhide") || host.contains("lulustream") ||
                    host.contains("lolololu") -> 3
                host.contains("vidara") -> 4
                host.contains("streamruby") || host.contains("stmruby") -> 5
                host.contains("tape") -> 6
                host.contains("firestream") -> 7
                host.contains("dood") || host.contains("playmogo") -> 8
                host.contains("uqload") -> 9
                host.contains("mixdrop") || host.contains("mxdrop") -> 10
                host.contains("byse") -> 11
                host.contains("voe") -> 12
                else -> 13
            }
        }

    /** megatuktuk/megamax iframe → Inertia → مرايا الجودات (فشل أي مرحلة = قائمة فارغة) */
    private fun megamaxMirrors(iframeUrl: String): List<Mirror> = runCatching {
        val page = Http.fetch(iframeUrl).body
        if (page.isBlank()) return@runCatching emptyList<Mirror>()
        val version = Regex(""""version"\s*:\s*"([^"]+)"""")
            .find(page)?.groupValues?.get(1)
            ?: return@runCatching emptyList<Mirror>()
        val resp = Http.fetch(
            iframeUrl,
            extraHeaders = mapOf(
                "X-Inertia" to "true",
                "X-Inertia-Version" to version,
                "X-Inertia-Partial-Component" to "files/mirror/video",
                "X-Inertia-Partial-Data" to "streams",
                "Accept" to "application/json"
            )
        )
        if (!resp.isOk) return@runCatching emptyList<Mirror>()
        val streams = JSONObject(resp.body)
            .optJSONObject("props")?.optJSONObject("streams")
            ?: return@runCatching emptyList<Mirror>()
        if (streams.optString("status") != "success") {
            return@runCatching emptyList<Mirror>()
        }
        val groups = streams.optJSONArray("data")
            ?: return@runCatching emptyList<Mirror>()
        val out = mutableListOf<Mirror>()
        for (g in 0 until groups.length()) {
            val group = groups.optJSONObject(g) ?: continue
            val quality = group.optString("label").substringBefore(" (").ifBlank { "Auto" }
            val mirrors = group.optJSONArray("mirrors") ?: continue
            val sorted = (0 until mirrors.length())
                .mapNotNull { mirrors.optJSONObject(it) }
                .sortedBy { driverPriority(it.optString("driver")) }
            for (m in sorted) {
                var link = m.optString("link").trim()
                if (link.startsWith("//")) link = "https:$link"
                if (!link.startsWith("http")) continue
                val driver = m.optString("driver").ifBlank { "host" }
                out += Mirror(quality, driver, driverName(driver), link)
            }
        }
                out
    }.getOrElse {
                emptyList()
    }

    // =====================================================================
    //  الحل النهائي
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        val host = runCatching { URI(source.url).host?.lowercase() }.getOrNull().orEmpty()
        return when {
            host.contains(".upns.") -> resolveUpns(source.url)
            else -> EmbedResolver.resolve(source, base() + "/")
        }
    }

    /**
     * مشغل توك توك نفسه (عائلة upns — نفس مفتاح risto/lodynet قياساً):
     * GET /api/v1/video?id={fragment} → هيكس AES-128-CBC → cfNative
     * (HLS 720p/1080p). يُشغَّل بلا مرجع (المرجع الأجنبي يرفض).
     */
    private fun resolveUpns(embedUrl: String): ResolvedLink {
        val frag = embedUrl.substringAfter('#', "").substringBefore('&').trim()
        if (frag.isBlank()) throw IllegalStateException("رابط مشغل توك توك تالف — جرّب سيرفرا آخر")
        val origin = runCatching { URI(embedUrl) }.getOrNull()
            ?.let { "${it.scheme}://${it.host}" }
            ?: throw IllegalStateException("رابط مشغل توك توك تالف — جرّب سيرفرا آخر")
        val raw = runCatching { Http.fetch("$origin/api/v1/video?id=$frag").body.trim() }.getOrNull()
        if (raw.isNullOrBlank()) {
            throw IllegalStateException("تعذر جلب بيانات مشغل توك توك — جرّب سيرفرا آخر")
        }
        val obj = runCatching { JSONObject(raw) }
            .recoverCatching {
                if (!raw.matches(Regex("[0-9a-fA-F]{64,}"))) throw it
                JSONObject(decryptUpnsHex(raw))
            }.getOrNull()
            ?: throw IllegalStateException("تعذر فك تشفير مشغل توك توك")
        if (obj.optString("message").contains("not found", ignoreCase = true)) {
            throw IllegalStateException("هذا المقطع محذوف من مشغل توك توك — جرّب سيرفرا آخر")
        }
        // ★★★ v29 — حمولات upns تختلف بحسب بلد الزائر (قياس حي 2026-10-20:
        //   نفس النداء من شبكة أخرى يرد JSON كاملاً بالمفتاح cfNative بينما
        //   رد جهاز المستخدم 4065 حرفاً بلا أي حقل من الحقلين المفحوصين
        //   سابقاً) — نجرّب كل حقول الروابط المعروفة للعائلة بالترتيب،
        //   ونُظهر رسالة الخادم الحقيقية إن رفض بدل خطأ عام
        fun linkCandidates(): Sequence<String> = sequence {
            yield(obj.optString("cfNative"))
            yield(obj.optString("source"))
            yield(obj.optString("file"))
            yield(obj.optString("link"))
            yield(obj.optString("url"))
            val sources = runCatching { obj.optJSONArray("sources") }.getOrNull()
            if (sources != null) {
                for (i in 0 until sources.length()) {
                    // ★ v30 — إصلاح فشل ترجمة CI (TukTukSite.kt:579/580):
                    //   كوتلن يمنع نداء yield المقيّد داخل لامبا runCatching
                    //   مهما كانت inline — يُقبل في جسد باني sequence فقط
                    //   (الyield المباشر أعلاه/أدناه ترجم سليماً في CI
                    //   نفسه). دوال org.json opt* لا ترمي استثناءات أصلاً
                    //   (null أو "" عند الغياب) فالقراءة المباشرة مكافئة
                    //   حرفياً: عنصر مفقود = تخطٍّ كما كان return@runCatching
                    val s = sources.optJSONObject(i) ?: continue
                    yield(s.optString("file"))
                    yield(s.optString("link"))
                }
            }
            // cf-master بديل آخر (نسخة كلاودفلير من القائمة الرئيسية)
            yield(obj.optString("cf"))
        }
        val cf = linkCandidates()
            .map { it.trim() }
            .filter { it.startsWith("http") }
            .firstOrNull()
            // ★ v31 — مسح عميق للشجرة كلها: حمولة الجهاز الجزائري بلا أي
            //   حقل من الحقول المعروفة — أي رابط وسائط تحت أي اسم حقل
            //   جديد يُقبل بدل «لا روابط» (قياس 2026-10-20)
            ?: com.orcagold.core.extract.UpnsPayload.deepMediaLink(obj)
        if (cf.isNullOrBlank()) {
            val srvMsg = obj.optString("message").trim()
            throw IllegalStateException(
                if (srvMsg.isNotBlank()) "مشغل توك توك رفض: $srvMsg — جرّب سيرفرا آخر"
                else "لا روابط في مشغل توك توك — جرّب سيرفرا آخر"
            )
        }
        val ttl = obj.optJSONObject("pk")?.optLong("kx", 0L)?.let { kx ->
            (kx - System.currentTimeMillis() / 1000).coerceIn(60L, 14400L)
        } ?: 10800L
                return ResolvedLink(
            url = cf,
            // ★ v1.0.0 — قياس عائلة upns 2026-10-15 (risto/lodynet): القطع
            //   على دومين خارجي يرفض العاري 403 ويقبل مرجع أصل المشغل —
            //   نفس العائلة والبروتوكول لمشغل توك توك
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to "$origin/"
            ),
            // ★ v29 — cf-master بديل هو قائمة HLS أيضاً (امتداد .txt لكنه
            //   قائمة رئيسية بنسخة كلاودفلير — يعاملها مشغلهم كمصدر HLS)
            mediaKind = if (cf.contains(".m3u8") || cf.contains("cf-master")) MediaKind.HLS else MediaKind.MP4,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** فك هيكس upns — AES-128-CBC بمفتاح وIV ثابتين (نفس عائلة risto/lodynet — قياس حي) */
    private fun decryptUpnsHex(hex: String): String = runCatching {
        val key = SecretKeySpec("kiemtienmua911ca".toByteArray(Charsets.UTF_8), "AES")
        val iv = IvParameterSpec("1234567890oiuytr".toByteArray(Charsets.UTF_8))
        val data = ByteArray(hex.length / 2) {
            hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, key, iv)
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrThrow()
}
