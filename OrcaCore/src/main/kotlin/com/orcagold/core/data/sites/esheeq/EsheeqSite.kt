package com.orcagold.core.data.sites.esheeq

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
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * ★★★ V1.0.7 — قصة عشق (3isk) — https://z.3isk.news/esheq-esh-qod1k/
 *   حصراً (طلب المستخدم الحرفي: «ضف هذا المصدر كما هو ولا تغير
 *   الموقع لموقع اخر ولا تخلط سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة z.3isk.news والوجهة المعطاة /esheq-esh-qod1k/ هي
 *     صفحة الموقع الرئيسية نفسها (قياس مباشر 2026-11-12: الجذر
 *     يحوّل 301 إليها — ووردبريس بقالب «3esk» خلف كلاودفلير بلا
 *     تحدي: كل الجلب المباشر 200).
 *   · السيرفرات معزولة عزلاً صارماً: القائمة تُبنى حصراً من أزرار
 *     صفحة الحلقة نفسها (#server-list li[data-watch]) في الموقع
 *     وحده — سيرفرات قياس الموقع: Vidspeed (vidspeed.org — عائلة
 *     مشغل jwplayer بحزمة packer — مسار الموزّع الموحد) وPlus
 *     (سلسلة anaplayer → cdnplus.sbs — نفس عائلة packer). بوابة
 *     x.krmzi.space/play.php?url= مجرد وكيل إطار يُفك إلى الرابط
 *     الحقيقي. سيرفر larhu.website ميت (إشعار إزالة) فيُتخطى.
 *     لا يُقبل رابط من أي موقع آخر ولا يُضاف سيرفر من عندنا.
 *
 * البنية (قياس حي 2026-11-12):
 *  - القوائم: واجهة REST مفتوحة بلا تحدي —
 *    /wp-json/wp/v2/series?per_page=24&page=N (560 مسلسلاً،
 *    حقول: slug/link/title.rendered/_embedded) و
 *    /wp-json/wp/v2/video?per_page=24&page=N (الحلقات الأخيرة)
 *  - البحث: /wp-json/wp/v2/series?search={q} + video?search={q}
 *  - المسلسل: /series/3isk-se-{slug}-watch[-esh-{عشوائي}]/ — h1.title
 *    + div.poster img + div.description + المواسم ul.idTabs
 *    li[data-value] + حلقات كل المواسم: a.ep-num > span + b(رقم)
 *    (نمط رابط الحلقة يحمل season-S-episode-E فيُستخرج الموسم منه)
 *  - الحلقة: /episode-3isk-{slug}-season-S-episode-E-watch[-esh-…]/ —
 *    ul#server-list li[data-watch] (تسمية span) وتضم الصفحة أيضاً
 *    فهرس حلقات الموسم كاملاً (#season-episodes a.ep-num)
 *  - لاحقة -esh-{عشوائي} تدور من الخادم: كل جلب يتبع 301 للنظير
 *    الطازج (Http يتبع التحويلات تلقائياً فلا تُخزن لاحقة قديمة)
 */
object EsheeqSite : SiteModule {

    override val id = "esheeq"
    override val title = "14 · إشيق"
    override val tagline = "قصة عشق — مسلسلات تركية مترجمة"
    override val accentColor = 0xFFE65100

    override val category = SiteCategory.GENERAL

    override val browseTabs = listOf(
        BrowseTab("series", "قائمة المسلسلات"),
        BrowseTab("eps", "أحدث الحلقات")
    )

    /** ★ الأصل فقط (أمر المستخدم) — الرابط المعطى بذاته */
    private const val BASE = "https://z.3isk.news"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_SERVERS = 12
    private const val MAX_CARDS = 48
    private const val PER_PAGE = 24

    /** مضيف الأصل فقط — أي نطاق آخر يُرفض صراحة (أمر المستخدم) */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host == "3isk.news" || host.endsWith(".3isk.news")
    }.getOrDefault(false)

    // ═══════════════════════════════════════════════════════════
    // الجلب — مباشر (بلا تحدي قياساً) مع احتياط المتصفح الخفي
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String? {
        val direct = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank() && !direct.body.trimStart().startsWith("[")
        ) return direct.body
        val viaBrowser = runCatching {
            WebViewFetch.fetch(AppContext.instance, url)
        }.getOrNull()?.takeIf { it.isNotBlank() && !Http.isChallenge(it) }
        return viaBrowser
    }

    /** جلب JSON من واجهة REST (تحقق بسيط أنه ليس HTML تحدي) */
    private suspend fun fetchJson(url: String): String? {
        val direct = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.trimStart().startsWith("[")
        ) return direct.body
        val viaBrowser = runCatching {
            WebViewFetch.fetch(AppContext.instance, url, rawText = true)
        }.getOrNull()?.takeIf { it.isNotBlank() && it.trimStart().startsWith("[") }
        return viaBrowser
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث — عبر واجهة REST المفتوحة
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val api = when (tabId) {
                "series" ->
                    "/wp-json/wp/v2/series?per_page=$PER_PAGE&page=$page&_embed=wp:featuredmedia"
                "eps" ->
                    "/wp-json/wp/v2/video?per_page=$PER_PAGE&page=$page&_embed=wp:featuredmedia"
                else -> return@withContext emptyList()
            }
            val json = fetchJson(base() + api) ?: return@withContext emptyList()
            val cards = parseRest(json, tabId == "eps").take(MAX_CARDS)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(base() + api)}" else null)
            cards
        }

    private fun tabLabel(tabId: String) =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val enc = URLEncoder.encode(q, "UTF-8")
            val out = LinkedHashMap<String, CatalogItem>()
            // المسلسلات أولاً ثم الحلقات مجمّعة
            val seriesJson = fetchJson(
                base() + "/wp-json/wp/v2/series?search=$enc&per_page=$PER_PAGE&_embed=wp:featuredmedia"
            )
            if (seriesJson != null) {
                for (c in parseRest(seriesJson, groupEpisodes = false)) {
                    out[c.url] = c
                }
            }
            val epsJson = fetchJson(
                base() + "/wp-json/wp/v2/video?search=$enc&per_page=$PER_PAGE&_embed=wp:featuredmedia"
            )
            if (epsJson != null) {
                for (c in parseRest(epsJson, groupEpisodes = true)) {
                    if (!out.containsKey(c.url)) out[c.url] = c
                }
            }
            val cards = out.values.toList()
            Diag.i(Diag.Cat.PARSE, id, "بحث قصة عشق «$q» ← ${cards.size} نتيجة")
            cards
        }

    /**
     * تحليل مصفوفة REST: المسلسلات بطاقاتها جاهزة، والحلقات تجمّع
     * في بطاقة عمل واحد (نفس درس إيجي ديد لايف) — عنوان الحلقة
     * نمطه «العمل الموسم M الحلقة N»
     */
    private fun parseRest(json: String, groupEpisodes: Boolean): List<CatalogItem> {
        val out = ArrayList<CatalogItem>()
        val arr = runCatching {
            org.json.JSONArray(json)
        }.getOrNull() ?: return emptyList()
        val episodeCards = ArrayList<CatalogItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val link = o.optString("link").trim()
            if (!link.startsWith("http") || !isOurHost(link)) continue
            val title = unescape(o.optJSONObject("title")?.optString("rendered")
                ?: o.optString("title"))
            if (title.isBlank()) continue
            // ★★★ V1.0.9 — featuredmedia غائب من REST قياساً — البوستر
            //   يُشتق من سلافة رابط العمل على CDN (فحص مباشر: يعمل)
            val poster = posterOf(o) ?: posterFromLink(link)
            val isEpisode = link.contains("/episode-") || link.contains("/video/")
            if (isEpisode) {
                if (episodeCards.any { it.url == link }) continue
                episodeCards += CatalogItem(
                    siteId = id,
                    title = cleanTitle(title),
                    url = link,
                    posterUrl = poster,
                    type = ItemType.EPISODE
                )
            } else {
                if (out.any { it.url == link }) continue
                out += CatalogItem(
                    siteId = id,
                    title = cleanTitle(title),
                    url = link,
                    posterUrl = poster,
                    type = ItemType.SERIES
                )
            }
        }
        return if (groupEpisodes) out + groupEpisodeCards(episodeCards)
        else out + episodeCards
    }

    /** بوستر _embedded wp:featuredmedia */
    private fun posterOf(o: JSONObject): String? {
        val media = o.optJSONObject("_embedded")
            ?.optJSONArray("wp:featuredmedia")?.optJSONObject(0) ?: return null
        return media.optString("source_url").takeIf { it.startsWith("http") }
    }

    /**
     * ★★★ V1.0.9 — بوستر القوائم من سلافة الرابط (قياس حي 2026-11-12):
     * واجهة REST للموقع صارت ترد featured_media=0 بلا أي _embedded —
     * البوسترات كلها على CDN الموقع بنمط حرفي ثابت مقيس على 100 بطاقة
     * من الرئيسية وصفحات المسلسلات:
     *   · حلقة episode-3isk-{slug}-season-{S}-episode-{E}-watch[-esh-{عشوائي}]
     *     ← https://cdn.3isk.news/series-{slug}-watch-online-season-{S}.jpg
     *   · مسلسل 3isk-se-{slug}-watch[-esh-{عشوائي}]
     *     ← series-{slug}-watch-online-season-1.jpg (حتى متعدد المواسم —
     *       قياس «اسمي ميلي» بموسمين: بوستر صفحته season-1)
     * (تحقق مباشر: 5 سلافات مختلفة ردت 200 image/jpeg — ومنها سلافات
     * شاذة مثل mhmt-fath وbenim-adim-melek)
     */
    private fun posterFromLink(link: String): String? {
        val seg = link.trimEnd('/').substringAfterLast('/')
        // حلقة: الموسم من الرابط نفسه
        Regex("""^episode-3isk-(.+?)-season-(\d+)-episode-\d+""")
            .find(seg)?.let { m ->
                return "$CDN/series-${m.groupValues[1]}-watch-online-season-${m.groupValues[2]}.jpg"
            }
        // مسلسل: يجرد البادئة واللاحقة العشوائية الدوّارة -esh-{x}
        Regex("""^(?:video-)?3isk-se-(.+?)(?:-esh-[A-Za-z0-9]+)?$""")
            .find(seg)?.let { m ->
                var slug = m.groupValues[1]
                if (slug.endsWith("-watch")) slug = slug.removeSuffix("-watch")
                if (slug.isBlank()) return null
                return "$CDN/series-$slug-watch-online-season-1.jpg"
            }
        return null
    }

    /** مضيف بوسترات الموقع (قياس: cdn.3isk.news لكل صور الرئيسية) */
    private const val CDN = "https://cdn.3isk.news"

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

    /** اسم العمل من عنوان الحلقة («… الموسم M الحلقة N») */
    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun unescape(s: String): String =
        Jsoup.parse(s).text().trim()

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:قصة عشق|3isk|3isk\.news)[^|–-]*\s*$"""), "")
        .replace(Regex("""\s+(اون|أون)\s+لاين$"""), "")
        .replace(Regex("""\s+(مترجمة?|مدبلجة?|كاملة?)\s*$"""), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات والحلقات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#").substringBefore("?")
            val html = fetchPage(pageUrl)
                ?: return@withContext DetailInfo(
                    item = item, sourcesNote = FETCH_FAIL_NOTE
                )
            val doc = Jsoup.parse(html, pageUrl)

            val title = doc.selectFirst("h1.title")?.text()?.trim()
                ?.takeIf { it.length > 1 } ?: item.title
            val poster = doc.selectFirst("div.poster img[src]")?.attr("abs:src")
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl
            val plot = doc.selectFirst("div.description")?.text()?.trim()
                ?.takeIf { it.length > 20 }

            // فهرس الحلقات: كل أزرار الحلقات في الصفحة (صفحة المسلسل
            // تضم مواسمها كلها — نمط الرابط يحمل الموسم والرقم معاً)
            val eps = episodeIndex(doc)
            // السيرفرات (صفحة الحلقة): أزرار data-watch حصراً
            val servers = collectServers(doc, pageUrl)

            if (eps.isEmpty() && servers.isEmpty()) {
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
                sourcesNote = if (servers.isEmpty()) "اختر حلقة من فهرس الحلقات لعرض سيرفراتها" else null
            )
        }

    /** فهرس الحلقات: a.ep-num (span + b رقم) والموسم من نمط الرابط */
    private fun episodeIndex(doc: Document): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("a.ep-num[href]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("/episode-")) continue
            if (out.containsKey(href)) continue
            val num = a.selectFirst("b")?.text()?.trim()?.let { digitsOf(it) }
                ?: episodeNumOf(href)
                ?: (out.size + 1)
            val season = seasonOf(href)
            out[href] = EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = href,
                season = season
            )
        }
        return out.values.sortedWith(compareBy({ it.season ?: 0 }, { it.number }))
    }

    /** رقم الحلقة/الموسم من نمط رابط الحلقة season-S-episode-E */
    private fun episodeNumOf(url: String): Int? =
        Regex("""-episode-(\d+)""").find(url)?.groupValues?.get(1)?.toIntOrNull()

    private fun seasonOf(url: String): Int? =
        Regex("""-season-(\d+)""").find(url)?.groupValues?.get(1)?.toIntOrNull()

    private fun digitsOf(s: String): Int? =
        s.map { c ->
            when (c) {
                '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                else -> c
            }
        }.joinToString("").toIntOrNull()

    /**
     * ★★★ السيرفرات — عزل صارم (أمر المستخدم): المصدر الوحيد
     * للقائمة أزرار ul#server-list li[data-watch] في صفحة الحلقة
     * نفسها. فك الطبقات:
     *   · x.krmzi.space/play.php?url={X} = وكيل إطار أخرق — يُستخرج
     *     الرابط الحقيقي X من المعامل ويتعامل معه مباشرة
     *   · anaplayer.online/albaplayer/ = غلاف ووردبريس يحمل iframe
     *     التضمين الحقيقي (cdnplus.sbs) — يُجلب ويُفك إطاره
     *   · larhu.website = سيرفر ميت (إشعار إزالة) — يُتخطى
     */
    private suspend fun collectServers(
        doc: Document,
        pageUrl: String
    ): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()

        suspend fun addRaw(raw: String, label: String) {
            var e = raw.trim().substringBefore("#")
            if (e.isBlank() || !e.startsWith("http")) return
            if (!seen.add(e)) return
            out += VideoSource(
                id = "$id:s${out.size}",
                label = label.take(26).ifBlank { "سيرفر ${out.size + 1}" },
                url = e,
                kind = EmbedResolver.kindOf(e),
                note = pageUrl
            )
        }

        for (li in doc.select("ul#server-list li[data-watch]")) {
            if (out.size >= MAX_SERVERS) break
            val label = li.selectFirst("span")?.text()?.trim().orEmpty()
                .ifBlank { li.text().trim() }
            val raw = li.attr("data-watch").trim()
            if (raw.isBlank()) continue

            when {
                // وكيل krmzi الأخرق: الرابط الحقيقي في معامل url=
                raw.contains("krmzi.space/play.php") -> {
                    val inner = unwrapProxyParam(raw)
                    if (inner != null) addRaw(inner, label.ifBlank { "سيرفر ${out.size + 1}" })
                }
                // غلاف anaplayer: إطار التضمين الحقيقي داخل صفحته
                raw.contains("anaplayer.online") -> {
                    val embed = iframeOfWrapper(raw)
                    if (embed != null) addRaw(embed, label.ifBlank { "سيرفر ${out.size + 1}" })
                }
                // السيرفر الميت يُتخطى (إشعار إزالة مقيس)
                raw.contains("larhu.website") -> continue
                else -> addRaw(raw, label)
            }
        }
        return out
    }

    /** استخراج معامل url من وكيل play.php?url={X} (مفكوك الترميز) */
    private fun unwrapProxyParam(proxyUrl: String): String? =
        runCatching {
            val q = URI(proxyUrl).query ?: return@runCatching null
            for (pair in q.split("&")) {
                val kv = pair.split("=", limit = 2)
                if (kv.size == 2 && kv[0] == "url") {
                    return@runCatching URLDecoder.decode(kv[1], "UTF-8")
                }
            }
            null
        }.getOrNull()

    /** جلب غلاف anaplayer واستخراج iframe التضمين الحقيقي منه */
    private suspend fun iframeOfWrapper(wrapperUrl: String): String? {
        val html = fetchPage(wrapperUrl) ?: return null
        val doc = Jsoup.parse(html, wrapperUrl)
        for (f in doc.select("iframe[src]")) {
            val src = f.attr("abs:src").trim()
            if (src.startsWith("http") && !src.contains("anaplayer.online")) return src
        }
        return null
    }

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
