package com.orcagold.core.data.sites.animezid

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
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.7 — انمي زد — https://animezid.org حصراً
 *   (طلب المستخدم الحرفي: «ضف هذا المصدر كما هو ولا تغير الموقع
 *   لموقع اخر ولا تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://animezid.org وحدها (قياس مباشر 2026-11-12:
 *     قوائم/بحث/صفحات المسلسلات كلها 200 مباشر بلا تحدي — محرك
 *     عائلة PHP Melody بقالب مخصص «az-» بمسارات watch.php?vid=
 *     وcategory.php?cat=).
 *   · صفحات المشاهدة watch.php?vid= خلف تحدي Cloudflare «لحظة…»
 *     للجلب المباشر (قياس: 403 من غير المتصفح) — تُعبر بالمتصفح
 *     الخفي (نفس درس بلكوم/ويت أنمي): جلسة واحدة تُسخّن ثم تعمل
 *     الهوية المحصودة للجلب المباشر.
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من صفحة
 *     المشاهدة نفسها (أزرار السيرفرات/إطاراتها كما يقدمها الموقع)
 *     — لا يُقبل رابط من أي موقع آخر ولا يُضاف سيرفر من عندنا.
 *
 * البنية (قياس حي 2026-11-12):
 *  - الأقسام:    category.php?cat={series|movies|anime|spacetoon|
 *    disney-masr|disney-series|new-series-eps} بترقيم PHP Melody
 *    القياسي ?page=N
 *  - البحث:      search.php?keywords={urlencoded} — النتائج بطاقات
 *    az-card (مسلسلات az-card--series) وحلقات watch.php?vid=
 *  - البطاقة:    article.az-card > a.az-card__link[href=watch.php?vid=
 *    أو /series/{slug}/] + img + span.az-badge--episode strong (رقم
 *    الحلقة) — العنوان من aria-label/alt
 *  - المسلسل:    /series/{slug}/ — h1 + إحصاءات
 *    (az-series-detail-hero__stats) + قصة + حلقات az-card
 *    (watch.php?vid={hash})
 *  - المشاهدة:   watch.php?vid={hash} — صفحة المشغل والسيرفرات
 */
object AnimezidSite : SiteModule {

    override val id = "animezid"
    override val title = "45 · انمي زد"
    override val tagline = "انمي زد — أنمي وكرتون مدبلج ومترجم"
    override val accentColor = 0xFF00897B

    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("eps", "أحدث الحلقات"),
        BrowseTab("series", "مسلسلات الكرتون"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("anime", "أنمي"),
        BrowseTab("spacetoon", "سبيستون"),
        BrowseTab("disney", "ديزني بالمصري")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://animezid.org"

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
        host == "animezid.org" || host.endsWith(".animezid.org")
    }.getOrDefault(false)

