package com.orcagold.core.data.sites.almstba

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

/**
 * ★★ v34 — المصدران 15 و16 (طلب المستخدم: «اريد منك ان تظيف لي هذه
 * المصادر الجديدة … باقي المصادر السابقين 14 لا تغير فيهم شيء»):
 *
 *   المصدر 15: المصطبة TV — www.almstba.tv (محرك PHP Melody)
 *   المصدر 16: كيو فيلم  — a.qfilm.tv   (نفس المحرك حرفياً)
 *   ★ v42 — المصدر 19 (شاهد فور يو sh4u.buzz) صار ثالث أبناء هذا
 *   القالب: فُتحت rules/base للتجاوز بمواقع الأبناء، ومسارات
 *   الأقسام تقبل الآن المسارات المطلقة (تبدأ بـ/ مثل /newvideos.php)
 *   بجانب سلاجات category.php القديمة
 *
 * ★★ v54 — تجميع الحلقات في بوستر جامع واحد لكل عمل (طلب المستخدم
 *   حرفياً: «في المصدر 15 اجمع حلقات المسلسلات في بوستر واحد جامع»):
 *   المحرك ينشر كل حلقة عملاً مستقلاً — فكان قسم المسلسلات يعرض
 *   عشرات البوسترات المتكررة لكل حلقة على حدة. الآن تُجمَّع بطاقات
 *   الحلقات باسم العمل النظيف في بطاقة واحدة (type=SERIES) شأنها
 *   شأن تجميع المواسم في قالب هوت سيما v49، وعند فتحها يُبنى شبك
 *   الحلقات كاملاً من نتائج بحث المحرك باسم العمل (المحرك لا يقدم
 *   قوائم حلقات داخل الصفحات — البحث يعيدها كلها — قياس «قهوة»:
 *   30/30 حلقة) مع رقم الموسم حين يعلنه العنوان فتظهر «S01 E05»
 *   ويعمل منتقي المواسم المضمّنة في شاشة التفاصيل تلقائياً.
 *   ★ التجميع مفعّل للمصطبة وكيو فيلم فقط (شاهد فور يو له تفاصيل
 *     خاصة — انظر Shahid4uSite).
 *
 * القياس الحي الكامل 2026-10-20 (بلا أي حجب — هوية متصفح كاملة فقط):
 *
 *  - البطاقات (الفئات والبحث معاً): ul#pm-grid > li > div.thumbnail >
 *    div.pm-video-thumb > a[href][title]، والبوستر في img[data-echo]
 *    (تأجيل تحميل — src يحمل صورة العنصر النائب echo-lzld فيُتجاهل)
 *  - الفئات: /category.php?cat={slug} + الترقيم &page=N (قياس: صفحة 134
 *    تعمل — أرشيف ضخم)
 *  - البحث: /search.php?keywords={q} (قياس: 80 نتيجة لـ«one») — صفحة أولى
 *  - صفحة العمل watch.php?vid={hex9} تحمل مشغّل معاينة BiBplayer يوجّه
 *    إلى play.php?vid=… وفيها قائمة السيرفرات كاملة:
 *
 *      var servers = ["\n<iframe\nsrc=\"https:\/\/…\"\n…>", …];
 *
 *    (مصفوفة JS لأسطر iframe متجاوَزة الهروب — تُستخرج بالتسوية ثم
 *    بمسح روابط http داخل مقطع المصفوفة فقط)
 *  - المضيفون المقيسون (كلهم ضمن عائلات الموزّع الموحد):
 *      vidmoly / uqload / mp4plus / vidoba / anafast / vidspeed /
 *      dhtpre / liiivideo → عائلة packer (قياس مباشر: eval(p,a,c,k,e,d)
 *      + jwplayer في صفحاتها) ✓
 *      voe.sx / filemoon.sx / ok.ru → مسار WebView ✓
 *      dsvplay → عائلة Dood ✓
 *  - القصة: div.StoryBoxText، والعنوان: og:title، والبوستر الحقيقي من
 *    thumb_url داخل pm_video_data (og:image رقمة اجتماعية صغيرة)
 *  - المسلسلات في المحرك: كل حلقة عمل مستقل بصفحته وسيرفراته (لا
 *    قوائم حلقات داخل الصفحات) — والنوع يُستنتج من العنوان
 *  - السيرفرات تُرتّب: العائلات المباشرة/packer أولاً وWebView أخيراً
 *    (مهلة 40ث للمتصفح الخفي — سياسة التطبيق نفسها في قالب ألبا)
 */

/** وسم تجميع الحلقات في رابط البطاقة المجمّعة (يُفك عند التفاصيل) */
private const val GROUP_MARK = "#melodygroup="

