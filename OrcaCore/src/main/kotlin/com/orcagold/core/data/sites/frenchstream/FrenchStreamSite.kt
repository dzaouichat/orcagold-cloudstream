package com.orcagold.core.data.sites.frenchstream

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
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.TreeSet

/**
 * وحدة French-Stream + French-Manga (السيرفر 5) — نسخة VF فقط.
 *
 *  قرار المستخدم v2.2.4: استخراج النسخ المدبلجة الفرنسية (VF) فقط
 *  لكل الأفلام وحلقات المسلسلات والأنمي — بلا VOSTFR إطلاقاً.
 *
 *  القوائم (تصنيفات VF الرسمية للموقع):
 *   أفلام VF:    /films/vf/   ← ترقيم ?cstart=N&do=cat&category=vf
 *   مسلسلات VF:  /s-tv/s-vf/  ← ?cstart=N&do=cat&category=s-vf
 *   أنمي VF:     french-manga.net (الموقع الشقيق) /mangas-vf/
 *                ← ?cstart=N&do=cat&category=mangas-vf
 *
 *  قواعد اللغة المكتشفة مختبرياً (film_api.php):
 *   - default = النسخة الأساسية للسيرفر: تطابق vfq في أفلام VF،
 *     وتطابق vostfr في نسخ VOSTFR-only
 *   - vfq = مدبلجة فرنسية (كندية غالباً) — vostfr = مترجمة نصياً
 *   ⇒ الفلترة: vf > vfq > default بشرط ألا يطابق vostfr وأن
 *     يملك الفيلم دليل VF (مفتاح vf/vfq أو default≠vostfr بأي سيرفر)
 *
 *  بيانات المسلسلات/الأنمي (نفس البنية في الموقعين):
 *   french-stream:  /static/series/{id}.js   ← {vf:{N:{srv:url}}, vostfr:…, info:…}
 *   french-manga:   /engine/ajax/manga_episodes_api.php?id={id}
 *   ⇒ الحلقات = مفاتيح خريطة vf حصراً، والسيرفرات من vf[N]
 *
 *  ثم كل سيرفر (vidzy XOR / uqload packer / trakx-dood / vidara …)
 *  يُفك عبر EmbedResolver المشترك.
 */
object FrenchStreamSite : SiteModule {

    override val id = "frenchstream"
    override val title = "38 · فرنش ستريم"
    override val tagline = "أفلام ومسلسلات وأنمي بالدبلجة الفرنسية VF"
    override val accentColor = 0xFF1E88E5
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.FRENCH

    override val browseTabs = listOf(
        BrowseTab("films", "أفلام VF"),
        BrowseTab("series", "مسلسلات VF"),
        BrowseTab("animes", "أنمي VF"),
    )

    /** مسارات القوائم: (مسار الصفحة الأولى، فئة ترقيم cstart، موقع شقيق؟) */
    private data class ListPath(val first: String, val category: String, val manga: Boolean = false)

    private val tabPaths = mapOf(
        "films" to ListPath("/films/vf/", "vf"),
        "series" to ListPath("/s-tv/s-vf/", "s-vf"),
        "animes" to ListPath("/mangas-vf/", "mangas-vf", manga = true),
    )

