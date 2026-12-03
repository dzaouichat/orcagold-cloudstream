package com.orcagold.core.data.sites.hotcima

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
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

/**
 * ★★ v34 — المصدر 17 (طلب المستخدم — والمصادر الـ14 السابقة
 * لم تُمس إطلاقاً):
 *
 *   المصدر 17: هوت سيما — hotcima.com  (قالب فيديو ووردبريس + FCplayer)
 *   ★ v44 — فشار (المصدر 18 سابقاً — fushaar.wiki، نفس القالب) حُذف
 *     كاملاً بطلب المستخدم مع إعادة ترقيم المصادر بعده؛ الحذف شمل
 *     السجل والقواعد وخريطة الدومينات ونبض الفاحص الشامل
 *
 * ★★ v49 — القالب المشترك صار معمّماً على المصدر 20 (وي سيما) أيضاً
 *   بعد هجرة شبكته إلى wecima.cc بنفس البنية حرفياً — كل تحسين هنا
 *   ينعكس عليه مباشرة.
 *
 * القياس الحي الكامل 2026-10-20:
 *
 *  - البطاقات (الفئات/الأحدث/البحث): ul.latest-data > li.video-grid >
 *    div.thumb > a[href] > img[data-src][alt] (src يحمل SVG عنصر نائب
 *    فيُتجاهل) — ★ v49: العنوان الحقيقي في h2.title a («مسلسل X
 *    الموسم N الحلقة M مترجمة») أما img.alt فيحمل اسم العمل+الموسم
 *    فقط ويتكرر على كل بطاقات الحلقات (قياس: 40 بطاقة Walking Dead
 *    بعنوانين فقط S10/S11) — انظر parseCards الجديد بالتجميع
 *  - الفئات: مسارات ثابتة (english-movies/ … أو category/aflam/…)
 *    • هوت سيما: لا ترقيم إطلاقاً — كل صيغ page/2 وpaged=2 توجّه
 *      للرئيسية (قياس ثلاثي) — القائمة الأولى فقط
 *  - البحث: /?s={q} (قياس: يعمل — صفحة أولى)
 *  - صفحة العمل /video/{code}/ معاينة FCplayer؛ الضغط يفتح
 *    /video/{code}/?go=watch وفيها نداء AJAX:
 *
 *      GET /wp-admin/admin-ajax.php?action=video_info&post_id={N}
 *
 *    يرد JSON: data.sources[{name, src}] — أسماء السيرفرات (سيرفر 1…)
 *    وروابط التضمين جاهزة (معرّف post_id موجود نصاً في الصفحة وفي
 *    iframe /embed/{N}/ معاً)
 *    ★ v49 — صيغة post_id تختلف بين المواقع: «post_id:731}» (هوت
 *    سيما) و«post_id = '8102';» (وي سيما) — الريجكس يقبض الاثنين
 *  - ★ الأياكس يتطلب Referer من الموقع نفسه (بلا مرجع يرد 403 —
 *    قياس) والتطبيق يرسله دائماً؛ ومع هوية متصفح مختصرة يتحدى
 *    Cloudflare — لذلك سقوط تلقائي للمتصفح الخفي عند أي تحدٍّ
 *    (نمط كراتين المعتمد في التطبيق نفسه)
 *  - المضيفون المقيسون: vidmoly / uqload / mxdrop / mp4plus /
 *    anafast / vidoba / vidspeed / 1vid / hlswish / liiivideo → عائلة
 *    packer ✓ — dsvplay → Dood ✓ — vk.com / ok.ru / voe.sx /
 *    filemoon.sx → WebView ✓
 *  - ★ المسلسلات: صفحة الحلقة تحمل شبكة الحلقات الكاملة
 *    div.episodes-container بتبويبات مواسم data-tab="season-N" ↔
 *    #season-N وكل موسم div.epslist > a.episode-card
 *    [data-episode-number][href] — نفس نمط «المواسم المضمّنة» في
 *    فايف تي في (EpisodeRef.season) فتظهر «S02 E05» ويعمل معها زر
 *    «الحلقة القادمة» التلقائي (v34) — ★ v49: نُقل التنفيذ إلى
 *    القالب المشترك (المستخرج الافتراضي) فشمل وي سيما أيضاً
 *    (قياس كونان: 2345 حلقة داخل season-1 واحدة)
 *  - القصة: og:description — والبوستر: og:image — والعنوان: og:title
 *  - السيرفرات تُرتّب: المباشر ثم العائلات السريعة وWebView أخيراً
 *    (سياسة ألبا نفسها)
 */

