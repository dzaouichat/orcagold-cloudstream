package com.orcagold.core.data.sites.myseed
import com.orcagold.core.shim.Base64Shim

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
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * ★ المصدر 14 — ماي سيد (m.myseed.pics) — قياس حي 2026-10-11:
 *
 * البنية المُقاسة (ووردبريس بقالب MySeed/ArabSeed Cinema V5 —
 * بلا أي حماية، كل الطلبات 200 مباشرة حتى من مراكز البيانات):
 *  - البطاقات: a.movie__block / a.series__block —
 *      h3 (العنوان) + img[data-src] (بوستر lazy) + div.__quality (جودة)
 *  - القوائم:
 *      /recently/                        → أحدث الإضافات (40 بطاقة)
 *      /movies/                          → أرشيف كل الأفلام (180 بطاقة، بلا ترقيم)
 *      /category/foreign-movies/page/N/  → أفلام أجنبية (ترقيم عميق مُقاس)
 *      /category/foreign-series/page/N/  → أحدث حلقات المسلسلات الأجنبية (حتى 643 صفحة)
 *      /category/animation-movies/page/N/→ أفلام أنمي وكرتون
 *      /category/cartoon-series/page/N/  → مسلسلات كرتون
 *    ⚠ /movies/ و/series/ صفحات أرشيف ثابتة — /series/ فارغة فعلياً
 *      (قياس: error__box) فاستُبعدت، و/movies/ تعاد للصفحة الأولى فقط.
 *  - البحث: /?s={q} مُرقّم بـ&page=N (قياس: صيغة /page/2/?s= ترد 400
 *      أما /?s=&page=2 فترد 200 بنتائج مختلفة).
 *  - صفحة العمل (فيلم-… / مسلسل-…-sN-epsM):
 *      og:title / og:image / og:description للوسوم.
 *      زر «مشاهدة الآن» → صفحة مشاهدة مستقلة {url}watch/.
 *
 * صفحة المشاهدة (المُقاسة بالكامل):
 *  - سيرفرات المشاهدة: li[data-link][data-qu][data-server-name]
 *      [data-direct-arabseed] داخل ul.servers__list — المجموعة
 *      الافتراضية 480p موجودة في الـHTML مباشرة (4 سيرفرات قياساً).
 *  - تبديل الجودات (480/720/1080) يعمل بـAJAX داخلي مُقاس فعلياً:
 *      POST {base}/get__quality__servers/  ← post_id, quality, csrf_token
 *      POST {base}/get__watch__server/     ← post_id, quality, server, csrf_token
 *        → JSON {"type":"success","server":"<رابط التضمين أو /vids.php?t=...>"}
 *      post_id من li[data-post]، وcsrf__token من سطر main__obj في الصفحة.
 *  - السيرفر المباشر (سيرفر ماي سيد المباشر — data-direct-arabseed="1"):
 *      1) /vids.php?t={token} صفحة غلاف فيها iframe واحد:
 *         https://d.myseed.tv/player-gateway.php?src=myseed&front=…&t=…
 *      2) صفحة البوابة videojs فيها <source src="https://…cdn.makeup/d/{hash}/video.mp4">
 *         — MP4 مباشر عالي الجودة (قياس: 2.07GB لجودة 1080).
 *      3) الملف يطلب مرجع https://d.myseed.tv/ حصراً (قياس: بلا مرجع 403،
 *         بمرجع 206) — يُثبَّت في ترويسات الرابط النهائي.
 *  - السيرفرات الخارجية: /vid/?id={base64} → فكها يعطي التضمين الحقيقي:
 *      vidara.to (عائلة Vidara) / bysezejataos.com (عائلة Byse → WebView)
 *      voe.sx (عائلة Voe → WebView) — كلها عبر الموزّع الموحد.
 */
object MySeedSite : SiteModule {

    override val id = "myseed"
    override val title = "22 · ماي سيد"
    override val tagline = "أفلام ومسلسلات وأنمي أجنبية مترجمة"
    override val accentColor = 0xFFE51E26

    override val browseTabs = listOf(
        BrowseTab("recent", "أحدث الإضافات"),
        BrowseTab("movies", "كل الأفلام"),
        BrowseTab("foreign_movies", "أفلام أجنبية"),
        BrowseTab("foreign_series", "مسلسلات أجنبية"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("anime_movies", "أفلام أنمي"),
        BrowseTab("cartoon_series", "مسلسلات كرتون"),
    )

    /** مسارات القوائم — أرشيفات ثابتة تُجاب للصفحة الأولى فقط */
    private val archiveTabs = mapOf(
        "recent" to "/recently/",
        "movies" to "/movies/",
        // ★ v52 — قالب ماي سيد الجديد (as-comeback-2026): أرشيف المسلسلات
        //   /series/ صار معموراً ببطاقات innov-series-card (روابط /selary/ —
        //   قياس 2026-10-28: 111 بطاقة) بعد أن كان فارغاً فعلياً في القديم
        "series" to "/series/",
    )

    /** أقسام مُرقّمة /page/N/ */
    private val categoryTabs = mapOf(
        "foreign_movies" to "/category/foreign-movies/",
        "foreign_series" to "/category/foreign-series/",
        "anime_movies" to "/category/animation-movies/",
        "cartoon_series" to "/category/cartoon-series/",
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() =
        "https://" + (rules.domain.ifBlank { "m.myseed.tv" }).trimEnd('/')

    private fun home() = base() + "/"

    // ═══════════════════════════════════════════════════════════
    //  القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val url = when {
                // أرشيف ثابت — بلا ترقيم (قياس)
                archiveTabs.containsKey(tabId) -> {
                    if (page > 1) return@withContext emptyList()
                    base() + archiveTabs[tabId]
                }
                categoryTabs.containsKey(tabId) -> {
                    val p = categoryTabs[tabId]
                    if (page > 1) "${base()}${p}page/$page/" else "${base()}$p"
                }
                else -> return@withContext emptyList()
            }
            val html = runCatching { Http.fetch(url, referer = home()).body }.getOrDefault("")
            parseCards(html)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            // ★ v73 — قياس 2026-11-07: صيغة /?s= صارت توجّه 301 إلى
            //   /find/?word= ويسقط معامل الصفحة أثناء التوجيه (و/find/…
            //   &page=2 يرد 404) — نطلب الصيغة الجديدة مباشرة بصفحة واحدة
            if (page > 1) return@withContext emptyList()
            val url = base() + "/find/?word=" + URLEncoder.encode(query.trim(), "UTF-8")
            val html = runCatching { Http.fetch(url, referer = home()).body }.getOrDefault("")
            parseCards(html)
        }

