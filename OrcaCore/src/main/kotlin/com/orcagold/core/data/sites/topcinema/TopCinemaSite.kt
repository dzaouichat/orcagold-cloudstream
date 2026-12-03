package com.orcagold.core.data.sites.topcinema

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

/**
 * وحدة توب سينما (web.topcinema.io) — WordPress:
 *
 *  المسار المكتشف:
 *   /movies/ أو /series/ أو فئات الأنمي   (بطاقات div.Small--Box > a.recent--block)
 *   /movies/page/N/                        (ترقيم)
 *   /search/?query=…&type=all              (نفس البطاقات)
 *   فيلم   → {url}/watch/   صفحة المشاهدة: li.server--item[data-id][data-server]
 *   مسلسل → /series/{slug} صفحة تفاصيل: حلقات allepcont + مواسم allseasonss
 *   حلقة   → {url}/watch/   + شبكة حلقات جانبية
 *
 *  السيرفرات تُجلب عبر نقطة AJAX الداخلية:
 *   POST /wp-content/themes/movies2023/Ajaxat/Single/Server.php  {id, i}
 *   → HTML يحمل <iframe src="رابط المضيف">
 *   ثم يوزّعه EmbedResolver حسب عائلة المضيف:
 *   VideoTube/UpDown/Doodstream/Filelions/Firestream/StreamTape/Lulu/Mixdrop/Filemoon
 *
 * ★ v29 — AJAX على أصل صفحة المشاهدة نفسها لا نطاق القواعد: نتائج
 *   البحث على web.topcinema.io تُشير كلها إلى مرآة topcinema.film
 *   (قياس حي 2026-10-20)، ومعرفات التدوينات data-id من قاعدة المرآة —
 *   كان الـPOST يذهب إلى web.topcinema.io فيرد استجابة فارغة 64 بايت
 *   لكل سيرفر (لوغ الطبيب: حل السيرفرات 0/10 حرفياً) بينما نفس
 *   الـPOST إلى أصل الصفحة يرد iframe السيرفر فوراً (قياس مباشر).
 *   الآن يُخزّن أصل الصفحة داخل مفتاح السيرفر ويُستخدم للـPOST والمرجع.
 */
object TopCinemaSite : SiteModule {