/** مواصفات موقع PHP Melody — tabs: (tabId، التسمية، مسار القسم) */
class MelodyConfig(
    val id: String,
    val title: String,
    val tagline: String,
    val accentColor: Long,
    val domain: String,
    val tabs: List<Triple<String, String, String>>,
    /** ★ v54 — تجميع بطاقات الحلقات في بطاقة عمل واحدة (المصطبة/كيو فيلم) */
    val groupEpisodes: Boolean = false
) {
    fun tabPath(tabId: String): String? = tabs.firstOrNull { it.first == tabId }?.third
}

/** قالب محرك PHP Melody المشترك */
open class MelodyTemplateSite(protected val cfg: MelodyConfig) : SiteModule {

    override val id = cfg.id
    override val title = cfg.title
    override val tagline = cfg.tagline
    override val accentColor = cfg.accentColor

    override val browseTabs: List<BrowseTab> =
        cfg.tabs.map { BrowseTab(it.first, it.second) }

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس
     *  ★ v42 — صار محمياً ومفتوحاً للتجاوز: بعض الأبناء (شاهد فور يو)
     *  يدققون قيمة القواعد قبل اعتمادها (دومين متقادم ميت قياساً) */
    protected val rules get() = RulesRepository.current(AppContext.instance).site(cfg.id)

    /** ★ v42 — مفتوحة للتجاوز بمواقع الأبناء التي تحتاج منطقاً خاصاً للدومين */
    protected open fun base() = "https://" + rules.domain.ifBlank { cfg.domain }
    protected fun home() = base() + "/"

    /** أقصى عدد سيرفرات نعرضه لكل عمل (البقية مكررة غالباً) */
    private companion object {
        const val MAX_SERVERS = 10
        /** أقصى حلقات يُجمّعها توسيع البحث لبطاقة مجموعة */
        const val MAX_GROUP_EPS = 400
    }

    /** النوع من العنوان العربي (المحرك لا يفصح عنه بنيةً) */
    private fun typeOf(title: String) = when {
        title.contains("مسلسل") && title.contains("حلقة") -> ItemType.EPISODE
        title.contains("مسلسل") || title.contains("برنامج") -> ItemType.SERIES
        title.contains("حلقة") -> ItemType.EPISODE
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = cfg.tabPath(tabId) ?: return emptyList()
        // ★ v42 — مسار مطلق (يبدأ بـ/ مثل /newvideos.php)؟ صفحة محرك
        // كاملة بترقيم ?page=N — وإلا فئة category.php?cat= كم عهدنا
        val url = if (path.startsWith("/")) {
            val joiner = if ("?" in path) "&" else "?"
            base() + path + (if (page > 1) "$joiner$page=$page" else "")
        } else if (page <= 1) {
            base() + "/category.php?cat=" + path
        } else {
            base() + "/category.php?cat=" + path + "&page=$page"
        }
        val r = Http.fetchWithRetry(url, home())
        return parseCards(r.body, url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList() // نتائج البحث بلا ترقيم (قياس)
        val url = base() + "/search.php?keywords=" +
                URLEncoder.encode(query, "UTF-8")
        val r = Http.fetchWithRetry(url, home())
        return parseCards(r.body, url)
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // ★ v54 — بطاقة مجموعة (بوستر جامع): شبك الحلقات من نتائج بحث
        //   المحرك باسم العمل + سيرفرات الحلقة المرساة نفسها
        if (item.url.contains(GROUP_MARK)) {
            return groupDetail(item)
        }
        val vid = Regex("[?&]vid=([a-zA-Z0-9]+)").find(item.url)
            ?.groupValues?.get(1)
            ?: throw IllegalStateException("رابط ${cfg.title} بلا معرف عمل")
        // play.php تحمل السيرفرات كاملة (watch.php معاينة فقط — قياس)
        val playUrl = base() + "/play.php?vid=$vid"
        val r = Http.fetchWithRetry(playUrl, home())
        // تسوية هروب JS (\/ → /) قبل أي تحليل للمصفوفة
        val raw = r.body.replace("\\/", "/")
        val doc = Jsoup.parse(raw, playUrl)

        val title = doc.selectFirst("meta[property=og:title]")
            ?.attr("content")?.trim()?.takeIf { it.isNotBlank() } ?: item.title
        // البوستر الحقيقي: نمط المحرك uploads/thumbs/{vid}-1.jpg (نفسه
        // بوستر البطاقة) — وog:image هنا رقعة اجتماعية صغيرة فيؤخّر؛
        // play.php بلا pm_video_data فيُبنى النمط حتمياً مع تحقق وجوده
        val poster = item.posterUrl?.takeIf { it.startsWith("http") }
            ?: (base() + "/uploads/thumbs/$vid-1.jpg")
                .takeIf { raw.contains("/uploads/thumbs/$vid-1") }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }
        val plot = doc.selectFirst("div.StoryBoxText")?.text()?.trim()
            ?.takeIf { it.isNotBlank() && it.length > 10 }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()

        val embeds = extractServerEmbeds(raw, doc)
        if (embeds.isEmpty()) {
            throw IllegalStateException("لا سيرفرات مشاهدة لهذا العمل حالياً — جرّب عملاً آخر")
        }

        // ترتيب أفضلية (سياسة ألبا نفسها): المباشر ثم العائلات المفكوكة
        // بسرعة، وأسرة WebView (مهلة 40ث) أخيراً — مع حفظ ترقيم الموقع
        // الأصلي في التسمية كي يطابق ما يراه المستخدم على الموقع
        // ★ v53 — رابط getfile.php (مشغل videojs المباشر في play.php)
        //   يُعلّم DIRECT كي يُشغّل فوراً بلا أي فك حزم (قياس سلمى 89)
        val sources = embeds.take(MAX_SERVERS)
            .mapIndexed { i, src -> i to src }
            .sortedWith(compareBy({ embedRank(it.second) }, { it.first }))
            .map { (i, src) ->
                val direct = src.contains("getfile.php") ||
                    Regex("""\.(m3u8|mp4|mkv)(\?|$)""").containsMatchIn(src)
                VideoSource(
                    id = "${cfg.id}:$i",
                    label = if (direct) "سيرفر ${i + 1} — مباشر" else "سيرفر ${i + 1}",
                    url = src,
                    kind = if (direct) SourceKind.DIRECT else EmbedResolver.kindOf(src),
                    ttlSeconds = null,
                    note = playUrl
                )
            }

        return DetailInfo(
            item = item,
            plot = plot,
            posterUrl = poster,
            sources = sources,
            isSeries = title.contains("مسلسل") || title.contains("برنامج")
        )
    }

