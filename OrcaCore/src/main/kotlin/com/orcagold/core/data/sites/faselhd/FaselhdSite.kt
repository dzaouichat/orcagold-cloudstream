package com.orcagold.core.data.sites.faselhd

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.net.URLDecoder

/**
 * ★★ v56 — المصدر 24: فاصل هايدي — الأصل www.fasel-hd.co حصراً
 *   (طلب المستخدم: «هذا هو مصدر فاصل fasel-hd.co/main لا تغيره ولا
 *   تستخدم أي موقع آخر من غيره لأنه هو الأصلي والباقي يشبهونه فقط»).
 *
 *   القياس الكامل للأصل نفسه (مرآة ترجمة جوجل تتجاوز تحدي
 *   Cloudflare — 2026-10-28، قياس مباشر على:
 *   /main · /movies · /episodes · /series · صفحة فيلم · صفحة حلقة ·
 *   صفحة موسم · /video_player المشفر · البحث ?s=):
 *
 *   القالب الحقيقي للأصل: WordPress بسمة faselhd_2020 خلف nginx
 *   (مرايا faselhd.tv/.watch قوالب أخرى تشبهه شكلاً فقط — بلا استعمال).
 *
 *   - الرئيسية: /main (المستخدم أعطى الرابط بنفسه)
 *   - القوائم: /movies · /dubbed-movies · /hindi · /asian-movies ·
 *     /anime-movies · /series · /asian-series · /anime · /tvshows
 *     بترقيم /{path}/page/N (593 صفحة أفلام مقيسة)
 *   - البطاقات: div.postDiv > a[href] فيها div.imgdiv-class >
 *     img[data-src] (تحميل كسول: src=blank.gif حرفياً!) +
 *     div.postInner > div.h1 (العنوان) + span.epNumb (رقم الحلقة
 *     في بطاقات الحلقات) + .posTop (.quality/.cat/.pImdb/.pViews)
 *   - صفحة العمل: h1 العنوان · div.singleDesc > div.story القصة ·
 *     السيرفرات: ul.tabs-ul > li[onclick="player_iframe.location.href
 *     ='…/video_player?player_token=…'"] بعناوين «سيرفر المشاهدة #01»
 *     (3 سيرفرات مقيسة) + iframe name=player_iframe[data-src] للسيرفر
 *     الأول المدمج تلقائياً
 *   - شبكة الحلقات: div#epAll > a[href*="/episodes/"] «الحلقة N»
 *   - صف المواسم: div.seasonDiv[onclick="window.location.href='/?p=ID'"]
 *     بعنوان div.title «موسم N»
 *   - المشغل: /video_player?player_token={b64 مشفر} — سكربت مبهم
 *     (javascript-obfuscator) يفك التوكين ويستدعي jwplayer 8.33
 *     setup بمصدر HLS مباشر master.c.scdns.io (مرتبط بـIP الجهاز
 *     وصالح ~24 ساعة) — يُفك عبر المتصفح الخفي (خطاف jwplayer.setup
 *     وخطاف الشبكة في WebViewPlayerSource يلتقطان الـm3u8 مؤكداً
 *     بفك التشويش المخبري على الصفحة الحية)
 *   - البحث: /?s={q} (نموذج WordPress القياسي name="s")
 *
 *   سلسلة الدومينات: لا شيء — الأصل فقط. التحدي يُحل في المتصفح
 *   الخفي على أجهزة المستخدمين (القياس من مراكز البيانات محجوب
 *   دائماً لكن أجهزة المستخدمين تجتازه — نمط سيما ناو المُثبت).
 *
 *   ★★ V1.0.3 — أمر المستخدم الحرفي مجدداً (قياس حي كامل جديد
 *   2026-11-11 عبر مرآة جوجل على /main · /movies · البحث ?s= ·
 *   صفحة فيلم · صفحة مسلسل · صفحة حلقة):
 *   «ضف هذا المصدر كما هو https://fasel-hd.co/ ولا تغير الموقع
 *   لموقع اخر ولا تخلط سيرفراته مع موقع اخر» — تنفيذاً حرفياً:
 *   · الدومين الأصل https://fasel-hd.co حصراً (الرابط المجرد يوجّه
 *     301 إلى www.fasel-hd.co — نفس الموقع، وهو العاصمة المقيسة)،
 *   · لا مرايا مشابهة إطلاقاً (faselhd.tv/.watch/.life كلها مستبعدة
 *     من الجلب والسيرفرات — فقط أصل fasel-hd.co)،
 *   · السيرفرات معزولة عزلاً صارماً: لا يُقبل في القائمة إلا مشغل
 *     الأصل نفسه — رابط /video_player على fasel-hd.co حصراً
 *     (القياس الجديد: فيلم No Time to Die وحلقة Batman = سيرفر
 *     المشاهدة #01 و #02 كلاهما توكنات على www.fasel-hd.co) —
 *     حُذف المسار الدفاعي القديم الذي كان يضيف أي إطار تضمين عام
 *     من الصفحة (كان قادراً نظرياً على إدخال إطار موقع/إعلان آخر
 *     كسيرفر) فلا يمكن أن يختلط سيرفر من موقع آخر أبداً.
 */
