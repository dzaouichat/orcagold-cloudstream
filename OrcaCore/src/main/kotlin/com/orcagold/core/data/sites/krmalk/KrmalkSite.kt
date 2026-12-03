package com.orcagold.core.data.sites.krmalk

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
 * ★★★ V1.0.7 — كرمالك — https://krmalk.space حصراً
 *   (طلب المستخدم الحرفي: «ضف هذا المصدر كما هو ولا تغير الموقع
 *   لموقع اخر ولا تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://krmalk.space وحدها (قياس مباشر 2026-11-12:
 *     كل الصفحات 200 بلا تحدي ولا كوكيز — CMS باسم PHP Melody
 *     بقالب مخصص «kr-» — الرئيسية تحوّل 301 إلى /kr21 والصفحات
 *     كلها تعمل مباشرة).
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من أزرار
 *     صفحة المشاهدة view.php?vid= في الموقع نفسه (#WatchServers
 *     button[data-embed]) — سيرفرات قياس الموقع: سيرفر 1
 *     s1.hdup400.com · سيرفر 2 ss.hd-vk.com (كلاهما عائلة مشغل
 *     jwplayer بحزمة packer — مسار الموزّع الموحد) · سيرفر 3
 *     ok.ru/videoembed (مسار WebView الأصلي) · سيرفر 4
 *     rty1.film77.xyz (packer كذلك بمرجع صفحة المشاهدة). لا يُقبل
 *     رابط من أي موقع آخر ولا يُضاف سيرفر من عندنا أبداً.
 *
 * البنية (قياس حي 2026-11-12):
 *  - المسلسلات:  /series01 (نظيف لِـ all-series.php) — 50 بطاقة/صفحة
 *    بترقيم ?page=2..44 · بأنواع series01?type=egyptian|gulf|
 *    indian|moroccan|shami|turkish|tv · بطاقة: article.kr-series-tile
 *    > a[href=series-profile.php?id=N] + h3 + img
 *  - الأفلام:    /movies01 (نظيف لِـ movies.php) — بطاقة:
 *    article.kr-vcard > a.kr-vcard-media[href=watch.php?vid=hash]
 *    + h3 + img (عبر وكيل catalog-thumb.php?src=…&w=)
 *  - الحلقات:    /episodes.php — بطاقة: div.video-card >
 *    a.video-link[href=watch.php?vid=hash] + div.video-title a +
 *    img.thumbnail-image + span.episode-duration · بترقيم ?page=
 *    (عميق جداً 1433+) وفلتر يوم ?d=today|yesterday|month
 *  - البحث:      search.php?keywords={urlencoded} — نفس بطاقات
 *    الحلقات (قياس: نتائج البحث بنفس نمط video-card)
 *  - المسلسل:    series-profile.php?id=N — المواسم &season=S
 *    (nav.kr-season-tabs a.kr-button) · الحلقات div.kr-episodes >
 *    article.kr-episode > a[href=watch.php?vid=hash] + h4 (العنوان
 *    «… الحلقة N …») + img[alt]
 *  - المشاهدة:   watch.php?vid={hash} صفحة وصف (بها JSON-LD
 *    embedUrl ثانٍ) · view.php?vid={hash} صفحة المشغل الحقيقية
 *    بأزرار السيرفرات · embed.php?vid= اختصار السيرفر الأول
 */
object KrmalkSite : SiteModule {

    override val id = "krmalk"
    override val title = "17 · كرم الك"
    override val tagline = "كرمالك — مسلسلات وأفلام وكرتون مدبلج"
    override val accentColor = 0xFF7B1FA2

    override val category = SiteCategory.GENERAL