    /**
     * ★ v54 — توسيع بطاقة المجموعة (بوستر جامع واحد لكل عمل):
     * يبحث المحرك باسم العمل فيعيد كل حلقاته (قياس «قهوة» 30/30) —
     * تُرشَّح بمفتاح الاسم النظيف نفسه وتُرقَّم من عناوينها ويُستخرج
     * موسمها حين يعلنه العنوان («الموسم الثاني») فتظهر بشبكة المواسم
     * المضمّنة في شاشة التفاصيل (منتقي مواسم + ترتيب تصاعدي).
     * سيرفرات الحلقة المرساة (أحدث حلقة في البطاقة) تُرفق أيضاً —
     * زر «مشاهدة» يبدأ من أول حلقة على أي حال.
     */
    private suspend fun groupDetail(item: CatalogItem): DetailInfo {
        // فك ترميز المفتاح (URLEncoder رمّز العربية والمسافات — المقارنة
        // والبحث يحتاجان الاسم المقروء)
        val seriesKey = java.net.URLDecoder.decode(
            item.url.substringAfter(GROUP_MARK).substringBefore('&'), "UTF-8"
        )
        val anchorUrl = item.url.substringBefore(GROUP_MARK)

        // شبك الحلقات من نتائج بحث المحرك باسم العمل النظيف
        var eps: List<EpisodeRef> = emptyList()
        runCatching {
            val q = URLEncoder.encode(seriesKey, "UTF-8")
            val r = Http.fetchWithRetry(base() + "/search.php?keywords=$q", home())
            // ★ تحليل خام بلا تجميع — نريد الحلقات نفسها هنا
            val cards = parseRawCards(r.body, base())
            val out = LinkedHashMap<String, EpisodeRef>()
            for (c in cards) {
                if (c.type != ItemType.EPISODE) continue
                if (seriesKeyOf(c.title) != seriesKey) continue
                if (out.containsKey(c.url)) continue
                val en = TitleCleaner.episodeOf(c.title, c.url)
                    ?: (out.size + 1)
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
            eps = out.values.sortedWith(compareBy({ it.season ?: 1 }, { it.number }))
        }.onFailure {
        }

        // سيرفرات الحلقة المرساة (تفاصيلها بالمسار العادي)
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

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        // ★ v53 — مسار DIRECT (رابط getfile.php لقوالب play.php الحديثة):
        //   يُشغّل فوراً بلا أي فك — مثل CimaNow (المستضيف يفحص المرجع)
        if (source.kind == SourceKind.DIRECT) {
            return ResolvedLink(
                url = source.url,
                headers = mapOf(
                    "Referer" to Http.safeHeaderValue(source.note ?: home()),
                    "User-Agent" to Http.userAgent
                ),
                mediaKind = com.orcagold.core.data.MediaKind.MP4
            )
        }
        return EmbedResolver.resolve(source, source.note ?: home())
    }

    // ═══════════════════════════════════════════════════════════
    // التحليل
    // ═══════════════════════════════════════════════════════════

    /** بطاقات ul#pm-grid الخام (قوائم الفئات والبحث) — بلا تجميع */
    private fun parseRawCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val raw = LinkedHashMap<String, CatalogItem>()
        for (li in doc.select("li:has(div.pm-video-thumb)")) {
            val a = li.selectFirst("div.pm-video-thumb a[href]") ?: continue
            val href = a.absUrl("href").substringBefore("#")
            if (!href.startsWith("http") || raw.containsKey(href)) continue
            var title = a.attr("title").trim()
            if (title.isBlank()) {
                title = li.selectFirst("h3.caption")?.text()?.trim().orEmpty()
            }
            if (title.isBlank()) {
                title = a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
            }
            if (title.isBlank()) continue
            val img = a.selectFirst("img")
            val poster = img?.attr("abs:data-echo")?.takeIf { it.startsWith("http") }
                ?: img?.attr("abs:src")?.takeIf {
                    it.startsWith("http") && !it.contains("echo-lzld")
                }
            raw[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = typeOf(title)
            )
        }

        return raw.values.toList()
    }