    /** فك بطاقات a.movie__block / a.series__block من أي صفحة قائمة/بحث
     *  ★ v52 — وبطاقات innov-series-card من قالب as-comeback-2026 الجديد
     *  (قياس 2026-10-28): div.innov-series-card > a[href] >
     *  div.card-media > img[src][alt] + h3 — روابطها /selary/ مسلسلات */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a.movie__block, a.series__block")) {
            val href = a.attr("abs:href").trim()
            if (!isItemUrl(href)) continue
            val title = a.selectFirst("h3")?.text()?.trim()?.ifBlank { null }
                ?: a.attr("title").trim().ifBlank { null }
                ?: continue
            // البوستر lazy: data-src أولاً ثم src
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:data-src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("abs:src")?.takeIf { it.isNotBlank() }
            val quality = a.selectFirst("div.__quality")?.text()?.trim()?.ifBlank { null }
            // ★ v1.2.1 — بطاقة واحدة لكل عمل: بطاقات الأقسام كلها حلقات
            // (-sN-epsM) فتتكرر بطاقة المسلسل مرة لكل حلقة بلا تمييز —
            // المفتاح = رابط الحلقة بعد شطف لاحقة -sN-epsM، وتُحجز أول
            // بطاقة (الأحدث) لكل عمل وحده
            // ★ V1.0.42 — الصيغة الطويلة تُجمَّع أيضاً: «…-الموسم-X-الحلقة-N-…»
            //   تُشطف لاحقة الحلقة لتتكرر بطاقة واحدة للعمل لا لكل حلقة
            val key = if (typeOf(href) == ItemType.EPISODE)
                href.replace(Regex("""-s\d+-eps\d+/?$"""), "/")
                    .replace(Regex("""-الحلقة-[^/]+/?$"""), "/")
            else href
            if (!out.containsKey(key)) {
                out[key] = CatalogItem(
                    siteId = id,
                    title = title,
                    url = href,
                    posterUrl = poster,
                    type = typeOf(href),
                    note = quality
                )
            }
        }
        // ★ v52 — بطاقات المسلسلات بالقالب الجديد (innov-series-card):
        // روابط selary تفتح صفحة سلسلة detailSelary (مواسم + حلقات)
        for (card in doc.select("div.innov-series-card")) {
            val a = card.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim().substringBefore("#")
            if (!href.startsWith("http") || !href.contains("/selary/")) continue
            if (out.containsKey(href)) continue
            val img = a.selectFirst("img")
            val title = a.selectFirst("h3")?.text()?.trim()?.ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: a.attr("title").trim().ifBlank { null }
                ?: continue
            val poster = img?.attr("abs:data-src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("abs:src")?.takeIf { it.isNotBlank() }
            val quality = card.selectFirst(".badge-quality")?.text()?.trim()?.ifBlank { null }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = ItemType.SERIES,
                note = quality
            )
        }
        return out.values.toList()
    }

    /** هل الرابط بطاقة عمل حقيقية (فيلم/مسلسل/حلقة)؟ */
    private fun isItemUrl(url: String): Boolean {
        if (!url.startsWith("http")) return false
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        if (!host.contains("myseed")) return false
        val path = runCatching { URI(url).path ?: "" }.getOrDefault("")
        // استبعاد الصفحات الداخلية (تصنيفات/أقسام/ممثلين/صفحات عامة)
        val excluded = listOf("/category/", "/actor/", "/escritor/", "/director/", "/selary/",
            "/movies/", "/series/", "/recently/", "/trend/", "/main/", "/login", "/register")
        if (excluded.any { path.startsWith(it) }) return false
        // بطاقات العمل: فيلم-… أو مسلسل-… أو عرض-…
        val decoded = runCatching { java.net.URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
        return decoded.contains("فيلم") || decoded.contains("مسلسل") ||
            decoded.contains("عرض") || decoded.contains("انمي") || decoded.contains("أنمي")
    }

    private fun typeOf(url: String): ItemType = when {
        // قياس: حلقات المسلسلات سطرها -s1-eps1 (بأي ترتيب أرقام)
        Regex("""-s\d+-eps\d+""").containsMatchIn(url) -> ItemType.EPISODE
        // ★ V1.0.42 — الصيغة الطويلة المعرّبة (صفحات selary الجذرية
        //   تسرد بها الحلقات): …-الموسم-X-الحلقة-N-…
        url.contains("-الحلقة-") || url.contains("%d8%a7%d9%84%d8%ad%d9%84%d9%82%d8%a9-") -> ItemType.EPISODE
        url.contains("مسلسل") || url.contains("%d9%85%d8%b3%d9%84%d8%b3%d9%84") -> ItemType.SERIES
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    //  صفحة التفاصيل — ★ v1.2.1 تدقيق المواسم والحلقات (طلب المستخدم:
    //  «التدقيق في ارقام حلقات المسلسلات و المواسم لانها لا تظهر لي
    //  ولا يمكنني ان افرق بينها»)
    //
    //  البنية المُقاسة حياً (2026-10-12):
    //   • بطاقات الأقسام كلها صفحات حلقات (-sN-epsM) — أحدث حلقة
    //     لكل مسلسل، فتتكرر بطاقات العمل بلا تمييز في القوائم.
    //   • كل عمل له صفحة سلسلة /selary/مسلسل-{slug}-مترجم/ وفيها
    //     روابط مواسمه /selary/مسلسل-{slug}-الموسم-{ترتيب}-مترجم/.
    //   • صفحة الموسم تسرد حلقاته كاملة (مسلسل-…-sN-eps1..M).
    //  لذا detail() يعالج ثلاث حالات:
    //   ① صفحة حلقة → سيرفرات المشاهدة + بطاقات مواسم العمل
    //     (من روابط selary داخل الصفحة) + حلقات موسمها كاملة.
    //   ② صفحة سلسلة بلا «الموسم» → بطاقات كل المواسم.
    //   ③ صفحة موسم → حلقاته كاملة + بطاقات المواسم الشقيقة.
    //  ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val decoded = decodeUrl(item.url)
            if (decoded.contains("/selary/")) detailSelary(item, decoded)
            else detailWatchable(item)
        }

    /** فك ترميز %XX في الرابط إلى نص عربي مقروء */
    private fun decodeUrl(url: String): String =
        runCatching { java.net.URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)

    /** slug العمل الأساسي من أي رابط عمل/سلسلة (بلا لاحقات الحلقة/الموسم/مترجم)
     *  ★ V1.0.42 — أُعيد بناؤه بعد قياس فشل مزدوج (سجل smgm2nt):
     *  ① صفحات selary الموسمية كانت تُخلف base ناقصاً: رابط
     *    «مسلسل-X-الموسم-الاول-مترجم» كان يزيل «-مترجم» أولاً ثم
     *    يعجز عن إزالة «-الموسم-الاول» (لم يعد آخر مقطع) فيبقى
     *    base=«مسلسل-X-الموسم-الاول» — فلا يطابق روابط حلقاته
     *    («مسلسل-X-الموسم-الاول-الحلقة-2») وتُسقط كلها (لوغ:
     *    «1 حلقة · 0 سيرفر» ثم «لا توجد حلقات مدرجة»).
     *  ② روابط الحلقات الطويلة «…-الموسم-الاول-الحلقة-1-الاولي-م»
     *    لم يكن يُزال منها مقطع الحلقة إطلاقاً.
     *  المنهج الجديد: تقطيع المسار على الشرطات وحذف المقاطع من
     *  النهاية رجعياً ما دامت من عائلة اللواحق (مترجم/مدبلج/م/
     *  كامل/الحلقة-…/الموسم-…) — لا اعتماد على ترتيب بعينه
     */
    private fun seriesBase(decodedUrl: String): String {
        // ★ V1.0.43 — فك الترميز أولاً: روابط selary تصل أحياناً مرمّزة
        //   %XX كاملة (قياس سجل smhpdt3: بطاقات القائمة تحمل العربية
        //   الخام، لكن روابط المواسم المستخرجة من HTML مرمّزة) —
        //   استخراج slug بلا فك ترك base سلسلة رموز لا تطابق أي
        //   رابط حلقة فسقطت كل الحلقات (لوغ: «3 حلقة» = المواسم فقط)
        val unenc = decodeUrl(decodedUrl)
        val path = Regex("""/selary/([^/]+)/?$""").find(unenc)
            ?.groupValues?.get(1)
            ?: Regex("""/([^/]+?)/?$""").find(unenc)?.groupValues?.get(1)
            ?: unenc
        // الصيغة القصيرة أولاً: -sN-epsM لاحقة واحدة صريحة
        var t = path.replace(Regex("""-s\d{1,2}-eps\d{1,4}$"""), "")
        // ثم تقليم مقاطع الذيل اللواحق واحدة تلو الأخرى
        while (true) {
            val t2 = t
                .replace(Regex("""-(?:مترجم|مدبلج|م|كامل|كاملة|مكتملة|اونلاين)$"""), "")
                // مقطع حلقة: الحلقة-N-[صفيه عربية مقطوعة أو كاملة]
                .replace(Regex("""-الحلقة-[^/]+$"""), "")
                // مقطع موسم: الموسم-N أو الموسم-<ترتيب عربي> (وقد يقطعه الموقع: «الحادية»)
                .replace(Regex("""-الموسم-[^/]+$"""), "")
            if (t2 == t) break
            t = t2
        }
        return t
    }

    /**
     * ① صفحة حلقة/فيلم — سيرفرات المشاهدة، وإن كانت حلقة أُضيفت
     * بطاقات مواسم العمل وحلقات موسمها كاملة (مقاسة من صفحة الحلقة
     * نفسها ومن صفحة selary الموسم).
     *  ★ v50 — مؤشر الحلقة من الصيغتين: القصيرة -sN-epsM والطويلة
     *  المعرّبة «الموسم-الثاني-الحلقة-4-الرابعة» (صفحات selary الجذرية
     *  تسرد حلقاتها بالطويلة — كانت غائبة فلا موسم إلا الجاري)
     */
    private suspend fun detailWatchable(item: CatalogItem): DetailInfo {
        // صفحة العمل نفسها — للوسوم (بوستر/قصة/عنوان)
        val html = runCatching { Http.fetch(item.url, referer = home()).body }.getOrDefault("")
        var title = item.title
        var poster = item.posterUrl
        var plot: String? = null
        if (html.isNotBlank()) {
            val doc = Jsoup.parse(html, item.url)
            title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.substringBefore("|")?.ifBlank { null } ?: item.title
            poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() } ?: item.posterUrl
            plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
        }

        // صفحة المشاهدة — سيرفرات كل الجودات
        val watchUrl = item.url.trimEnd('/') + "/watch/"
        val sources = fetchWatchSources(watchUrl)

        // حلقة؟ ← مواسم العمل وحلقات موسمها (الصيغة القصيرة أو الطويلة)
        val dec = decodeUrl(item.url)
        val idx = Regex("""-s(\d{1,2})-eps(\d{1,4})(?:/|\?|$)""").find(dec)?.let { m ->
            (m.groupValues[1].toIntOrNull() to m.groupValues[2].toIntOrNull())
                .takeIf { it.first != null && it.second != null }
        } ?: run {
            // ★ v50 — الصيغة الطويلة: مسلسل-…-الموسم-الثاني-الحلقة-4-الرابعة
            val label = dec.trimEnd('/').substringAfterLast('/').replace('-', ' ')
            val sn = com.orcagold.core.data.TitleCleaner.seasonOf(label)
            val en = com.orcagold.core.data.TitleCleaner.episodeOf(label)
            if (sn != null && en != null) sn to en else null
        }
        var refs: List<EpisodeRef> = emptyList()
        if (idx != null && html.isNotBlank()) {
            val curSeason = idx.first
            val base = seriesBase(dec)
            // مواسم العمل: من روابط selary في صفحة الحلقة، ثم تُكمَل من
            // صفحة selary الموسم نفسها (فيها روابط كل المواسم الشقيقة —
            // قياس: صفحة الموسم الثاني تسرد الموسم الأول أيضاً)
            // ★ v50 — المفتاح رقم الموسم لا رابطه: الموقع يخلط الدومينات
            // (myseed.pics/myseed.tv) وصيغ الروابط للموسم نفسه فيظهر
            // «الموسم 2» مرتين ويكرر أرقام حلقاته (لوغ v49: 1,2,2,2)
            val seasons = LinkedHashMap<Int, EpisodeRef>()
            for (r in seasonRefsFrom(html, base, excludeUrl = null)) seasons.putIfAbsent(r.number, r)
            // حلقات الموسم الحالي — كاملة من صفحة selary الموسم
            val curSelary = seasons.values.firstOrNull { it.number == curSeason }?.url
                ?: rootSelaryFrom(html, base)
            var eps: List<EpisodeRef> = emptyList()
            if (curSelary != null) {
                val data = selaryData(curSelary, base)
                for (r in data.first) seasons.putIfAbsent(r.number, r)
                eps = data.second
            }
            if (eps.isEmpty()) eps = siblingEpisodesFrom(html, base)
            refs = seasons.values.sortedBy { it.number } + eps
        }

        return DetailInfo(
            item = item.copy(title = title, posterUrl = poster),
            plot = plot,
            posterUrl = poster,
            episodes = refs,
            sources = sources,
            // بطاقات الحلقات (-s1-eps1) تعمل كصفحة مشاهدة مباشرة
            isSeries = false
        )
    }

    /**
     * ②③ صفحات selary — سلسلة العمل (بطاقات مواسمه) أو موسم (حلقاته
     * كاملة + مواسمه الشقيقة).
     */
    private suspend fun detailSelary(item: CatalogItem, decoded: String): DetailInfo {
        val base = seriesBase(decoded)
        var (seasons, epsAll) = selaryData(item.url, base)
        // ★ V1.0.44 — إنقاذ متعدد المسارات عند فراغ النتيجة كلياً:
        //   مسار أ: صفحة السلسلة الأم (إن كنا في صفحة موسم)
        //   مسار ب: إعادة جلب no-store وإعادة التحليل
        //   مسار ج: صفحة السلسلة بصيغة -مترجم (بديل معروف للقالب)
        if (seasons.isEmpty() && epsAll.isEmpty()) {
            com.orcagold.core.diag.Diag.w(
                com.orcagold.core.diag.Diag.Cat.PARSE, id,
                "selary فارغة — بدء مسارات الإنقاذ", "base=$base · url=${item.url}"
            )
            // مسار أ: السلسلة الأم
            runCatching {
                val root = "https://m.myseed.tv/selary/$base/"
                if (decodeUrl(root).trimEnd('/') != decodeUrl(item.url).trimEnd('/')) {
                    val d = selaryData(root, base)
                    if (d.first.isNotEmpty() || d.second.isNotEmpty()) {
                        seasons = d.first; epsAll = d.second
                    }
                }
            }
        }
        if (seasons.isEmpty() && epsAll.isEmpty()) {
            runCatching {
                val alt = "https://m.myseed.tv/selary/$base-مترجم/"
                if (decodeUrl(alt).trimEnd('/') != decodeUrl(item.url).trimEnd('/')) {
                    val d = selaryData(alt, base)
                    if (d.first.isNotEmpty() || d.second.isNotEmpty()) {
                        seasons = d.first; epsAll = d.second
                    }
                }
            }
        }
        // ★ V1.0.42 — صفحة الموسم تعرض حلقات موسمها فقط: صفحات الموقع
        //   تحمل ودجت «أحدث الحلقات» (حلقات أعمال/مواسم أخرى) كانت
        //   تتسرب لقائمة الحلقات (قياس 9-1-1 موسم 4: حلقة s10e5 دخيلة)
        val pageSeason = seasonPageOf(item.url)
        val eps = if (pageSeason != null) epsAll.filter { it.season == pageSeason }
                  else epsAll

        return DetailInfo(
            item = item.copy(title = item.title),
            posterUrl = item.posterUrl,
            // صفحة الموسم: حلقاته + مواسمه الشقيقة؛ صفحة السلسلة: مواسمه وآخر حلقاته
            episodes = seasons + eps,
            sources = emptyList(),
            isSeries = true,
            sourcesNote = if (seasons.isEmpty() && eps.isEmpty())
                "لا توجد حلقات مدرجة لهذا العمل في المصدر حالياً" else null
        )
    }

    /** بطاقات مواسم العمل من روابط selary في صفحة ما — مسلسل-{base}-الموسم-{ترتيب}-مترجم
     *  ★ v50 — التجميع برقم الموسم (لا بالرابط): الموقع يخدم الموسم نفسه
     *  بصيغتين/دومينين مختلفين (myseed.pics/myseed.tv) فالتجميع بالرابط
     *  أنتج «الموسم 2» مكرراً في الواجهة وخلط أرقامه بحلقاته (لوغ v49) */
    private fun seasonRefsFrom(html: String, base: String, excludeUrl: String?): List<EpisodeRef> {
        val out = LinkedHashMap<Int, EpisodeRef>()
        val excl = excludeUrl?.let { decodeUrl(it).trimEnd('/') }
        for (m in Regex("""href="(https?://[^"]*?/selary/([^"]+?))"""").findAll(html)) {
            val href = m.groupValues[1]
            // ★ V1.0.43 — استبعاد روابط المشاركة: تيليجرام/واتساب/فيسبوك
            //   تحمل رابط selary كاملاً داخل معامل url= فكانت تُصطاد
            //   كبطاقة موسم — والضغط عليها يفتح تيليجرام بلا حلقات
            //   (قياس سجل smhpdt3: GET telegram.me/share/url?...)
            if (SHARE_HOST_RX.containsMatchIn(href)) continue
            val slug = decodeUrl(m.groupValues[2]).trimEnd('/')
            if (!slug.contains("$base-")) continue           // عمل آخر (ودجت الأكثر بحثاً)
            if (!slug.contains("-الموسم-")) continue          // صفحة السلسلة الأم لا موسم
            if (slug.contains("/page/")) continue
            if (excl != null && decodeUrl(href).trimEnd('/') == excl) continue
            // الترتيب العربي من الـslug (الموسم-الثاني → 2) ثم الرقمي
            val label = slug.replace('-', ' ')
            val sn = com.orcagold.core.data.TitleCleaner.seasonOf(label)
                ?: Regex("""-الموسم-(\d{1,2})""").find(slug)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            out.putIfAbsent(sn, EpisodeRef(
                number = sn,
                label = "الموسم $sn",
                url = href,
                season = sn
            ))
        }
        return out.values.sortedBy { it.number }
    }

    /** ★ V1.0.42 — رقم موسم صفحة selary من رابطها (إن كانت صفحة موسم) */
    private fun seasonPageOf(selaryUrl: String): Int? {
        val dec = decodeUrl(selaryUrl)
        val slug = dec.trimEnd('/').substringAfterLast('/')
        val m = Regex("""-الموسم-([^/]+)$""").find(slug) ?: return null
        val tail = m.groupValues[1]
        tail.toIntOrNull()?.let { return it }
        return com.orcagold.core.data.TitleCleaner.seasonOf(
            slug.replace('-', ' ').substringBeforeLast(' ') + " الموسم " + tail.replace('-', ' ')
        ) ?: com.orcagold.core.data.TitleCleaner.seasonOf("الموسم " + tail)
    }

    /** رابط صفحة السلسلة الأم (بلا الموسم) من صفحة الحلقة — احتياط جلب الحلقات */
    private fun rootSelaryFrom(html: String, base: String): String? {
        for (m in Regex("""href="(https?://[^"]*?/selary/([^"]+?))"""").findAll(html)) {
            if (SHARE_HOST_RX.containsMatchIn(m.groupValues[1])) continue
            val slug = decodeUrl(m.groupValues[2]).trimEnd('/')
            if (slug == base || slug == "$base-مترجم") return m.groupValues[1]
        }
        return null
    }

    /** حلقات ومواسم صفحة selary — صفحات مترقية تُتابع حتى تتوقف (تدقيق كامل)
     *  ★ v50 — التجميع برقم الموسم و(موسم+رقم) للحلقة: التجميع بالرابط
     *  سمح لتعدد صيغ رابط الحلقة نفسها بالتسلل تكراراً */
    private suspend fun selaryData(
        selaryUrl: String,
        base: String
    ): Pair<List<EpisodeRef>, List<EpisodeRef>> {
        val seasons = LinkedHashMap<Int, EpisodeRef>()
        val eps = LinkedHashMap<String, EpisodeRef>()
        var page = 1
        while (page <= 4) {
            val url = if (page == 1) selaryUrl else selaryUrl.trimEnd('/') + "/page/$page/"
            // ★ V1.0.45 — عبر كاسر البوابة الإعلانية (قياس smopwea:
            //   صفحات سليمة 165KB+ تُستبدل أحياناً ببوابة بلا أي href)
            val html = runCatching { Http.fetchSkippingAdGate(url, referer = home()).body }.getOrNull() ?: break
            if (html.isBlank()) break
            val before = eps.size
            // ★ V1.0.44 — تشخيص صفحة بلا حلقات: يسجل عدّاد الروابط الخام
            //   وعينة HTML — يفضح أي اختلاف بين ما يراه الجهاز والمرجع
            if (page == 1) {
                val rawEps = Regex("""-s\d{1,2}-eps\d{1,4}""").findAll(html).count()
                if (rawEps == 0) {
                    com.orcagold.core.diag.Diag.w(
                        com.orcagold.core.diag.Diag.Cat.PARSE, id,
                        "بصمة selary بلا حلقات — عينة HTML",
                        "href=${Regex(""""href=""""").findAll(html).count()} · طول=${html.length} · عينة=${html.take(400).replace("\n", " ")}"
                    )
                }
            }
            // المواسم الشقيقة (صفحة 1 تكفي — تكرار الروابط لا يضر بالتمييز)
            for (r in seasonRefsFrom(html, base, excludeUrl = selaryUrl)) {
                seasons.putIfAbsent(r.number, r)
            }
            for (er in siblingEpisodesFrom(html, base)) {
                eps.putIfAbsent("s${er.season ?: 1}-e${er.number}", er)
            }
            // لا صفحة تالية معلنة أو لا جديد → توقف
            val hasNext = html.contains("/page/${page + 1}/")
            if (!hasNext || eps.size == before) break
            page++
        }
        return seasons.values.sortedBy { it.number } to
            eps.values.sortedWith(compareBy({ it.season ?: 1 }, { it.number }))
    }

    /** روابط حلقات العمل في صفحة ما — الموسم والرقم من الرابط
     *  ★ v50 — التجميع بمفتاح (موسم، رقم) لا بالرابط + دعم الصيغة الطويلة
     *  المعربة «الموسم-الأول-الحلقة-1-الأولى» — صفحات selary الجذرية
     *  تسرد حلقات كل المواسم بها حصراً فكانت تغيب كلياً (لا حلقات إلا
     *  للموسم الجاري — قياس maigret: حلقات موسم 1 لم تكن مرئية) */
    private fun siblingEpisodesFrom(html: String, base: String): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        // ★ v73 — توحيد الهمزات في مطابقة سلاگ العمل (قياس «حب أسود»:
        //   حلقات 1–21 بسلاگ «حب-أسود» و22–25 «حب-اسود» فكانت الأربع تُسقط)
        val baseN = normSlug(base)
        for (m in Regex("""href="(https?://[^"]*?/[^"]*?-s(\d{1,2})-eps(\d{1,4})/?)""""").findAll(html)) {
            val href = m.groupValues[1]
            val dec = decodeUrl(href)
            if (!normSlug(dec).contains("$baseN-")) continue
            val sn = m.groupValues[2].toIntOrNull() ?: continue
            val en = m.groupValues[3].toIntOrNull() ?: continue
            out.putIfAbsent("s$sn-e$en", EpisodeRef(
                number = en,
                label = "الحلقة $en",
                url = href,
                season = sn
            ))
        }
        // الصيغة الطويلة — روابط عربية مرمّزة %XX في المصدر تُفك أولاً
        for (m in Regex("""href="(https?://[^"]+)""""").findAll(html)) {
            val href = m.groupValues[1]
            if (href.contains("/selary/") || href.contains("/page/")) continue
            if (SHARE_HOST_RX.containsMatchIn(href)) continue
            val dec = decodeUrl(href)
            if (!normSlug(dec).contains("$baseN-")) continue
            if (!dec.contains("الموسم-") || !dec.contains("الحلقة-")) continue
            val label = dec.trimEnd('/').substringAfterLast('/').replace('-', ' ')
            val sn = com.orcagold.core.data.TitleCleaner.seasonOf(label) ?: continue
            val en = com.orcagold.core.data.TitleCleaner.episodeOf(label) ?: continue
            out.putIfAbsent("s$sn-e$en", EpisodeRef(
                number = en,
                label = "الحلقة $en",
                url = href,
                season = sn
            ))
        }
        return out.values.toList()
    }

    /** ★ V1.0.43 — نطاقات المشاركة الاجتماعية: روابطها تحمل روابط
     *  الموقع داخل معامل url= فلا يجوز اصطيادها كبطاقات/مواسم */
    private val SHARE_HOST_RX = Regex(
        """telegram\.(?:me|to)/|wa\.me/|whatsapp://|facebook\.com/sharer|twitter\.com/intent|x\.com/intent|t\.me/""",
        RegexOption.IGNORE_CASE
    )

    /** ★ v73 — توحيد أشكال الألف (أ/إ/آ ← ا) لمطابقة سلاگات تكتبها
     *  المواقع بصيغتين مختلفتين لنفس العمل */
    private fun normSlug(s: String): String =
        s.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')

    /** معلومات صفحة المشاهدة المُستخرجة */
    private data class WatchInfo(
        val postId: String,
        val csrf: String,
        /** الجودات المعلنة بالترتيب (480/720/1080 قياساً) */
        val qualities: List<String>,
        /** سيرفرات الـHTML الافتراضية (مجموعة الجودة الأولى) */
        val staticServers: List<StaticServer>
    )

    private data class StaticServer(
        val link: String,
        val quality: String,
        val name: String,
        val isDirect: Boolean
    )

    private fun parseWatchPage(html: String): WatchInfo? {
        if (html.isBlank()) return null
        val postId = Regex("""data-post="(\d+)"""").find(html)?.groupValues?.get(1)
            ?: return null
        val csrf = Regex("""csrf__token["']?\s*[:=]\s*["']([a-f0-9]{6,32})["']""")
            .find(html)?.groupValues?.get(1).orEmpty()
        // الجودات المعلنة بترتيب ظهورها (480 ثم 720 ثم 1080 قياساً)
        val qualities = Regex("""data-quality="(\d{3,4})"""").findAll(html)
            .map { it.groupValues[1] }.distinct().toList()
        val servers = Regex("""<li[^>]*data-link="([^"]+)"[^>]*>""").findAll(html)
            .map { m ->
                val tag = m.value
                val qu = Regex("""data-qu="(\d{3,4})"""").find(tag)?.groupValues?.get(1) ?: ""
                val name = Regex("""data-server-name="([^"]+)"""").find(tag)
                    ?.groupValues?.get(1) ?: "سيرفر"
                val direct = tag.contains("""data-direct-arabseed="1"""")
                StaticServer(m.groupValues[1].trim(), qu, name, direct)
            }
            .filter { it.link.isNotBlank() }
            .toList()
        return WatchInfo(postId, csrf, qualities, servers)
    }

    /** جمع سيرفرات كل الجودات: المباشر لكل جودة + الخارجيين من الـHTML */
    private suspend fun fetchWatchSources(watchUrl: String): List<VideoSource> {
        val html = runCatching { Http.fetch(watchUrl, referer = home()).body }.getOrDefault("")
        val info = parseWatchPage(html)
            ?: return emptyList() // صفحة بلا سيرفرات (VIP/محذوف) — يعرض التطبيق ملاحظة

        val sources = mutableListOf<VideoSource>()
        val seen = mutableSetOf<String>()
        var idx = 1

        // (أ) السيرفر المباشر لكل جودة — عبر AJAX المُقاس (قياس: أعلى جودة أولاً)
        val qualities = (info.qualities.sortedDescending()).ifEmpty { listOf("480") }
        for (q in qualities.take(3)) {
            runCatching { ajaxWatchServer(info.postId, q, "0", info.csrf, watchUrl) }
                .getOrNull()
                ?.takeIf { it.contains("/vids.php") || it.startsWith("http") }
                ?.let { vidsLink ->
                    val full = if (vidsLink.startsWith("/")) base() + vidsLink else vidsLink
                    if (seen.add(full)) {
                        sources += VideoSource(
                            id = "ms-$idx",
                            label = "ماي سيد المباشر",
                            quality = "${q}p",
                            url = full,
                            kind = DIRECT_KIND,
                            note = watchUrl
                        )
                        idx++
                    }
                }
        }

        // (ب) السيرفرات الخارجية من الـHTML (فك /vid/?id= أو رابط مباشر)
        for (s in info.staticServers) {
            if (s.isDirect) continue // المباشر عولج أعلاه بكل جوداته
            val embed = decodeMySeedLink(s.link) ?: continue
            if (!seen.add(embed)) continue
            sources += VideoSource(
                id = "ms-$idx",
                label = s.name.ifBlank { "سيرفر $idx" },
                quality = s.quality.takeIf { it.isNotBlank() }?.let { "${it}p" },
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = watchUrl
            )
            idx++
        }

        // (ج) احتياط: لا AJAX ولا خارجيون — استخدم المباشر الثابت كما هو
        if (sources.isEmpty()) {
            info.staticServers.firstOrNull { it.isDirect }?.let { s ->
                val full = if (s.link.startsWith("/")) base() + s.link else s.link
                sources += VideoSource(
                    id = "ms-1",
                    label = s.name.ifBlank { "ماي سيد المباشر" },
                    quality = s.quality.takeIf { it.isNotBlank() }?.let { "${it}p" },
                    url = full,
                    kind = DIRECT_KIND,
                    note = watchUrl
                )
            }
        }
        return sources
    }

    /** POST get__watch__server — يعيد رابط التضمين أو /vids.php?t=… */
    private suspend fun ajaxWatchServer(
        postId: String, quality: String, server: String, csrf: String, referer: String
    ): String? {
        if (postId.isBlank() || csrf.isBlank()) return null
        val resp = runCatching {
            Http.postForm(
                "${base()}/get__watch__server/",
                mapOf(
                    "post_id" to postId,
                    "quality" to quality,
                    "server" to server,
                    "csrf_token" to csrf
                ),
                referer = referer,
                extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest")
            )
        }.getOrNull() ?: return null
        if (!resp.isOk) return null
        val json = runCatching { JSONObject(resp.body) }.getOrNull() ?: return null
        if (json.optString("type") != "success") return null
        return json.optString("server").takeIf { it.isNotBlank() }
    }

    /** فك رابط /vid/?id={base64} إلى التضمين الحقيقي (قياس: vidara/byse/voe)
     *  ★ v26 — android.util.Base64 بدل java.util.Base64 (API 26+):
     *  على أندرويد 7 (جهاز أيكون API 24) كان الفشل دائماً صامتاً —
     *  سيرفرات ماي سيد المباشرة لا تُفك أبداً. هذا يعمل منذ API 1 */
    private fun decodeMySeedLink(link: String): String? {
        return if (link.contains("/vid/?id=")) {
            runCatching {
                val b64 = link.substringAfter("id=").trim()
                String(Base64Shim.decode(padBase64(b64)))
            }.getOrNull()?.takeIf { it.startsWith("http") }
        } else if (link.startsWith("http")) link else null
    }

    private fun padBase64(s: String): String =
        s + "=".repeat((4 - s.length % 4) % 4)

    // ═══════════════════════════════════════════════════════════
    //  الحل
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val url = source.url
            when {
                // السيرفر المباشر: vids.php → بوابة d.myseed.tv → MP4 بمرجع البوابة
                url.contains("/vids.php") -> resolveDirectServer(url, source)

                // وسيط /vid/?id={base64} → فك ثم موزّع موحد
                url.contains("/vid/?id=") -> {
                    val embed = decodeMySeedLink(url)
                        ?: throw IllegalStateException("تعذر فك رابط السيرفر — جرّب سيرفراً آخر")
                    val es = VideoSource(
                        id = source.id, label = source.label, quality = source.quality,
                        url = embed, kind = EmbedResolver.kindOf(embed), note = source.note ?: home()
                    )
                    EmbedResolver.resolve(es, home())
                }

                // تضمين خارجي مباشر — الموزّع الموحد
                else -> {
                    val es = VideoSource(
                        id = source.id, label = source.label, quality = source.quality,
                        url = url, kind = EmbedResolver.kindOf(url), note = source.note ?: home()
                    )
                    EmbedResolver.resolve(es, home())
                }
            }
        }

    /**
     * سلسلة السيرفر المباشر المُقاسة:
     *  1) GET /vids.php?t=… (بمرجع صفحة المشاهدة) → صفحة غلاف iframe
     *  2) GET بوابة d.myseed.tv/player-gateway.php (بمرجع vids.php)
     *  3) استخراج <source src="…video.mp4"> أو أول mp4/m3u8 في الصفحة
     *  4) الرابط النهائي يُشغَّل بمرجع https://d.myseed.tv/ (قياس: بدونه 403)
     */
    private suspend fun resolveDirectServer(vidsUrl: String, source: VideoSource): ResolvedLink {
        val watchReferer = source.note?.takeIf { it.startsWith("http") } ?: home()
        // (1) صفحة الغلاف
        val wrap = runCatching { Http.fetch(vidsUrl, referer = watchReferer) }.getOrNull()
            ?: throw IllegalStateException("تعذر فتح السيرفر المباشر — جرّب سيرفراً آخر")
        if (!wrap.isOk || wrap.body.isBlank()) {
            throw IllegalStateException("السيرفر المباشر لا يستجيب — جرّب سيرفراً آخر")
        }
        // (2) بوابة المشغل
        val gateway = Jsoup.parse(wrap.body, vidsUrl)
            .selectFirst("iframe[src*=player-gateway]")?.attr("abs:src")?.trim()
            ?: Regex("""https?://[^"']+player-gateway\.php[^"']*""").find(wrap.body)
                ?.groupValues?.get(0)
            ?: throw IllegalStateException("تغيرت بنية السيرفر المباشر — جرّب سيرفراً آخر")
        val gw = runCatching { Http.fetch(gateway, referer = vidsUrl) }.getOrNull()
            ?: throw IllegalStateException("تعذر فتح بوابة المشغل — جرّب سيرفراً آخر")
        if (!gw.isOk || gw.body.isBlank()) {
            throw IllegalStateException("بوابة المشغل لا تستجيب — جرّب سيرفراً آخر")
        }
        // (3) رابط الوسائط — source أولوية ثم أي mp4/m3u8 نظيف
        val doc = Jsoup.parse(gw.body, gateway)
        val media = doc.selectFirst("video source[src]")?.attr("abs:src")?.trim()?.takeIf { it.startsWith("http") }
            ?: Regex("""https?://[^"'\s<>]+?\.(?:mp4|m3u8)[^"'\s<>]*""").find(gw.body)
                ?.groupValues?.get(0)
            ?: throw IllegalStateException("لم يُعثر على ملف الفيديو — جرّب سيرفراً آخر")
        // (4) فحص حيوي بالمرجع المُقاس (اتساق الفحص والتشغيل)
        val referer = runCatching { URI(gateway).let { "${it.scheme}://${it.host}/" } }
            .getOrDefault("https://d.myseed.tv/")
        if (!Http.probeAlive(media, referer)) {
            throw IllegalStateException("ملف السيرفر المباشر رُفض — انتهت صلاحيته، أعد المحاولة أو جرّب سيرفراً آخر")
        }
        return JwPlayerExtractor.toLink(media, referer)
    }

    /** نوع يميز السيرفر المباشر — يُحل داخل الوحدة قبل الموزّع */
    private val DIRECT_KIND = SourceKind.DIRECT
}