    override val browseTabs = listOf(
        BrowseTab("eps", "أحدث الحلقات"),
        BrowseTab("series", "كل المسلسلات"),
        BrowseTab("turkish", "مسلسلات تركية"),
        BrowseTab("egyptian", "مسلسلات مصرية"),
        BrowseTab("movies", "أفلام")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://krmalk.space"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_SERVERS = 12
    private const val MAX_CARDS = 60
    private const val MAX_SEASON_TABS = 8

    /** مضيف الأصل فقط — أي نطاق آخر يُرفض صراحة (أمر المستخدم)
     *  ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: الجلب كان ينجح
     *    (200 · 123KB لكن «0 بطاقة» في كل الأقسام) لأن الموقع صار يوجه
     *    krmalk.life ← kirmalk.com (قالب 2025 الجديد بجلسة نقل ثابتة)
     *    فصارت بطاقاته تحمل نطاق kirmalk.com — بينما isOurHost كان
     *    يقبل krmalk.space الأصلي فقط فيُرفض كل بطاقة صامتاً. الآن:
     *    نطاق القواعد الحي + كل مرايا كرمالك المعروفة (المتحركات
     *    كrmalk.life/kirmalk.com ومتحركات tld) — ما زال عزلاً صارماً
     *    ضد أي نطاق أجنبي */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        // النطاق الحي كما حُل من القواعد (نلقطه من العاصمة المبنية)
        val live = runCatching { URI(base()).host?.lowercase() }.getOrNull()
            ?.removePrefix("www.") ?: "krmalk.life"
        val h = host.removePrefix("www.")
        val roots = setOf("krmalk", "kirmalk")
        h == live || h == "kirmalk.com" || h.endsWith(".kirmalk.com") ||
            h == "krmalk.life" || h.endsWith(".krmalk.life") ||
            h == "krmalk.space" || h.endsWith(".krmalk.space") ||
            roots.any { h == it || h.endsWith(".$it.com") || h.endsWith(".$it.life") || h.endsWith(".$it.space") }
    }.getOrDefault(false)