    /** أسماء عرض مقربة للسيرفرات */
    private val SERVER_LABELS = mapOf(
        "vidzy" to "سيرفر A",
        "uqload" to "سيرفر B",
        "dood" to "سيرفر C",
        "voe" to "سيرفر D",
        "filmoon" to "سيرفر E",
        "premium" to "سيرفر F",
        "netu" to "سيرفر G",
        "luluvid" to "سيرفر H",
        "lulustream" to "سيرفر I"
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "french-stream.net" })

    /** نطاق موقع الأنمي الشقيق — يُكتشف بالتوجيه ويُخبأ */
    @Volatile private var mangaHost: String? = null

    private fun mangaBase(): String {
        mangaHost?.let { return "https://$it" }
        val conf = rules.domain2?.trim()
        if (!conf.isNullOrBlank()) {
            mangaHost = conf
            return "https://$conf"
        }
        // اكتشاف تلقائي: french-manga.net يوجّه للمرآة الحالية (w16…)
        val host = runCatching {
            val r = Http.fetch("https://french-manga.net/", referer = base() + "/")
            Regex("""https?://([^/]+)/?""").find(r.finalUrl)?.groupValues?.get(1)
        }.getOrNull() ?: "w16.french-manga.net"
        mangaHost = host
        return "https://$host"
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // ---------- القوائم والبحث ----------

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val p = tabPaths[tabId] ?: return emptyList()
        val url = if (page <= 1) {
            (if (p.manga) mangaBase() else base()) + p.first
        } else {
            val b = if (p.manga) mangaBase() else base()
            b + "/index.php?cstart=$page&do=cat&category=${p.category}"
        }
        val r = Http.fetchWithRetry(url, base() + "/")
        return parseCards(r.body, url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val out = LinkedHashMap<String, CatalogItem>()

            // 1) أفلام ومسلسلات french-stream
            runCatching {
                val r = Http.post(
                    url = base() + "/engine/ajax/search.php",
                    body = "query=" + URLEncoder.encode(query, "UTF-8") + "&page=$page",
                    referer = base() + "/",
                    origin = base(),
                    contentType = "application/x-www-form-urlencoded"
                )
                parseSearchItems(r.body, base()).forEach { out[it.url] = it }
            }

            // 2) أنمي french-manga (الصفحة الأولى فقط دفعاً للتعدد)
            if (page <= 1) {
                runCatching {
                    val mb = mangaBase()
                    val r = Http.post(
                        url = "$mb/engine/ajax/search.php",
                        body = "query=" + URLEncoder.encode(query, "UTF-8") + "&page=1",
                        referer = "$mb/",
                        origin = mb,
                        contentType = "application/x-www-form-urlencoded"
                    )
                    parseSearchItems(r.body, mb).forEach { out[it.url] = it }
                }
            }

            if (out.isEmpty() && page == 1) {
                throw IllegalStateException("لا نتائج للبحث عن \"$query\"")
            }
            out.values.toList()
        }

    // ---------- التفاصيل ----------

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // حلقة مشفرة كـ …#ep=N — من بيانات المسلسل/الأنمي
        if (item.url.contains("#ep=")) return episodeDetail(item)

        val isManga = item.url.contains("french-manga")
        val pageUrl = item.url.substringBefore("#")
        val r = Http.fetchWithRetry(pageUrl, base() + "/")
        val doc = Jsoup.parse(r.body, pageUrl)

        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.takeIf { it.isNotBlank() }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("img[src*=image.tmdb.org]")?.absUrl("src")?.takeIf { it.startsWith("http") }

        val newsId = if (isManga) extractMangaNewsId(pageUrl, doc) else extractNewsId(pageUrl, doc)

        if (isManga) {
            // أنمي — واجهة الحلقات الخاصة بـ french-manga
            if (newsId != null) {
                val data = fetchMangaEpisodes(newsId)
                val episodes = parseSeriesEpisodes(newsId, data, mangaBase())
                if (episodes.isNotEmpty()) {
                    return DetailInfo(
                        item = item, plot = plot, posterUrl = poster ?: item.posterUrl,
                        episodes = episodes, isSeries = true
                    )
                }
                throw IllegalStateException("لا تتوفر نسخة مدبلجة (VF) لهذا الأنمي حالياً")
            }
        } else {
            // صفحة مسلسل → بيانات الحلقات
            val isSeries = doc.selectFirst("#serie-data") != null ||
                    doc.selectFirst("#players-list") != null
            if (isSeries && newsId != null) {
                val data = fetchSeriesData(newsId)
                val episodes = parseSeriesEpisodes(newsId, data, base())
                if (episodes.isNotEmpty()) {
                    return DetailInfo(
                        item = item, plot = plot, posterUrl = poster ?: item.posterUrl,
                        episodes = episodes, isSeries = true
                    )
                }
                throw IllegalStateException("لا تتوفر نسخة مدبلجة (VF) لهذا المسلسل حالياً")
            }

            // فيلم → مصفوفة السيرفرات (فلترة VF)
            if (newsId != null) {
                val film = fetchFilmApi(newsId)
                val sources = parseFilmPlayers(film, newsId)
                if (sources.isNotEmpty()) {
                    return DetailInfo(
                        item = item, plot = plot, posterUrl = poster ?: item.posterUrl,
                        sources = sources, isSeries = false
                    )
                }
                throw IllegalStateException("لا تتوفر نسخة مدبلجة (VF) لهذا الفيلم حالياً")
            }
        }
        throw IllegalStateException("تعذر استخراج معرف العنوان — أعد المحاولة")
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        val referer = source.note?.takeIf { it.startsWith("http") } ?: base() + "/"
        var url = source.url
        // v2.3.3 — بوابات kokoflix (dood/voe/filmoon): بوابة تحويل
        //  محمية بـCloudflare — نتبعها إلى مزوّد المشاهدة الحقيقي
        //  ثم نفكه كأي تضمين آخر (لا مشغل تضمين مرئي — فك خالص)
        if (url.contains("kokoflix")) {
            url = followGateway(url, referer)
                        return EmbedResolver.resolve(
                source.copy(url = url, kind = EmbedResolver.kindOf(url)),
                referer
            )
        }
        return EmbedResolver.resolve(source, referer)
    }

    /**
     * v2.3.3 — متبع بوابة تحويل kokoflix:
     *  1) GET مباشر بلا توجيه — لعلها 302 جاهزة
     *  2) إن كانت صفحة تحدٍ Cloudflare — WebViewFetch يعبرها
     *     (متصفح خفي لا يراه المستخدم) ويحصد cf_clearance
     *  3) نعيد الجلب بعد العبور — 302 أو تحليل صفحة
     *     البوابة: iframe / meta-refresh / location.replace /
     *     أول رابط لمضيف مشغلات معروف
     */
    private suspend fun followGateway(gateUrl: String, referer: String): String {
        // (أ) 302 مباشر؟
        Http.locationOf(gateUrl, referer)?.let { loc ->
            if (loc.startsWith("http") && !loc.contains("kokoflix")) return loc
            if (loc.startsWith("/")) {
                val abs = java.net.URI(gateUrl).resolve(loc).toString()
                if (!abs.contains("kokoflix")) return abs
            }
        }
        // (ب) صفحة تحدي/بوابة — عبور WebView خفي
        val html = runCatching {
            WebViewFetch.fetch(
                com.orcagold.core.shim.AppContext.instance, gateUrl,
                timeoutMs = 30_000L
            )
        }.getOrNull() ?: throw IllegalStateException("تعذر عبور بوابة السيرفر — جرّب مجددا")
        // (ج) المزوّد مكتوب في صفحة البوابة نفسها
        findGatewayTarget(html)?.let { return it }
        // (د) إعادة الجلب المباشر بعد حصاد كوكيز العبور
        runCatching {
            val r = Http.fetch(gateUrl, referer = referer)
            if (!r.finalUrl.contains("kokoflix") && r.finalUrl.startsWith("http")) {
                return r.finalUrl
            }
            findGatewayTarget(r.body)?.let { return it }
        }
        throw IllegalStateException("تعذر تتبع بوابة السيرفر — جرّب سيرفرا آخر")
    }

    /** يبحث في صفحة البوابة عن هدف التحويل الحقيقي */
    private fun findGatewayTarget(html: String): String? {
        val media = Regex("""https?://[^\s"'<>]+?\.(?:m3u8|mp4|mkv)[^\s"'<>]*""")
            .find(html)?.groupValues?.get(1)
        if (media != null && !com.orcagold.core.extract.JwPlayerExtractor.isDecoy(media)) return media
        // iframe src
        Regex("""<iframe[^>]+src=["'](https?://[^"']+)["']""").find(html)?.let {
            if (!it.groupValues[1].contains("cloudflare")) return it.groupValues[1]
        }
        // meta refresh
        Regex("""http-equiv=["']?refresh["']?[^>]+content=["']?\d+;\s*url=(https?://[^"'>]+)""", RegexOption.IGNORE_CASE)
            .find(html)?.let { return it.groupValues[1] }
        // location.replace / .href / window.location
        for (re in listOf(
            Regex("""location\.replace\(["'](https?://[^"']+)["']"""),
            Regex("""location(?:\.href)?\s*=\s*["'](https?://[^"']+)["']"""),
            Regex("""window\.open\(["'](https?://[^"']+)["']""")
        )) {
            re.find(html)?.let { return it.groupValues[1] }
        }
        // أول رابط لمضيف مشغلات معروف
        val playerHosts = listOf(
            "dood", "ds2play", "dsvplay", "msbaby", "doood",
            "voe.", "voe-", "videlo", "styachaemic",
            "filmoon", "vidara", "filmunos",
            "vidzy", "fsvid",
            "uqload", "mp4upload", "mixdrop", "mxdrop",
            "streamwish", "vidmoly", "lulustream", "luluvdo",
            "filemoon", "filelions", "streamtape", "megaplay"
        )
        for (host in playerHosts) {
            val re = Regex("""https?://[^\s"'<>]*${Regex.escape(host)}[^\s"'<>]*""")
            re.find(html)?.let { return it.groupValues[0] }
        }
        return null
    }

    // ---------- تفاصيل الحلقة ----------

    private suspend fun episodeDetail(item: CatalogItem): DetailInfo {
        val isManga = item.url.contains("french-manga") || item.url.contains("src=fm")
        val siteBase = if (isManga) mangaBase() else base()
        val newsId = item.url.substringAfter("newsid=").substringBefore("&").substringBefore("#")
            .ifBlank { item.url.substringAfter(".net/").substringBefore("#").substringBefore("-") }
        val epNum = item.url.substringAfter("#ep=").substringBefore("&").toIntOrNull()
            ?: throw IllegalStateException("رقم حلقة غير صالح")

        val data = if (isManga) fetchMangaEpisodes(newsId) else fetchSeriesData(newsId)
        // ★ v73 — السيرفرات بأولوية اللغة (طلب المستخدم: VF دائماً أولاً ثم
        //   باقي النسخ عند غيابها) — لا مزيد من «لا تتوفر نسخة مدبلجة» مع
        //   وجود نسخة مترجمة شغالة (سيرفرات vostfr: vidzy/lulust مقيسّة 200)
        val players = playerMapForEpisodeAny(data, epNum)
        if (players.isEmpty()) {
            throw IllegalStateException("لا تتوفر أي نسخة (مدبلجة أو مترجمة) للحلقة $epNum")
        }
        val sources = players.map { (server, url, lang) ->
            val base = SERVER_LABELS[server] ?: server.replaceFirstChar { it.uppercase() }
            VideoSource(
                id = "fs:$newsId:$epNum:$server",
                label = if (lang == "vostfr" || lang == "vo") "$base · ${lang.uppercase()}" else base,
                quality = null,
                url = url,
                kind = EmbedResolver.kindOf(url),
                note = "$siteBase/index.php?newsid=$newsId"
            )
        }
        return DetailInfo(
            item = item,
            plot = episodeInfo(data, epNum, "synopsis"),
            posterUrl = episodeInfo(data, epNum, "poster") ?: item.posterUrl,
            sources = sources,
            isSeries = true
        )
    }

    // ---------- طبقات البيانات ----------

    private fun extractNewsId(url: String, doc: org.jsoup.nodes.Document): String? {
        Regex("""newsid=(\d+)""").find(url)?.let { return it.groupValues[1] }
        Regex("""/(\d{6,10})-""").find(url)?.let { return it.groupValues[1] }
        doc.selectFirst("#serie-data[data-newsid]")?.attr("data-newsid")?.let { return it }
        doc.selectFirst("input[name=post_id]")?.attr("value")?.let { return it }
        return null
    }

    private fun extractMangaNewsId(url: String, doc: org.jsoup.nodes.Document): String? {
        doc.selectFirst("#serie-config[data-news-id]")?.attr("data-news-id")?.let { return it }
        Regex("""newsid=(\d+)""").find(url)?.let { return it.groupValues[1] }
        Regex("""/(\d{6,10})-""").find(url)?.let { return it.groupValues[1] }
        return null
    }

    /** سيرفرات الفيلم من film_api.php */
    private suspend fun fetchFilmApi(newsId: String): Map<String, Map<String, String>> {
        val r = Http.fetch(
            base() + "/engine/ajax/film_api.php?id=$newsId",
            referer = base() + "/",
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest")
        )
        return runCatching {
            val obj = Json.parseToJsonElement(r.body).jsonObject
            val players = obj["players"]?.jsonObject ?: return emptyMap()
            players.entries.associate { (server, variants) ->
                server to runCatching {
                    variants.jsonObject.entries.associate { (lang, v) ->
                        lang to v.jsonPrimitive.content
                    }
                }.getOrDefault(emptyMap())
            }
        }.getOrDefault(emptyMap())
    }

    /** بيانات حلقات المسلسل: static/series/N.js مع بدائل مضادة للحجب */
    private suspend fun fetchSeriesData(newsId: String): Map<String, JsonElement> {
        val v = System.currentTimeMillis() / 30000
        val candidates = listOf(
            "/static/series/$newsId.js?v=$v",
            "/css/sr_$newsId.css?v=$v",
            "/font/sr_$newsId.woff2?v=$v",
            "/assets/poster_$newsId.json?v=$v",
            "/data/eps_$newsId.txt?v=$v",
            "/ep-data.php?id=$newsId&format=js&v=$v"
        )
        for (path in candidates) {
            val r = runCatching { Http.fetch(base() + path, referer = base() + "/") }.getOrNull()
            val body = r?.body?.trim().orEmpty()
            if (r != null && r.isOk && body.startsWith("{") && (body.contains("vostfr") || body.contains("\"vf\"") || body.contains("\"vfq\"") || body.contains("\"vff\""))) {
                return runCatching {
                    Json.parseToJsonElement(body).jsonObject
                }.getOrDefault(emptyMap())
            }
        }
        throw IllegalStateException("تعذر جلب بيانات حلقات المسلسل")
    }

    /** بيانات حلقات الأنمي من french-manga */
    private suspend fun fetchMangaEpisodes(newsId: String): Map<String, JsonElement> {
        val mb = mangaBase()
        val r = Http.fetch(
            "$mb/engine/ajax/manga_episodes_api.php?id=$newsId",
            referer = "$mb/",
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val body = r.body.trim()
        if (r.isOk && body.startsWith("{")) {
            return runCatching {
                Json.parseToJsonElement(body).jsonObject
            }.getOrDefault(emptyMap())
        }
        throw IllegalStateException("تعذر جلب بيانات حلقات الأنمي")
    }

    // ---------- التحليل ----------

    /** بطاقات القوائم: a.short-poster[href] مع alt=العنوان */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a.short-poster[href]")) {
            val href = a.absUrl("href")
            if (!href.startsWith("http") && !href.startsWith("/")) continue
            var url = if (href.startsWith("/")) {
                (if (pageUrl.contains("french-manga")) mangaBase() else base()) + href
            } else href
            // ★ v12 — توحيد شكل رابط العمل (dleCanonical)
            url = dleCanonical(url)
            if (out.containsKey(url)) continue
            val title = a.attr("alt").trim()
                .ifBlank { a.selectFirst("img")?.attr("alt")?.trim() ?: "" }
            if (title.isBlank() || title.endsWith("affiche")) continue
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:src")?.ifBlank { img.attr("abs:data-src") }
            val quality = a.parent()?.selectFirst("span.film-quality")?.text()?.trim()
            out[url] = CatalogItem(
                siteId = id,
                title = if (quality.isNullOrBlank() || quality == "HD") title
                else "$title [$quality]",
                url = url,
                posterUrl = poster?.takeIf { it.startsWith("http") },
                type = ItemType.MOVIE
            )
        }
        return out.values.toList()
    }

    /** نتائج بحث AJAX: div.search-item (onclick + img + .search-title) */
    private fun parseSearchItems(html: String, siteBase: String): List<CatalogItem> {
        val out = LinkedHashMap<String, CatalogItem>()

        // ★ v51 — نمط المسلسلات الجديد (قياس حي 2026-10-27): النتيجة
        //   صارت <div class='search-item search-series' onclick='showSeasons(this)'
        //   data-seasons='[{&quot;n&quot;:1,&quot;l&quot;:&quot;/15122382-antigang-saison-1-2025.html&quot;,
        //   &quot;p&quot;:&quot;poster…&quot;},…]'&gt; — لا location.href إطلاقاً، فكانت
        //   المسلسلات تسقط من البحث كلياً (لوغ v49: «Antigang Saison» صفر نتيجة
        //   والموقع يردها). نستخرج كل موسم منه كبطاقة مستقلة كما في تصفح الموقع.
        for (m in Regex(
            """<div class='search-item search-series'[^>]*data-seasons='([^']+)'[\s\S]*?<img src='([^']+)'[^>]*alt='([^']*)'"""
        ).findAll(html)) {
            val seasonsJson = m.groupValues[1]
                .replace("&quot;", "\"")
                .replace("&#039;", "'")
                .replace("&amp;", "&")
            val fallbackPoster = m.groupValues[2].takeIf { it.startsWith("http") }
            val name = m.groupValues[3].trim()
            if (name.isBlank()) continue
            runCatching {
                for (el in json.parseToJsonElement(seasonsJson).jsonArray) {
                    val o = el.jsonObject
                    val n = o["n"]?.jsonPrimitive?.content?.toIntOrNull() ?: continue
                    val l = o["l"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: continue
                    val p = o["p"]?.jsonPrimitive?.content?.takeIf { it.startsWith("http") }
                        ?: fallbackPoster
                    var url = if (l.startsWith("http")) l else siteBase + l
                    url = dleCanonical(url)
                    if (out.containsKey(url)) continue
                    out[url] = CatalogItem(
                        siteId = id,
                        title = "$name - Saison $n",
                        url = url,
                        posterUrl = p,
                        type = ItemType.SERIES
                    )
                }
            }
        }

        // النمط الأصلي للأفلام: onclick="location.href='…'" (ما زال حياً)
        for (m in Regex(
            """<div class='search-item' onclick="location\.href='([^']+)'[\s\S]*?<img src='([^']+)'\s+alt='([^']*)'[\s\S]*?class='search-title'>([^<]*)</div>"""
        ).findAll(html)) {
            var url = m.groupValues[1].let { if (it.startsWith("http")) it else siteBase + it }
            // ★ v12 — توحيد الشكل: نتائج البحث تصل /15140982-stormen.html
            //   بينما بطاقات التصفح /index.php?newsid=15140982 — وجهان لنفس
            //   العمل كانا يظهران عملين مختلفين (فحص الأصل + المفضلة + البحث
            //   الشامل) — قِيس حياً على «Stormen» (french-stream)
            url = dleCanonical(url)
            if (out.containsKey(url)) continue
            val title = m.groupValues[3].trim().ifBlank { m.groupValues[4].trim() }
            if (title.isBlank() || title.endsWith("affiche")) continue
            out[url] = CatalogItem(
                siteId = id,
                title = title,
                url = url,
                posterUrl = m.groupValues[2].takeIf { it.startsWith("http") },
                type = ItemType.MOVIE
            )
        }
        // احتياط: عناصر search-item بدون صورة
        if (out.isEmpty()) {
            for (m in Regex(
                """<div class='search-item' onclick="location\.href='([^']+)'"""
            ).findAll(html)) {
                var url = m.groupValues[1].let { if (it.startsWith("http")) it else siteBase + it }
                url = dleCanonical(url)
                out[url] = CatalogItem(
                    siteId = id, title = url.substringAfterLast('/')
                        .substringBefore(".html").substringAfter("-"),
                    url = url
                )
            }
        }
        return out.values.toList()
    }

    /**
     * ★★★ v12 — توحيد روابط DLE إلى الشكل القياسي index.php?newsid=N:
     * بطاقات التصفح تحمل /index.php?newsid=15140982 ونتائج البحث تحمل
     * /15140982-stormen.html (قِيس حياً) — بلا توحيد يظهر العمل الواحد
     * مرتين (بحث شامل/مفضلة/تحقق الأصل) ويكسر مقارنة "وجدنا الأصل".
     * الشكلان يفتحان نفس الصفحة على الموقع — التوحيد لا يغير السلوك.
     */
    private fun dleCanonical(raw: String): String {
        if (!raw.startsWith("http")) return raw
        return runCatching {
            val u = java.net.URI(raw)
            val m = Regex("""^/(\d+)-[^/]*\.html$""").find(u.path ?: "")
                ?: return raw
            val qs = if (u.rawQuery.isNullOrBlank()) "" else "?" + u.rawQuery
            "https://" + u.host + "/index.php?newsid=" + m.groupValues[1] + qs
        }.getOrDefault(raw)
    }

    /**
     * سيرفرات الفيلم — فلترة VF الصارمة:
     *  1) vf أو vfq أو vff (المفتاح الجديد 2026-10) صريح ⇒ VF مؤكد
     *  2) default بشرط ألا يطابق vostfr (تطابقه يعني أن نسخة
     *     السيرفر هي VOSTFR) وأن يملك الفيلم دليل VF
     *  (مفتاح vf/vfq/vff بأي سيرفر أو default≠vostfr بأي سيرفر)
     */
    private fun parseFilmPlayers(
        players: Map<String, Map<String, String>>,
        newsId: String
    ): List<VideoSource> {
        // دليل VF على مستوى الفيلم
        val hasVfEvidence = players.values.any { v ->
            v.containsKey("vf") || v.containsKey("vfq") || v.containsKey("vff") ||
                    (v["vostfr"] != null && v["default"] != null && v["default"] != v["vostfr"])
        }

        val out = ArrayList<VideoSource>()
        val seen = HashSet<String>()
        for ((server, variants) in players) {
            val serverLabel = SERVER_LABELS[server] ?: server.replaceFirstChar { it.uppercase() }

            val vfUrl: String? = when {
                variants["vf"]?.startsWith("http") == true -> variants["vf"]
                variants["vfq"]?.startsWith("http") == true -> variants["vfq"]
                variants["vff"]?.startsWith("http") == true -> variants["vff"]
                else -> {
                    val def = variants["default"]
                    val vost = variants["vostfr"]
                    when {
                        def == null || !def.startsWith("http") -> null
                        // السيرفر يعرض نسختين والمطلوب غير المترجمة
                        vost != null && def != vost -> def
                        // default = vostfr نفسها ⇒ استبعاد
                        vost != null -> null
                        // default وحدها — تُقبل فقط إن ثبت أن للفيلم نسخة VF
                        hasVfEvidence -> def
                        else -> null
                    }
                }
            }
            if (vfUrl == null || !seen.add(vfUrl)) continue

            out.add(
                VideoSource(
                    id = "fs:$newsId:$server",
                    label = serverLabel,
                    url = vfUrl,
                    kind = EmbedResolver.kindOf(vfUrl),
                    note = pageUrlFor(newsId)
                )
            )
        }
        return out
    }

    /** حلقات المسلسل/الأنمي — ★ v73 (طلب المستخدم الحرفي: «الأولوية تكون
     *  دائماً وابداً للنسخة vf وبعدها باقي النسخ اذا لم تجدها»): كانت
     *  الأرقام تُجمع من مفاتيح VF حصراً فكان كل عمل بلا مدبلجة (64% من
     *  تغذية الأنمي — قياس 2026-11-07) يرمي «لا تتوفر نسخة مدبلجة (VF)»
     *  رغم توفر حلقاته المترجمة، والأعمال ذات VF الجزئي تخفي بقية حلقاتها.
     *  الآن: الأرقام من كل النسخ (vf/vfq/vff + vostfr + vo) وكل حلقة
     *  تحمل في شذيتها نسختها الأولى المتاحة بالأولوية — VF أولاً دائماً */
    private fun parseSeriesEpisodes(
        newsId: String,
        data: Map<String, JsonElement>,
        siteBase: String
    ): List<EpisodeRef> {
        val numbers = TreeSet<Int>()
        for (lang in LANG_KEYS_PRIORITY) {
            data[lang]?.let { el ->
                runCatching {
                    el.jsonObject.keys.forEach { k -> k.toIntOrNull()?.let(numbers::add) }
                }
            }
        }
        val isManga = siteBase.contains("french-manga")
        return numbers.sorted().map { n ->
            val rawTitle = episodeInfo(data, n, "title")?.trim().orEmpty()
            val redundant = rawTitle.toIntOrNull() != null ||
                    Regex("""(?i)^épisode\s*-?\s*\d+$""").matches(rawTitle)
            // ★ v73 — نسخة هذه الحلقة: أول لغة متوفرة بالأولوية
            val lang = LANG_KEYS_PRIORITY.firstOrNull { l ->
                runCatching {
                    (data[l] as? kotlinx.serialization.json.JsonObject)
                        ?.containsKey(n.toString()) == true
                }.getOrDefault(false)
            } ?: "vf"
            val vostfrOnly = lang == "vostfr" || lang == "vo"
            val label = when {
                rawTitle.isBlank() || redundant ->
                    if (vostfrOnly) "الحلقة $n — مترجمة" else "الحلقة $n"
                else -> "الحلقة $n — $rawTitle" + if (vostfrOnly) " (مترجمة)" else ""
            }
            // وسم الأنمي داخل الشظية ليميز عند فك الحلقة
            val frag = buildString {
                append("#ep=$n")
                if (lang != "vf") append("&v=").append(lang)
                if (isManga) append("&src=fm")
            }
            EpisodeRef(
                number = n,
                label = label,
                url = "$siteBase/index.php?newsid=$newsId$frag"
            )
        }
    }

    /** ★ v73 — تسلسل اللغات بالأولوية: المدبلجة دائماً أولاً ثم المترجمة ثم الأصلية */
    private val LANG_KEYS_PRIORITY = listOf("vf", "vfq", "vff", "vostfr", "vo")

    /** ★ v73 — خريطة سيرفرات الحلقة بأولوية اللغة: vf→vfq→vff ثم السقوط
     *  إلى vostfr ثم vo (كل لغة تُسلّم سيرفراتها بأسمائها مع وسم اللغة) */
    private fun playerMapForEpisodeAny(
        data: Map<String, JsonElement>,
        epNum: Int
    ): List<Triple<String, String, String>> {
        for (lang in LANG_KEYS_PRIORITY) {
            val map = runCatching {
                data[lang]?.jsonObject?.get(epNum.toString())?.jsonObject
            }.getOrNull() ?: continue
            val entries = map.entries.mapNotNull { (server, v) ->
                runCatching { Triple(server, v.jsonPrimitive.content, lang) }.getOrNull()
            }.filter { it.second.startsWith("http") }
            if (entries.isNotEmpty()) return entries
        }
        return emptyList()
    }

    private fun episodeInfo(
        data: Map<String, JsonElement>,
        epNum: Int,
        field: String
    ): String? = runCatching {
        data["info"]?.jsonObject?.get(epNum.toString())?.jsonObject?.get(field)
            ?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun pageUrlFor(newsId: String) = "${base()}/index.php?newsid=$newsId"
}