    // ═══════════════════════════════════════════════════════════
    // الجلب — مباشر للقوائم والبحث؛ صفحات المشاهدة خلف تحدي CF
    // فتُعبر بالمتصفح الخفي ثم تعمل الهوية المحصودة مباشرة
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String? {
        val direct = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank() &&
            // ★ V1.0.38 — استجابة القوائم يجب أن تحمل بصمة الموقع الحقيقية
            //   (az-card/az-cinema/watch.php/series)؛ صفحة CF منتفخة أو
            //   قالب خطأ ناعم بحجم كبير تُرفض ويُجرب المتصفح الخفي
            (direct.body.contains("az-card") || direct.body.contains("az-cinema") ||
                direct.body.contains("az-series") || direct.body.contains("watch.php") ||
                direct.body.contains("/series/") || !url.contains("category.php"))
        ) return direct.body
        // صفحات المشاهدة خلف التحدي — عبور المتصفح الخفي
        val viaBrowser = runCatching {
            WebViewFetch.fetch(AppContext.instance, url)
        }.getOrNull()?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
        return viaBrowser
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val cat = when (tabId) {
                "eps" -> "new-series-eps"
                "series" -> "series"
                "movies" -> "movies"
                "anime" -> "anime"
                "spacetoon" -> "spacetoon"
                "disney" -> "disney-masr"
                else -> return@withContext emptyList()
            }
            val url = base() + "/category.php?cat=$cat" +
                if (page > 1) "&page=$page" else ""
            var html = fetchPage(url) ?: return@withContext emptyList()
            var cards = parseCards(html).take(MAX_CARDS)
            // ★★★ V1.0.39 — قسم بلا بطاقة = استجابة ظرفية (قياس سجل
            //   المستخدم 11-15/11-18: «ديزني بالمصري/أفلام/أحدث
            //   الحلقات ← 0 بطاقة» مع 200 وحجم كامل، بينما نفس الرابط
            //   من شبكة الفحص يرد 60 بطاقة بكل الهويات — أي الخادم
            //   يُخدم جهازاً بعينه نسخة قالب منتفخة بلا بطاقات، غالباً
            //   بوابة CF ناعمة تتخطى فحص isChallenge لضخمها). المحاولة
            //   الثانية عبر المتصفح الخفي: يجتاز التحدي ويعيد القالب
            //   الحقيقي ببطاقاته
            if (cards.isEmpty()) {
                Diag.i(Diag.Cat.PARSE, id,
                    "صف «${tabLabel(tabId)}» بلا بطاقات (استجابة ظرفية؟) — إعادة عبر المتصفح الخفي")
                val viaBrowser = runCatching {
                    WebViewFetch.fetch(AppContext.instance, url)
                }.getOrNull()?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
                if (viaBrowser != null) {
                    html = viaBrowser
                    cards = parseCards(html).take(MAX_CARDS)
                }
            }
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    private fun tabLabel(tabId: String) =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val url = base() + "/search.php?keywords=" +
                URLEncoder.encode(q, "UTF-8")
            val html = fetchPage(url) ?: return@withContext emptyList()
            val cards = parseCards(html)
            Diag.i(Diag.Cat.PARSE, id, "بحث انمي زد «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    /**
     * بطاقات az-card: مسلسل (/series/{slug}/) أو حلقة/فيلم
     * (watch.php?vid=) — بطاقات الحلقات تُجمّع في بطاقة عمل واحد
     * (نفس درس إيجي ديد لايف)
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()
        val episodeCards = ArrayList<CatalogItem>()

        fun posterOf(img: Element?): String? {
            img ?: return null
            return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:src").takeIf {
                    it.startsWith("http") && !it.startsWith("data:")
                }
        }

        fun typeOf(href: String, title: String): ItemType = when {
            href.contains("/series/") -> ItemType.SERIES
            href.contains("watch.php") ->
                if (title.contains("حلقة")) ItemType.EPISODE else ItemType.MOVIE
            else -> ItemType.MOVIE
        }