    // ═══════════════════════════════════════════════════════════
    // الجلب — مباشر (الموقع بلا تحدي قياساً) مع احتياط المتصفح الخفي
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

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val path = when (tabId) {
                "eps" -> "/episodes.php?page=$page"
                "series" -> "/series01?page=$page"
                "turkish" -> "/series01?type=turkish&page=$page"
                "egyptian" -> "/series01?type=egyptian&page=$page"
                "movies" -> "/movies01?page=$page"
                else -> return@withContext emptyList()
            }
            val html = fetchPage(base() + path) ?: return@withContext emptyList()
            val cards = parseCards(html).take(MAX_CARDS)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(base() + path)}" else null)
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
            Diag.i(Diag.Cat.PARSE, id, "بحث كرمالك «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    /**
     * بطاقات القوائم الثلاث أنواعها: مسلسل (kr-series-tile) · فيلم
     * (kr-vcard) · حلقة (video-card) — وتُجمّع بطاقات الحلقات في
     * بطاقة عمل واحد (نفس درس إيجي ديد لايف)
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()

        fun add(href: String, title: String, poster: String?, forced: ItemType?) {
            val h = href.substringBefore("#").trim()
            if (!h.startsWith("http") || !isOurHost(h)) return
            if (out.containsKey(h) || title.isBlank()) return
            val type = forced ?: typeOf(h, title)
            out[h] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = poster,
                type = type
            )
        }

        // مسلسلات: article.kr-series-tile
        for (art in doc.select("article.kr-series-tile")) {
            val a = art.selectFirst("a[href]") ?: continue
            val img = art.selectFirst("img")
            val title = art.selectFirst("h3")?.text()?.trim().orEmpty()
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
            add(a.attr("abs:href"), title, posterOf(img), ItemType.SERIES)
        }
        // أفلام: article.kr-vcard
        for (art in doc.select("article.kr-vcard")) {
            val a = art.selectFirst("a[href]") ?: continue
            val img = art.selectFirst("img")
            val title = art.selectFirst("h3")?.text()?.trim().orEmpty()
                .ifBlank { a.attr("title").trim() }
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
            add(a.attr("abs:href"), title, posterOf(img), ItemType.MOVIE)
        }
        // حلقات: div.video-card
        val episodeCards = ArrayList<CatalogItem>()
        for (card in doc.select("div.video-card")) {
            val a = card.selectFirst("a.video-link[href]") ?: continue
            val img = card.selectFirst("img")
            val title = card.selectFirst("div.video-title a")?.text()?.trim().orEmpty()
                .ifBlank { a.attr("title").trim() }
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank()) continue
            val h = a.attr("abs:href").substringBefore("#").trim()
            if (!h.startsWith("http") || !isOurHost(h) || !h.contains("watch.php")) continue
            if (episodeCards.any { it.url == h }) continue
            episodeCards += CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = h,
                posterUrl = posterOf(img),
                type = ItemType.EPISODE
            )
        }
        // تجميع بطاقات الحلقات في بطاقة عمل واحد
        val others = out.values.toList()
        return others + groupEpisodeCards(episodeCards)
    }

    /** تجميع حلقات اليوميات في بطاقة (عمل) واحدة تفتح أحدث حلقة */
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

    private fun typeOf(url: String, title: String): ItemType = when {
        url.contains("series-profile") -> ItemType.SERIES
        url.contains("watch.php") ->
            if (title.contains("حلقة") || title.contains("الحلقة")) ItemType.EPISODE
            else ItemType.MOVIE
        else -> ItemType.MOVIE
    }

    /** البوستر: data-src كسول أو src (وكيل catalog-thumb مقبول) */
    private fun posterOf(img: Element?): String? {
        img ?: return null
        return img.attr("abs:data-src").takeIf { it.startsWith("http") }
            ?: img.attr("abs:src").takeIf {
                it.startsWith("http") && !it.contains("blank") &&
                    !it.startsWith("data:")
            }
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:كرمالك|krmalk)[^|–-]*\s*$"""), "")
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
            //   العمل كلياً — صفحة watch.php بلا vid ترد 404 ولا سيرفرات
            //   إطلاقاً (قياس مختبري: «حبك نار» وكل الأفلام والحلقات).
            //   يُقتطع الجزء «#» فقط — الاستعلام كله لازم (vid أو id).
            val pageUrl = item.url.substringBefore("#")
            if (item.type == ItemType.SERIES && pageUrl.contains("series-profile")) {
                detailSeries(item, pageUrl)
            } else {
                detailWatch(item, pageUrl)
            }
        }

    /**
     * تفاصيل المسلسل: صفحة series-profile — عنوان ومواسم وحلقات.
     * تبويبات المواسم تُجلب كلها (صفحة لكل موسم — سقف 8) وتُدمج
     * حلقاتها بأرقام مواسمها.
     */
    private suspend fun detailSeries(item: CatalogItem, pageUrl: String): DetailInfo {
        val html = fetchPage(pageUrl)
            ?: return DetailInfo(item = item, sourcesNote = FETCH_FAIL_NOTE)
        val doc = Jsoup.parse(html, pageUrl)

        val title = doc.selectFirst("h1#series-title")?.text()?.trim()
            ?.takeIf { it.length > 1 } ?: item.title
        val poster = doc.selectFirst("img.kr-hero-poster")?.attr("abs:src")
            ?.takeIf { it.startsWith("http") } ?: item.posterUrl
        // ★★★ V1.0.99 — القصة من div.story (قياس حي 2026-11-25:
        //   series-profile.php?id=2864 «ينجح سارقان غير متمرسين…» داخل
        //   <div class="story"> بينما .kr-story لم تعد موجودة في القالب
        //   الجديد — نحاول الجديدة ثم القديمة ثم og:description)
        val plot = doc.selectFirst("div.story")?.text()?.trim()
            ?.takeIf { it.length > 15 }
            ?: doc.selectFirst(".kr-story")?.text()?.trim()
                ?.takeIf { it.length > 15 }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.trim()?.takeIf { it.length > 15 }

        val eps = LinkedHashMap<String, EpisodeRef>()

        fun collectFrom(body: Document, season: Int?) {
            for (ep in body.select("div.kr-episodes article.kr-episode")) {
                val a = ep.selectFirst("a[href]") ?: continue
                val href = a.attr("abs:href").substringBefore("#").trim()
                if (!href.startsWith("http") || !isOurHost(href)) continue
                if (!href.contains("watch.php")) continue
                if (eps.containsKey(href)) continue
                val t = ep.selectFirst("h4")?.text()?.trim().orEmpty()
                    .ifBlank { ep.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                val num = Regex("""(?:الحلقة|حلقه)\s*([0-9٠-٩]+)""").find(t)
                    ?.groupValues?.get(1)?.let { digitsOf(it) }
                    ?: (eps.size + 1)
                eps[href] = EpisodeRef(
                    number = num,
                    label = "الحلقة $num",
                    url = href,
                    season = season
                )
            }
        }

        collectFrom(doc, 1)
        // تبويبات المواسم: صفحة لكل موسم (سقف حماية)
        val seasonHrefs = doc.select("nav.kr-season-tabs a.kr-button[href]").mapNotNull {
            it.attr("abs:href").substringBefore("#").trim()
                .takeIf { h -> h.startsWith("http") && isOurHost(h) && h.contains("season=") }
        }.distinct().take(MAX_SEASON_TABS)
        for (sUrl in seasonHrefs) {
            if (seasonHrefs.size <= 1) break
            val sHtml = fetchPage(sUrl) ?: continue
            collectFrom(Jsoup.parse(sHtml, sUrl), seasonOfTabs(sUrl))
        }

        return DetailInfo(
            item = item.copy(title = cleanTitle(title)),
            plot = plot,
            posterUrl = poster,
            episodes = eps.values.sortedWith(compareBy({ it.season ?: 0 }, { it.number })),
            sources = emptyList(),
            isSeries = true,
            sourcesNote = "اختر حلقة من فهرس الحلقات لعرض سيرفراتها"
        )
    }

    /** رقم الموسم من معامل season= في الرابط أو التسلسل الافتراضي */
    private fun seasonOfTabs(url: String): Int? =
        Regex("""[?&]season=(\d+)""").find(url)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * تفاصيل الحلقة/الفيلم: السيرفرات من صفحة المشغل view.php?vid=
     * (أزرار #WatchServers حصراً — أمر المستخدم: سيرفرات الموقع نفسه
     * فقط) مع احتياطي JSON-LD من صفحة الوصف watch.php نفسها.
     */
    private suspend fun detailWatch(item: CatalogItem, pageUrl: String): DetailInfo {
        val vid = Regex("""vid=([a-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(pageUrl)?.groupValues?.get(1)
        val viewUrl = if (vid != null) base() + "/view.php?vid=$vid" else pageUrl

        var servers: List<VideoSource> = emptyList()
        var title = item.title
        var poster = item.posterUrl
        var plot: String? = null

        val viewHtml = fetchPage(viewUrl)
        if (viewHtml != null) {
            val vdoc = Jsoup.parse(viewHtml, viewUrl)
            servers = collectServers(vdoc, viewUrl)
            title = vdoc.selectFirst("h1.modern-video-title")?.text()?.trim()
                ?.takeIf { it.length > 1 } ?: title
            poster = vdoc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") } ?: poster
        }

        // احتياط: JSON-LD itemprop/embedUrl من صفحة الوصف
        if (servers.isEmpty()) {
            val watchHtml = fetchPage(pageUrl)
            if (watchHtml != null) {
                val wdoc = Jsoup.parse(watchHtml, pageUrl)
                plot = wdoc.selectFirst("meta[name=description]")?.attr("content")
                    ?.takeIf { it.length > 15 }
                servers = serversFromLd(wdoc, pageUrl)
            }
        }

        if (servers.isEmpty()) {
            return DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                sourcesNote = NO_SERVERS_NOTE
            )
        }
        return DetailInfo(
            item = item.copy(title = cleanTitle(title)),
            plot = plot,
            posterUrl = poster,
            sources = servers,
            isSeries = false
        )
    }

    /**
     * سيرفرات view.php: #WatchServers button[data-embed] حصراً —
     * أسماؤها من span داخل الزر («سيرفر 1»…) والمضيف من
     * data-server-host. عزل صارم: لا يُضاف سيرفر من خارج هذه الأزرار.
     */
    private fun collectServers(doc: Document, viewUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (btn in doc.select("#WatchServers button[data-embed]")) {
            if (out.size >= MAX_SERVERS) break
            val embed = btn.attr("data-embed").trim()
            if (embed.isBlank() || !embed.startsWith("http")) continue
            if (!seen.add(embed)) continue
            val name = btn.selectFirst("span")?.text()?.trim().orEmpty()
                .ifBlank {
                    val host = btn.attr("data-server-host").trim()
                    if (host.isNotBlank()) "سيرفر $host" else ""
                }
                .ifBlank { "سيرفر ${out.size + 1}" }
            out += VideoSource(
                id = "$id:s${out.size}",
                label = name.take(26),
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = viewUrl
            )
        }
        return out
    }

    /** احتياطي JSON-LD: embedUrl في watch.php (قياس: سيرفر ثانٍ مكشوف) */
    private fun serversFromLd(doc: Document, watchUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (m in doc.select("link[itemprop=embedUrl][href]")) {
            val e = m.attr("abs:href").trim()
            if (e.isBlank() || !e.startsWith("http") || !seen.add(e)) continue
            out += VideoSource(
                id = "$id:ld${out.size}",
                label = "سيرفر ${out.size + 1}",
                url = e,
                kind = EmbedResolver.kindOf(e),
                note = watchUrl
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
