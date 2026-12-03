package com.orcagold.core.data.sites.jetanimerco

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
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.GDriveResolver
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * ★★★ V1.0.110 — طلب المستخدم 2026-11-26: «ضف هذا المصدر كاملاً
 *   https://jet.animerco.org/ ولا تخلط بينه وبين موقع آخر ولا مصدر
 *   آخر ولا سيرفرات أخرى. أريده أن يشغل كل الأعمال الموجودة فيه.
 *   اجلب كل الأقسام الموجودة في هذا الموقع كما هي» — جيت أنيمرکو (59):
 *
 *   · العاصمة https://jet.animerco.org وحدها (قياس حي 2026-11-26:
 *     ووردبريس بقالب MiraiThemes نفس عائلة eva لكن بلا تحدي
 *     Cloudflare — كل الصفحات تُجلب مباشراً بلا متصفح: الرئيسية
 *     109KB والقوائم والمواسم والحلقات كلها 200 فورية).
 *
 * البنية المقيسة حياً 2026-11-26 (كل الأقسام كما في شريط الموقع):
 *  - الرئيسية:     / — صفوف «أحدث الحلقات» + أنميات + أفلام
 *  - قائمة الأنميات: /animes بترقيم /page/{N}
 *  - قائمة المواسم:  /seasons بترقيم /page/{N}
 *  - قائمة الحلقات:  /episodes بترقيم /page/{N}
 *  - قائمة الأفلام:  /movies بترقيم /page/{N}
 *  - صيف 2026:      /season/summer-2026 (فصول الموسم الحالية)
 *  - خريف 2026:     /season/fall-2026
 *  - مواعيد الحلقات: /schedule — جدول أيام الأسبوع
 *  - صفحة الأنمي:    /animes/{slug} → قائمة مواسمه (li data-number
 *    داخل episodes-lists مع روابط /seasons/{slug-season-N})
 *  - صفحة الموسم:    /seasons/{slug} → قائمة حلقاته (روابط
 *    /episodes/{slug}-الحلقة-{N} — عنوان عربي مرقّم)
 *  - البحث:         /?s={q} بترقيم &paged={N} (ووردبريس القياسي)
 *
 * السيرفرات (عزل صارم بطلب المستخدم — من صفحة الحلقة حصراً):
 *  · أزرار a.btn.option[data-embed-url] — كل زر سيرفر (قياس بلاك
 *    كلوفر ح1: خمسة سيرفرات) يفتح صفحة وسيطة على الموقع نفسه
 *    /player/?pnonce=…&exp=…&sig=… تكشف إطار المضيف الحقيقي:
 *    drive.google.com · yourupload.com · mega.nz · mp4upload.com ·
 *    video.sibnet.ru — يُحل كلٌّ منها بفاكّه الخاص (قياس حي:
 *    GDrive 206 مباشرة، mp4upload عبر resolveMp4Upload، وyourupload
 *    صفحة jwplayer ساكنة فيها mp4 vidcache يعمل 206 بمرجعه).
 *  · لا يُقبل سيرفر من أي موقع آخر ولا يُضاف من عندنا إطلاقاً.
 */
object JetAnimercoSite : SiteModule {

    override val id = "jetanimerco"
    override val title = "59 · جيت أنيمرکو"
    override val tagline = "أنمي مترجم — مواسم وحلقات وأفلام"
    override val accentColor = 0xFF00897B

    override val category = SiteCategory.ANIME

    /** كل الأقسام كما في شريط الموقع (طلب المستخدم: «كما هي») */
    override val browseTabs = listOf(
        BrowseTab("eps", "قائمة الحلقات"),
        BrowseTab("animes", "قائمة الأنميات"),
        BrowseTab("seasons", "قائمة المواسم"),
        BrowseTab("movies", "قائمة الأفلام"),
        BrowseTab("summer", "صيف 2026"),
        BrowseTab("fall", "خريف 2026"),
        BrowseTab("schedule", "مواعيد الحلقات")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://jet.animerco.org"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_SERVERS = 16
    private const val MAX_CARDS = 48

    /** مضيف الأصل فقط — أي نطاق آخر يُرفض صراحة (أمر المستخدم) */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host == "animerco.org" || host.endsWith(".animerco.org")
    }.getOrDefault(false)