    override val id = "topcinema"
    override val title = "1 · توب سيما"
    override val tagline = "أفلام ومسلسلات وأنمي"
    override val accentColor = 0xFFFF434C

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("anime_movies", "أنمي — أفلام"),
        BrowseTab("anime_series", "أنمي — مسلسلات"),
    )

    private val tabPaths = mapOf(
        "movies" to "/movies/",
        // أرشيف /series/ يعلق من الخادم — فئة المسلسلات أثبتت الاستقرار (مُرقّمة أيضاً)
        "series" to "/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a/",
        "anime_movies" to "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d9%86%d9%85%d9%8a-2/",
        "anime_series" to "/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d9%86%d9%85%d9%8a/",
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    // ★ v64 — هاجر الموقع: topcinema.film → topcinemaa.vip (301 قياس 2026-10-31)
    private fun base() = "https://" + (rules.domain.ifBlank { "topcinemaa.vip" })
    // ★ v29 — ajaxUrl() حُذفت: نقطة AJAX تُبنى الآن على أصل صفحة المشاهدة نفسها

    private val EPISODE_WORD = "%d8%a7%d9%84%d8%ad%d9%84%d9%82%d8%a9" // الحلقة

    private fun typeOf(url: String) = when {
        url.contains("/series/") -> ItemType.SERIES
        url.contains(EPISODE_WORD) || url.contains("الحلقة") -> ItemType.EPISODE
        else -> ItemType.MOVIE
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = tabPaths[tabId] ?: return emptyList()
        val url = if (page <= 1) base() + path
        else base() + path.trimEnd('/') + "/page/$page/"
        val r = Http.fetchWithRetry(url, base() + "/")
        return parseCards(r.body, url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList() // نتائج البحث بلا ترقيم
        val url = base() + "/search/?query=" +
                URLEncoder.encode(query, "UTF-8") + "&type=all"
        val r = Http.fetchWithRetry(url, base() + "/")
        return parseCards(r.body, url)
    }

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // النوع من بنية الرابط نفسه (أدق من النوع المحفوظ):
        // /series/ → صفحة مسلسل/موسم | غير ذلك → صفحة مشاهدة
        val isSeriesPage = item.url.contains("/series/")

        if (!isSeriesPage) {
            // فيلم أو حلقة → صفحة المشاهدة وفيها السيرفرات (+ حلقات جانبية)
            val watchUrl = item.url.trimEnd('/') + "/watch/"
            val r = Http.fetchWithRetry(watchUrl, base() + "/")
            val doc = Jsoup.parse(r.body, watchUrl)
            // ★ v29 — أصل صفحة المشاهدة نفسها (قد تكون مرآة غير نطاق القواعد)
            val pageOrigin = originOf(watchUrl)
            val servers = extractServers(doc, pageOrigin)
            if (servers.isNotEmpty()) {
                return DetailInfo(
                    item = item,
                    plot = plotOf(doc),
                    posterUrl = posterOf(doc) ?: item.posterUrl,
                    sources = servers,
                    episodes = extractEpisodes(doc),
                    isSeries = item.type == ItemType.EPISODE
                )
            }
        }

        // صفحة مسلسل: قد تكون صفحة موسم (حلقات allepcont مباشرة)
        // أو صفحة المسلسل الأم (مواسم allseasonss)
        val r = Http.fetchWithRetry(item.url, base() + "/")
        val doc = Jsoup.parse(r.body, item.url)

        // 1) حلقات مباشرة (صفحة موسم)
        val episodes = extractEpisodes(doc)
        if (episodes.isNotEmpty()) {
            return DetailInfo(
                item = item,
                plot = plotOf(doc),
                posterUrl = posterOf(doc) ?: item.posterUrl,
                episodes = episodes,
                isSeries = true
            )
        }

        // 2) مواسم — تُعرض كقائمة يفتح منها كل مومم على حلقاته
        val seasons = extractSeasons(doc)
        if (seasons.isNotEmpty()) {
            return DetailInfo(
                item = item,
                plot = plotOf(doc),
                posterUrl = posterOf(doc) ?: item.posterUrl,
                episodes = seasons,
                isSeries = true
            )
        }
        throw IllegalStateException("لم يُعثر على حلقات أو سيرفرات — جرّب عنواناً آخر")
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        // المورد يحمل مفتاح AJAX (postId|serverIndex|origin) داخل note
        // ★ v29 — origin أصل صفحة المشاهدة: معرفات التدوينات تتبع قاعدة
        //   بيانات المرآة التي جاءت منها الصفحة، والـPOST يجب أن يذهب إلى
        //   نفس الأصل (المفاتيح القديمة بصيغة جزأين تسقط إلى نطاق القواعد)
        val key = source.note ?: throw IllegalStateException("سيرفر توب سينما بلا مفتاح AJAX")
        val parts = key.split("|")
        if (parts.size < 2) throw IllegalStateException("مفتاح AJAX تالف")
        val postId = parts[0]
        val serverIndex = parts[1]
        val origin = parts.getOrNull(2)?.takeIf { it.startsWith("http") } ?: base()

        val embed = fetchServerEmbed(postId, serverIndex, origin)
        val kind = EmbedResolver.kindOf(embed)
        val embedSource = VideoSource(
            id = source.id,
            label = source.label,
            quality = source.quality,
            url = embed,
            kind = kind,
            ttlSeconds = null,
            note = origin + "/"
        )
        return EmbedResolver.resolve(embedSource, origin + "/")
    }

    /** ★ v29 — أصل الرابط (scheme://host) — مرايا الموقع تتعدد والـAJAX يتبع أصل صفحة المشاهدة نفسها */
    private fun originOf(url: String): String = runCatching {
        val u = java.net.URI(url)
        "${u.scheme}://${u.host}"
    }.getOrDefault(base())

    // ---------- التحليل ----------

    /** بطاقات div.Small--Box > a.recent--block (قوائم وبحث) */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("div.Small--Box a[href]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (!href.startsWith("http") || out.containsKey(href)) continue
            val fallbackTitle = a.selectFirst("h3.title")?.text()?.trim().orEmpty()
            val title = a.attr("title").ifBlank { fallbackTitle }.trim()
            if (title.isBlank()) continue
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:data-src")?.ifBlank { img.attr("abs:src") }?.takeIf {
                it.startsWith("http") && !it.contains("cover.jpg")
            }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = typeOf(href)
            )
        }
        return out.values.toList()
    }

    /**
     * سيرفرات صفحة المشاهدة: li.server--item[data-id][data-server]
     * نحفظ الثلاثي (postId, serverIndex, pageOrigin) في note ثم نجلب
     * الـ iframe وقت التشغيل — ★ v29 الأصل لازم لأن معرف التدوينة
     * صالح على قاعدة بيانات المرآة التي جاءت منها الصفحة حصراً.
     */
    private fun extractServers(doc: Document, pageOrigin: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = HashSet<String>()
        for (li in doc.select("li.server--item[data-id][data-server]")) {
            val postId = li.attr("data-id")
            val idx = li.attr("data-server")
            if (postId.isBlank() || idx.isBlank()) continue
            val key = "$postId|$idx|$pageOrigin"
            if (seen.contains(key)) continue
            seen.add(key)
            val name = li.selectFirst("span")?.text()?.trim()
                ?: ("سيرفر " + (idx.toIntOrNull()?.plus(1) ?: idx))
            out.add(
                VideoSource(
                    id = "tc:$key",
                    label = name,
                    url = pageOrigin + "/wp-content/themes/movies2023/Ajaxat/Single/Server.php",
                    kind = SourceKind.WEB, // مؤقت — يُستبدل برابط التضمين عند الحل
                    note = key
                )
            )
        }
        return out
    }

    /** POST AJAX → iframe src — ★ v29 على أصل صفحة المشاهدة نفسها (لا نطاق القواعد) */
    suspend fun fetchServerEmbed(postId: String, serverIndex: String, origin: String): String {
        val ajax = origin + "/wp-content/themes/movies2023/Ajaxat/Single/Server.php"
        val r = Http.postForm(
            ajax,
            mapOf("id" to postId, "i" to serverIndex),
            referer = origin + "/",
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest")
        )
        val doc = Jsoup.parse(r.body, ajax)
        val iframe = doc.selectFirst("iframe[src], iframe[litespeed-src], iframe[data-src]")
            ?: throw IllegalStateException("استجابة سيرفر فارغة من توب سينما")
        var src = iframe.attr("abs:src").orEmpty()
        if (!src.startsWith("http")) {
            val alt = iframe.attr("litespeed-src").ifBlank { iframe.attr("data-src") }
            src = if (alt.startsWith("http")) alt else ""
        }
        if (src.isBlank()) throw IllegalStateException("لم يصل iframe السيرفر من AJAX")
        return src
    }

    /**
     * حلقات: شبكة المشاهدة الجانبية (episodes--list--side) أو
     * قائمة حلقات صفحة الموسم (section.allepcont)
     */
    private fun extractEpisodes(doc: Document): List<EpisodeRef> {
        val seen = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("div.episodes--list--side a[href], section.allepcont a[href]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (!href.startsWith("http") || seen.containsKey(href)) continue
            val num = a.selectFirst("em")?.text()?.trim()?.toIntOrNull()
                ?: a.selectFirst("div.epnum")?.text()?.let {
                    Regex("(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()
                }
                ?: Regex("الحلقة[-_ ]*(\\d+)").find(a.text())?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("الحلقة[-_ ]*(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: (seen.size + 1)
            val label = "الحلقة $num"
            seen[href] = EpisodeRef(
                number = num,
                label = label,
                url = if (href.endsWith("/watch/")) href else href.trimEnd('/') + "/watch/"
            )
        }
        return seen.values.toList()
    }

    /**
     * مواسم صفحة المسلسل الأم: section.allseasonss
     * بطاقات Small--Box.Season مع epnum "الموسم N"
     */
    private fun extractSeasons(doc: Document): List<EpisodeRef> {
        val seen = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("section.allseasonss a[href], div.allseasonss a[href]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (!href.startsWith("http") || seen.containsKey(href)) continue
            val num = a.selectFirst("div.epnum")?.text()?.let {
                Regex("(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()
            }
                ?: Regex("الموسم[-_ ]*(\\d+)").find(a.text())?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("الموسم[-_ ]*(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: (seen.size + 1)
            seen[href] = EpisodeRef(
                number = num,
                label = "الموسم $num",
                url = href
            )
        }
        return seen.values.sortedBy { it.number }
    }

    private fun plotOf(doc: Document): String? =
        doc.selectFirst("div.story p")?.text()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.takeIf { it.isNotBlank() }

    private fun posterOf(doc: Document): String? =
        doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }
}