        for (art in doc.select("article.az-card")) {
            val a = art.selectFirst("a.az-card__link[href]") ?: continue
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (href == home().trimEnd('/') || href == base()) continue
            // ★ V1.0.26 صيانة: بطاقة بلا هوية (watch.php بلا ?vid= — قياس سجل
            //   sh327yy: 404 ×19.1KB) تُرفض من المنبع فلا تصل للمشغل إطلاقاً
            if (href.substringBefore("?").trimEnd('/') == "${base()}/watch.php") continue
            val img = art.selectFirst("img")
            val title = a.attr("aria-label").trim()
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                .ifBlank { art.selectFirst("h3")?.text()?.trim().orEmpty() }
                .ifBlank { art.selectFirst(".az-card__title")?.text()?.trim().orEmpty() }
            if (title.isBlank()) continue
            val item = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = posterOf(img),
                type = typeOf(href, title)
            )
            if (item.type == ItemType.EPISODE) {
                if (!episodeCards.any { it.url == href }) episodeCards += item
            } else if (!out.containsKey(href)) {
                out[href] = item
            }
        }
        // ★★★ V1.0.38 — طبقة احتياطية (قياس سجل المستخدم 2026-11-15/
        //   2026-11-18 المتكرر: أقسام أفلام/أحدث الحلقات/ديزني بالمصري
        //   ترجع 200 بحجم كامل 105KB لكن «0 بطاقة» بينما أقسام
        //   المسلسلات تعمل — أي بنية بطاقات تلك الأقسام تغيرت عن
        //   article.az-card > a.az-card__link). الشبكة الأوسع: أي
        //   مرساة تشير إلى watch.php?vid= أو /series/ وتحمل صورة،
        //   مهما كانت أسماء أصنافها — تُقبل بطاقةً صالحة
        if (out.isEmpty() && episodeCards.isEmpty()) {
            for (a in doc.select("a[href]")) {
                val href = a.attr("abs:href").substringBefore("#").trim()
                if (!href.startsWith("http") || !isOurHost(href)) continue
                val isWork = (href.contains("watch.php?vid=") || href.contains("/series/")) &&
                    href.substringBefore("?").trimEnd('/') != "${base()}/watch.php"
                if (!isWork) continue
                val img = a.selectFirst("img") ?: a.parent()?.selectFirst("img")
                val title = a.attr("aria-label").trim()
                    .ifBlank { a.attr("title").trim() }
                    .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                    .ifBlank { a.text().trim() }
                if (title.isBlank() || title.length < 3) continue
                val item = CatalogItem(
                    siteId = id,
                    title = cleanTitle(title),
                    url = href,
                    posterUrl = posterOf(img),
                    type = typeOf(href, title)
                )
                if (item.type == ItemType.EPISODE) {
                    if (!episodeCards.any { it.url == href }) episodeCards += item
                } else if (!out.containsKey(href)) {
                    out[href] = item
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

    /** اسم العمل من عنوان الحلقة: يُقتطع كل ما بعد مؤشر الحلقة */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:انمي زد|animezid|AnimeZid)[^|–-]*\s*$"""), "")
        .replace(Regex("""\s+(اون|أون)\s+لاين$"""), "")
        .replace(Regex("""\s+HD$"""), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات والحلقات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // ★★★ V1.0.8 — إصلاح صيانة: كان يُقتطع «?vid=» من رابط
            //   المشاهدة قبل تحليله (substringBefore("?")) فتُفقد هوية
            //   العمل — watch.php بلا vid يرد 404 فلا سيرفرات إطلاقاً
            //   (قياس مختبري مباشر). يُقتطع «#» فقط — الاستعلام كله لازم.
            val pageUrl = item.url.substringBefore("#")
            if (item.type == ItemType.SERIES && pageUrl.contains("/series/")) {
                detailSeries(item, pageUrl)
            } else {
                detailWatch(item, pageUrl)
            }
        }

    /** تفاصيل المسلسل: /series/{slug}/ — عنوان وقصة وفهرس الحلقات */
    private suspend fun detailSeries(item: CatalogItem, pageUrl: String): DetailInfo {
        val html = fetchPage(pageUrl)
            ?: return DetailInfo(item = item, sourcesNote = FETCH_FAIL_NOTE)
        val doc = Jsoup.parse(html, pageUrl)

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.length > 1 } ?: item.title
        val poster = doc.selectFirst(".az-series-detail-hero img[src]")?.attr("abs:src")
            ?.takeIf { it.startsWith("http") } ?: item.posterUrl
        val plot = doc.selectFirst(".az-series-description__copy")?.text()?.trim()
            ?.takeIf { it.length > 20 }

        val eps = LinkedHashMap<String, EpisodeRef>()
        for (art in doc.select("article.az-card")) {
            val a = art.selectFirst("a.az-card__link[href]") ?: continue
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("watch.php")) continue
            // ★ V1.0.26 صيانة: watch.php بلا vid (404 مؤكد قياساً) يُرفض
            if (!href.contains("vid=")) continue
            if (eps.containsKey(href)) continue
            val t = a.attr("aria-label").trim()
                .ifBlank { art.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            // ★★★ V1.0.37 — ترقيم الحلقات الصحيح: بنية الموقع الحالية
            //   aria-label="الحلقة 2: مسلسل X الحلقة 2 مدبلجة" — المؤشر
            //   الأول بعد «الحلقة» هو الرقم الصحيح دائماً، وشارة البطاقة
            //   قد تحمل رقماً آخر أو ترتيباً خاطئاً (قياس سجل المستخدم
            //   2026-11-18: الترقيم كان يتصاعد بترتيب الظهور لا برقم
            //   الحلقة الفعلي). الأولوية: aria-label ثم شارة strong
            //   ثم نص المرساة.
            val num = Regex("""(?:الحلقة|حلقه)\s*([0-9٠-٩]+)""").find(t)
                ?.groupValues?.get(1)?.let { digitsOf(it) }
                ?: art.selectFirst(".az-badge--episode strong")?.text()?.trim()
                    ?.let { digitsOf(it) }
                ?: (eps.size + 1)
            eps[href] = EpisodeRef(number = num, label = "الحلقة $num", url = href)
        }

        return DetailInfo(
            item = item.copy(title = cleanTitle(title)),
            plot = plot,
            posterUrl = poster,
            episodes = eps.values.sortedBy { it.number },
            sources = emptyList(),
            isSeries = true,
            sourcesNote = "اختر حلقة من فهرس الحلقات لعرض سيرفراتها"
        )
    }

    /**
     * تفاصيل الحلقة/الفيلم: صفحة المشاهدة watch.php?vid= — السيرفرات
     * منها حصراً (عزل صارم: لا سيرفر من أي مكان آخر) بفاكّ متعدد
     * الطبقات: أزرار data-embed ثم إطارات iframe ثم data-watch ثم
     * مصادر الفيديو المباشرة في المشغل.
     */
    private suspend fun detailWatch(item: CatalogItem, pageUrl: String): DetailInfo {
        val html = fetchPage(pageUrl)
            ?: return DetailInfo(item = item, sourcesNote = FETCH_FAIL_NOTE)
        val doc = Jsoup.parse(html, pageUrl)

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.length > 1 }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: item.title
        // ★ V1.0.37 — البوستر من صفحة العمل نفسها (az-cinema-poster)
        //   قبل og:image: نفس صورة البطاقة دائماً فلا «يتغير» البوستر
        //   بين الرئيسية والتفاصيل
        val poster = doc.selectFirst(".az-cinema-poster img[src]")?.attr("abs:src")
            ?.takeIf { it.startsWith("http") }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }
            ?: item.posterUrl
        // ★★★ V1.0.37 — القصة الكاملة بلا اقتطاع: قسم القصة
        //   az-cinema-story هو المصدر الأساسي (نص كامل «عن العمل»)،
        //   ثم الملخص az-cinema-summary، ثم ميتا الوصف احتياطاً
        val plot = doc.selectFirst("[data-story-copy]")?.text()?.trim()
            ?.takeIf { it.length > 20 }
            ?: doc.selectFirst(".az-cinema-summary")?.text()?.trim()
                ?.takeIf { it.length > 20 }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
                ?.takeIf { it.length > 20 }

        val servers = collectServers(doc, pageUrl)

        // ★★★ V1.0.37 — بنية الموقع الجديدة (قياس 2026-11-18): صفحة
        //   watch.php صارت بطاقة معلومات بلا سيرفرات، والمشغل انتقل
        //   إلى play.php?vid= — زر «مشاهدة» الرئيسي في az-cinema-actions
        //   يسير إليه. السيرفرات تُجلب من هناك عبر WebViewPlayerSource
        //   (قائمة السيرفرات تُحمّل بجلسة CSRF داخل الصفحة الحية — لا
        //   يمكن جلبها بـ OkHttp خارجي). إن كانت watch.php تحمل
        //   السيرفرات (القالب القديم) تبقى كما هي أولاً.
        var finalServers = servers
        var note: String? = null
        if (finalServers.isEmpty()) {
            val playHref = doc.selectFirst("a.az-cinema-button--primary[href*=play.php]")?.attr("abs:href")
                ?: doc.selectFirst("a[href*=play.php]")?.attr("abs:href")
            if (playHref.isNullOrBlank() || !isOurHost(playHref)) {
                return DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    sourcesNote = NO_SERVERS_NOTE
                )
            }
            note = "جارٍ تجهيز سيرفرات المشاهدة…"
            finalServers = listOf(
                VideoSource(
                    id = "$id:play",
                    label = "مشاهدة (مشغل أنمي زد)",
                    url = playHref.substringBefore("#"),
                    kind = SourceKind.WEBVIEW,
                    note = pageUrl
                )
            )
        }
        return DetailInfo(
            item = item.copy(title = cleanTitle(title)),
            plot = plot,
            posterUrl = poster,
            sources = finalServers,
            isSeries = false,
            sourcesNote = note
        )
    }

    /**
     * فاكّ السيرفرات متعدد الطبقات — من صفحة المشاهدة نفسها فقط:
     * (1) أزرار السيرفرات button[data-embed] (نمط عائلة PHP Melody
     *     المقيس في كرمالك — #WatchServers أو أي container آخر)
     * (2) أزرار li/a[data-watch] (نمط أزرار التبديل)
     * (3) إطارات iframe[src] للتضمين (مع استثناء إطار التريلر يوتيوب)
     * (4) روابط وسائط مباشرة (m3u8/mp4) في الصفحة إن انكشفت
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

        // (1) أزرار data-embed (عائلة PHP Melody: #WatchServers)
        for (btn in doc.select("button[data-embed], #WatchServers button")) {
            if (out.size >= MAX_SERVERS) break
            val embed = btn.attr("data-embed").trim()
            val name = btn.selectFirst("span")?.text()?.trim().orEmpty()
                .ifBlank { btn.text().trim() }
                .ifBlank { btn.attr("data-server-host").trim() }
            addRaw(embed, name)
        }

        // (2) أزرار data-watch / li[data-link] (نمط قوائم السيرفرات)
        for (li in doc.select("[data-watch], li[data-link]")) {
            if (out.size >= MAX_SERVERS) break
            val raw = li.attr("data-watch").ifBlank { li.attr("data-link") }.trim()
            val name = li.selectFirst("span, p")?.text()?.trim().orEmpty()
                .ifBlank { li.text().trim() }
            addRaw(raw, name)
        }

        // (3) إطارات التضمين — لا إطار التريلر (يوتيوب)
        for (f in doc.select("iframe[src]")) {
            if (out.size >= MAX_SERVERS) break
            val src = f.attr("abs:src").trim()
            if (src.isBlank()) continue
            val host = runCatching { URI(src).host?.lowercase() }.getOrNull() ?: ""
            // إطارات الموقع الداخلية ليست سيرفرات
            if (isOurHost(src)) continue
            addRaw(src, host.removePrefix("www.").substringBefore("."))
        }

        // (4) احتياط: رابط وسائط مباشر في المشغل (m3u8/mp4 مكشوف)
        if (out.isEmpty()) {
            val body = doc.outerHtml()
            Regex(""""?(?:file|src|url)"?\s*[:=]\s*["']?(https?://[^"'\s<>]+\.(?:m3u8|mp4|mkv)[^"'\s<>]*)""")
                .findAll(body).map { it.groupValues[1] }
                .firstOrNull()?.let { addRaw(it, "مشاهدة مباشرة") }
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
        "تعذر فتح هذا العمل في موقع الأصل — أعد المحاولة"
    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا المصدر حالياً — " +
            "جرّب مصدراً آخر من قائمة المصادر."

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — الموزّع الموحد (كل عائلات مضيفي الموقع مدعومة)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