    /** ★ v54 — بطاقات مع تجميع الحلقات (قوائم الفئات والبحث) */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val cards = parseRawCards(html, pageUrl)
        if (!cfg.groupEpisodes) return cards

        // ★ v54 — تجميع الحلقات: كل حلقة كان لها بوستر مستقل — الآن بطاقة
        //   واحدة لكل عمل تفتح شبك حلقاته الكامل (الأفلام تبقى مستقلة)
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
        // الأفلام أولاً ثم بطاقات الأعمال المجمّعة (أحدثها كما رتبها الموقع)
        return movies + groups.values
    }

    /**
     * ★ v54 — مفتاح اسم العمل من عنوان الحلقة: تُقتلع سياقات
     * الموسم/الحلقة والأقواس الوصفية ((الأخيرة)) وكلمات النوع —
     * ويُنتج الاسم النظيف الموحّد نفسه للعناوين المتكررة للعمل
     * (أساس التجميع ومطابقة توسيع البحث)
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
        return TitleCleaner.cleanTitle(t).trim()
    }

    /**
     * روابط تضمين السيرفرات من مصفوفة JS:
     *   var servers = ["<iframe src=\"https://…\">…", …];
     * (بعد تسوية الهروب) — ثم fallback على iframe #Playerholder الأول
     * إن غابت المصفوفة (مقاومة لتغيّر القوالب)
     *
     * ★ v53 — النمط الثالث المقيس (لوغ بناء 52 — سلمى الحلقة 89):
     *   play.php بلا مصفوفة سيرفرات ولا iframe إطلاقاً — بدلها مشغل
     *   videojs مباشر: #Playerholder > video > source[src] يحمل رابط
     *   getfile.php?f={base64} (يخدم الـmp4 نفسه بمرجع play.php — هكذا
     *   يلعبه متصفح الموقع نفسه) — يُحصد كرابط مباشر
     */
    private fun extractServerEmbeds(raw: String, doc: Document): List<String> {
        val out = LinkedHashSet<String>()
        val seg = Regex("var servers = \\[(.*?)\\];", RegexOption.DOT_MATCHES_ALL)
            .find(raw)?.groupValues?.get(1)
        if (seg != null) {
            for (m in Regex("""https?://[^\s"'\\<>]+""").findAll(seg)) {
                val u = m.value.trim()
                if (u.startsWith("http") && !u.contains(cfg.domain) &&
                    !u.contains("w3.org") && !u.contains("cloudflare")
                ) out.add(u)
            }
        }
        if (out.isEmpty()) {
            doc.selectFirst("#Playerholder iframe[src]")?.let {
                val src = it.attr("abs:src").trim()
                if (src.startsWith("http")) out.add(src)
            }
        }
        // ★ v53 — مشغل videojs المباشر (video > source[src]): قوالب
        //   play.php الحديثة بلا مصفوفة ولا iframe — الوسم نفسه يحمل
        //   الرابط (getfile.php المباشر أو mp4/m3u8 صريح)
        if (out.isEmpty()) {
            for (el in doc.select(
                "#Playerholder video source[src], #Playerholder video[src], " +
                    "#video-wrapper video source[src], #video-wrapper video[src], " +
                    ".embedded-video video source[src], .embedded-video video[src]"
            )) {
                val src = el.attr("abs:src").ifBlank { el.attr("src") }.trim()
                if (src.startsWith("http") &&
                    (src.contains("getfile.php") ||
                        Regex("""\.(m3u8|mp4|mkv)(\?|$)""").containsMatchIn(src))
                ) out.add(src)
            }
        }
        return out.toList()
    }

    /**
     * أفقية المضيف (سياسة التطبيق في قالب ألبا — قياس حي مشترك)
     *  ★ v52 — ترتيب من قياس جهاز المستخدم الفعلي (لوغ 2026-10-27):
     *    liiivideo (تُفك لنطاقات egy*) وvidmoly وanafast وvidoba
     *    وuqload حية مؤكدة على شبكته فتتقدم — بينما mp4plus يعطي
     *    روابط بلا وسائط (aflam-store1) وabyssplayer يفشل فك حزمته
     *    فتتأخرا قبل مسار WebView مباشرة — البداية الذكية والتجاوز
     *    التلقائي يلتقطان السيرفر الشغال من المحاولة الأولى
     */
    private fun embedRank(embedUrl: String): Int {
        if (Regex("""\.(m3u8|mp4)(\?|$)""").containsMatchIn(embedUrl)) return 0
        // ★ v53 — رابط getfile.php المباشر في القمة دائماً
        if (embedUrl.contains("getfile.php")) return 0
        val h = embedUrl.substringAfter("//").substringBefore('/')
        return when {
            h.contains("liiivideo") || h.contains("vidmoly") ||
                h.contains("anafast") || h.contains("vidoba") ||
                h.contains("uqload") -> 1
            h.contains("mp4plus") || h.contains("abyssplayer") ||
                h.contains("larhu") -> 3
            else -> when (EmbedResolver.kindOf(embedUrl)) {
                SourceKind.WEBVIEW -> 90
                else -> 2
            }
        }
    }
}