    /** عناوين قوائم/تنقّل لا تُعد أعمالاً (نصوص القالب العامة) */
    private val NAV_PATHS = listOf(
        "/my-account", "/login", "/register", "/signup", "/signin",
        "/dmca", "/contact", "/about", "/privacy", "/terms", "/disclaimer",
        "/feed", "/rss", "/wp-", "/author/", "/category/", "/tag/",
        "/page/", "/sitemap", "/search", "/announcements", "/requests",
        "/report", "/faq", "/help", "/contact-us", "/سياسة"
    )

    private val NAV_TITLES = listOf(
        "تسجيل الدخول", "إنشاء حساب", "الرئيسية", "الرئيسة", "الصفحة الرئيسية",
        "قائمة الأنميات", "قائمة الانميات", "قائمة المواسم", "قائمة الحلقات",
        "قائمة الأفلام", "أحدث الحلقات", "أفلام الأنمي", "اتصل بنا", "من نحن",
        "سياسة الخصوصية", "شروط الاستخدام", "إخلاء المسؤولية", "dmca",
        "logout", "login", "register", "account", "home", "search",
        "watch online", "مشاهدة الآن", "شاهد الآن", "المزيد", "المتابعة",
        "اشترك", "الأقسام", "التصنيفات", "مرحبا", "عرض الكل", "مواعيد الحلقات",
        "صيف 2026", "خريف 2026", "السبت", "الأحد", "الاثنين", "الثلاثاء",
        "الأربعاء", "الخميس", "الجمعة"
    )

    private fun isNavTitle(t: String): Boolean {
        val n = TitleCleaner.normalizeDigits(t).trim().lowercase()
        if (n.length < 2 || n.length > 40) return true
        return NAV_TITLES.any { n == it || n.startsWith(it) && it.length > 3 }
    }

    private fun isNavUrl(u: String): Boolean {
        val p = u.substringBefore("?").lowercase()
        if (u.contains("?s=") || u.contains("&s=")) return true
        return NAV_PATHS.any { p.contains(it) }
    }

    // ═══════════════════════════════════════════════════════════
    // الجلب — بلا كلاودفلير (قياس: كل الصفحات 200 مباشرة)
    // ═══════════════════════════════════════════════════════════

    /**
     * ★★★ V1.0.110 — جلب مباشر بلا بوابة متصفح: قياس الرمل
     *   2026-11-26 — jet بلا تحدي Cloudflare أصلاً (curl يمر فوراً).
     *   لو تغيّر ذلك مستقبلاً (ورد 403 «لحظة…») نجرب بوابة كلاودفلير
     *   الخاصة بأخيه eva (نفس القالب والجلسات على نطاق الأب).
     */
    private suspend fun fetchPage(url: String): String =
        withContext(Dispatchers.IO) {
            val r = Http.fetch(url, home())
            if (r.isOk && r.body.length > 3_000) return@withContext r.body
            // ★ شبكة أمان: لو ظهر تحدٍّ مستقبلاً — بوابة النطاق الأب
            com.orcagold.core.data.sites.CloudflareGate.fetchPage(
                domain = "jet.animerco.org",
                siteId = id,
                entryUrl = home(),
                url = url,
                minBody = 3_000,
                waitForJs = CARDS_PROBE
            )
        }