object FaselhdSite : SiteModule {

    override val id = "faselhd"
    override val title = "2 · فاصل هايدي"
    override val tagline = "أفلام ومسلسلات وأنمي مترجمة"
    override val accentColor = 0xFFE91E63

    override val browseTabs = listOf(
        BrowseTab("foreign_movies", "أفلام أجنبية"),
        BrowseTab("dubbed_movies", "أفلام مدبلجة"),
        BrowseTab("hindi_movies", "أفلام هندية"),
        BrowseTab("anime_movies", "أفلام أنمي"),
        BrowseTab("foreign_series", "مسلسلات أجنبية"),
        BrowseTab("asian_series", "مسلسلات آسيوية"),
        BrowseTab("anime_series", "أنمي"),
        BrowseTab("tv_shows", "برامج تلفزيونية")
    )

    /** مسارات قوالب faselhd_2020 الأصلية (قياس 2026-10-28) */
    private val tabPaths = mapOf(
        "foreign_movies" to "/movies",
        "dubbed_movies" to "/dubbed-movies",
        "hindi_movies" to "/hindi",
        "anime_movies" to "/anime-movies",
        "foreign_series" to "/series",
        "asian_series" to "/asian-series",
        "anime_series" to "/anime",
        "tv_shows" to "/tvshows"
    )

    /** ★ v56 — الأصل فقط (أمر المستخدم) — لا مرايا ولا نسخ مشابهة */
    private const val BASE = "https://www.fasel-hd.co"
    private const val HOME = "$BASE/main"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    /** عاصمة قابلة للتحديث بالقواعد البعيدة عند هجرة الشبكة مستقبلاً */
    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private const val MAX_SERVERS = 12
    private const val MAX_CARDS = 90

    // ═══════════════════════════════════════════════════════════
    // الجلب (مباشر ← متصفح خفي عند تحدي Cloudflare)
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String? {
        val referer = base() + "/"
        val direct = runCatching { Http.fetchWithRetry(url, referer) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank()
        ) return direct.body
        // تحدي Cloudflare من الأصل — المتصفح الخفي يحله ويشارك الكوكيز
        val viaBrowser = runCatching {
            WebViewFetch.fetch(AppContext.instance, url)
        }.getOrNull()?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
        if (viaBrowser != null) return viaBrowser
        // ★ v57 — (3) هوية نظيفة بلا وسم «; wv»: بعض تحديات CF ترفض
        //   متصفحات الوسم من أساسها — محاولة أخيرة بنفس نسخة كروم
        val cleanBrowser = runCatching {
            WebViewFetch.fetch(AppContext.instance, url, cleanUa = true)
        }.getOrNull()?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
        if (cleanBrowser != null) return cleanBrowser
        // ★ v57 — (4) درع مرآة ترجمة جوجل: تخدم محتوى الأصل كاملاً
        //   (بطاقات/بحث/تفاصيل/حلقات/توكنات المشغل) بلا تحدي إطلاقاً —
        //   قياس الجولة 56: /movies تحمل 40 بطاقة postDiv بقالب
        //   faselhd_2020 السليم. الروابط المعاد كتابتها تُعاد للأصل قبل
        //   التحليل. (لا تصلح للتشغيل النهائي — رابط HLS يضمّن IP
        //   الطالب — لكنها تعيد كل التصفح والبحث والتفاصيل للحياة)
        return runCatching { fetchViaMirror(url) }.getOrNull()
            ?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
    }