/** مواصفات موقع قالب فيديو ووردبريس — tabs: (tabId، التسمية، المسار) */
class CimaConfig(
    val id: String,
    val title: String,
    val tagline: String,
    val accentColor: Long,
    val domain: String,
    val tabs: List<Triple<String, String, String>>,
    /** هل تدعم الفئات ترقيم /page/N/ — ★ v44: بقيت في البنية (هوت سيما
     *  بلا ترقيم =false قياساً)؛ فشار (الابن المُرقّم الوحيد) حُذف
     *  بطلب المستخدم — ★ v49: وي سيما ترقيمه وهمي (نفس أكواد صفحة 1)
     *  فصار =false أيضاً */
    val paginated: Boolean
) {
    fun tabPath(tabId: String): String? = tabs.firstOrNull { it.first == tabId }?.third
}

/** قالب فيديو ووردبريس المشترك (هوت سيما 17 + وي سيما 20) */
open class CimaTemplateSite(protected val cfg: CimaConfig) : SiteModule {

    override val id = cfg.id
    override val title = cfg.title
    override val tagline = cfg.tagline
    override val accentColor = cfg.accentColor

    override val browseTabs: List<BrowseTab> =
        cfg.tabs.map { BrowseTab(it.first, it.second) }

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(cfg.id)
    private fun base() = "https://" + rules.domain.ifBlank { cfg.domain }
    private fun home() = base() + "/"

    /** أقصى عدد سيرفرات نعرضه لكل عمل */
    private companion object {
        const val MAX_SERVERS = 10
    }

    /** النوع من العنوان العربي */
    protected fun typeOf(title: String) = when {
        title.contains("مسلسل") && title.contains("حلقة") -> ItemType.EPISODE
        title.contains("مسلسل") || title.contains("برنامج") -> ItemType.SERIES
        title.contains("حلقة") -> ItemType.EPISODE
        else -> ItemType.MOVIE
    }

