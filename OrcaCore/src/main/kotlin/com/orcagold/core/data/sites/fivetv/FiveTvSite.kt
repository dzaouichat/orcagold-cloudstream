package com.orcagold.core.data.sites.fivetv

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * ★ المصدر 13 — فايف تي في (5tv.lol) — قياس حي 2026-10-11:
 *
 * البنية المُقاسة (ووردبريس بقالب مخصص ftv-* — بلا أي حماية،
 * كل الطلبات 200 مباشرة حتى من مراكز البيانات):
 *  - النطاق الأمامي 5tv.lol يحوّل تلقائياً إلى نطاق عامل متدول
 *    (قياس: new61.5tv.lol) — الجلب عبر النطاق الأمامي يتبع
 *    التحويل ويعيد كل الروابط المطلقة بالنطاق العامل نفسه.
 *  - البطاقات: article.ftv-home-poster-card —
 *      a.ftv-home-poster-card__image[href] + img[src] (بوستر)
 *      a.ftv-home-poster-card__title (العنوان)
 *      span.ftv-poster-badge--year / --category / --quality (شارات)
 *  - القوائم (ترقيم /page/N/ مُقاس حتى 102):
 *      /latest-movies/    → أحدث الأفلام
 *      /latest-series/    → أحدث المسلسلات
 *      /latest-episodes/  → أحدث الحلقات
 *      /category/أنمي/    → الأنمي (قياس /page/2/ يعمل)
 *  - البحث: /search/?q={q} — مُرقّم بـ&pg=N (قياس)،
 *      ونتائجه بنفس بطاقات القوائم حرفياً.
 *      ⚠ الصيغة /?s= لا تعمل (قياس 200 بلا نتائج) — /search/?q= حصراً.
 *  - صفحة العمل (movie/series/episode):
 *      og:title / og:image / og:description للوسوم.
 *      سيرفرات المشاهدة: button.ftv-watch-tab[data-server-url] —
 *        الاسم داخل strong والجودة داخل small (قياس: 71Stream/Bluray).
 *      المشغل الافتراضي: iframe.ftv-player-iframe[src] (احتياط).
 *  - صفحة المسلسل: ألواح مواسم div.ftv-season-panel — كلها موجودة
 *      في الـHTML مرة واحدة (is-active الأولى فقط)، وبطاقة الحلقة:
 *      a.ftv-series-episode-card[href=/episode/{slug}-{n}/] وفيها
 *      strong «الحلقة N». العدد المُقاس: 33 رابطاً لصفحة memorist
 *      (مع تكرار زر التشغيل — يُزال بالتمييز).
 *  - مضيفات التضمين المُقاسة (كلها تغطيها عائلات الموزّع الموحد):
 *      71stream.one / ult4vid.one (packer — افتراضياً)
 *      dsvplay.com (عائلة Dood) / morencius.com / vidmoly.net (packer)
 *      hgcloud.to (StreamHG — خلفيتها audinifer.com معروفة)
 *  - ⚠ قياس حي: مضيفا 71stream وult4vid يحجبان شبكات مراكز البيانات
 *      بجدار Cloudflare (403) — يعملان من شبكات الأجهزة الحقيقية
 *      (نمط uqload/StreamTape المعروف — هاتف المستخدم طبيعياً).
 */
object FiveTvSite : SiteModule {

    override val id = "fivetv"
    override val title = "15 · فايف تي في"
    override val tagline = "أفلام ومسلسلات أجنبية وآسيوية وأنمي"
    override val accentColor = 0xFF00BFA5

    override val browseTabs = listOf(
        BrowseTab("movies", "أحدث الأفلام"),
        BrowseTab("series", "أحدث المسلسلات"),
        BrowseTab("eps", "أحدث الحلقات"),
        BrowseTab("anime", "أنمي مترجم"),
    )

