package com.orcagold.core.data.sites.phoenix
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
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.extract.GDriveResolver
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/**
 * ★ السيرفر 8 — أنمي فينيكس (anime-phoenix.com) — v2.3.10
 *
 * ووردبريس بقالب streamit (نسخة Anastasia) — بلا حماية (200 مباشرة).
 * البنية الحية المُقاسة بالكامل 2026-10-06:
 *
 *  الصفحات الثابتة:
 *   /                        → الرئيسية (316KB ثابتة — تُجلب مرة وتُخزَّن)
 *   /episodes                → أحدث الحلقات (30 بطاقة EpCard ثابتة)
 *   /completed               → أنميات مكتملة (روابط /animes/)
 *   /index                   → الفهرس الشامل (1MB — 1430 أنمي + 471 فيلم)
 *   /search?q=               → النتائج JS فقط (لا تُستخدم)
 *
 *  أقسام الرئيسية (كل قسم بحاويته الخاصة — قياس):
 *   div.FJ-Phoenix-Anastasia-Movies-Wrap ×3 — «موسم الخريف…» (8 أنمي)
 *     و«آخر الأفلام» (24 فيلم) و«أنميات مكتملة» (24 أنمي)
 *   div.home-cols-col ×4 — أعمدة تصنيفات (7 بطاقات لكل عمود)
 *   aside.…-Top10 — أفضل 10 (30 بنداً)
 *   main.…-Latest — آخر الحلقات المضافة (30 EpCard)
 *   البطاقات الموحدة: a.FJ-Phoenix-Anastasia-EpCard (img[alt] + h3 +
 *     span.…-EpCard-Quality) و a.home-cols-card و a.…-Top10-Item
 *
 *  صفحة الأنمي /animes/{slug}:
 *   div.FJ-EpsGrid > a.FJ-EpPill — أحدث ~24 حلقة فقط (قياس ون بيس:
 *   1157-1180 + حلقة 1) — الشبكة العامة للنص الكامل غير معروضة ثابتاً.
 *   صفحة /animes/{slug}/episodes تحمل أول ~18 حلقة (a.FJ-episode-wrap).
 *   ندمج المصدرين (الأولى + الأحدث) بلا تكرار.
 *
 *  صفحة الحلقة /episodes/{slug} وصفحة مشاهدة الفيلم /movies/{slug}/watch:
 *   سيرفرات div[data-server="BASE64"] → فك → URLDecode → JSON:
 *     {name, type:"direct", link:"https://…workers.dev/…mkv"}
 *     {name, type:"iframe", link:"<iframe src=…></iframe>"}
 *   - الحلقات: 9 مرايا مباشرة (workers.dev — ملفات MKV مباشرة:
 *     8/9 حيّة قياساً بـ206 بلا أي مرجع — الأصلية anime-phoenix ميتة DNS)
 *   - الأفلام الحديثة: نفس المرايا المباشرة؛ القديمة: iframes
 *     (GOOGLEDRIVE → فاكّ Drive المدمج، UQLOAD → packer، والبقية
 *     عبر الموزّع الموحد — كثير منها ميت والتجاوز تلقائي)
 *
 *  ★ v2.3.10 — توفر ملفات الحلقات عند الطلب فقط (طلب المستخدم: بلا
 *   فحص حيوي خلفي ولا كاش 12 ساعة): التشخيص الحي 2026-10-13 كشف أن
 *   صفحات حلقات ون بيس 1180 كلها موجودة لكن ملفات المرايا من الحلقة
 *   ~1038 فقط (القديمة 404 على كل المرايا المتزامنة — الموقع نفسه لا
 *   يشغلها). الحل طبقة واحدة خفيفة بلا أي عبء خلفي على التطبيق: عند
 *   فتح أي حلقة تُفحص مراياها المباشرة كلها بالتوازي خلال ~ثانية —
 *   الحية فقط تُعرض بترتيبها، وإن ماتت كلها تُعرض رسالة صادقة فورية
 *   بدل روليت السيرفرات (~15 ثانية). (حُذف مسح v2.3.9 الخلفي وكاشه
 *   وبطاقاته الباهتة كاملة؛ والتنقل بالقوائم الطويلة حُلّ بأزرار
 *   القفز «أول حلقة ↔ آخر حلقة» في صفحة العمل — v1.3.2)
 */
object PhoenixSite : SiteModule {

    private const val TAG = "PHOENIX"

