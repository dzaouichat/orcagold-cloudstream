package com.orcagold.core.data.sites.alba

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * ★ المصدران 10 و11 — قالب موحد (قياس حي 2026-10-08):
 *   المصدر 10: شوف لايف — shooflive.net (قالب WordPress «shoof»)
 *   المصدر 11: قرمزي     — qrmzi.tv   (قالب WordPress «qrmzi» — نفس البنية حرفياً)
 *
 * البنية المُقاسة المشتركة:
 *  - البطاقات: article.post > a[href] (أفلام /movies/{slug} — مسلسلات
 *    /series/{slug}) + img.imgBg/imgSer ببوسترها الحقيقي في data-src
 *    (بلا اقتباس أحياناً — يجسوبي يتعامل معه) وsrc يحمل placeholder
 *    بـbase64 يُتجاهل. العنوان من a@title (تُنظف لاحقة «قرمزي»).
 *  - الأقسام: مسارات ثابتة + ترقيم ووردبريس /page/N/ (قياس: صفحة 2
 *    محتوى مختلف كلياً — 50 بطاقة).
 *  - البحث: /?s={q} (صفحة واحدة — قياس).
 *  - صفحة الفيلم/الحلقة تحمل مباشرة iframe المشغل:
 *      شوف لايف → shooof.site/albaplayer/{slug}
 *      قرمزي     → w.anaplayer.online/albaplayer/{slug}
 *    (المضيف يُستخرج من الصفحة نفسها وقت التشغيل — لا تثبيت).
 *  - ★ صفحة المشغل AlbaPlayer (سريعة <ثانية) تحمل قائمة سيرفرات
 *    aplr-menu: مراسٍ {player}?serv=N لكل مضيف (AnaFast/MP4Plus/
 *    VidSpeed/CDNPlus/Vk/Voe — تختلف حسب العمل) وكل serv=N يعرض
 *    iframe مضيف التضمين.
 *  - المضيفون (قياس الفحص الحي 2026-10-08):
 *      anafast.cyou  → صفحة مكشوفة فيها sources:[{file:"….m3u8"}]
 *                      مباشرة (hls2 على cdnz.quest — التوكينات طازجة
 *                      لكل جلب؛ السلسلة كاملة 200 بلا أي مرجع)
 *      mp4plus.cyou  → file:"….mp4" مكشوف (فحص 206 جزئي حقيقي)
 *      vidspeed      → صفحة packer (تُفك بالموزّع الموحد)
 *      cdnplus.sbs   → صفحة packer
 *      vk.com        → لا مسار فك — تُستثنى كلياً (سياسة لا انتظار عبثي)
 *      voe.sx        → توجيه متقلب — تُرتب أخيرة فقط
 *  - صفحة المسلسل: article.postEp > a[href*=/episode/] برقم الحلقة في
 *    div.episodeNum (القالب يعرض الأحدث أولاً — نعكسه: 1 → الأخيرة).
 *  - القصة: div.story، والخلفية: og:image.
 */

/** مواصفات موقع قالب AlbaPlayer — tabs: (tabId, label, مسار القسم) */
public class AlbaConfig(
    val id: String,
    val title: String,
    val tagline: String,
    val accentColor: Long,
    val domain: String,
    val tabs: List<Triple<String, String, String>>,
) {
    fun tabPath(tabId: String): String? = tabs.firstOrNull { it.first == tabId }?.third
}

public open class AlbaTemplateSite(protected val cfg: AlbaConfig) : SiteModule {

    override val id = cfg.id
    override val title = cfg.title
    override val tagline = cfg.tagline
    override val accentColor = cfg.accentColor

    override val browseTabs: List<BrowseTab> =
        cfg.tabs.map { BrowseTab(it.first, it.second) }

    private fun base() = "https://" + cfg.domain
    private fun home() = base() + "/"

    /** أقصى عدد سيرفرات مضيفين نفكها لكل عمل (الباقي يُهمل) */
    private companion object {
        const val MAX_SERVERS = 8
    }