/** ★ المصدر 15 — المصطبة TV (قياس 2026-10-20) — ★ v54 تجميع الحلقات مفعّل */
object AlmstbaSite : MelodyTemplateSite(
    MelodyConfig(
        id = "almstba",
        title = "7 · المصطبة",
        // ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم
        tagline = "أفلام ومسلسلات مترجمة",
        accentColor = 0xFFE23B4E,
        domain = "www.almstba.tv",
        groupEpisodes = true,
        // ★ v43 — قياس حي 2026-10-22 (curl مباشر على كل فئات الموقع):
        //   english-series وdubbed-series فارغتان من الموقع نفسه برسالته
        //   الحرفية «عذراً، لا توجد أي مقاطع في التصنيف حالياً» (وكذلك
        //   turkish/indian/ramadan/tv-shows) — حذفنا الميتتين من
        //   التبويبات؛ بقية الست معمورة ومؤكدة على أجهزة المستخدمين
        tabs = listOf(
            Triple("movies_2026", "أفلام 2026", "2026-movies"),
            Triple("arabic_movies", "أفلام عربي", "arabic-movies"),
            Triple("english_movies", "أفلام أجنبية", "english-movies"),
            Triple("anime_movies", "أفلام أنمي", "anime-movies"),
            Triple("arabic_series", "مسلسلات عربية", "arabic-series"),
            Triple("anime_series", "مسلسلات أنمي", "anime-series")
        )
    )
)

/** ★ المصدر 16 — كيو فيلم (نفس المحرك — قياس 2026-10-20) */
object QfilmSite : MelodyTemplateSite(
    MelodyConfig(
        id = "qfilm",
        title = "23 · كيو فيلم",
        // ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم
        tagline = "أفلام مترجمة بكل التصنيفات",
        accentColor = 0xFF7C5CFF,
        domain = "a.qfilm.tv",
        groupEpisodes = true,
        tabs = listOf(
            Triple("movies_2026", "أفلام 2026", "2026-movies"),
            Triple("arabic_movies", "أفلام عربي", "arabic-movies"),
            Triple("foreign_movies", "أفلام أجنبية", "foreign-movies"),
            Triple("anime_movies", "أنيميشن", "anime-movies"),
            Triple("action_movies", "أكشن", "action-movies"),
            Triple("dubbed_movies", "مدبلجة", "dubbed-movies"),
            Triple("indian_movies", "أفلام هندي", "indian-movies"),
            Triple("horror_movies", "رعب", "horror-movies")
        )
    )
)