    /** مسارات القوائم (tabId → مسار نسبي بترقيم /page/N/) */
    private val tabPaths = mapOf(
        "movies" to "/latest-movies/",
        "series" to "/latest-series/",
        "eps" to "/latest-episodes/",
        "anime" to "/category/%d8%a3%d9%86%d9%85%d9%8a/", // أنمي — مُرمَّز كما يقيسه الموقع حرفياً
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() =
        "https://" + (rules.domain.ifBlank { "new61.5tv.lol" }).trimEnd('/')

    private fun home() = base() + "/"

    /** ★ v44 — جلب بمقاومة التحدي (قياس 2026-10-23: مسارا القوائم
     *  والبحث من شبكاتٍ محددة يردان «One moment, please…» — على
     *  أجهزة المستخدمين يمرّ أحياناً ويُحلّ أحياناً بالتحدي؛ الجلب
     *  المباشر الصادق أولاً وعند التحدي سقوط فوري للمتصفح الخفي
     *  الذي يحلّ ويحصد الكوكيز فتُكمل الطلبات اللاحقة مباشرة) */
    private suspend fun fetchPage(url: String): String {
        val direct = runCatching { Http.fetch(url, referer = home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body) &&
            direct.body.isNotBlank()
        ) return direct.body
        return runCatching {
            com.orcagold.core.extract.WebViewFetch.fetch(
                com.orcagold.core.shim.AppContext.instance, url
            )
        }.getOrDefault("")
    }

    // ═══════════════════════════════════════════════════════════
    //  القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            val url = if (page > 1) base() + path + "page/$page/" else base() + path
            parseCards(fetchPage(url))
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            // صيغة البحث المُقاسة: /search/?q={q}&pg=N (لست /?s=)
            val url = if (page > 1) "${base()}/search/?q=$q&pg=$page" else "${base()}/search/?q=$q"
            parseCards(fetchPage(url))
        }