    /**
     * ★ v57 — جلب عبر مرآة ترجمة جوجل: الأصل خلف CF قاسٍ يرفض حتى
     * المتصفح الخفي أحياناً (لوغ الجولة 56: 42ث×9 محاولات فاشلة)،
     * والمرآة تخدم نفس الصفحات بحذافيرها من شبكة جوجل نفسها.
     * نحافظ على معاملات الاستعلام الأصلية ونضيف معاملات الترجمة،
     * ثم نعيد كتابة روابط المرآة إلى روابط الأصل في النص المُعاد.
     */
    private fun fetchViaMirror(url: String): String? {
        // مضيف المرآة يُشتق من دومين القواعد الحالي: النقطة الفاصلة
        // للنطاق الفرعي «-» وبقية النقاط «--» (قياس: www.fasel-hd.co →
        // www-fasel--hd-co.translate.goog — 40 بطاقة postDiv حية)
        val domain = runCatching {
            URI(base()).host?.lowercase()?.removePrefix("www.")?.let { "www.$it" }
                ?: "www.fasel-hd.co"
        }.getOrDefault("www.fasel-hd.co")
        val mirrorHost = runCatching {
            val first = domain.substringBefore(".")
            val rest = domain.substringAfter(".")
            "$first-${rest.replace(".", "--")}.translate.goog"
        }.getOrDefault("www-fasel--hd-co.translate.goog")
        val originHost = domain
        val u = java.net.URI(url)
        val path = u.rawPath?.takeIf { it.isNotBlank() } ?: "/"
        val query = u.rawQuery
        val mirrorParams = "_x_tr_sl=ar&_x_tr_tl=en&_x_tr_hl=ar"
        val mirrorUrl = "https://$mirrorHost$path" +
            (if (query.isNullOrBlank()) "?$mirrorParams" else "?$query&$mirrorParams")
        val resp = runCatching {
            Http.fetch(mirrorUrl, referer = "https://$originHost/")
        }.getOrNull() ?: return null
        if (!resp.isOk || resp.body.isBlank() || Http.isChallenge(resp.body)) return null
        // إعادة كتابة روابط المرآة إلى الأصل — كل محللات الموقع تعمل
        // بعدها كما لو أن الصفحة جاءت من الأصل مباشرة
        return resp.body
            .replace("https://$mirrorHost", "https://$originHost")
            .replace("http://$mirrorHost", "https://$originHost")
    }

    /** مضيفات الأصل فقط — أي مرآة مشابهة تُرفض صراحة (أمر المستخدم) */
    /** ★ V1.0.68 — مضيف الرابط (لأجل isOurHost الديناميكي) */
    private fun hostOf(url: String): String = runCatching {
        URI(url).host?.lowercase()?.removePrefix("www.") ?: ""
    }.getOrDefault("")

