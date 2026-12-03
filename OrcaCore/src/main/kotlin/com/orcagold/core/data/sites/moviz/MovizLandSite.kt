package com.orcagold.core.data.sites.moviz

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder

/**
 * ★★ v52 — المصدر 21 (بعد إعادة ترقيم v54): موفيزلاند —
 * www.moviz.land (ووردبريس بقالب MovizLand حسب الطلب — قياس حي
 * كامل 2026-10-28 بلا أي حماية):
 *
 *  - بنية القوائم: مقالات article.movie-slide تحمل البيانات كاملة
 *    في سماتها: data-title (العنوان) + data-url (رابط صفحة العمل) +
 *    data-image (البوستر) — كل قسم سلايدر واحد ضخم (قياس: /movies/
 *    476 مقالة و/series/ 419 و/kids/ 60 — بلا ترقيم: الأرشيف كله
 *    يُقدَّم دفعة واحدة فالصفحة الأولى تكفي)
 *  - طبيعة المحتوى: كل مقالة حلقة/فيلم مستقل («مشاهدة فيلم X» /
 *    «مشاهدة مسلسل Gomorrah الموسم الاول الحلقة 1») — بلا صفحات
 *    سلسلة تجمع الحلقات
 *  - ★★ v54 — تجميع الحلقات في بوستر واحد جامع لكل عمل (طلب
 *    المستخدم حرفياً: «اجمع الحلقات في مواسم تعرض بوستر واحد وعند
 *    الدخول له يعرض الموسم اذا فيه اكثر من موسم ويعرض الحلقات
 *    مرتبة»): بطاقات الحلقات (مسلسل/برنامج بحلقة) تُجمَّع بمفتاح
 *    اسم العمل النظيف في بطاقة واحدة — وعند فتحها تُجلب أقسام
 *    المسلسلات والأطفال (كاش 10 دقائق) وتُرشَّح حلقات العمل نفسه
 *    بأرقام مواسمها وحلقاتها من العنوان — فتظهر بشبكة المواسم
 *    المضمّنة في شاشة التفاصيل: منتقي مواسم + حلقات مرتبة تصاعدياً
 *    (نفس نمط فايف تي في المعتاد) — والأفلام تبقى بطاقات مستقلة.
 *  - الأقسام المُقاسة: /movies/ (أفلام) · /series/ (حلقات مسلسلات
 *    وبرامج) · /kids/ (أطفال)
 *  - البحث: /?s={q} — بطاقات article.search-card > a[href] +
 *    img[src][alt] (قياس «deadpool»: 5 نتائج)
 *  - صفحة العمل: {url} — بلا سيرفرات؛ زر المشاهدة → {url}/watch/
 *  - صفحة المشاهدة: {url}/watch/ — button.server-card[data-src=
 *    "رابط المشغل"][data-quality] + aria-label باسم السيرفر
 *    (قياس: سيرفر واحد لكل عمل — «سيرفر موفيز لاند» على مشغل
 *    MyVid الخاص بهم: upbom.cam/watch-{hash}.html)
 *  - مشغل upbom.cam: صفحة مشغل مستقلة (جذرها صفحة «MyVid») بلا
 *    packer ولا مصادر مكشوفة — تُصنّف WEBVIEW فيلتقط المتصفح الخفي
 *    رابط الوسائط من حركة الشبكة (جذر upbom متاح من الشبكات
 *    المنزلية وإن حجب بعض مراكز البيانات — قياس)
 */
object MovizLandSite : SiteModule {