    override val id = "phoenix"
    override val title = "50 · فينكس"
    override val tagline = "أنمي بلوراي" // ★ v1.1.5 — حُذف «مرايا مباشرة متعددة» بطلب المستخدم
    override val accentColor = 0xFFFF8F3E
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("latest_eps", "آخر الحلقات"),
        BrowseTab("airing", "يُعرض الآن"),
        BrowseTab("popular", "الأكثر شعبية"),
        BrowseTab("movies", "أفلام الأنمي"),
        BrowseTab("completed", "أنميات مكتملة"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "anime-phoenix.com" }).trimEnd('/')

    // =====================================================================
    //  كاش HTML خفيف — الرئيسية والفهرس تُجلبان مرة واحدة للجلسة
    // =====================================================================

    private val htmlCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private const val CACHE_TTL_MS = 15 * 60 * 1000L // ربع ساعة

    private fun cachedFetch(url: String, referer: String? = null): String {
        val hit = htmlCache[url]
        if (hit != null && System.currentTimeMillis() - hit.first < CACHE_TTL_MS) {
            return hit.second
        }
        val body = runCatching { Http.fetch(url, referer = referer).body }.getOrDefault("")
        if (body.length > 1000) {
            htmlCache[url] = System.currentTimeMillis() to body
        }
        return body
    }

    // =====================================================================
    //  القوائم والبحث
    // =====================================================================

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList() // كل الأقسام صفحة واحدة (قياس)
            val items: List<CatalogItem> = when (tabId) {
                "latest_eps" -> parseEpisodeCards(cachedFetch(base() + "/episodes", base() + "/"))
                "completed" -> parseCompletedPage(cachedFetch(base() + "/completed", base() + "/"))
                else -> {
                    val home = cachedFetch(base() + "/", base() + "/")
                    when (tabId) {
                        "airing" -> parseSeasonWrap(home, wantMovies = false, season = true)
                        "movies" -> parseSeasonWrap(home, wantMovies = true, season = false)
                        "popular" -> mergePopular(home)
                        else -> emptyList()
                    }
                }
            }
                        items
        }

    /**
     * البحث عبر الفهرس الشامل /index (1430 أنمي + 471 فيلم — ثابت كلياً):
     * يُجلب مرة ويفلتر محلياً — أسرع وأدق من بحث الموقع (JS فقط).
     *
     * ★ v2.3.8 — بوسترات النتائج (سجل v2.3.7: «عند البحث البوسترات لا
     * تظهر»): الفهرس بلا صور، لكن صفحة كل عمل تحمل og:image في أول ~16KB
     * (الحجم على السلك ~22KB مضغوطاً). نجلبها لأول 12 نتيجة على 3 طلبات
     * متوازية مع الكاش — الفشل صامت (بوستر فارغ فقط) والتجاوز تلقائي.
     * (ملاحظة قياس: بحث API الرسمي /api/search.php موقّع HMAC يعمل لكنه
     * يفهرس المحتوى الحديث فقط — naruto/bleach = 0 نتيجة — فلا يصلح).
     */
    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val indexHtml = cachedFetch(base() + "/index", base() + "/")
            if (indexHtml.isBlank()) return@withContext emptyList()
            val doc = Jsoup.parse(indexHtml, base())
            // ★ v1.0.0 — تنقية علامات الترقيم من الطرفين قبل التقطيع:
            //   قياس «Kekkon suru tte, Hontou desu ka» = صفر نتيجة لأن
            //   الرمز «tte,» بفاصلتها لا يطابق اسم الفهرس بلا فاصلة —
            //   والآن العناوين المتطابقة نصياً (بلا ترقيم) تُلتقط دائماً
            val norm: (String) -> String = { s ->
                s.replace(Regex("[\\p{Punct}\\u060C\\u061B\\u061F]"), " ")
            }
            val q = norm(query.trim().lowercase())
            val qWords = q.split(Regex("\\s+")).filter { it.isNotBlank() }
            val out = mutableListOf<CatalogItem>()
            for (a in doc.select("a.FJ-Phoenix-Anastasia-Index-Item[href]")) {
                val name = a.selectFirst("span.FJ-Phoenix-Anastasia-Index-Name")
                    ?.attr("title")?.trim()
                    ?: a.text().trim()
                if (name.isBlank()) continue
                val nameNorm = norm(name.lowercase())
                // ★★★ v12 — مطابقة الـslug أيضاً (قِيس حياً): الفهرس يعرض
                //   الاسم الإنجليزي («365 Days to the Wedding») بينما بطاقات
                //   الحلقات تسميه بالروماجي («Kekkon suru tte, Hontou desu
                //   ka») — والـslug في الرابط يحمل الروماجي دائماً
                //   (/animes/kekkon-suru-tte-hontou-desu-ka/) فبمطابقته
                //   يجد البحث العمل باسميه.
                val href = a.attr("abs:href")
                val slugNorm = norm(
                    href.substringBefore("?").substringAfterLast("/").lowercase()
                ).split(Regex("\\s+")).filter { it.isNotBlank() }.joinToString(" ")
                val hit = qWords.all { nameNorm.contains(it) } ||
                        (slugNorm.isNotBlank() && qWords.all { slugNorm.contains(it) })
                if (!hit) continue
                val outHref = href
                out += CatalogItem(
                    siteId = id,
                    title = name,
                    url = outHref,
                    posterUrl = null, // يُستكمل أدناه من og:image للصفحة
                    type = if (outHref.contains("/movies/")) ItemType.MOVIE else ItemType.SERIES
                )
                if (out.size >= 60) break
            }
            enrichSearchPosters(out)
                        out
        }

    /** ★ v2.3.8 — جلب og:image لأول 12 نتيجة بحث (دفعات ثلاثية متوازية) */
    private suspend fun enrichSearchPosters(items: MutableList<CatalogItem>) {
        val targets = items.filter { it.posterUrl.isNullOrBlank() }.take(12)
        if (targets.isEmpty()) return
        val sem = java.util.concurrent.Semaphore(3)
        val posterRe = Regex(
            """<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']""" +
                """|<meta[^>]*content=["']([^"']+)["'][^>]*property=["']og:image["']"""
        )
        coroutineScope {
            targets.map { item ->
                async(Dispatchers.IO) {
                    runCatching {
                        sem.acquire()
                        try {
                            val html = cachedFetch(item.url, base() + "/")
                            val poster = posterRe.find(html)?.groupValues
                                ?.firstOrNull { it.isNotBlank() }
                            if (!poster.isNullOrBlank()) {
                                val i = items.indexOfFirst { it.url == item.url }
                                if (i >= 0) items[i] = items[i].copy(posterUrl = poster)
                            }
                        } finally {
                            sem.release()
                        }
                    }
                }
            }.awaitAll()
        }
    }

    // ---------------------------------------------------------------------
    //  محللات القوائم
    // ---------------------------------------------------------------------

    /** بطاقات a.FJ-Phoenix-Anastasia-EpCard — تصلح للحلقات ولأعمال الرئيسية */
    /** ★ v54 — بوستر الصورة: التحميل الكسول أولاً (data-src/الأصل/المؤجل)
     *  ثم src — بعض الأقسام كانت بلا بوستر لأن img يحمل العنصر النائب
     *  في src والبوستر الحقيقي في سمة الكسول (قياس أقسام البلوراي) */
    private fun imgPoster(img: org.jsoup.nodes.Element?): String? {
        img ?: return null
        return img.attr("abs:data-src").takeIf { it.isNotBlank() }
            ?: img.attr("abs:data-original").takeIf { it.isNotBlank() }
            ?: img.attr("abs:data-lazy-src").takeIf { it.isNotBlank() }
            ?: img.attr("abs:src").takeIf { it.isNotBlank() && !it.endsWith("logo.png") }
    }

    private fun parseEpisodeCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a.FJ-Phoenix-Anastasia-EpCard[href]")) {
            val href = a.attr("abs:href")
            if (!href.contains("anime-phoenix.com/")) continue
            val img = a.selectFirst("img")
            val title = a.selectFirst("h3")?.text()?.trim()
                ?: img?.attr("alt")?.trim() ?: continue
            val quality = a.selectFirst("span.FJ-Phoenix-Anastasia-EpCard-Quality")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = imgPoster(img),
                type = typeFromUrl(href),
                note = quality
            )
        }
        return out.values.toList()
    }

    /** بطاقات عمود التصنيف + أفضل 10 + البطل — مدموجة بلا تكرار */
    private fun mergePopular(homeHtml: String): List<CatalogItem> {
        val doc = Jsoup.parse(homeHtml, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select(
            "a.home-cols-card[href], a.FJ-Phoenix-Anastasia-Top10-Item[href], a.FJ-Phoenix-Anastasia-Hero-Card[href]"
        )) {
            val href = a.attr("abs:href")
            if (!href.contains("anime-phoenix.com/")) continue
            val img = a.selectFirst("img")
            val title = a.selectFirst("h3")?.text()?.trim()
                ?: img?.attr("alt")?.trim() ?: continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = imgPoster(img),
                type = typeFromUrl(href),
                note = null
            )
        }
        return out.values.toList()
    }

    /**
     * أقسام Movies-Wrap الثلاثة: نميزها بمحتواها:
     *  - بطاقات /movies/ → قسم الأفلام
     *  - بطاقات /animes/ + عنوان يبدأ بـ«موسم»/ينتهي بـ«2026» → قسم الموسم الحالي
     *  - بطاقات /animes/ + عنوان «مكتملة» → قسم المكتملة (المفضلة صفحة /completed)
     */
    private fun parseSeasonWrap(homeHtml: String, wantMovies: Boolean, season: Boolean): List<CatalogItem> {
        val doc = Jsoup.parse(homeHtml, base())
        for (wrap in doc.select("div.FJ-Phoenix-Anastasia-Movies-Wrap")) {
            val head = wrap.selectFirst("h1, h2, h3")?.text()?.trim() ?: continue
            val links = wrap.select("a[href]")
                .map { it.attr("abs:href") }
                .filter { it.contains("anime-phoenix.com/") }
            val hasMovies = links.any { it.contains("/movies/") }
            val looksSeason = head.contains("موسم") || head.contains("2026")
            if (wantMovies && hasMovies) return wrapCards(wrap)
            if (season && !hasMovies && looksSeason) return wrapCards(wrap)
        }
        return emptyList()
    }

    /** بطاقات داخل Movies-Wrap — نفس بنية EpCard (img + h3 + quality) */
    private fun wrapCards(wrap: org.jsoup.nodes.Element): List<CatalogItem> {
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in wrap.select("a[href]")) {
            val href = a.attr("abs:href")
            if (!href.contains("anime-phoenix.com/")) continue
            if (!href.contains("/animes/") && !href.contains("/movies/")) continue
            val img = a.selectFirst("img")
            val title = a.selectFirst("h3")?.text()?.trim()
                ?: img?.attr("alt")?.trim() ?: continue
            val quality = a.selectFirst("span.FJ-Phoenix-Anastasia-EpCard-Quality")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = imgPoster(img),
                type = typeFromUrl(href),
                note = quality
            )
        }
        return out.values.toList()
    }

    /** صفحة /completed — روابط /animes/ الثابتة
     *  ★ v2.3.8 — إصلاح البوسترات (سجل v2.3.7): كل بطاقة تحمل رابطين
     *  بنفس الـ href: a.FJ-episode-img-box (يحمل img.FJ-episode-bg) ثم
     *  a.…-EpCard-Name (نص فقط) — الكود القديم كان يطغى بالأخير فيصفّر
     *  البوستر. الآن: نجمع أول قيمة غير فارغة لكل رابط (بوستر وعنوان). */
    private fun parseCompletedPage(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, Pair<String?, String?>>() // href -> (title, poster)
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href")
            if (!href.contains("anime-phoenix.com/animes/")) continue
            val img = a.selectFirst("img")
            val poster = imgPoster(img)
            val title = a.attr("title").trim()
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                .ifBlank { a.text().trim() }
            val prev = out[href]
            out[href] = (prev?.first?.takeIf { it.isNotBlank() } ?: title.takeIf { it.isNotBlank() }) to
                (prev?.second ?: poster)
        }
        return out.entries.mapNotNull { (href, meta) ->
            val title = meta.first ?: return@mapNotNull null
            CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = meta.second,
                type = ItemType.SERIES,
                note = "مكتمل"
            )
        }
    }

    private fun typeFromUrl(url: String): ItemType = when {
        url.contains("/episodes/") -> ItemType.EPISODE
        url.contains("/animes/") -> ItemType.SERIES
        url.contains("/movies/") -> ItemType.MOVIE
        else -> ItemType.MOVIE
    }

    // =====================================================================
    //  صفحة التفاصيل
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            when {
                item.url.contains("/animes/") -> animeDetail(item)
                item.url.contains("/episodes/") -> episodeDetail(item)
                item.url.contains("/movies/") -> movieDetail(item)
                else -> episodeDetail(item)
            }
        }

    /**
     * صفحة أنمي: شبكة الحلقات (أحدث ~24) + أول ~18 من صفحة الحلقات —
     * دمج بلا تكرار وترتيب تصاعدي (الشبكة بالموقع تنازلية).
     *
     * ★ v2.3.8 — توليد القائمة الكاملة (سجل v2.3.7: «هانتر هانتر لا تظهر
     * كل الحلقات» وغيره كثير): روابط الحلقات في الموقع حتمية النمط:
     *   /episodes/{بادئة-الأنمي}-episode-{N}
     * قِيست وسطيات ون بيس (60/300/700) وهانتر (19/70/124) — كلها 200
     * بسريرفرات كاملة. نستخرج البادئة من أي رابط حقيقي، ثم نولّد كل
     * الأرقام بين أصغر وأكبر رقم حقيقي (الشبكة تعطي ep1 + الأحدث 24،
     * وصفحة /episodes تعطي أول 18 — فنستنتج المدى الكامل منهما).
     */
    private suspend fun animeDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = runCatching {
                Http.fetch(item.url, referer = base() + "/").body
            }.getOrDefault("")
            val doc = Jsoup.parse(html, item.url)
            val meta = readMeta(doc, item)

            val collected = mutableMapOf<Int, String>() // num -> url
            fun addEps(root: Document, scoped: Boolean) {
                val anchors = if (scoped) root.select("div.FJ-EpsGrid a[href]")
                else root.select("a[href]")
                for (a in anchors) {
                    val href = a.attr("abs:href")
                    if (!href.contains("/episodes/")) continue
                    val num = episodeNumFromUrl(href) ?: continue
                    if (!collected.containsKey(num)) collected[num] = href
                }
            }
            // (1) شبكة الحلقات في صفحة الأنمي — أحدث ~24 + الأولى (محصورة
            // بالشبكة كي لا تسرب روابط حلقات أعمال أخرى من أقسام «الأحدث»)
            addEps(doc, scoped = true)
            val gridCount = collected.size
            // (2) أرشيف /episodes — أول ~18 (الصفحة كلها حلقات هذا العمل)
            val maxNum = collected.keys.maxOrNull() ?: 0
            if (collected.isEmpty() || maxNum > 25) {
                val allHtml = runCatching {
                    Http.fetch(
                        item.url.trimEnd('/') + "/episodes",
                        referer = base() + "/"
                    ).body
                }.getOrDefault("")
                if (allHtml.isNotBlank()) {
                    addEps(Jsoup.parse(allHtml, item.url), scoped = false)
                }
            }
            // (3) ★ v2.3.8 — توليد الوسط المفقود بالنمط الحتمي
            // البادئة من أكثر روابط نمطاً — ثم نستبعد أي رابط دخيل عنها
            // ★ v73 — إصلاح جوهري (قياس 2026-11-07): مسلسلات مثل
            //   يو-غي-أو GX تحمل لواحق سلاگ بعد الرقم
            //   (…-episode-5-2) فكان توليد الوسط يبني …-episode-5 بلا
            //   اللاحقة = رابط العمل الآخر (يو-غي-أو الأصلي!) فيُشغّل
            //   محتوى خاطئ/404. الآن: الحلقة المفقودة تُشتق من أقرب
            //   حلقة حقيقية بإحلال رقمها فقط — فتبقى اللاحقة محفوظة
            val eps = mutableListOf<EpisodeRef>()
            if (collected.isNotEmpty()) {
                val prefixCounts = collected.values.groupingBy { u ->
                    u.substringBeforeLast("-episode-").substringAfterLast("/")
                }.eachCount()
                val prefix = prefixCounts.maxByOrNull { it.value }?.key.orEmpty()
                val seen = if (prefix.isBlank()) collected
                else collected.filterValues { u ->
                    u.substringBeforeLast("-episode-").substringAfterLast("/") == prefix
                }
                val minNum = seen.keys.minOrNull() ?: 0
                val maxReal = seen.keys.maxOrNull() ?: 0
                if (prefix.isNotBlank() && maxReal > minNum) {
                    for (n in minNum..maxReal) {
                        val url = seen[n] ?: siblingUrlFor(seen, n, prefix)
                        eps += EpisodeRef(number = n, label = "الحلقة $n", url = url)
                    }
                } else {
                    seen.forEach { (n, u) -> eps += EpisodeRef(number = n, label = "الحلقة $n", url = u) }
                }
            }
            val sorted = eps.sortedBy { it.number }
            DetailInfo(
                item = item.copy(title = meta.first.ifBlank { item.title }, posterUrl = meta.second ?: item.posterUrl),
                plot = meta.third,
                posterUrl = meta.second ?: item.posterUrl,
                episodes = sorted,
                sources = emptyList(),
                isSeries = true
            )
        }

    /** صفحة حلقة — سيرفرات data-server مباشرة
     *  ★ v2.3.10 — ترشيح حيوي موازٍ قبل العرض: صفحات الحلقات القديمة
     *  (ون بيس < ~1038) تعرض 9 مرايا كلها ميتة (404/دنياً ميتة DNS)
     *  — يضغط المستخدم سيرفراً سيرفراً وكلها تفشل. الآن نفحص المرايا
     *  المباشرة كلها بالتوازي فور فتح الحلقة: الحية فقط تُعرض بترتيبها،
     *  وإن ماتت كلها تُعرض رسالة صادقة بمكان قائمة السيرفرات (يقرأها
     *  المشغل التلقائي فوراً بدل سلسلة التجاوز ~15 ثانية). */
    private suspend fun episodeDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = runCatching {
                Http.fetch(item.url, referer = base() + "/").body
            }.getOrDefault("")
            val doc = Jsoup.parse(html, item.url)
            val meta = readMeta(doc, item)
            var sources = extractServers(html)
            // ★ v57 — درع الإطارات الخام: بعض صفحات الحلقات القديمة بلا
            //   أي data-server لكن إطاراتها مدمجة مباشرة في HTML الخام
            //   (قياس حلقة ناروتو: iframe drive.google.com مكشوف نصاً
            //   والمحلل القديم يتخطاه — فجوة حقيقية كشفتها مراجعة 56)
            if (sources.isEmpty()) {
                sources = extractRawIframes(html)
            }
            var note: String? = null
            val hadDirect = sources.any { it.kind == SourceKind.DIRECT }
            if (hadDirect) {
                sources = filterAliveDirect(sources)
                if (sources.isEmpty()) {
                    note = "ملف هذه الحلقة لم يُرفع بعد على سيرفرات الموقع — " +
                        "الصفحة موجودة لكن الفيديو غير متوفر حالياً، وستعمل تلقائياً فور رفعها"
                }
            }
            // ★★★ V1.0.85 — سجل stf30rr (فينكس): صفحات حلقات كثيرة
            //   (Avatar Book 2 وغيرها) تُجلب 200 لكن بلا data-server
            //   ولا إطارات خام — سيرفراتها تُبنى ديناميكياً أو غيّر
            //   القالب نمطه. مشغّل الموقع (WebView) يفتح الحلقة الحية
            //   داخل التطبيق بدل قائمة فارغة.
            if (sources.isEmpty()) {
                sources += VideoSource(
                    id = "phoenix:wv:0",
                    label = "مشغّل الموقع",
                    quality = "الحلقة داخل الموقع",
                    url = item.url,
                    kind = SourceKind.WEBVIEW,
                    note = item.url
                )
            }
            DetailInfo(
                item = item.copy(title = meta.first.ifBlank { item.title }, posterUrl = meta.second ?: item.posterUrl),
                plot = meta.third,
                posterUrl = meta.second ?: item.posterUrl,
                episodes = emptyList(),
                sources = sources,
                isSeries = false,
                sourcesNote = note
            )
        }

    /** صفحة فيلم — السيرفرات في صفحة المشاهدة {url}/watch */
    private suspend fun movieDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = runCatching {
                Http.fetch(item.url, referer = base() + "/").body
            }.getOrDefault("")
            val doc = Jsoup.parse(html, item.url)
            val meta = readMeta(doc, item)

            val watchUrl = item.url.trimEnd('/') + "/watch"
            val watchHtml = runCatching {
                val r = Http.fetch(watchUrl, referer = item.url)
                if (r.isOk) r.body else ""
            }.getOrDefault("")
            var sources = extractServers(watchHtml)
            if (sources.isEmpty()) sources = extractServers(html) // ملاود نادر
            if (sources.isEmpty()) sources = extractRawIframes(html) // ★ v57 إطارات خام
            // ★★★ V1.0.107 — سجل swrmgdc: كل أفلام فينكس تُعرض «0 سيرفر»
            //   رغم أن صفحة المشاهدة {url}/watch تُجلب 200 — قالب الأفلام
            //   نفسه صار خزنة أزرار (a.server-link[data-k]) لا data-server
            //   مباشرة. مشغّل الموقع (WebView يفتح /watch نفسها — هي التي
            //   تحمل الأزرار كصفحة الحلقة تماماً) يفتحها حية داخل التطبيق.
            if (sources.isEmpty() && watchHtml.isNotBlank()) {
                sources += VideoSource(
                    id = "phoenix:wv:movie",
                    label = "مشغّل الموقع",
                    quality = "الفيلم داخل الموقع",
                    url = watchUrl,
                    kind = SourceKind.WEBVIEW,
                    note = watchUrl
                )
            }
                        DetailInfo(
                item = item.copy(title = meta.first.ifBlank { item.title }, posterUrl = meta.second ?: item.posterUrl),
                plot = meta.third,
                posterUrl = meta.second ?: item.posterUrl,
                episodes = emptyList(),
                sources = sources,
                isSeries = false
            )
        }

    private fun episodeNumFromUrl(url: String): Int? =
        Regex("""episode-(\d+)""").find(url)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * ★ v73 — رابط حلقة مفقودة من أقرب حلقة حقيقية بإحلال رقمها فقط:
     * يحفظ أي لاحقة سلاگ بعد الرقم (قياس GX: …-episode-5-2 ← توليد 7
     * من 6 يعطي …-episode-7-2 الصحيح بدل …-episode-7 الذي هو عمل آخر
     * تماماً). الملاذ الأخير: النمط الحتمي القديم من البادئة.
     */
    private fun siblingUrlFor(
        seen: Map<Int, String>,
        n: Int,
        prefix: String
    ): String {
        val sib = seen.entries
            .filter { it.key != n }
            .minByOrNull { kotlin.math.abs(it.key - n) }
        if (sib != null) {
            val rx = Regex("""episode-${Regex.escape(sib.key.toString())}(?!\d)""")
            val generated = rx.replaceFirst(sib.value, "episode-$n")
            if (generated != sib.value && generated.contains("episode-$n")) return generated
        }
        return base() + "/episodes/" + prefix + "-episode-" + n
    }

    // =====================================================================
    //  ★ v2.3.10 — الفحص الحيوي عند الطلب فقط (بلا عبء خلفي ولا كاش)
    // =====================================================================

    /**
     * ★ v2.3.10 — فحص عند الطلب حصراً لحظة فتح الحلقة (طلب
     *   المستخدم: بلا فحص خلفي ولا كاش 12 ساعة — لا أي عبء على التطبيق).
     * ترشيح السيرفرات المباشرة الحية فقط (بترتيبها الأصلي):
     * تُفحص كلها بالتوازي فور فتح صفحة الحلقة (~ثانية) — الحية تُعرض
     * والميتة تُحذف، فلا روليت سيرفرات. غير المباشرة تُمرّر كما هي.
     */
    private suspend fun filterAliveDirect(sources: List<VideoSource>): List<VideoSource> {
        val directIdx = sources.indices.filter { sources[it].kind == SourceKind.DIRECT }
        if (directIdx.isEmpty()) return sources
        val aliveSet = ConcurrentHashMap.newKeySet<Int>()
        val sem = java.util.concurrent.Semaphore(9)
        coroutineScope {
            directIdx.map { i ->
                async(Dispatchers.IO) {
                    sem.acquire()
                    try {
                        if (withTimeoutOrNull(4_500L) {
                                Http.probeAlive(sources[i].url, null)
                            } == true) {
                            aliveSet += i
                        }
                    } finally { sem.release() }
                }
            }.awaitAll()
        }
        return sources.filterIndexed { i, _ -> i !in directIdx || i in aliveSet }
    }

    /** (عنوان، بوستر، وصف) — og: أولاً */
    private fun readMeta(doc: Document, item: CatalogItem): Triple<String, String?, String?> {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: doc.title().substringBefore("|").trim().ifBlank { item.title }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst("meta[name=twitter:image]")?.attr("content")
        val desc = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
        return Triple(title, poster?.takeIf { it.isNotBlank() }, desc?.takeIf { it.isNotBlank() })
    }

    // =====================================================================
    //  data-server — فك Base64 → URLDecode → JSON
    // =====================================================================

    /**
     * ★ v57 — حصد الإطارات الخام من صفحات الحلقات/الأفلام عند غياب
     * data-server كلياً: يلتقط drive.google.com (GDRIVE عبر الفاكّ
     * المدمج) وuqload وأي مضيف مشغلات معروف — بنفس سياسة الاستثناءات
     * (ok.ru/filemoon بلا روابط مباشرة — سياسة اللا-تضمين)
     */
    private fun extractRawIframes(html: String): List<VideoSource> {
        if (html.isBlank()) return emptyList()
        val out = mutableListOf<VideoSource>()
        val seen = mutableSetOf<String>()
        var idx = 1
        for (m in Regex(
            """<iframe[^>]+src=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).findAll(html)) {
            val link = m.groupValues[1].trim()
            if (!link.startsWith("http")) continue
            val host = runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty()
            // استثناءات الموقع نفسه والاجتماعيات فقط
            // ★ v73 — ok.ru وfilemoon عادا للتشغيل (طلب المستخدم: «أريد
            //   تشغيل كل الأقسام وكل الأعمال»): الأعمال التراثية رفعتها
            //   على 4shared/dood الميتة وok.ru وحده حي (قياس Yu-Gi-Oh:
            //   224 حلقة كلها ok.ru سليمة) — كلاهما يُفك عبر المتصفح الخفي
            if (host.contains("anime-phoenix")) continue
            if (host.contains("youtube.com") || host.contains("disqus")) continue
            if (!seen.add(link)) continue
            val quality = qualityFromUrl(link)
            val kind = when {
                host.contains("drive.google.com") -> SourceKind.GDRIVE
                else -> EmbedResolver.kindOf(link)
            }
            out += VideoSource(
                id = "ph-r$idx",
                label = host.removePrefix("www.").substringBefore("."),
                quality = quality.takeIf { it != "Auto" },
                url = link,
                kind = kind,
                note = base() + "/"
            )
            idx++
            if (out.size >= 10) break
        }
        return out
    }

    /**
     * يستخرج سيرفرات data-server:
     *  - type=direct → رابط mkv/mp4 مباشر (workers.dev) — يُقدَّم أولاً
     *  - type=iframe → استخراج src (فاكّ v29 من المحلل الأصلي):
     *    drive.google.com → GDRIVE (الفاكّ المدمج)، uqload → packer،
     *    ok.ru/filemoon → مستثناة (سياسة اللا-تضمين)
     */
    private fun extractServers(html: String): List<VideoSource> {
        if (html.isBlank()) return emptyList()
        val out = mutableListOf<VideoSource>()
        val seen = mutableSetOf<String>()
        var idx = 1
        // المباشرة أولاً ثم البقية — نمرّ مرتين
        for (pass in 0..1) {
            for (m in Regex("""data-server="([A-Za-z0-9+/=]{40,})"""").findAll(html)) {
                val obj = runCatching {
                    JSONObject(URLDecoder.decode(
                        String(Base64Shim.decode(m.groupValues[1]), Charsets.UTF_8),
                        "UTF-8"
                    ))
                }.getOrNull() ?: continue
                val rawLink = obj.optString("link").trim()
                val name = obj.optString("name").ifBlank { "سيرفر $idx" }
                val link = cleanLink(rawLink) ?: continue
                if (!seen.add(link)) continue
                val isDirect = link.contains("workers.dev") ||
                    Regex("""\.(mp4|mkv|m3u8)(\?|$)""").containsMatchIn(link)
                if ((pass == 0) != isDirect) continue // المرة الأولى للمباشرة فقط
                val host = runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty()
                // ★ v73 — ok.ru/filemoon سيرفرات مشروعة الآن (WEBVIEW
                //   عبر المتصفح الخفي): سياسة اللا-تضمين القديمة كانت تحرم
                //   الأعمال التراثية من سيرفرها الحي الوحيد
                val quality = qualityFromUrl(link)
                val kind = when {
                    isDirect -> SourceKind.DIRECT
                    host.contains("drive.google.com") -> SourceKind.GDRIVE
                    else -> EmbedResolver.kindOf(link)
                }
                out += VideoSource(
                    id = "ph-$idx",
                    label = if (isDirect) "ميرا $idx${if (quality != "Auto") " · $quality" else ""}"
                            else name,
                    quality = quality.takeIf { it != "Auto" },
                    url = link,
                    kind = kind,
                    note = base() + "/"
                )
                idx++
            }
        }
                return out
    }

    /** تنظيف قيمة link: iframe كامل → src؛ رابط نظيف → كما هو */
    private fun cleanLink(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("http")) return t
        val src = Regex("""src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(t)?.groupValues?.get(1)
        if (src != null && src.startsWith("http")) return src
        return Regex("""https?://[^\s"'<>)\]]+""").find(t)?.value
    }

    /** جودة من نمط اسم الملف: [WebDL - 1080p - Ar - x265]
     *  ⚠ الرابط الخام مُرمَّز (%5BWebDL%20-%201080p…) — نفك الترميز أولاً */
    private fun qualityFromUrl(url: String): String {
        val decoded = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return Regex("""\[(?:BluRay|WEB[- ]?DL|WEBRip|BDRip|HDTV)[^\]]*?(\d{3,4})\s*p[^\]]*\]""", RegexOption.IGNORE_CASE)
            .find(decoded)?.groupValues?.get(1)?.let { "${it}p" } ?: "Auto"
    }

    // =====================================================================
    //  الحل
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
                        when (source.kind) {
                // مرايا workers.dev — ملفات mkv/mp4 تقبل الطلب المجرد (قياس 206)
                // ★ v2.3.8 — فحص حيوي قبل التشغيل (سجل v2.3.7: «بعض الأعمال
                // لا تعمل»): بعض المرايا يموت DNS/503 — نتحقق فوراً ونرمي
                // خطأً واضحاً فيتجاوز المشغل للمرآة التالية خلال ~ثانية بدل
                // دورة ExoPlayer كاملة (~4 ثوان لكل مرآة ميتة)
                SourceKind.DIRECT -> {
                    // ★ v2.0.0 — فحص حيوي بصبر (قياس لوغ الجهاز: مرايا ميرا
                    //   2/5/6/7/8 فشلت متقطعة «هذه المرآة لا تستجيب» في جولة
                    //   ونجحت في غيرها — عاملها 4.8-5.1ث من مختبر سريع، أي
                    //   على حافة مهلة الفحص 8ث، والازدحام المتوازي يفشلها):
                    //   عارياً ثم بعد 700مللي ثانية عارياً ثم بمرجع الموقع —
                    //   أي نجاح يكفي، وقبل إعلان موتها نهائياً
                    val alive = Http.probeAlive(source.url, null) ||
                        runCatching {
                            delay(700L)
                            Http.probeAlive(source.url, null)
                        }.getOrDefault(false) ||
                        Http.probeAlive(source.url, source.note ?: base() + "/")
                    if (!alive) {
                        throw IllegalStateException("هذه المرآة لا تستجيب — جرّب سيرفراً آخر")
                    }
                    ResolvedLink(
                        url = source.url,
                        headers = mapOf("User-Agent" to Http.userAgent),
                        mediaKind = when {
                            source.url.substringBefore('?').endsWith(".mkv") -> MediaKind.MKV
                            source.url.substringBefore('?').endsWith(".m3u8") -> MediaKind.HLS
                            else -> MediaKind.MP4
                        },
                        ttlSeconds = 6 * 3600L, // روابط ثابتة بلا توكنات (قياس)
                        resolvedAtEpochMs = System.currentTimeMillis(),
                        canSeek = true
                    )
                }

                // أفلام قديمة — drive.google.com/file/d/{id}/preview
                SourceKind.GDRIVE -> {
                    val fileId = Regex("""/file/d/([A-Za-z0-9_-]{10,})""")
                        .find(source.url)?.groupValues?.get(1)
                        ?: Regex("""[?&]id=([A-Za-z0-9_-]{10,})""").find(source.url)?.groupValues?.get(1)
                        ?: throw IllegalStateException("رابط Google Drive تالف — جرّب سيرفراً آخر")
                    val r = GDriveResolver.resolve(fileId)
                                        ResolvedLink(
                        url = r.directUrl,
                        headers = mapOf("User-Agent" to Http.userAgent),
                        mediaKind = MediaKind.MP4,
                        ttlSeconds = 3600L,
                        resolvedAtEpochMs = System.currentTimeMillis(),
                        canSeek = true
                    )
                }

                else -> EmbedResolver.resolve(source, base() + "/")
            }
        }
}