    /** فك بطاقات article.ftv-home-poster-card من أي صفحة قائمة/بحث
     *  ★ v1.2.1 — بطاقات الحلقات تُنزَّل لبطاقة واحدة لكل عمل (أحدث
     *  حلقة): صفحة «أحدث الحلقات» كانت تكرر المسلسل نفسه مرة لكل حلقة
     *  فلا يفرّق المشاهد بينها — المفتاح = رابط الحلقة بعد شطف لاحقة
     *  الموسم×الحلقة (-4x1) فتُحجز أول بطاقة (الأحدث) لكل عمل وحده */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        val cards = doc.select("article.ftv-home-poster-card")
            .ifEmpty { doc.select("article") }
        for (card in cards) {
            // الرابط: أي a[href] داخل البطاقة (الصورة أو العنوان)
            val a = card.selectFirst("a.ftv-home-poster-card__image")
                ?: card.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim()
            if (!isItemUrl(href)) continue
            val title = card.selectFirst("a.ftv-home-poster-card__title")?.text()?.trim()
                ?.ifBlank { null }
                ?: a.attr("title").trim().ifBlank { card.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank()) continue
            val poster = card.selectFirst("img")?.let { img ->
                img.attr("abs:data-src").takeIf { it.isNotBlank() }
                    ?: img.attr("abs:data-original").takeIf { it.isNotBlank() }
                    ?: img.attr("abs:src").takeIf { it.isNotBlank() }
            }
            val year = card.selectFirst("span.ftv-poster-badge--year")?.text()?.trim().orEmpty()
            val cat = card.selectFirst("span.ftv-poster-badge--category")?.text()?.trim().orEmpty()
            val quality = card.selectFirst("span.ftv-poster-badge--quality")?.text()?.trim().orEmpty()
            val note = listOfNotNull(
                cat.ifBlank { null },
                listOf(year, quality).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
            ).joinToString(" · ")
            // ★ v1.2.1 — مفتاح التمييز: الحلقات بمفتاح «العمل» لا رابط
            // الحلقة نفسها (شطف -{موسم}x{حلقة} من آخر المسار)
            val key = if (typeOf(href) == ItemType.EPISODE)
                href.replace(Regex("""-\d+x\d+/?$"""), "/") else href
            if (!out.containsKey(key)) {
                out[key] = CatalogItem(
                    siteId = id,
                    title = title,
                    url = href,
                    posterUrl = poster,
                    type = typeOf(href),
                    note = note.ifBlank { null }
                )
            }
        }
        return out.values.toList()
    }

    /** هل الرابط بطاقة عمل حقيقية (movie/series/episode)؟ */
    private fun isItemUrl(url: String): Boolean {
        if (!url.startsWith("http")) return false
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        // ★ V1.0.36 — صيانة 2026-11-17: النطاق المتدول صار 5tv.rest
        //   (new61.5tv.lol يحوّل إليه) — القبول للعائلتين معاً
        if (!host.contains("5tv.lol") && !host.contains("5tv.rest")) return false
        return url.contains("/movie/") || url.contains("/series/") || url.contains("/episode/")
    }

    private fun typeOf(url: String): ItemType = when {
        url.contains("/episode/") -> ItemType.EPISODE
        url.contains("/series/") -> ItemType.SERIES
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    //  صفحة التفاصيل (فيلم / مسلسل / حلقة)
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // ★ V1.0.25 صيانة: صفحات العمل خلف تحدي «One moment» (قياس
            //   2026-11-14: Http المباشر يرد صفحة التحدي) — عبور المتصفح
            //   الخفي نفسه المستعمل للقوائم فلا تتفكك التفاصيل بعدها
            val html = fetchPage(item.url)
                ?: throw IllegalStateException("تعذر فتح صفحة العمل — أعد المحاولة")
            val doc = Jsoup.parse(html, item.url)

            val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.substringBefore("|")?.ifBlank { null } ?: item.title
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() } ?: item.posterUrl
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.isNotBlank() }

            // حلقة ضمن مسلسل → صفحتها هي المشاهدة نفسها (كالفيلم)
            if (item.type == ItemType.SERIES) {
                val episodes = parseEpisodes(doc)
                DetailInfo(
                    item = item.copy(title = title, posterUrl = poster),
                    plot = plot,
                    posterUrl = poster,
                    episodes = episodes,
                    sources = emptyList(),
                    isSeries = true
                )
            } else {
                val sources = parseWatchSources(doc)
                DetailInfo(
                    item = item.copy(title = title, posterUrl = poster),
                    plot = plot,
                    posterUrl = poster,
                    episodes = emptyList(),
                    sources = sources,
                    isSeries = false
                )
            }
        }

    /**
     * سيرفرات المشاهدة: button.ftv-watch-tab[data-server-url] —
     * الاسم strong + الجودة small. البديل: iframe.ftv-player-iframe[src].
     */
    private fun parseWatchSources(doc: Document): List<VideoSource> {
        val sources = mutableListOf<VideoSource>()
        val seen = mutableSetOf<String>()
        var idx = 1
        for (btn in doc.select("button.ftv-watch-tab[data-server-url]")) {
            val embed = btn.attr("data-server-url").trim()
            if (!embed.startsWith("http") || !seen.add(embed)) continue
            if (btn.attr("data-server-vip") == "1") continue // سيرفرات VIP تُتجاوز بصمت
            val name = btn.selectFirst("strong")?.text()?.trim().orEmpty()
                .ifBlank { "سيرفر $idx" }
            val quality = btn.selectFirst("small")?.text()?.trim()?.ifBlank { null }
            sources += VideoSource(
                id = "5tv-$idx",
                label = name,
                quality = quality,
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = embedOrigin(embed)
            )
            idx++
        }
        // احتياط: مشغل الصفحة الافتراضي إن لم توجد أزرار
        if (sources.isEmpty()) {
            doc.selectFirst("iframe.ftv-player-iframe[src]")?.attr("abs:src")?.trim()
                ?.takeIf { it.startsWith("http") }?.let { embed ->
                    sources += VideoSource(
                        id = "5tv-1",
                        label = "سيرفر الموقع",
                        url = embed,
                        kind = EmbedResolver.kindOf(embed),
                        note = embedOrigin(embed)
                    )
                }
        }
        return sources
    }

    /** مرجع التضمين: جذر مضيفه (الأب الطبيعي) */
    private fun embedOrigin(embed: String): String = runCatching {
        val u = URI(embed)
        (u.scheme ?: "https") + "://" + u.host + "/"
    }.getOrDefault(home())

    /**
     * حلقات المسلسل — ★ v1.2.1 تدقيق المواسم والحلقات (طلب المستخدم:
     * «التدقيق في ارقام حلقات المسلسلات و المواسم لانها لا تظهر لي
     * ولا يمكنني ان افرق بينها»):
     *
     *  ① كل لوح موسم div.ftv-season-panel[data-season-panel="N"] —
     *     حلقاته بطاقات a.ftv-series-episode-card (strong «الحلقة M»
     *     و small «… الموسم N الحلقة M» — قياس حي).
     *  ② ورابط الحلقة نفسه يحمل النمط -{N}x{M} (قياس: -4x1) —
     *     يُستخرج منه الموسم والحلقة معاً عند غياب اللوح.
     *  ③ احتياط بلا ألواح ولا NxM: المسار القديم (-{n} أو strong)
     *     بلا موسم معلن.
     *  الحلقة تحمل [season] صريحاً فتُعرض «S02 E05» وتُجمع مواسمها
     *  في بطاقات مواسم داخل صفحة التفاصيل نفسها.
     *  التكرار (زر تشغيل + بطاقة) يُزال بالتمييز.
     */
    private fun parseEpisodes(doc: Document): List<EpisodeRef> {
        val seen = mutableSetOf<String>()
        val eps = mutableListOf<EpisodeRef>()
        var ovaIdx = 9000

        val panels = doc.select("div.ftv-season-panel[data-season-panel]")
        for (panel in panels) {
            val seasonNo = panel.attr("data-season-panel").trim().toIntOrNull()
            for (a in panel.select("a[href*=/episode/]")) {
                addEpisode(a, seasonNo, seen, eps, { ovaIdx++ })
            }
        }
        // حلقات خارج ألواح المواسم (بنية قديمة أو لوح بلا سمة رقم)
        if (panels.isEmpty()) {
            for (a in doc.select("a[href*=/episode/]")) {
                addEpisode(a, null, seen, eps, { ovaIdx++ })
            }
        }
        return eps.sortedWith(compareBy({ it.season ?: 1 }, { it.number }))
    }

    /** فك بطاقة حلقة واحدة: الموسم من اللوح أو النمط NxM، والرقم من
     *  strong «الحلقة N» أو لاحقة المسار */
    private fun addEpisode(
        a: org.jsoup.nodes.Element,
        panelSeason: Int?,
        seen: MutableSet<String>,
        eps: MutableList<EpisodeRef>,
        nextOva: () -> Int
    ) {
        val href = a.attr("abs:href").trim()
        if (!href.startsWith("http") || !seen.add(href)) return

        // الموسم والحلقة من نمط المسار -{N}x{M} (قياس: diamond-no-ace-4x1)
        val sxm = Regex("""-(\d{1,2})x(\d{1,4})/?$""").find(href)
        val season = sxm?.groupValues?.get(1)?.toIntOrNull() ?: panelSeason
        var num = sxm?.groupValues?.get(2)?.toIntOrNull()

        // الرقم: «الحلقة N» داخل البطاقة أولاً ثم لاحقة المسار -{n}
        val strong = a.selectFirst("strong")?.text()?.trim().orEmpty()
        if (num == null) {
            num = Regex("""(\d{1,4})""").find(strong)?.groupValues?.get(1)?.toIntOrNull()
        }
        if (num == null) {
            num = Regex("""-(\d{1,4})/?$""").find(href)?.groupValues?.get(1)?.toIntOrNull()
        }
        if (num != null) {
            eps += EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = href,
                season = season
            )
        } else {
            // حلقة خاصة/أوفا بلا رقم — في النهاية
            val short = a.text().trim().ifBlank { "حلقة خاصة" }
            eps += EpisodeRef(number = nextOva(), label = short.take(40), url = href, season = season)
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  الحل — كل المضيفين عبر الموزّع الموحد
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val es = VideoSource(
                id = source.id,
                label = source.label,
                quality = source.quality,
                url = source.url,
                kind = EmbedResolver.kindOf(source.url),
                note = source.note ?: home()
            )
            EmbedResolver.resolve(es, home())
        }
}