    override val id = "movizland"
    // ★ v54 — 21 بعد حذف سيما ناو بطلب المستخدم وإعادة الترقيم
    override val title = "20 · مويزلاند"
    // ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم
    override val tagline = "أفلام ومسلسلات وأطفال"
    override val accentColor = 0xFF00E5A0

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("kids", "أطفال")
    )

    /** مسارات الأقسام (أرشيف دفعة واحدة — بلا ترقيم قياساً) */
    private val tabPaths = mapOf(
        "movies" to "/movies/",
        "series" to "/series/",
        "kids" to "/kids/"
    )

    private const val DOMAIN = "www.moviz.land"
    private fun base() = "https://$DOMAIN"
    private fun home() = base() + "/"

    /** أقصى عدد بطاقات لكل قسم (السلايدر يقدم المئات) */
    private const val CARDS_CAP = 120

    /** أقصى حلقات لبطاقة مجموعة الواحدة */
    private const val MAX_GROUP_EPS = 400

    /** وسم بطاقة المجموعة في الرابط */
    private const val GROUP_MARK = "#movizgroup="

    // ═══════════════════════════════════════════════════════════
    // كاش أقسام الأرشيف (تجميع الحلقات يستعمل القسمين معاً)
    // ═══════════════════════════════════════════════════════════

    private class ArchiveCache {
        var at: Long = 0L
        var items: List<CatalogItem> = emptyList()
    }

    private val archiveCache = HashMap<String, ArchiveCache>()
    private val archiveTtlMs = 10L * 60_000L

    private suspend fun archive(path: String): List<CatalogItem> {
        val cached = synchronized(archiveCache) {
            archiveCache[path]?.takeIf {
                System.currentTimeMillis() - it.at < archiveTtlMs
            }?.items
        }
        if (cached != null) return cached
        val fresh = parseSlides(fetchPage(base() + path))
        synchronized(archiveCache) {
            val c = archiveCache.getOrPut(path) { ArchiveCache() }
            c.at = System.currentTimeMillis()
            c.items = fresh
        }
        return fresh
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            if (page < 1) return@withContext emptyList()
            // ★ v54 — ترقيم محلي على الأرشيف المُخزَّن (دفعة واحدة من
            //   الموقع لكن الشبكة تعرضها صفحات — «كل الأعمال» لا 120 فقط)
            val raw = archive(path)
            val items = if (tabId == "movies") raw else groupCards(raw)
            items.drop((page - 1) * CARDS_CAP).take(CARDS_CAP)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val url = base() + "/?s=" + URLEncoder.encode(query.trim(), "UTF-8")
            groupCards(parseSearchCards(fetchPage(url)))
        }

    private suspend fun fetchPage(url: String): String =
        runCatching {
            val r = Http.fetch(url, referer = home())
            if (r.isOk) r.body else ""
        }.getOrDefault("")

    /** مقالات article.movie-slide — البيانات في السمات (قياس) */
    private fun parseSlides(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (art in doc.select("article.movie-slide")) {
            val url = art.attr("data-url").trim()
            if (!url.startsWith("http") || !url.contains("moviz.land")) continue
            if (out.containsKey(url)) continue
            val title = art.attr("data-title").trim()
                .ifBlank { art.selectFirst(".movie-slide-title")?.text()?.trim().orEmpty() }
            if (title.isBlank()) continue
            val poster = art.attr("data-image").trim().takeIf { it.startsWith("http") }
                ?: art.selectFirst("img")?.attr("abs:src")?.takeIf { it.startsWith("http") }
            out[url] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = url,
                posterUrl = poster,
                type = typeOf(title)
            )
        }
        return out.values.toList()
    }

    /** بطاقات البحث article.search-card (قياس) */
    private fun parseSearchCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        // أولاً: بطاقات movie-slide إن وجدت (توحيد المسارين)
        parseSlides(html).forEach { out[it.url] = it }
        for (card in doc.select("article.search-card")) {
            val a = card.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim().substringBefore("#").trimEnd('/')
            if (!href.startsWith("http") || !href.contains("moviz.land")) continue
            if (out.containsKey(href)) continue
            val img = card.selectFirst("img")
            val title = card.selectFirst(".search-card-title, h2, h3")?.text()?.trim()
                ?.ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: a.attr("aria-label").trim().ifBlank { null }
                ?: continue
            out[href] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = img?.attr("abs:src")?.takeIf { it.startsWith("http") }
                    ?: img?.attr("abs:data-src")?.takeIf { it.startsWith("http") },
                type = typeOf(title)
            )
        }
        return out.values.toList()
    }

    /** تنظيف بادئة «مشاهدة» من العناوين (كل عناوين الموقع تبدأ بها) */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("^\\s*مشاهدة\\s+"), "")
        .trim()

    /** النوع من العنوان العربي */
    private fun typeOf(title: String): ItemType = when {
        title.contains("مسلسل") && title.contains("حلقة") -> ItemType.EPISODE
        title.contains("مسلسل") || title.contains("برنامج") -> ItemType.EPISODE
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    // ★ v54 — تجميع الحلقات في بطاقة عمل واحدة
    // ═══════════════════════════════════════════════════════════

    /**
     * مفتاح اسم العمل من عنوان الحلقة («مشاهدة مسلسل Gomorrah الموسم
     * الاول الحلقة 1 الاولي مترجمة HD» → «Gomorrah»): تُقتلع سياقات
     * الموسم/الحلقة والأوصاف الترتيبية وكلمات النوع والجودة
     */
    private fun seriesKeyOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        t = Regex("""\([^)]{1,24}\)""").replace(t, " ")
        // ★ اقتطاع من أول مؤشر موسم/جزء/حلقة — كل ما بعده سياق الحلقة
        //   (العناوين تحمل ترتيبات مطولة بعده: «الحلقة 29 التاسعة
        //   والعشرون» — قياس المصطبة)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        // ★ V1.0.30 — توحيد المفتاح: بادئات النوع تُقتلع كي يطابق مفتاح
        //   صفحة العرض المجردة (Kırmızı Oda) مفتاح حلقاتها (مسلسل Kırmızı
        //   Oda الموسم…) — قياس سجل المصدر 20: 0 حلقة للجميع
        for (p in listOf("مسلسل ", "برنامج ", "انمي ", "فيلم ")) {
            if (t.startsWith(p)) { t = t.removePrefix(p).trim(); break }
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    /** الأفلام تبقى مستقلة والحلقات تُجمَّع باسم العمل في بطاقة واحدة */
    private fun groupCards(cards: List<CatalogItem>): List<CatalogItem> {
        val movies = cards.filter { it.type != ItemType.EPISODE }
        val groups = LinkedHashMap<String, CatalogItem>()
        for (c in cards.filter { it.type == ItemType.EPISODE }) {
            val key = seriesKeyOf(c.title)
            if (key.isBlank()) continue
            if (groups.containsKey(key)) continue
            groups[key] = CatalogItem(
                siteId = id,
                title = key,
                url = c.url + GROUP_MARK + URLEncoder.encode(key, "UTF-8"),
                posterUrl = c.posterUrl,
                type = ItemType.SERIES
            )
        }
        return movies + groups.values
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // ★ v54 — بطاقة المجموعة: شبك حلقات العمل كاملاً بأرقام مواسمه
        if (item.url.contains(GROUP_MARK)) {
            return groupDetail(item)
        }

        // صفحة العمل — الوسوم + القصة
        val html = fetchPage(item.url)
        var title = item.title
        var poster: String? = item.posterUrl
        var plot: String? = null
        if (html.isNotBlank()) {
            val doc = Jsoup.parse(html, item.url)
            doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf { it.length > 1 }?.let { title = cleanTitle(it) }
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }?.let { poster = it }
            plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.trim()?.takeIf { it.length > 20 }
                ?: doc.selectFirst(".movie-preview-description, .description")?.text()?.trim()
                    ?.takeIf { it.length > 20 }
        }

        // صفحة المشاهدة {url}/watch/ — أزرار server-card
        val watchUrl = item.url.trimEnd('/') + "/watch/"
        val watchHtml = fetchPage(watchUrl)
        val sources = collectServers(watchHtml, watchUrl)

        // ★ V1.0.30 — قياس سجل المصدر 20 (sid9s8x): بطاقات صفحات العروض
        //   (Kırmızı Oda) تتسلل من أرشيف المسلسلات بلا سيرفرات ولا حلقات —
        //   سلافتها بلا «مشاهدة-» بادئة. عند فشل السيرفرات نعالجها كصفحة
        //   عرض: حلقات العمل من أرشيف المسلسلات/الأطفال بمفتاح الاسم الموحد.
        if (sources.isEmpty()) {
            val dec = runCatching {
                java.net.URLDecoder.decode(item.url.trimEnd('/').substringAfterLast('/'), "UTF-8")
            }.getOrDefault("")
            val isShowPage = !dec.startsWith("مشاهدة-")
            if (isShowPage) {
                val showDetail = showPageDetail(item, title, poster, plot)
                if (showDetail != null) return showDetail
            }
        }

        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster,
            sources = sources,
            isSeries = false,
            sourcesNote = if (sources.isEmpty())
                "لا سيرفرات مشاهدة لهذا العمل في موقع المصدر — جرّب عملاً آخر" else null
        )
    }

    /**
     * ★ V1.0.30 — تفاصيل صفحة عرض المسلسل: حلقات العمل من أرشيف
     * المسلسلات والأطفال (كاش مشترك) مطابقةً بمفتاح الاسم الموحد —
     * نفس منطق بطاقة المجموعة بلا مرساة حلقة.
     */
    private suspend fun showPageDetail(
        item: CatalogItem,
        title: String,
        poster: String?,
        plot: String?
    ): DetailInfo? {
        val key = seriesKeyOf(title.ifBlank { item.title })
        if (key.isBlank()) return null
        val pool = (archive("/series/") + archive("/kids/"))
            .filter { it.type == ItemType.EPISODE && seriesKeyOf(it.title) == key }
        val out = LinkedHashMap<String, EpisodeRef>()
        for (c in pool) {
            if (out.containsKey(c.url)) continue
            val en = TitleCleaner.episodeOf(c.title, c.url) ?: (out.size + 1)
            val sn = TitleCleaner.seasonOf(c.title) ?: 1
            out[c.url] = EpisodeRef(
                number = en,
                label = "الحلقة $en",
                url = c.url,
                season = sn
            )
            if (out.size >= MAX_GROUP_EPS) break
        }
        if (out.isEmpty()) return null
        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster ?: item.posterUrl,
            episodes = out.values.sortedWith(compareBy({ it.season ?: 1 }, { it.number })),
            isSeries = true,
            sourcesNote = "اختر حلقة من فهرس الحلقات لعرض سيرفراتها"
        )
    }

    /**
     * ★ v54 — توسيع بطاقة المجموعة: حلقات العمل من أقسام المسلسلات
     * والأطفال معاً (كاش مشترك) مرشَّحة بمفتاح الاسم النظيف، مع رقم
     * الموسم والحلقة من العنوان — فتظهر منتقي المواسم المضمّنة
     * وحلقات مرتبة تصاعدياً في شاشة التفاصيل (طلب المستخدم حرفياً)
     */
    private suspend fun groupDetail(item: CatalogItem): DetailInfo {
        // فك ترميز المفتاح (URLEncoder رمّز العربية والمسافات — المقارنة
        // تحتاج الاسم المقروء)
        val seriesKey = java.net.URLDecoder.decode(
            item.url.substringAfter(GROUP_MARK).substringBefore('&'), "UTF-8"
        )
        val anchorUrl = item.url.substringBefore(GROUP_MARK)

        val pool = (archive("/series/") + archive("/kids/"))
            .filter { it.type == ItemType.EPISODE && seriesKeyOf(it.title) == seriesKey }

        val out = LinkedHashMap<String, EpisodeRef>()
        for (c in pool) {
            if (out.containsKey(c.url)) continue
            val en = TitleCleaner.episodeOf(c.title, c.url) ?: (out.size + 1)
            // موسم افتراضي 1: الحلقات بلا موسم معلن كانت ستختفي من
            // شبكة المواسم المضمّنة (الموسم null يُستبعد منها)
            val sn = TitleCleaner.seasonOf(c.title) ?: 1
            out[c.url] = EpisodeRef(
                number = en,
                label = "الحلقة $en",
                url = c.url,
                season = sn
            )
            if (out.size >= MAX_GROUP_EPS) break
        }
        val eps = out.values.sortedWith(compareBy({ it.season ?: 1 }, { it.number }))

        // معلومات الحلقة المرساة (بوستر/قصة/سيرفرات أحدث حلقة)
        val anchor = runCatching {
            detail(item.copy(url = anchorUrl, type = ItemType.EPISODE))
        }.getOrNull()

        return DetailInfo(
            item = item,
            plot = anchor?.plot,
            posterUrl = anchor?.posterUrl ?: item.posterUrl,
            episodes = eps,
            sources = anchor?.sources ?: emptyList(),
            isSeries = eps.isNotEmpty(),
            sourcesNote = if (eps.isEmpty() && (anchor?.sources?.isEmpty() != false))
                "لم تُعثر على حلقات هذا العمل في موقع المصدر — جرّب عملاً آخر" else null
        )
    }

    /**
     * سيرفرات صفحة المشاهدة: button.server-card[data-src] واسمها من
     * aria-label («تشغيل سيرفر موفيز لاند») — قياس 2026-10-28.
     * احتياط: أي iframe خارجي إن غابت الأزرار.
     */
    private fun collectServers(html: String, watchUrl: String): List<VideoSource> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, watchUrl)
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (btn in doc.select("button.server-card[data-src], .server-card[data-src]")) {
            // ★ v73 — تطبيع الروابط النسبية //host (نمط تاكسي السيما نفسه)
            var embed = btn.attr("data-src").trim()
            if (embed.startsWith("//")) embed = "https:$embed"
            if (!embed.startsWith("http") || !seen.add(embed)) continue
            val label = btn.attr("aria-label").trim()
                .replace(Regex("^تشغيل\\s*"), "").ifBlank { "سيرفر ${out.size + 1}" }
            out += VideoSource(
                id = "$id:${out.size}",
                label = "سيرفر ${out.size + 1}",
                quality = label.take(14),
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = watchUrl
            )
        }
        if (out.isEmpty()) {
            for (f in doc.select("iframe[src]")) {
                val src = f.attr("abs:src").trim().substringBefore("#")
                if (!src.startsWith("http") || !seen.add(src)) continue
                if (src.contains("moviz.land") || src.contains("youtube.com")) continue
                out += VideoSource(
                    id = "$id:${out.size}",
                    label = "سيرفر ${out.size + 1}",
                    url = src,
                    kind = EmbedResolver.kindOf(src),
                    note = watchUrl
                )
            }
        }
        // ★ v73 — قياس 2026-11-07: ترتيب بالحيوية المقيسة — vidspeed يعيد
        //   403 من كل المراجع (سيرفر «الخائن» الوحيد — ميّت موقعياً)، و
        //   hgcloud خلفيته audinifer ترد 404 — نؤخرهما ونقدّم العائلات
        //   الحية (vidmoly/1vid/upbom/vk عبر WebView — إصلاح vk.ru في
        //   الموزّع الموحد) كي تلتهم البدايةُ الذكية الأفضل دائماً
        return out.sortedBy { hostRank(it.url) }
    }

    /** أفقية المضيفين المقيسة: 0 = الأوثق حياة */
    private fun hostRank(embedUrl: String): Int {
        val h = runCatching { java.net.URI(embedUrl).host?.lowercase() }.getOrNull().orEmpty()
        return when {
            h.contains("vidmoly") || h.contains("1vid.") -> 0
            h.contains("upbom") -> 1
            h.contains("vk.ru") || h.contains("vk.com") -> 2
            h.contains("vidspeed") -> 90
            h.contains("hgcloud") -> 91
            else -> 5
        }
    }

    // ═══════════════════════════════════════════════════════════
    // الحل
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