    /** فحص ظهور البطاقات داخل الصفحة (انتظار JS في المتصفح الخفي) */
    private const val CARDS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'article a[href], .card a[href], a[href]').length>0" +
            "}catch(e){return false}})()"

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val path = when (tabId) {
                "eps" -> "/episodes"
                "animes" -> "/animes"
                "seasons" -> "/seasons"
                "movies" -> "/movies"
                "summer" -> "/season/summer-2026"
                "fall" -> "/season/fall-2026"
                "schedule" -> "/schedule"
                else -> return@withContext emptyList()
            }
            val url = base() + path + if (page > 1) "/page/$page" else ""
            val html = fetchPage(url)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html).take(MAX_CARDS)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    private fun tabLabel(tabId: String) =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val enc = URLEncoder.encode(q, "UTF-8")
            val url = home() + "?s=$enc" + if (page > 1) "&paged=$page" else ""
            val html = fetchPage(url)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html)
            Diag.i(Diag.Cat.PARSE, id, "بحث جيت «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    // ═══════════════════════════════════════════════════════════
    // فاكّ البطاقات — نفس طبقات إيفا (نفس القالب حرفياً)
    // ═══════════════════════════════════════════════════════════

    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()
        val episodeCards = ArrayList<CatalogItem>()

        fun posterNear(a: org.jsoup.nodes.Element?): String? {
            a ?: return null
            // ★★★ V1.0.111 — سجل المستخدم sy07suk 2026-11-26: «البوسترات
            //   لا تظهر في الصفحة الرئيسية اما في صفحة التفاصيل تظهر» —
            //   قياس بطاقات jet الحية: قالب Animerco لا يضع <img> في
            //   البطاقات أصلاً (lazyload خاص به) — البوستر على الخاصية
            //   data-src لوسم <a class="image"> نفسه:
            //   <a href="…/animes/black_clover/" class="image lazyactive"
            //      data-src="https://…jpg" title="Black Clover">
            //   فاكّ img القديم كان يعيد null دائماً → بلا بوسترات.
            //   الترتيب: data-src المرساة نفسها أولاً (بقالب jet)، ثم
            //   بطاقة الحاوية، ثم أي جار/سليل يحمل النمط
            fun imgPosterOf(el: org.jsoup.nodes.Element?): String? {
                el ?: return null
                val img = el.selectFirst("img") ?: return null
                return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                    ?: img.attr("abs:data-original").takeIf { it.startsWith("http") }
                    ?: img.attr("abs:data-lazy-src").takeIf { it.startsWith("http") }
                    ?: img.attr("abs:src").takeIf {
                        it.startsWith("http") && !it.startsWith("data:")
                    }
            }

            fun anchorPosterOf(el: org.jsoup.nodes.Element?): String? {
                el ?: return null
                return el.attr("abs:data-src").takeIf {
                    it.startsWith("http") && it.contains("/wp-content/uploads/")
                }
            }

            return anchorPosterOf(a)
                ?: anchorPosterOf(a.closest("article, .card, figure, li, .anime-card, .item, .media-block")
                    ?.selectFirst("a[data-src]"))
                ?: imgPosterOf(a.closest("article, .card, figure, li, .anime-card, .item"))
                ?: imgPosterOf(a)
                ?: imgPosterOf(a.parent())
                ?: imgPosterOf(a.nextElementSibling())
                ?: imgPosterOf(a.previousElementSibling())
        }

        fun add(href: String, title: String) {
            val h = href.substringBefore("#").trim()
            if (!h.startsWith("http") || !isOurHost(h)) return
            if (h == home().trimEnd('/') || h == base()) return
            if (h == base() + "/animes" || h == base() + "/seasons" ||
                h == base() + "/episodes" || h == base() + "/movies" ||
                h == base() + "/schedule" || h.removeSuffix("/").endsWith("/season")
            ) return
            if (isNavUrl(h)) return
            if (isNavTitle(title)) return
            if (out.containsKey(h) || title.isBlank()) return
            val type = when {
                h.contains("/episodes/") -> ItemType.EPISODE
                h.contains("/movies/") -> ItemType.MOVIE
                else -> ItemType.SERIES // /animes/ أو /seasons/
            }
            val anchor = doc.select("a[href]").firstOrNull {
                it.attr("abs:href").substringBefore("#").trim() == h
            }
            val item = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = posterNear(anchor),
                type = type
            )
            if (item.type == ItemType.EPISODE) {
                if (!episodeCards.any { it.url == h }) episodeCards += item
            } else out[h] = item
        }

        // (1) بطاقات الأرشيف الشائعة في قالب MiraiThemes
        for (art in doc.select("article, .card, .anime-card, .item, figure")) {
            val a = art.selectFirst("h2 a[href], h3 a[href], a[href]") ?: continue
            val img = art.selectFirst("img[src], img[data-src], img[data-original]")
                ?: art.closest("li")?.selectFirst("img")
                ?: continue // بلا بوستر ← ليست بطاقة عمل
            val title = a.attr("title").trim().ifBlank { a.text().trim() }
                .ifBlank { img.attr("alt").trim() }
            if (title.isBlank() || title.length < 2) continue
            add(a.attr("abs:href"), title)
        }
        // (2) عناوين h2/h3 المرتبطة (طبقة الإنقاذ)
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("h2 a[href], h3 a[href], .title a[href]")) {
                val title = a.attr("title").trim().ifBlank { a.text().trim() }
                if (isNavTitle(title)) continue
                add(a.attr("abs:href"), title)
            }
        }
        // (3) مرساة: أي رابط أنمي/موسم/حلقة/فيلم بعنوان نصي
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("a[href]")) {
                val href = a.attr("abs:href")
                if (!href.contains("/episodes/") && !href.contains("/seasons/") &&
                    !href.contains("/animes/") && !href.contains("/movies/")
                ) continue
                val title = a.text().trim()
                if (title.length < 3) continue
                if (isNavTitle(title) || isNavUrl(href)) continue
                add(href, title)
            }
        }
        return out.values.toList() + groupEpisodeCards(episodeCards)
    }

    /** تجميع بطاقات الحلقات في بطاقة (أنمي) واحدة تفتح أحدث حلقة */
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

    /** اسم الأنمي من عنوان الحلقة: يُقتطع كل ما بعد المؤشرات */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:انمي ركو|أنمي ركو|AnimerCo|animerco|jet)[^|–-]*\s*$"""), "")
        .replace(Regex("""\s+(اون|أون)\s+لاين$"""), "")
        .replace(Regex("""\s+(مترجمة?|مدبلجة?)\s*$"""), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات والحلقات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#").substringBefore("?")
            val html = fetchPage(pageUrl)
            if (html.isBlank()) {
                return@withContext DetailInfo(item = item, sourcesNote = FETCH_FAIL_NOTE)
            }
            val doc = Jsoup.parse(html, pageUrl)

            val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf { it.length > 1 }
                ?: doc.selectFirst("h1")?.text()?.trim()
                ?: item.title
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.length > 20 }

            // فهرس الحلقات: روابط /episodes/ داخل الصفحة (صفحة الموسم
            // تضم قائمة حلقاته كاملة — وصفحة الأنمي تضم روابط مواسمه
            // فتُفتح لجلب حلقاتها)
            val eps = episodeIndex(doc)
            // السيرفرات: من صفحة الحلقة نفسها حصراً (عزل صارم)
            val servers = collectServers(doc, pageUrl)

            // صفحة أنمي بلا حلقات مباشرة — اجلب أول موسم منها
            // (قياس: /animes/black_clover/ فيها قائمة مواسم فقط —
            //  li data-number داخل .media-seasons)
            if (servers.isEmpty() && eps.isEmpty()) {
                val seasonLink = doc.selectFirst(".media-seasons a[href], .episodes-lists a[href]")
                if (seasonLink != null) {
                    val sUrl = seasonLink.attr("abs:href").substringBefore("#")
                    if (isOurHost(sUrl) && sUrl != pageUrl) {
                        val sHtml = fetchPage(sUrl)
                        if (sHtml.isNotBlank()) {
                            val sDoc = Jsoup.parse(sHtml, sUrl)
                            val sEps = episodeIndex(sDoc)
                            val sServers = collectServers(sDoc, sUrl)
                            if (sEps.isNotEmpty() || sServers.isNotEmpty()) {
                                return@withContext DetailInfo(
                                    item = item.copy(title = cleanTitle(title)),
                                    plot = plot,
                                    posterUrl = poster,
                                    episodes = sEps,
                                    sources = sServers,
                                    isSeries = sEps.isNotEmpty(),
                                    sourcesNote = if (sServers.isEmpty())
                                        "اختر حلقة من فهرس الحلقات لعرض سيرفراتها" else null
                                )
                            }
                        }
                    }
                }
            }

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

    /** فهرس الحلقات: روابط /episodes/ داخل الصفحة — الرقم من الرابط */
    private fun episodeIndex(doc: Document): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("/episodes/")) continue
            if (out.containsKey(href)) continue
            val text = a.text().trim()
            val num = Regex("""(?:الحلقة|حلقه|ep\.?)\s*([0-9٠-٩]+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.let { digitsOf(it) }
                ?: episodeNumOf(href) ?: continue
            val season = Regex("""(?:الموسم|season)\s*([0-9٠-٩]+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.let { digitsOf(it) }
                ?: seasonNumOf(href)
            out[href] = EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = href,
                season = season
            )
        }
        return out.values.sortedWith(compareBy({ it.season ?: 0 }, { it.number }))
    }

    /** رقم الحلقة/الموسم من سلافة الرابط «…-الحلقة-N» */
    private fun episodeNumOf(url: String): Int? {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return Regex("""الحلقة-(\d+)""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun seasonNumOf(url: String): Int? {
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        return Regex("""(?:الموسم|season-)(\d+)""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
    }

    /**
     * ★★★ السيرفرات — عزل صارم (أمر المستخدم): المصدر الوحيد
     * للقائمة صفحة الحلقة نفسها. في jet (قياس 2026-11-26) أزرار
     * السيرفرات a.btn.option[data-embed-url] تشير لصفحة وسيطة على
     * الموقع نفسه (jet.animerco.org/player/?pnonce=…) — تُحل هذه
     * لاحقاً في resolve() إلى المضيف الحقيقي داخل إطارها.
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
            if (JwPlayerExtractor.isAdLink(e)) return
            // صور البوستارات وملفات القالب ليست وسائط تشغيل
            val path = e.substringBefore("?").lowercase()
            if (path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                path.endsWith(".png") || path.endsWith(".webp") ||
                path.endsWith(".gif") || path.endsWith(".svg") ||
                path.endsWith(".ico") || path.endsWith(".css") ||
                path.endsWith(".js") || path.endsWith(".woff2")
            ) return
            out += VideoSource(
                id = "$id:s${out.size}",
                label = label.take(26).ifBlank { "سيرفر ${out.size + 1}" },
                url = e,
                kind = EmbedResolver.kindOf(e),
                note = pageUrl
            )
        }

        // (1) أزرار السيرفرات في jet: data-embed-url على نطاق الموقع
        //     نفسه (صفحة /player/ الوسيطة) — الحل الحقيقي عند التشغيل
        for (el in doc.select("[data-embed-url]")) {
            if (out.size >= MAX_SERVERS) break
            val raw = el.attr("data-embed-url").trim()
            if (!raw.startsWith("http")) continue
            // ★ ترميز &amp; في الخاصية (قياس: صُححت جافاسكربتياً في
            //   المتصفح وتبقى خامّة في HTML)
            val e = raw.replace("&amp;", "&")
            val name = el.text().trim()
                .ifBlank { "سيرفر ${out.size + 1}" }
            addRaw(e, name)
        }

        // (2) أزرار مفاتيح السيرفرات الشائعة في قالب Mirai
        for (el in doc.select("[data-embed], [data-watch], [data-link]")) {
            if (out.size >= MAX_SERVERS) break
            val raw = el.attr("data-embed").ifBlank { el.attr("data-watch") }
                .ifBlank { el.attr("data-link") }.trim()
            val name = el.selectFirst("span, p, b")?.text()?.trim().orEmpty()
                .ifBlank { el.text().trim() }
            addRaw(raw, name)
        }

        // (3) إطارات التضمين الخارجية
        for (f in doc.select("iframe[src]")) {
            if (out.size >= MAX_SERVERS) break
            val src = f.attr("abs:src").trim()
            if (src.isBlank()) continue
            if (isOurHost(src)) continue // صفحات الموقع نفسه ليست سيرفرات
            val host = runCatching { URI(src).host?.lowercase() }.getOrNull() ?: ""
            addRaw(src, host.removePrefix("www.").substringBefore("."))
        }

        // (4) وسائط مباشرة في المشغل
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
    // الحل النهائي — الموزّع الموحد (عائلات مضيفي jet كاملة)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val host = runCatching { URI(source.url).host?.lowercase() }.getOrNull() ?: ""

            // ★★★ V1.0.111 — صفحة /player/ الوسيطة على نطاق jet نفسه:
            //   تُجلب (مرجعها صفحة الحلقة) وتُستخرج الوسائط منها — قياس
            //   حي 2026-11-26 لسيرفري «Vidrco» و«mp4upload FHD» في حلقة
            //   demons-crest 2: نوعان من صفحات المشغّل:
            //   أ. Vidrco (رابط /player/{uuid}): صفحة videojs مخصصة فيها
            //      <video src="https://video.vidrco.com/video/{uuid}?token=…&expires=…">
            //      نصاً — بلا iframe إطلاقاً (المسار القديم كان يفشل
            //      «هذا السيرفر بلا مشغّل ظاهر» — سجل sy07suk 5 مرات!).
            //      البث mp4 يعمل 206 حصراً بمرجع jet.animerco.org (بلا
            //      مرجع أو بمرجع vidrco نفسه = 403 — مقيس ثلاث مرات).
            //   ب. المضيفون الآخرون (/player/?pnonce=…): إطار iframe
            //      للمضيف الحقيقي (drive/yourupload/mega/mp4upload/
            //      sibnet/dood/vidmoly/uqload/vk/ok/dailymotion/megamax).
            //      ★ ملاحظة مرجع حاسمة (قياس): mp4upload المباشر
            //      a4.mp4upload.com:183/d/…/video.mp4 يرد 206 بمرجع
            //      https://www.mp4upload.com/ و403 بمرجع jet — لكن فاكّه
            //      المركزي resolveMp4Upload يبني المرجع الصحيح بنفسه،
            //      فالمسار إليه بمرجع jet (لوصول الصفحة) سليم.
            if (isOurHost(source.url) && source.url.contains("/player/")) {
                val page = Http.fetch(source.url, source.note ?: home())
                if (!page.isOk) {
                    throw IllegalStateException("تعذر فتح صفحة مشغّل السيرفر — أعد المحاولة")
                }
                val body = page.body
                val doc = Jsoup.parse(body, source.url)

                // (أ) فيديو مباشر نصاً في الصفحة — عائلة Vidrco (مقيس)
                val videoEl = doc.selectFirst("video[src]")
                val directVideo = videoEl?.attr("abs:src")?.trim()
                    ?.takeIf { it.startsWith("http") }
                if (directVideo != null) {
                    val vHost = runCatching {
                        URI(directVideo).host?.lowercase()
                    }.getOrNull() ?: ""
                    return@withContext when {
                        // ★ Vidrco: توكن قصير الأجل + مرجع jet إلزامي (مقيس
                        //   206/403/403) — رابط الصفحة نفسها هو المرجع الصحيح
                        vHost.contains("vidrco.com") -> ResolvedLink(
                            url = directVideo,
                            headers = mapOf(
                                "User-Agent" to Http.userAgent,
                                "Referer" to home()
                            ),
                            mediaKind = MediaKind.MP4,
                            ttlSeconds = 45 * 60L, // expires المقيس ~2.7 ساعة — نحفظ 45ث للاطمئنان
                            resolvedAtEpochMs = System.currentTimeMillis(),
                            canSeek = true
                        )
                        else -> JwPlayerExtractor.toLink(
                            directVideo,
                            null,
                            mapOf("User-Agent" to Http.userAgent)
                        )
                    }
                }

                // (ب) إطار المضيف الحقيقي داخل الصفحة
                val frame = doc.selectFirst("iframe[src]")
                    ?: throw IllegalStateException("هذا السيرفر بلا مشغّل ظاهر — جرّب سيرفراً آخر")
                val inner = frame.attr("abs:src").trim()
                if (!inner.startsWith("http")) {
                    throw IllegalStateException("رابط مشغّل تالف — جرّب سيرفراً آخر")
                }
                val innerHost = runCatching { URI(inner).host?.lowercase() }.getOrNull() ?: ""
                // ★ GDrive — الفاكّ المدمج (قياس: 206 مباشرة)
                if (innerHost.contains("drive.google.com")) {
                    val fileId = Regex("""/file/d/([A-Za-z0-9_-]{10,})""")
                        .find(inner)?.groupValues?.get(1)
                        ?: Regex("""[?&]id=([A-Za-z0-9_-]{10,})""")
                            .find(inner)?.groupValues?.get(1)
                        ?: throw IllegalStateException("رابط Google Drive تالف — جرّب سيرفراً آخر")
                    val r = GDriveResolver.resolve(fileId)
                    return@withContext ResolvedLink(
                        url = r.directUrl,
                        headers = mapOf("User-Agent" to Http.userAgent),
                        mediaKind = MediaKind.MP4,
                        ttlSeconds = 3600L,
                        resolvedAtEpochMs = System.currentTimeMillis(),
                        canSeek = true
                    )
                }
                // ★ باقي المضيفين — عبر فاكّ التضمين المركزي:
                //   mp4upload/dood/vidmoly/uqload يبنون مراجعهم الصحيحة
                //   داخل فاكّاتهم (مقيس) — نمرر مرجع المضيف نفسه لصفحة
                //   embed (لوصولها) والفاكّ يضبط مرجع الوسائط النهائي
                val kind = EmbedResolver.kindOf(inner)
                val innerSource = source.copy(
                    url = inner,
                    kind = kind,
                    label = source.label
                )
                val solved = EmbedResolver.resolve(innerSource, inner)
                // ★★★ V1.0.111 — روابط uqload/vidmoly/dood قصيرة العمر:
                //   السجل يظهر البث يبدأ ثم ينقطع — توكناتها تحمل
                //   e=14400/43200 (4-12 ساعة) لكن تنتهي جلسة المشغل
                //   قبلها؛ نحفظها 45 دقيقة فقط (إعادة الحل رخيصة ثانيتين
                //   — تخزين أطول = تشغيل رابط ميت بعد انقطاع قصير)
                val shortLived = runCatching { URI(solved.url).host ?: "" }
                    .getOrDefault("").contains("uqload") ||
                    solved.url.contains("vmpx.online") ||
                    solved.url.contains("cloudatacdn")
                val solvedTtl = solved.ttlSeconds ?: 0L
                return@withContext if (shortLived && solvedTtl > 45 * 60L) {
                    solved.copy(ttlSeconds = 45 * 60L)
                } else solved
            }

            // رابط مضيف مباشر (سيرفر جُمع من إطار صفحة الحلقة مباشرة)
            if (host.contains("drive.google.com")) {
                val fileId = Regex("""/file/d/([A-Za-z0-9_-]{10,})""")
                    .find(source.url)?.groupValues?.get(1)
                    ?: Regex("""[?&]id=([A-Za-z0-9_-]{10,})""")
                        .find(source.url)?.groupValues?.get(1)
                    ?: throw IllegalStateException("رابط Google Drive تالف — جرّب سيرفراً آخر")
                val r = GDriveResolver.resolve(fileId)
                return@withContext ResolvedLink(
                    url = r.directUrl,
                    headers = mapOf("User-Agent" to Http.userAgent),
                    mediaKind = MediaKind.MP4,
                    ttlSeconds = 3600L,
                    resolvedAtEpochMs = System.currentTimeMillis(),
                    canSeek = true
                )
            }

            // العائلات الأخرى (mp4upload/sibnet/yourupload/mega…) —
            // الفاكّ المركزي يعرفها كلها بمرجع صفحة الحلقة الأصلية
            EmbedResolver.resolve(source, source.note ?: home())
        }
}