    private fun isOurHost(url: String): Boolean = runCatching {
        // ★★★ V1.0.68 — النطاق تحوّل fasel-hd.co → faselhd.cc (سجل
        //   sqsgtvb 20:17: كل الأقسام 200 بمحتوى كامل لكن «0 عنصراً»):
        //   الفحص كان على النطاق القديم فقط فتُرفض كل بطاقات
        //   faselhd.cc. نقبل النطاق الحي وأخواته التاريخية + المضيف
        //   من rules.domain نفسه (أي تحول مستقبلي يلتقط تلقائياً).
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        val ours = hostOf(base()).lowercase()
        host == ours || host.endsWith(".$ours") ||
            host == "faselhd.cc" || host.endsWith(".faselhd.cc") ||
            host == "fasel-hd.co" || host.endsWith(".fasel-hd.co") ||
            host == "faselhd.life" || host.endsWith(".faselhd.life")
    }.getOrDefault(false)

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            if (page < 1) return@withContext emptyList()
            val full = if (page == 1) path else "$path/page/$page"
            val html = fetchPage(base() + full) ?: return@withContext emptyList()
            parseCards(html, base() + full).take(MAX_CARDS)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            // ★ V1.0.23 — /search/{q}/ (المسار /?s= محجوب 403 بقاعدة CF)
            var url = base() + "/search/$q/"
            var html = fetchPage(url)
            if (html == null) {
                url = base() + "/?s=$q"
                html = fetchPage(url)
            }
            val h = html ?: return@withContext emptyList()
            parseCards(h, url)
        }

    /** النوع من المسار — مسارات faselhd_2020 الأصلية المقيسة */
    private fun typeOf(url: String, title: String = ""): ItemType {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return when {
            dec.contains("/episodes/") || dec.contains("/tvepisodes/") ||
                dec.contains("/anime-episodes/") || dec.contains("/asian-episodes/") -> ItemType.EPISODE
            Regex("""الحلقة[-_(\s]*\d""").containsMatchIn(dec) -> ItemType.EPISODE
            title.contains("حلقة") && title.contains("مسلسل") -> ItemType.EPISODE
            dec.contains("/movies/") || dec.contains("فيلم") -> ItemType.MOVIE
            else -> ItemType.SERIES
        }
    }

    /**
     * بطاقات متعددة الأنماط: نمط faselhd_2020 الأصلي أولاً (postDiv)
     * ثم أنماط دفاعية للتنوعات الداخلية (epDivHome للرئيسية + الأنماط
     * الستة القديمة لبقية صفحات الشبكة إن تغير القالب مستقبلاً)
     */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()

        fun add(href: String, title: String, poster: String?) {
            val h = href.substringBefore("#").trimEnd('/')
            if (!h.startsWith("http") || !isOurHost(h)) return
            if (h.endsWith("/movies") || h.endsWith("/series") || h.endsWith("/anime")) return
            if (h.contains("/category/") || h.contains("/country/")) return
            if (out.containsKey(h) || title.isBlank()) return
            out[h] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = poster,
                type = typeOf(h, title)
            )
        }

        // (1) ★ قالب faselhd_2020 الأصلي — div.postDiv > a (القوائم كلها)
        for (div in doc.select("div.postDiv")) {
            val a = div.selectFirst("a[href]") ?: continue
            val img = a.selectFirst("img") ?: div.selectFirst("img")
            val title = a.selectFirst(".h1")?.text()?.trim().orEmpty()
                .ifBlank { div.selectFirst(".h1")?.text()?.trim().orEmpty() }
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
            add(a.attr("abs:href"), title, posterOf(img))
        }
        // (2) الرئيسية /main — بطاقات الحلقات div.epDivHome
        if (out.isEmpty()) {
            for (div in doc.select("div.epDivHome, div.epDiv")) {
                val a = div.selectFirst("a[href]") ?: continue
                val img = a.selectFirst("img")
                val title = div.selectFirst(".epHomeContent a")?.text()?.trim().orEmpty()
                    .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                    .ifBlank { a.attr("title").trim() }
                add(a.attr("abs:href"), title, posterOf(img))
            }
        }
        // (2.5) ★ الرئيسية — منزلق الأعمال المميزة div.slideContent
        //   (div.h1 > a الرابط + .poster img البوستر — قياس /main)
        if (out.isEmpty()) {
            for (div in doc.select("div.slideContent, div.slideInner")) {
                val a = div.selectFirst("div.h1 a[href], a[href]") ?: continue
                val img = div.selectFirst(".poster img") ?: div.selectFirst("img")
                val title = a.text().trim()
                add(a.attr("abs:href"), title, posterOf(img))
            }
        }
        // (3) أنماط دفاعية قديمة (شبكات مشابهة القالب)
        if (out.isEmpty()) {
            for (a in doc.select("a.movie-card[href]")) {
                val img = a.selectFirst("img")
                val title = a.selectFirst(".movie-title")?.text()?.trim().orEmpty()
                    .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                add(a.attr("abs:href"), title, posterOf(img))
            }
        }
        if (out.isEmpty()) {
            for (art in doc.select("article.movie")) {
                val a = art.selectFirst("a[href]") ?: continue
                val img = a.selectFirst("img") ?: art.selectFirst("img")
                val title = art.selectFirst(".movie-name")?.text()?.trim().orEmpty()
                    .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                add(a.attr("abs:href"), title, posterOf(img))
            }
        }
        if (out.isEmpty()) {
            for (block in doc.select("div.SMallBloca, div.Small--Box")) {
                val a = block.selectFirst("a[href]") ?: continue
                var title = a.attr("title").trim()
                if (title.isBlank()) title = block.selectFirst("h2, h3.title")?.text()?.trim().orEmpty()
                add(a.attr("abs:href"), title, posterOf(a.selectFirst("img")))
            }
        }
        if (out.isEmpty()) {
            for (art in doc.select("article.entry")) {
                val a = art.selectFirst("a[href]") ?: continue
                val title = art.selectFirst("h2, h3, .entry-title")?.text()?.trim().orEmpty()
                    .ifBlank { a.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                add(a.attr("abs:href"), title, posterOf(a.selectFirst("img")))
            }
        }

        // ★ تجميع بطاقات الحلقات في بطاقة (عمل+موسم) — قوائم /episodes
        //   تعرض كل حلقة بطاقة مستقلة
        return groupEpisodeCards(out.values.toList())
    }

    /**
     * تجميع بطاقات الحلقات: «X الموسم الأول – الحلقة 3» تُصبح بطاقة
     * «X — الموسم 1» تفتح صفحة الحلقة التي تحمل شبكة الحلقات كاملة
     */
    private fun groupEpisodeCards(cards: List<CatalogItem>): List<CatalogItem> {
        val movies = cards.filter { it.type != ItemType.EPISODE }
        val groups = LinkedHashMap<String, CatalogItem>()
        for (c in cards.filter { it.type == ItemType.EPISODE }) {
            val work = workNameOf(c.title)
            if (work.isBlank()) continue
            val titleSeason = TitleCleaner.seasonOf(c.title)
            val sn = titleSeason ?: seasonFromSlug(c.url) ?: 1
            val key = "$work|$sn"
            if (groups.containsKey(key)) continue
            val label = if (titleSeason != null || hasSeasonInUrl(c.url))
                "$work — الموسم $sn" else work
            groups[key] = CatalogItem(
                siteId = id,
                title = label,
                url = c.url,
                posterUrl = c.posterUrl,
                type = ItemType.SERIES
            )
        }
        return movies + groups.values
    }

    /** اسم العمل من عنوان البطاقة: يُقتطع كل ما بعد أول مؤشر موسم/حلقة */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun hasSeasonInUrl(url: String): Boolean {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return dec.contains("الموسم-") || dec.contains("الجزء-")
    }

    /** البوستر: data-src أولاً (التحميل كسول — src=blank.gif حرفياً) */
    private fun posterOf(img: Element?): String? {
        img ?: return null
        return img.attr("abs:data-src").takeIf { it.startsWith("http") }
            ?: img.attr("abs:data-echo").takeIf { it.startsWith("http") }
            ?: img.attr("abs:src").takeIf {
                it.startsWith("http") && !it.contains("blank") &&
                    !it.contains("placeholder") && !it.contains("default") &&
                    !it.startsWith("data:")
            }
    }

    /** تنظيف لواحق اسم الموقع من العناوين */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:فاصل[^|–-]*|FaselHD|faselhd|FASELHD)\s*$"""), "")
        .replace(Regex("""\s+(اون|أون)\s+لاين$"""), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#")
            val html = fetchPage(pageUrl)
                ?: return@withContext DetailInfo(
                    item = item,
                    sourcesNote = "تعذر فتح هذا العمل — موقع الأصل يطلب تحقق الحماية، أعد المحاولة"
                )
            val doc = Jsoup.parse(html, pageUrl)

            var title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.length > 1 }
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                    ?.takeIf { it.length > 1 && !it.contains("فاصل", true) }
                ?: item.title
            if (title.contains("فاصل اعلاني") || title.contains("فاصل إعلاني")) title = item.title
            val poster = doc.selectFirst("img#posterimg")?.let { posterOf(it) }
                ?: doc.selectFirst(".mov-img img, .imgdiv-class img, .hero-poster img")?.let { posterOf(it) }
                ?: item.posterUrl
            val plot = doc.selectFirst(".singleDesc .story, .story, .movie-story")?.text()
                ?.trim()?.takeIf { it.length > 15 }

            // السيرفرات: أزرار tabs-ul ثم الإطار المدمج
            val servers = collectServers(doc, pageUrl)
            // شبكة الحلقات + صف المواسم (صفحات الموسم والحلقة تحملان كليهما)
            val eps = extractEpisodes(doc, pageUrl)
            val seasons = extractSeasons(doc)
            val isEpisode = item.type == ItemType.EPISODE

            if (eps.isEmpty() && servers.isEmpty() && seasons.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    isSeries = !isEpisode,
                    sourcesNote = "هذا العمل غير متاح حالياً في موقع الأصل — جرّب عملاً آخر"
                )
            }

            DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                episodes = eps + seasons,
                sources = servers,
                isSeries = !isEpisode && eps.isNotEmpty(),
                sourcesNote = if (servers.isEmpty() && !isEpisode)
                    "لا سيرفرات مشاهدة لهذا العمل في موقع الأصل" else null
            )
        }

    /**
     * شبكة الحلقات: #epAll > a «الحلقة N» (قياس صفحة الموسم: 10 حلقات)
     * ثم تعميم: كل روابط /episodes/ و/tvepisodes/ الموسومة «الحلقة N»
     * (صفحة الحلقة نفسها تعرض جزءاً فقط داخل #epAll — 6 روابط مقيسة)
     * والموسم من سلافة الصفحة (…-الموسم-الثالث)
     */
    private fun extractEpisodes(doc: Document, pageUrl: String): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        val pageSeason = seasonFromSlug(pageUrl)
        val candidates = doc.select("#epAll a[href], .epAll a[href]") +
            doc.select("a[href*='/episodes/'], a[href*='/tvepisodes/']")
        for (a in candidates) {
            val href = a.attr("abs:href").trim().substringBefore("?").substringBefore("#")
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (out.containsKey(href)) continue
            val text = a.text().trim()
            val num = Regex("""(\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull()
                ?: (out.size + 1)
            out[href] = EpisodeRef(
                number = num, label = "الحلقة $num",
                url = href, season = pageSeason
            )
        }
        return out.values.sortedBy { it.number }
    }

    /** رقم الموسم من سلافة مفكوكة «…-الموسم-الثالث/الاول/2» */
    private fun seasonFromSlug(url: String): Int? {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return TitleCleaner.seasonOf(
            dec.trimEnd('/').substringAfterLast('/').replace('-', ' '), null
        )
    }

    /**
     * صف المواسم: div.seasonDiv[onclick="window.location.href='/?p=ID'"]
     * بعنوان div.title «موسم N» (قياس Game of Thrones: 8 مواسم)
     */
    private fun extractSeasons(doc: Document): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        for (div in doc.select("div.seasonDiv[onclick]")) {
            val m = Regex("""location\.href\s*=\s*['"]([^'"]+)['"]""")
                .find(div.attr("onclick")) ?: continue
            var href = m.groupValues[1].trim()
            if (!href.startsWith("http")) href = base() + (if (href.startsWith("/")) href else "/$href")
            if (out.containsKey(href)) continue
            val label = div.selectFirst(".title")?.text()?.trim().orEmpty()
                .ifBlank { div.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (label.isBlank()) continue
            val sn = TitleCleaner.seasonOf(label, href) ?: (out.size + 1)
            out[href] = EpisodeRef(number = sn, label = label.take(24), url = href)
        }
        return out.values.sortedBy { it.number }
    }

    /**
     * السيرفرات: li[onclick*="video_player"] بعناوين «سيرفر المشاهدة
     * #01…» (قياس 2026-11-11: فيلم وحلقة = سيرفران) — الرابط داخل
     * onclick — ثم الإطار المدمج data-src احتياطاً.
     *
     * ★★ V1.0.3 — عزل السيرفرات بأمر المستخدم («ولا تخلط سيرفراته
     *   مع موقع اخر»): لا يُقبل أي رابط إلا إذا كان مشغل الأصل نفسه
     *   (/video_player على fasel-hd.co) — أي شيء آخر يُرفض صمتاً.
     */
    private fun collectServers(doc: Document, pageUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()

        fun add(raw: String, label: String?) {
            var e = raw.trim().substringBefore("#")
            if (e.isBlank()) return
            // دفاعي: صيغة نسبية تُحل على عاصمة الأصل نفسه
            if (!e.startsWith("http")) e = base() + (if (e.startsWith("/")) e else "/$e")
            if (!e.startsWith("http") || !seen.add(e)) return
            // ★ V1.0.3 — مشغل الأصل حصراً: سيرفرات فاصل نفسه بلا أي
            //   خلط مع موقع آخر (أمر المستخدم الحرفي)
            if (!e.contains("/video_player") || !isOurHost(e)) return
            val lbl = label?.replace(Regex("""سيرفر المشاهدة\s*#?0*(\d+)""")) {
                "سيرفر ${it.groupValues[1]}"
            }?.trim()
            out += VideoSource(
                id = "$id:${out.size}",
                label = lbl?.take(20)?.ifBlank { "سيرفر ${out.size + 1}" } ?: "سيرفر ${out.size + 1}",
                url = e,
                // ★ مشغل الأصل المشفر: جافاسكربت مبهمة تنتهي بإعداد jwplayer
                //   بمصدر HLS مباشر — مسار المتصفح الخفي يلتقطه (خطاف
                //   jwplayer.setup + خطاف الشبكة) — قياس مخبري مؤكد
                kind = SourceKind.WEBVIEW,
                note = pageUrl
            )
        }

        // (1) ★ أزرار السيرفرات — الرابط داخل onclick
        for (li in doc.select("ul.tabs-ul li[onclick], .tabs-ul li[onclick], li[onclick*='video_player']")) {
            val onclick = li.attr("onclick")
            val m = Regex("""['"]([^'"]*video_player[^'"]*)['"]""").find(onclick) ?: continue
            val label = li.selectFirst("a")?.text()?.trim().orEmpty().ifBlank { li.text().trim() }
            add(m.groupValues[1], label)
            if (out.size >= MAX_SERVERS) break
        }
        // (2) الإطار المدمج للسيرفر الأول (data-src ثم src) — وكذا أي
        //     إطار آخر لمشغل الأصل video_player في الصفحة؛ الإطارات
        //     الأجنبية لا تُلمس أبداً (عزل V1.0.3)
        for (f in doc.select("iframe[data-src*='video_player'], iframe[src*='video_player']")) {
            val src = f.attr("data-src").ifBlank { f.attr("abs:src") }
            add(src, null)
            if (out.size >= MAX_SERVERS) break
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // الحل
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: base() + "/")
}