    /**
     * ★★★ V1.0.99 — القصة الحقيقية من <div class="series-story"><h2>📖
     * قصة العمل</h2><p>…</p></div> (قياس wecima 2026-11-25): هي القصة
     * الكاملة للعمل، بينما og:description يحمل وصف الحلقة فقط
     * («مشاهدة وتحميل مسلسل … الحلقة الأولى (1) كاملة …») — عند غياب
     * القسم (أفلام بلا قصة مثلاً) نرد null فيسقط الاستدعاء إلى og.
     */
    protected fun plotFromSeriesStory(raw: String): String? {
        val m = Regex(
            """<div[^>]+class="[^"]*series-story[^"]*"[^>]*>\s*(?:<h2>[^<]*</h2>)?\s*<p[^>]*>(.+?)</p>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(raw) ?: return null
        val txt = m.groupValues[1]
            .replace(Regex("""<br\s*/?>"""), "\n")
            .replace(Regex("""<[^>]+>"""), " ")
            .replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#8217;", "'").replace("&nbsp;", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return txt.takeIf { it.length >= 40 }
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = cfg.tabPath(tabId) ?: return emptyList()
        // ★ بلا ترقيم (كل الصيغ توجّل للرئيسية — قياس) — القائمة
        //   الأولى فقط وما بعدها فراغ صادق
        if (page > 1 && !cfg.paginated) return emptyList()
        val url = if (page <= 1) base() + path
        else base() + path.trimEnd('/') + "/page/$page/"
        return parseCards(fetchPage(url), url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList() // نتائج البحث بلا ترقيم (قياس)
        val url = base() + "/?s=" + URLEncoder.encode(query, "UTF-8")
        return parseCards(fetchPage(url), url)
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // صفحة المشاهدة الحقيقية (?go=watch) تحمل معرّف النداء
        val watchUrl = if (item.url.contains("go=watch")) item.url
        else item.url.trimEnd('/') + "/?go=watch"

        // ★★ v54 — مسار خفيف للأفلام والحلقات (إصلاح كراش كونان المصدر
        //   20 وطلب المستخدم): صفحات هذا القالب تحمل شبكة حلقات العمل
        //   كاملة داخل كل صفحة (قياس كونان: ٢٣٤٥ بطاقة و652KB لكل صفحة!)
        //   فكان فتح أي حلقة يبني DOM ضخماً (عشرات الميغابايت) مرة في
        //   شاشة التفاصيل وأخرى في المشغل وثالثة في التجهيز المسبق
        //   للحلقة القادمة — حتى ينفد الذاكرة وينهار التطبيق. الحلقة
        //   والفيلم لا يحتاجان الشبكة إطلاقاً: العنوان/البوستر/القصة
        //   وpost_id تُستخرج نصياً من HTML الخام بالتعبيرات النمطية
        //   (أسرع بعشرات المرات وأخف بمئات المرات) — والسيرفرات من
        //   نداء الأياكس نفسه. المسار الكامل (Jsoup + شبكة الحلقات)
        //   يبقى لبطاقات المسلسلات وحدها حيث تُعرض الحلقات فعلاً.
        val heavyGrid = item.type == ItemType.SERIES
        val raw = fetchPage(watchUrl)

        // ★ v73 — درع «الصفحة الخاطئة» للمسارين: قياس 2026-11-07 — الموقع
        //   يدخل أحياناً حالة خادم متقلبة ترد فيها ?go=watch خطأ 500/301
        //   بصفحة الرئيسية (شبكتا حلقات مدموجتان: كونان 1184 + ون بيس
        //   1153 + post_id حلقة أخرى!) فيُشغّل فيديو غير المطلوب وتُعرض
        //   حلقات أعمال أخرى. og:url في تلك الصفحة هو جذر الموقع حرفياً —
        //   نرفضه برسالة صادقة بدل المحتوى الخطأ (قياس حي: الدرع أثناء
        //   الحالة نشط فعلاً و2337 بطاقة لا تبني DOM بفضل المستخرج الخفيف)
        val ogUrl = Regex("""<meta[^>]*property=["']og:url["'][^>]*content=["']([^"']+)["']""")
            .find(raw)?.groupValues?.get(1)?.trim()
        if (ogUrl != null && Regex("""https?://[^/]+/?$""").matches(ogUrl)) {
            throw IllegalStateException(
                "الموقع قدم الصفحة الرئيسية بدل هذا العمل (حالة خادم مؤقتة) — أعد المحاولة"
            )
        }

        if (!heavyGrid) {
            val title = Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""")
                .find(raw)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() } ?: item.title
            val poster = Regex("""<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']""")
                .find(raw)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl
            // ★★★ V1.0.99 — القصة الحقيقية من div.series-story (قياس حي
            //   2026-11-25: wecima «ميد تيرم» — og:description يحمل وصف
            //   الحلقة «مشاهدة وتحميل مسلسل … الحلقة الأولى» بينما
            //   القصة الكاملة داخل <div class="series-story"><h2>📖 قصة
            //   العمل</h2><p>…</p></div> — نقرأها أولاً ونسقط لـ og)
            val plot = plotFromSeriesStory(raw)
                ?: Regex("""<meta[^>]*property=["']og:description["'][^>]*content=["']([^"']+)["']""")
                    .find(raw)?.groupValues?.get(1)?.trim()?.takeIf { it.length > 10 }
            val postId = Regex("""post_id[\s:'"=]+(\d+)""").find(raw)?.groupValues?.get(1)
                ?: Regex("""/embed/(\d+)/""").find(raw)?.groupValues?.get(1)
            val sources = if (postId != null) {
                fetchAjaxSources(postId, watchUrl)
            } else emptyList()
            if (sources.isEmpty()) {
                throw IllegalStateException(
                    "لا سيرفرات مشاهدة لهذا العمل حالياً — جرّب عملاً آخر"
                )
            }
            return DetailInfo(
                item = item.copy(title = title),
                plot = plot,
                posterUrl = poster,
                episodes = emptyList(),
                sources = sources,
                isSeries = false
            )
        }

        // ★★ v73 — إبادة كراش كونان نهائياً (طلب المستخدم: «عندما أختار أي
        //   حلقة يخرج التطبيق»): مسار بطاقات المسلسلات (SERIES) كان آخر
        //   مسار ثقيل متبقٍ — Jsoup.parse على صفحات 652KB بـ1184+ بطاقة
        //   يبني DOM بعشرات الميغابايت ثلاث مرات متزامنة (شاشة + مشغل +
        //   تجهيز مسبق) فتنفد الذاكرة على أجهزة رام صغير وOutOfMemoryError
        //   (Error لا يُمسكه catch(Exception)!) يقتل التطبيق كله. الآن كل
        //   الاستخراج نصي بالتعبيرات النمطية على HTML الخام — نفس بيانات
        //   og:* وسيرفرات الأياكس وشبكة الحلقات بترتيب مواسمها، بلا DOM
        val title = Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""")
            .find(raw)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotBlank() } ?: item.title
        val poster = Regex("""<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']""")
            .find(raw)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.startsWith("http") } ?: item.posterUrl
        val plot = plotFromSeriesStory(raw)
            ?: Regex("""<meta[^>]*property=["']og:description["'][^>]*content=["']([^"']+)["']""")
                .find(raw)?.groupValues?.get(1)?.trim()?.takeIf { it.length > 10 }
        // أو من iframe /embed/{N}/ إن غاب)
        // ★ v49 — الصيغتان المقاستان: «post_id:731}» و«post_id = '8102';»
        val postId = Regex("""post_id[\s:'"=]+(\d+)""").find(raw)?.groupValues?.get(1)
            ?: Regex("""/embed/(\d+)/""").find(raw)?.groupValues?.get(1)
        val sources = if (postId != null) {
            fetchAjaxSources(postId, watchUrl)
        } else emptyList()

        if (sources.isEmpty()) {
            throw IllegalStateException(
                "لا سيرفرات مشاهدة لهذا العمل حالياً — جرّب عملاً آخر"
            )
        }

        return DetailInfo(
            item = item,
            plot = plot,
            posterUrl = poster,
            episodes = extractEpisodesLight(raw, watchUrl),
            sources = sources,
            isSeries = title.contains("مسلسل") || title.contains("برنامج") ||
                item.type == ItemType.SERIES
        )
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())

    /**
     * ★ v34 — شبكة الحلقات المضمّنة (قياس هوت سيما: The Walking Dead
     * 11 موسماً و181 بطاقة في صفحة الحلقة نفسها؛ وقياس وي سيما: كونان
     * 2345 حلقة داخل season-1): تبويبات data-tab="season-N" ↔ #season-N
     * وكل موسم a.episode-card[data-episode-number] — أرقام المواسم
     * الصريحة تفعل نمط «المواسم المضمّنة» (S02 E05) وتعمل معها «الحلقة
     * القادمة» التلقائية.
     * ★ v49 — نُقل من هوت سيما إلى القالب المشترك (المستخرج الافتراضي)
     * فشمل وي سيما (المصدر 20) بلا أي كود إضافي.
     */
    protected open fun extractEpisodes(doc: Document): List<EpisodeRef> {
        val eps = LinkedHashMap<String, EpisodeRef>()
        for (tab in doc.select("div.episodes-container div.tab-content")) {
            val season = tab.id().removePrefix("season-").toIntOrNull()
            for (a in tab.select("a.episode-card[href]")) {
                val href = a.absUrl("href").substringBefore("#")
                if (!href.startsWith("http") || eps.containsKey(href)) continue
                val num = a.attr("data-episode-number").trim().toIntOrNull()
                    ?: Regex("(\\d+)").find(a.text())?.groupValues?.get(1)?.toIntOrNull()
                    ?: (eps.size + 1)
                eps[href] = EpisodeRef(
                    number = num,
                    label = "الحلقة $num",
                    url = href,
                    season = season
                )
            }
        }
        return eps.values.toList()
    }

    /**
     * ★ v73 — المستخرج النصي الخفيف لشبكة الحلقات (بديل Jsoup.parse —
     * إبادة كراش OOM في كونان 1184+ بطاقة): يقسم HTML الخام عند علامات
     * id="season-N" فيتبع كل بطاقة episode-card موسمها، بلا بناء DOM.
     * نفس منطق extractEpisodes الأصلي بالضبط (الرقم من data-episode-number
     * أو أول رقم بالرابط والا فالترتيب).
     */
    private fun extractEpisodesLight(raw: String, pageUrl: String): List<EpisodeRef> {
        val eps = LinkedHashMap<String, EpisodeRef>()
        val seasonMarks = Regex("""id=["']season-(\d+)["']""").findAll(raw).toList()
        if (seasonMarks.isEmpty()) return emptyList()
        val baseRoot = runCatching {
            val u = java.net.URI(pageUrl)
            u.scheme + "://" + u.host + (if (u.port > 0) ":" + u.port else "")
        }.getOrNull() ?: ""
        for ((i, mark) in seasonMarks.withIndex()) {
            val season = mark.groupValues[1].toIntOrNull() ?: continue
            val start = mark.range.last + 1
            val end = seasonMarks.getOrNull(i + 1)?.range?.first ?: raw.length
            val block = raw.substring(start, end.coerceAtMost(raw.length))
            for (tagMatch in Regex("""<a\b[^>]*episode-card[^>]*>(.*?)</a>""",
                RegexOption.DOT_MATCHES_ALL).findAll(block)) {
                val tag = tagMatch.value
                val inner = tagMatch.groupValues[1]
                val href = Regex("""href=["']([^"']+)["']""").find(tag)?.groupValues?.get(1)
                    ?.substringBefore("#")?.trim() ?: continue
                val abs = when {
                    href.startsWith("http") -> href
                    href.startsWith("/") && baseRoot.isNotBlank() -> baseRoot + href
                    else -> continue
                }
                if (!abs.startsWith("http") || eps.containsKey(abs)) continue
                // ★ الرقم: data-episode-number ثم أول رقم بنص البطاقة ثم
                //   الترتيب — لا نقرأ رقماً من المسار أبداً (مسارات
                //   /video/{معرف-المنشور}/ تحمل معرفاً لا رقم حلقة!)
                val num = Regex("""data-episode-number=["']?(\d+)["']?""").find(tag)
                    ?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""(\d+)""").find(
                        Regex("""<[^>]*>""").replace(inner, " ")
                    )?.groupValues?.get(1)?.toIntOrNull()
                    ?: (eps.size + 1)
                eps[abs] = EpisodeRef(
                    number = num,
                    label = "الحلقة $num",
                    url = abs,
                    season = season
                )
            }
        }
        return eps.values.toList()
    }

    /**
     * ★ v39 — جلب بمقاومة Cloudflare على مستوى القالب كله (قياس جهاز
     * حقيقي: 5 تصنيفات هوت سيما صفر بطاقات بتحدي «Just a moment» ثم
     * انفتاح قاطع الدوائر فتعطّل البحث والتفاصيل معاً — والموقع نفسه
     * سليم من شبكات أخرى).
     * المسار المباشر أولاً كالعادة؛ وعند تحدي/حجب فقط — سقوط فوري
     * للمتصفح الخفي الذي يحل التحدي ويحصد كوكيز cf_clearance + هويته
     * فتُكمل بقية الطلبات مباشرة بلا متصفح (نمط كراتين/سيما ناو).
     * التصنيفات الفارغة أصلاً (رد 200 حقيقي بلا بطاقات) لا تُمارَس
     * عليها العملية أصلاً فلا يُهدَر المتصفح عليها وقتاً.
     */
    private suspend fun fetchPage(url: String): String {
        val direct = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body)) {
            return direct.body
        }
        return runCatching {
            WebViewFetch.fetch(AppContext.instance, url)
        }.getOrElse {
            // المتصفح أعجز أيضاً — نعيد الجسم المباشر إن كان رداً صادقاً
            direct?.takeIf { it.isOk && !Http.isChallenge(it.body) }?.body
                ?: throw IllegalStateException(
                    "تعذر جلب الصفحة — الموقع يطلب تحقق الحماية، أعد المحاولة"
                )
        }
    }

    // ═══════════════════════════════════════════════════════════
    // نداء السيرفرات
    // ═══════════════════════════════════════════════════════════

    /**
     * GET admin-ajax.php?action=video_info&post_id=N — يتطلب مرجعاً من
     * الموقع (بلا مرجع 403 — قياس) ومع تحدي Cloudflare يسقط تلقائياً
     * للمتصفح الخفي (نمط كراتين المعتمد — يجتاز التحدي ويحمل الكوكيز)
     */
    private suspend fun fetchAjaxSources(
        postId: String,
        watchUrl: String
    ): List<VideoSource> {
        val ajax = base() + "/wp-admin/admin-ajax.php?action=video_info&post_id=$postId"
        var body: String? = null
        val direct = runCatching { Http.fetch(ajax, referer = watchUrl) }.getOrNull()
        if (direct != null && direct.isOk && !Http.isChallenge(direct.body)) {
            body = direct.body
        }
        if (body == null) {
            body = runCatching {
                WebViewFetch.fetch(AppContext.instance, ajax, rawText = true)
            }.getOrNull()
        }
        val txt = body?.takeIf { it.trim().startsWith("{") }
            ?: return emptyList()

        val arr = runCatching {
            JSONObject(txt).getJSONObject("data").getJSONArray("sources")
        }.getOrNull() ?: return emptyList()

        // ترتيب أفضلية (سياسة ألبا): المباشر ثم العائلات السريعة،
        // وأسرة WebView (مهلة 40ث) أخيراً — مع حفظ تسمية الموقع نفسها
        val out = ArrayList<Pair<Int, String>>() // (فهرس أصلي، رابط)
        val labels = HashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val o = runCatching { arr.getJSONObject(i) }.getOrNull() ?: continue
            val src = o.optString("src").trim()
            if (!src.startsWith("http")) continue
            out.add(i to src)
            labels[i] = o.optString("name").trim().ifBlank { "سيرفر ${i + 1}" }
        }
        return out.take(MAX_SERVERS)
            .sortedWith(compareBy({ embedRank(it.second) }, { it.first }))
            .map { (i, src) ->
                VideoSource(
                    id = "${cfg.id}:$postId:$i",
                    label = labels[i] ?: "سيرفر ${i + 1}",
                    url = src,
                    kind = EmbedResolver.kindOf(src),
                    ttlSeconds = null,
                    note = watchUrl
                )
            }
    }

    // ═══════════════════════════════════════════════════════════
    // التحليل
    // ═══════════════════════════════════════════════════════════

    /**
     * ★★ v49 — بطاقات مجمّعة ببوستر واحد لكل موسم (طلب المستخدم:
     * «في المسلسلات هنالك العديد من البوسترات لحلقات … اريد منك ان
     * تجمعها وتعرض كل موسم لمسلسل ببوستر واحد»):
     *
     * القالب ينشر كل حلقة كبطاقة مستقلة — عنوانها الحقيقي (h2.title)
     * يحمل «مسلسل X الموسم N الحلقة M مترجمة» بينما img.alt يحمل اسم
     * العمل+الموسم فقط ويتكرر حرفياً على كل حلقات الموسم، فكانت القائمة
     * تعرض عشرات البوسترات المتطابقة (قياس هوت سيما: 40 بطاقة كلها
     * «The Walking Dead Season 11»؛ ووي سيما: 41× كونان).
     *
     * الآن: بطاقة الحلقة (عنوانها الحقيقي فيه كلمة «حلقة») تُجمَّع
     * بمفتاح alt — بطاقة واحدة لكل (عمل+موسم) بعنوان نظيف «X — الموسم
     * N» تفتح شبكة الحلقات الكاملة (كل المواسم) من صفحة أحدث حلقة،
     * والنوع SERIES فيعمل زر المشاهدة من أول حلقة بالترتيب الصحيح.
     * بطاقات الأفلام (بلا «حلقة») تبقى مستقلة كما هي.
     */
    protected open fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (li in doc.select("li.video-grid:has(a[href])")) {
            val a = li.selectFirst("div.thumb a[href]") ?: li.selectFirst("a[href]") ?: continue
            val href = a.absUrl("href").substringBefore("#")
            if (!href.startsWith("http") || !href.contains("/video/")) continue
            val img = a.selectFirst("img")
            // ★ v49 — العنوان الحقيقي من سطر البطاقة أولاً (يحمل رقم
            //   الحلقة) — ثم alt كاحتياط (بطاقة فيلم مثلاً)
            val realTitle = li.selectFirst("h2.title a, h3.title a, .data .title a")
                ?.text()?.trim().orEmpty()
            val altTitle = img?.attr("alt")?.trim().orEmpty()
            var title = realTitle.ifBlank { altTitle }
            if (title.isBlank()) title = a.attr("title").trim()
            if (title.isBlank()) title = li.selectFirst("h3, h2")?.text()?.trim().orEmpty()
            if (title.isBlank()) continue
            val poster = img?.attr("abs:data-src")?.takeIf { it.startsWith("http") }
                ?: img?.attr("abs:src")?.takeIf { it.startsWith("http") && !it.contains("svg") }

            val isEpisodeCard = realTitle.contains("حلقة")
            if (isEpisodeCard && altTitle.isNotBlank()) {
                // تجميع الموسم: أول بطاقة (الأحدث في ترتيب الموقع) تمثله
                val key = "season:$altTitle"
                if (out.containsKey(key)) continue
                out[key] = CatalogItem(
                    siteId = id,
                    title = seasonCardTitle(altTitle),
                    url = href,
                    posterUrl = poster,
                    type = ItemType.SERIES
                )
            } else {
                val key = "url:$href"
                if (out.containsKey(key)) continue
                // ★ بطاقة فيلم/عمل مستقل: alt الأنظف أولاً — h2 يحمل
                //   الصيغة الدعائية المطوّلة («مشاهدة فيلم X 2018 مترجم»)
                //   بينما alt هو «X 2018» نظيفاً (قياس)
                out[key] = CatalogItem(
                    siteId = id,
                    title = altTitle.ifBlank { title },
                    url = href,
                    posterUrl = poster,
                    type = typeOf(altTitle.ifBlank { title })
                )
            }
        }
        return out.values.toList()
    }

    /**
     * ★ v49 — عنوان بطاقة الموسم المجمّعة: يقتلع رقم الموسم من ذيل
     * alt («مسلسل المداح الموسم 5» / «The Walking Dead Season 11»)
     * ويعيد «المداح — الموسم 5» بصيغة موحدة — وعنوان بلا موسم يعاد
     * كما هو (كونان/ون بيس: قائمة واحدة لكل العمل)
     */
    private fun seasonCardTitle(alt: String): String {
        val sn = TitleCleaner.seasonOf(alt) ?: return alt.trim()
        val name = alt.replace(
            Regex(
                """\s*[-–—]?\s*(?:الموسم|موسم|الجزء|جزء|season)\s*[:.#-]?\s*\d{1,2}\s*$""",
                RegexOption.IGNORE_CASE
            ),
            ""
        ).trim().ifBlank { alt.trim() }
        return "$name — الموسم $sn"
    }

    /** أفقية المضيف (سياسة التطبيق في قالب ألبا — قياس حي مشترك)
     *  ★ v53 — خفض المضيفين الضعاف قبل WebView مباشرة (قياس لوغ بناء
     *    52: mp4plus يعطي روابط ugc-cdn…cloudwindow-route بلا وسائط
     *    وabyssplayer يفشل فك حزمته — البداية الذكية تجرب الأحياء أولاً) */
    private fun embedRank(embedUrl: String): Int {
        if (Regex("""\.(m3u8|mp4)(\?|$)""").containsMatchIn(embedUrl)) return 0
        val h = embedUrl.substringAfter("//").substringBefore('/')
        if (h.contains("mp4plus") || h.contains("abyssplayer") ||
            h.contains("cloudwindow")
        ) return 3
        return when (EmbedResolver.kindOf(embedUrl)) {
            SourceKind.WEBVIEW -> 90
            else -> 1
        }
    }
}

/** ★ المصدر 17 — هوت سيما (قياس 2026-10-20)
 *  ★ v54 — حذف تبويب الأفلام من التصفح بطلب المستخدم («احذف قسم
 *    الافلام واتركه لما يبحث عن اي فلم يظهر وتشاهده عادي»): البحث
 *    يعيد الأفلام كما هو بلا أي تغيير — الأقسام صارت مسلسلات فقط.
 *  ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم */
object HotcimaSite : CimaTemplateSite(
    CimaConfig(
        id = "hotcima",
        title = "16 · هوت سيما",
        tagline = "أفلام ومسلسلات وأنمي",
        accentColor = 0xFF2AA8E0,
        domain = "hotcima.com",
        paginated = false,
        // ★ v43 — قياس حي 2026-10-22 (curl مباشر — عينة الأقسام الثمانية):
        //   arabic-movies/anime-movies/anime-series/turkish-series/asian-series
        //   صفر بطاقات من الموقع نفسه (هيكل 57KB بلا أي video-grid —
        //   المؤلف لم يعمرها أصلاً) بينما english-series=40 وarabic-series=41
        //   وenglish-movies=6 معمورة فعلاً — حذفنا الميتات كي لا يرى
        //   المستخدم تبويبات مكسورة، وعندما يعمرها الموقع تُعاد بسهولة
        //   ★ v54 — تبويب أفلام أجنبي حُذف بطلب المستخدم (البحث يشمل
        //   الأفلام دائماً — القسم وحده اختفى من التصفح)
        tabs = listOf(
            Triple("english_series", "مسلسلات أجنبية", "/english-series/"),
            Triple("arabic_series", "مسلسلات عربية", "/arabic-series/")
        )
    )
)
