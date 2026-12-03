package com.orcagold.core.data.sites.animerco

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
 * ★★★ V1.0.7 — أنمي ركو (إيفا) — https://eva.animerco.org/ حصراً
 *   (طلب المستخدم الحرفي: «ضف هذا المصدر كما هو ولا تغير الموقع
 *   لموقع اخر ولا تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://eva.animerco.org وحدها (الجذر animerco.org
 *     يحوّل إليها) — ووردبريس بقالب MiraiThemes (قياس 2026-11-12:
 *     مكتبة أنمي كاملة — أنميات ومواسم وحلقات وأفلام — خلف تحدي
 *     Cloudflare صارم (403 «لحظة…» لكل جلب مباشر) — العبور ببوابة
 *     كلاودفلير المشتركة (تسخين المتصفح الخفي مرة واحدة ثم جلب
 *     مباشر دائم — نفس درس بلكوم وويت أنمي).
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من صفحة
 *     الحلقة نفسها (أزرار السيرفرات/إطاراتها كما يقدمها الموقع —
 *     صفحات الحلقة تقدم روابط مشاهدة متعددة الجودات 720p/1080p/
 *     4K وتحميلاً) — لا يُقبل رابط من أي موقع آخر ولا يُضاف
 *     سيرفر من عندنا.
 *
 * البنية (قياس 2026-11-12 من فهرسة محركات البحث الحية للقالب):
 *  - الأنميات:   /animes بترقيم /page/{N} (فرز: الأكثر شعبية/
 *    الأقدم أولاً/الأكثر تقييماً + بحث متقدم)
 *  - المواسم:    /seasons بترقيم /page/{N} — صفحة الموسم
 *    /seasons/{slug} تعرض قائمة حلقاته («الحلقة 1 · الحلقة 2…»)
 *  - الحلقات:    /episodes بترقيم /page/{N} — صفحة الحلقة
 *    /episodes/{anime-slug}-الحلقة-{N} (روابطها تحمل اسم الأنمي
 *    ورقم الحلقة — قياس: black-clover-الحلقة-25)
 *  - الأفلام:    /movies بترقيم /page/{N}
 *  - البحث:      /?s={q} بترقيم &paged={N} (ووردبريس القياسي)
 */
object EvaAnimercoSite : SiteModule {

    override val id = "eva"
    override val title = "50 · إيفا أنيمرکو"
    override val tagline = "أنمي ركو — أنمي مترجم بجودات متعددة"
    override val accentColor = 0xFFD81B60

    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("eps", "أحدث الحلقات"),
        BrowseTab("animes", "قائمة الأنميات"),
        BrowseTab("seasons", "قائمة المواسم"),
        BrowseTab("movies", "أفلام الأنمي")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://eva.animerco.org"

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

    /** فحص ظهور البطاقات داخل الصفحة (انتظار JS في المتصفح الخفي) */
    private const val CARDS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'article a[href], .card a[href], a[href]').length>0" +
            "}catch(e){return false}})()"

    /** فحص ظهور أزرار السيرفرات في صفحة المشاهدة */
    private const val SERVERS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'iframe[src], [data-embed], [data-watch], video, source, .server a').length>0" +
            "}catch(e){return false}})()"

    private suspend fun fetchPage(url: String, waitForJs: String? = null): String =
        CloudflareGate.fetchPage(
            domain = "eva.animerco.org",
            siteId = id,
            entryUrl = home(),
            url = url,
            minBody = 6_000,
            waitForJs = waitForJs
        )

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
                else -> return@withContext emptyList()
            }
            val url = base() + path + if (page > 1) "/page/$page" else ""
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

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val enc = URLEncoder.encode(q, "UTF-8")
            val url = home() + "?s=$enc" + if (page > 1) "&paged=$page" else ""
            val html = fetchPage(url, CARDS_PROBE)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html)
            Diag.i(Diag.Cat.PARSE, id, "بحث أنمي ركو «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

        /** ★ V1.0.27 صيانة: روابط التنقل والحسابات والصفحات الفرعية ليست
         *  أعمالاً — تُرفض من المنبع (قياس سجل shhkj2e: «تسجيل الدخول»
         *  و«إنشاء حساب» و«قائمة الحلقات» ظهرت كبطاقات في الصفحة الرئيسية) */

    private val NAV_PATHS = listOf(
        "/my-account", "/login", "/register", "/signup", "/signin",
        "/dmca", "/contact", "/about", "/privacy", "/terms", "/disclaimer",
        "/feed", "/rss", "/wp-", "/author/", "/category/", "/tag/",
        "/page/", "/sitemap", "/search", "/announcements", "/requests",
        "/report", "/faq", "/help"
    )

    /** عناوين قوائم/تنقّل لا تُعد أعمالاً (نصوص القالب العامة) */
    private val NAV_TITLES = listOf(
        "تسجيل الدخول", "إنشاء حساب", "الرئيسية", "الرئيسة", "الصفحة الرئيسية",
        "قائمة الأنميات", "قائمة الانميات", "قائمة المواسم", "قائمة الحلقات",
        "قائمة الأفلام", "أحدث الحلقات", "أفلام الأنمي", "اتصل بنا", "من نحن",
        "سياسة الخصوصية", "شروط الاستخدام", "إخلاء المسؤولية", "dmca",
        "logout", "login", "register", "account", "home", "search",
        "watch online", "مشاهدة الآن", "شاهد الآن", "المزيد", "المتابعة",
        "اشترك", "الأقسام", "التصنيفات", "مرحبا"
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

    /**
     * فاكّ بطاقات MiraiThemes متعدد الطبقات: بطاقات الأرشيف الشائعة
     * ثم عناوين h2/h3 ثم مرساة روابط الأنمي/الموسم/الحلقة/الفيلم —
     * بطاقات الحلقات تُجمّع في بطاقة (أنمي) واحد (درس إيجي ديد لايف)
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()
        val episodeCards = ArrayList<CatalogItem>()

        fun posterNear(a: org.jsoup.nodes.Element?): String? {
            a ?: return null
            // ★ V1.0.27 صيانة: أقرب حاوية بطاقة فعلية — لا div الخارجي
            //   الضخم (كان يسحب أول صورة في الصفحة/صورة الهيدر)
            val card = a.closest("article, .card, figure, li, .anime-card, .item")
            val img = card?.selectFirst("img")
                ?: a.selectFirst("img")
                ?: a.parent()?.selectFirst("img")
                ?: a.nextElementSibling()?.selectFirst("img")
                ?: a.previousElementSibling()?.selectFirst("img")
            img ?: return null
            return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:data-original").takeIf { it.startsWith("http") }
                ?: img.attr("abs:data-lazy-src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:src").takeIf {
                    it.startsWith("http") && !it.startsWith("data:")
                }
        }

        fun add(href: String, title: String) {
            val h = href.substringBefore("#").trim()
            if (!h.startsWith("http") || !isOurHost(h)) return
            if (h == home().trimEnd('/') || h == base()) return
            if (h == base() + "/animes" || h == base() + "/seasons" ||
                h == base() + "/episodes" || h == base() + "/movies"
            ) return
            if (isNavUrl(h)) return
            if (isNavTitle(title)) return
            if (out.containsKey(h) || title.isBlank()) return
            val type = when {
                h.contains("/episodes/") -> ItemType.EPISODE
                h.contains("/movies/") -> ItemType.MOVIE
                else -> ItemType.SERIES // /anime/ أو /seasons/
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
        // ★ V1.0.27 صيانة: البطاقة الحقيقية تحمل صورة بوستر — li/div
        //   القوائم (تسجيل الدخول، DMCA…) بلا صور تُرفض، وبذلك تظهر
        //   البوسترات في البطاقات كلها (قياس سجل shhkj2e)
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
                if (isNavTitle(title)) continue // ★ V1.0.27: عناوين القوائل تُرفض
                add(a.attr("abs:href"), title)
            }
        }
        // (3) مرساة: أي رابط أنمي/موسم/حلقة/فيلم بعنوان نصي
        if (out.size + episodeCards.size < 4) {
            for (a in doc.select("a[href]")) {
                val href = a.attr("abs:href")
                if (!href.contains("/episodes/") && !href.contains("/seasons/") &&
                    !href.contains("/anime") && !href.contains("/movies/")
                ) continue
                val title = a.text().trim()
                if (title.length < 3) continue
                if (isNavTitle(title) || isNavUrl(href)) continue // ★ V1.0.27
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
        .replace(Regex("""\s*[|–-]\s*(?:انمي ركو|أنمي ركو|AnimerCo|animerco)[^|–-]*\s*$"""), "")
        .replace(Regex("""\s+(اون|أون)\s+لاين$"""), "")
        .replace(Regex("""\s+(مترجمة?|مدبلجة?)\s*$"""), "")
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
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.length > 20 }

            // فهرس الحلقات: روابط الحلقات داخل الصفحة (صفحة الموسم
            // تضم قائمة حلقاته كاملة — وصفحة الحلقة تضمها أيضاً)
            val eps = episodeIndex(doc)
            // السيرفرات: من صفحة الحلقة نفسها حصراً (عزل صارم)
            val servers = collectServers(doc, pageUrl)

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
     * للقائمة صفحة الحلقة نفسها بفاكّ متعدد الطبقات:
     * (1) أزرار data-embed/data-watch/data-src (مفاتيح السيرفرات
     *     في قالب Mirai: أزرار تبديل السيرفرات)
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
            // ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: صفحة حلقة
            //   «Dreamland» حصدت إطار إعلان a-ads.com كسيرفر «acceptable» —
            //   حزمة packer زائفة تحرق 30ث لكل محاولة. نفس فحص الإعلانات
            //   المركزي (JwPlayerExtractor.isAdLink) يُطبَّق هنا عند الحصاد
            //   فلا تصل إطارات شبكات الإعلانات لقائمة السيرفرات أصلاً
            if (JwPlayerExtractor.isAdLink(e)) return
            // ★ V1.0.26 صيانة: صور البوستارات (wp-content/uploads/*.jpg —
            //   قياس سجل sh327yy: 16 «سيرفراً» في صفحة موسم إيفا كلها jpg
            //   بلاحقة packer زائفة تحترق 30ث لكل منها) ليست وسائط تشغيل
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