    private fun typeOf(url: String) = when {
        url.contains("/series/") -> ItemType.SERIES
        url.contains("/episode/") -> ItemType.EPISODE
        url.contains("/movies/") -> ItemType.MOVIE
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = cfg.tabPath(tabId) ?: return emptyList()
        val url = if (page <= 1) base() + path
        else base() + path.trimEnd('/') + "/page/$page/"
        return parseCards(fetchPage(url), url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val url = base() + "/?s=" + URLEncoder.encode(query.trim(), "UTF-8")
        return parseCards(fetchPage(url), url)
    }

    /**
     * ★ v46 — جلب صفحة بهبوط تلقائي للمتصفح الخفي: قياس قرمزي (المصدر 11)
     * على أجهزة حقيقية أثبت أن بعض الشبكات تفرض تحدي Cloudflare على
     * دومينات القالب (الموقع نفسه أو المشغل anaplayer) بينما تُجاب الطلبات
     * المباشرة من شبكات أخرى — قبل هذا الإصلاح كان التحدي يعني «المصدر
     * لا يشتغل» كلياً على تلك الشبكات: القوائم فارغة والتفاصيل تعلن ألا
     * سيرفرات. المتصفح الخفي يحل التحدي ويثبّت كوكيز cf_clearance ثم
     * تعمل كل الطلبات المباشرة اللاحقة بلا متصفح. يُجرّب أيضاً عند فشل
     * الطلب الشبكي كلياً — بعض الحواسيب تحجب بصمة OkHttp وتقبل المتصفح.
     */
    private suspend fun fetchPage(url: String): String {
        val direct = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body)) return direct.body
        val viaWv = runCatching {
            WebViewFetch.fetch(AppContext.instance, url, timeoutMs = 42_000L)
        }.getOrNull()
        if (!viaWv.isNullOrBlank() && !Http.isChallenge(viaWv)) return viaWv
        // كلا المسارين تعثر — أعد الأفضل مما توفر ليحكم التحليل بنفسه
        return direct?.body ?: viaWv ?: ""
    }

    /**
     * بطاقات القسم/البحث (مقيس): كل مرساة إلى /movies/{slug} أو
     * /series/{slug} أو /episode/{slug} — العنوان من a@title (ينظف من
     * لاحقة اسم الموقع) والبوستر من img[data-src].
     */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href").substringBefore("#").trimEnd('/')
            if (!href.startsWith("http")) continue
            if (!(href.contains("/movies/") || href.contains("/series/") ||
                    href.contains("/episode/"))
            ) continue
            if (out.containsKey(href)) continue
            val title = cleanTitle(
                a.attr("title").ifBlank { a.selectFirst("img")?.attr("alt") ?: "" }
            )
            if (title.isBlank()) continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = posterNear(a),
                type = typeOf(href)
            )
        }
        return out.values.toList()
    }

    /** ينظف لاحقة اسم الموقع من العناوين (قياس قرمزي: «فيلم لا يعقل قرمزي») */
    private fun cleanTitle(t: String): String = t
        .replace(Regex("\\s*قرمزي\\s*$"), "")
        .replace(Regex("\\s*شوف لايف\\s*$"), "")
        .trim()

    /** بوستر البطاقة: data-src (الحقيقي) ثم src غير الـplaceholder */
    private fun posterNear(a: Element): String? {
        var el: Element? = a
        var depth = 0
        while (el != null && depth < 4) {
            val img = el.selectFirst("img")
            if (img != null) {
                val src = img.attr("abs:data-src").ifBlank { img.attr("abs:src") }
                if (src.isNotBlank() && !src.startsWith("data:") &&
                    !src.contains("placeholder")
                ) return src
            }
            el = el.parent()
            depth++
        }
        return null
    }

    // ═══════════════════════════════════════════════════════════
    // صفحة التفاصيل
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // ★ v46 — عبر fetchPage: هبوط المتصفح الخفي عند تحدي الشبكة المحلية
        val doc = Jsoup.parse(fetchPage(item.url), item.url)
        val plot = doc.selectFirst("div.story")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() } ?: item.posterUrl

        // ★ v1.0.8 — detail واعٍ بالنوع (إصلاح خلط الأفلام بالحلقات):
        // الموقع يضع في كل صفحة سايدبار «أحدث الحلقات» لأعمال أخرى —
        // كنا نكشط كل a[href*=/episode/] فتلوث صفحة الفيلم بقائمة حلقات
        // غريبة، وصفحة الحلقة بسلسلة حلقات أخرى عشوائية!
        return when {
            // مسلسل: حلقاته هو فقط (من بطاقات قالب المسلسل postEp)
            item.url.contains("/series/") -> {
                val episodes = extractEpisodes(doc)
                if (episodes.isEmpty()) {
                    // مسلسل أُعلن عنه ولم تُرفع حلقاته بعد (قياس: البشتختة)
                    // ★ v53 — isSeries=true حتى للصفحة الفارغة (قياس لوغ
                    //   بناء 52: «عروس اسطنبول» عرضت «فيلماً» بصفر حلقات
                    //   والموقع يقول حرفياً «يعرض قريباً في موقع قرمزي»)
                    val comingSoon = doc.selectFirst(".noResult h3")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }
                    DetailInfo(
                        item = item,
                        plot = plot,
                        posterUrl = poster,
                        isSeries = true,
                        sourcesNote = comingSoon?.let { "«$it» — لم تُرفع حلقات هذا العمل بعد في موقع المصدر" }
                            ?: "لم تُرفع حلقات هذا العمل بعد في موقع المصدر — جرّب لاحقاً أو من سيرفر آخر"
                    )
                } else {
                    DetailInfo(
                        item = item,
                        plot = plot,
                        posterUrl = poster,
                        episodes = episodes,
                        isSeries = true
                    )
                }
            }
            // فيلم أو حلقة: المشغّل مباشرة — بلا أي قائمة حلقات إطلاقاً
            else -> {
                val playerUrl = iframePlayerUrl(doc)
                    ?: return DetailInfo(
                        item = item,
                        plot = plot,
                        posterUrl = poster,
                        sourcesNote = "لا يوجد مشغّل جاهز لهذا العمل في موقع المصدر — جرّب من سيرفر آخر"
                    )
                val sources = collectServers(playerUrl)
                DetailInfo(
                    item = item,
                    plot = plot,
                    posterUrl = poster,
                    sources = sources,
                    isSeries = false,
                    sourcesNote = if (sources.isEmpty())
                        "كل سيرفرات هذا العمل معطوبة في موقع المصدر — جرّب سيرفراً آخر" else null
                )
            }
        }
    }

    /** رابط iframe مشغل AlbaPlayer من صفحة العمل (مقيس) */
    private fun iframePlayerUrl(doc: Document): String? =
        doc.select("iframe[src]").asSequence()
            .map { it.attr("abs:src").trim() }
            .firstOrNull { it.contains("albaplayer/") }

    /**
     * يجلب سيرفرات المشغل (مقيس): القائمة aplr-menu (أسماء + روابط
     * ?serv=N) ثم كل سيرفر بالتوازي → iframe المضيف. الترتيب بأفضلية
     * القياس (m3u8/mp4 المكشوف أولاً ثم packer ثم voe أخيراً) وvk.com
     * مستثنى كلياً (لا مسار فك له).
     */
    private suspend fun collectServers(playerUrl: String): List<VideoSource> =
        coroutineScope {
            // ★ v46 — عبر fetchPage: صفحة المشغل نفسها قد تُحجب إقليمياً
            val body = runCatching { fetchPage(playerUrl) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: return@coroutineScope emptyList()
            val doc = Jsoup.parse(body, playerUrl)

            // روابط السيرفرات من القائمة (href مميز بـ?serv=N)
            data class Serv(val name: String, val url: String)
            val menu = LinkedHashMap<String, Serv>()
            for (a in doc.select("a.aplr-link[href]")) {
                val href = a.absUrl("href").substringBefore("#")
                if (!href.startsWith("http") || menu.containsKey(href)) continue
                val name = a.text().trim()
                if (name.isBlank()) continue
                menu[href] = Serv(name, href)
            }
            // ما بعد القائمة: iframe واحد مباشر في صفحة المشغل نفسها
            if (menu.isEmpty()) {
                val emb = iframeEmbed(doc)
                return@coroutineScope listOfNotNull(emb?.let { embedSource(0, it, "سيرفر 1", playerUrl) })
            }

            // كل السيرفرات بالتوازي (صفحات سريعة) — أول MAX_SERVERS فقط
            val urls = menu.values.take(MAX_SERVERS)
            val fetched = urls.map { s ->
                async(Dispatchers.IO) {
                    val page = runCatching {
                        Http.fetchWithRetry(s.url, playerUrl, retries = 0)
                    }.getOrNull()
                    val emb = page?.takeIf { it.isOk }
                        ?.let { iframeEmbed(Jsoup.parse(it.body, s.url)) }
                    // vk.com مستثنى كلياً — لا مسار فك له (سياسة لا انتظار عبثي)
                    if (emb == null || emb.contains("vk.com")) null
                    else Triple(s.name, emb, embedRank(emb))
                }
            }.awaitAll().filterNotNull()

            // ترتيب الأفضلية: المكشوف المباشر ثم packer ثم voe أخيراً
            fetched.sortedBy { it.third }
                .mapIndexed { i, (name, emb, _) -> embedSource(i, emb, name, playerUrl) }
        }

    /** iframe المضيف من صفحة serv (مقيس: div.video-con > iframe) */
    private fun iframeEmbed(doc: Document): String? =
        doc.select("iframe[src]").asSequence()
            .map { it.attr("abs:src").trim() }
            .firstOrNull {
                it.startsWith("http") && !it.contains(cfg.domain) &&
                    !it.contains("cloudflareinsights") && !it.contains("albaplayer")
            }

    /** أفقية المضيف بالقياس الحي (كلما صغرت كانت أسرع وأوثق)
     *  ★ v52 — ترتيب جديد من قياس جهاز المستخدم الفعلي (لوغ 2026-10-27
     *    لقرمزي «حلم أشرف» و«اهمس لي ان نسيت»): anafast/vidoba/vidspeed
     *    حية مؤكدة على شبكته، بينما cdnplus محجوب من المزود نفسه
     *    وmp4plus/larhu تعطي روابط بلا وسائط — الشغالة تتقدم كلياً
     *    كي تلتقطها البداية الذكية والتجاوز التلقائي فوراً */
    private fun embedRank(embedUrl: String): Int {
        val h = embedUrl.substringAfter("//").substringBefore('/')
        return when {
            h.contains("anafast") || h.contains("vidoba") || h.contains("vidspeed") -> 0
            // ★ v46 — vidoba انضمت لعائلة packer الحية (قياس قرمزي 2026-10-26:
            //   المضيفون هاجروا جماعياً من .cyou إلى .space — المنطق قائم على
            //   المحتوى فلم يتأثر الفك، والترتيب فقط حُسّن للمضيف الجديد)
            h.contains("vidmoly") || h.contains("streamwish") -> 1
            h.contains("cdnplus") || h.contains("mp4plus") || h.contains("larhu") -> 2
            h.contains("voe") || h.contains("vidora") || h.contains("tubeless") -> 90
            else -> 3
        }
    }

    /** يبني مصدرًا واحدًا: النوع من الموزّع الموحد + مرجع المشغل في note */
    private fun embedSource(index: Int, embed: String, serverName: String, playerUrl: String): VideoSource =
        VideoSource(
            id = "${id}-$index",
            label = "سيرفر ${index + 1}",
            quality = serverName.take(14),
            url = embed,
            kind = EmbedResolver.kindOf(embed),
            note = playerUrl   // مرجع صفحة المشغل هو المرجع الطبيعي للمضيف
        )

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())

    // ═══════════════════════════════════════════════════════════
    // الحلقات
    // ═══════════════════════════════════════════════════════════

    /**
     * حلقات المسلسل (مقيس) — ★ v1.0.8: من بطاقات قالب المسلسل فقط
     * (article.postEp) — السايدبار يعرض حلقات أعمال أخرى فلا يُلمس.
     * الرقم من div.episodeNum (آخر span رقمي — قياس: [حلقة، 17]؛
     * يفيد أيضاً ترتيب [موسم، N، حلقة، M]) مع تحويل الأرقام
     * العربية-الهندية. القالب يسرد الأحدث أولاً — نرتب تصاعدياً دائماً.
     *
     * ★ v73 — إصلاح «الترقيم الخاطئ» (طلب المستخدم): الموقع يضع كل
     *   مواسم المسلسل في صفحة /series/ واحدة (قياس «الهيبة»: 5 مواسم
     *   × 30 = 150 بطاقة، الموسم 5 أولاً ثم 4→1) وdiv.episodeNum يحمل
     *   رقم الحلقة داخل موسمها فقط — بلا استخراج الموسم كانت الأرقام
     *   تتكرر 5 مرات والقوائم تتداخل. الآن: الموسم من title البطاقة أو
     *   سلاگ الرابط («…-الموسم-5-الحلقة-1-») → EpisodeRef.season +
     *   التسمية «الموسم S — الحلقة N» + فرز (موسم، رقم) — وواجهة
     *   التفاصيل تجمعها برقائق المواسم تلقائياً. يشمل قرمزي (11) بنفس
     *   القالب.
     */
    private fun extractEpisodes(doc: Document): List<EpisodeRef> {
        val seen = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("article.postEp a[href*=\"/episode/\"]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (href.isBlank() || seen.containsKey(href)) continue
            val num = a.selectFirst(".episodeNum")?.select("span")
                ?.mapNotNull { it.text().trim().toWesternInt() }
                ?.lastOrNull()
                ?: Regex("الحلقة\\s*(\\d+)").find(a.attr("title"))?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("الحلقة\\s*([\\u0660-\\u0669]+)").find(a.attr("title"))?.groupValues?.get(1)?.westToInt()
                ?: (seen.size + 1)
            // ★ v73 — الموسم: من title البطاقة أولاً ثم سلاگ الرابط
            val season = Regex("الموسم\\s*[:#-]?\\s*(\\d{1,2})")
                .find(a.attr("title") + " " + a.text())?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("[-_]?الموسم[-_](\\d{1,2})[-_]")
                    .find(java.net.URLDecoder.decode(href, "UTF-8"))?.groupValues?.get(1)?.toIntOrNull()
            seen[href] = EpisodeRef(
                number = num,
                label = if (season != null) "الموسم $season — الحلقة $num" else "الحلقة $num",
                url = href,
                season = season
            )
        }
        // ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: «قيامة أرطغرل
        //   الموسم الأول غير موجود» — الموقع يسرد مواسم 2-5 بروابط تحمل
        //   «الموسم-N-الحلقة-M» بينما حلقات الموسم الأول روابطها عارية
        //   («الحلقة-1-مترجمة») فتأخذ season=null وتظهر خارج أي موسم
        //   (شريحة بلا رقاقة) فيبدو الموسم الأول مفقوداً. القاعدة: أي
        //   حلقة عارية الموسم في مسلسل موسمه الآخر موجود = الموسم 1
        val anySeasoned = seen.values.any { it.season != null }
        if (anySeasoned) {
            for ((href, ep) in seen) {
                if (ep.season == null) {
                    seen[href] = ep.copy(
                        season = 1,
                        label = "الموسم 1 — الحلقة ${ep.number}"
                    )
                }
            }
        }
        return seen.values.sortedWith(compareBy({ it.season ?: 1 }, { it.number }))
    }

    /** تحويل الأرقام العربية-الهندية (٠-٩) إلى غربية ثم parse — null إن لم تكن رقماً */
    private fun String.toWesternInt(): Int? {
        val western = buildString {
            for (c in this@toWesternInt) {
                when (c) {
                    in '٠'..'٩' -> append('0' + (c - '٠'))
                    in '0'..'9' -> append(c)
                    else -> return null
                }
            }
        }
        return western.toIntOrNull()
    }

    private fun String.westToInt(): Int? {
        val sb = StringBuilder()
        for (c in this) {
            if (c in '٠'..'٩') sb.append('0' + (c - '٠'))
            else if (c in '0'..'9') sb.append(c)
        }
        return if (sb.isEmpty()) null else sb.toString().toIntOrNull()
    }
}

/** ★ المصدر 10 — شوف لايف (shooflive.net) — قياس 2026-10-08 */
object ShoofLiveSite : AlbaTemplateSite(
    AlbaConfig(
        id = "shooflive",
        title = "5 · شوف لايف",
        tagline = "أفلام ومسلسلات عربية وتركية وأجنبية",
        accentColor = 0xFF00C853,
        domain = "shooflive.watch",
        tabs = listOf(
            Triple("foreign_movies", "أفلام أجنبية", "/foreign-movies/"),
            Triple("arabic_movies", "أفلام عربية", "/arabic-movies/"),
            Triple("animation", "أفلام أنميشن", "/animation-movies/"),
            Triple("arabic_series", "مسلسلات عربية", "/arabic-series/"),
            Triple("turkish_series", "مسلسلات تركية", "/turkish-series/"),
            Triple("foreign_series", "مسلسلات أجنبية", "/foreign-series/"),
        )
    )
)

/** ★ المصدر 11 — قرمزي (qrmzi.tv) — قياس 2026-10-08 */
object QrmziSite : AlbaTemplateSite(
    AlbaConfig(
        id = "qrmzi",
        title = "24 · قرمزي",
        tagline = "المسلسلات والأفلام التركية",
        accentColor = 0xFFD500F9,
        domain = "www.qrmzi.tv",
        tabs = listOf(
            Triple("turkish_series", "مسلسلات تركية", "/all-turkish-series/"),
            Triple("turkish_movies", "أفلام تركية", "/all-turkish-movies/"),
        )
    )
)
