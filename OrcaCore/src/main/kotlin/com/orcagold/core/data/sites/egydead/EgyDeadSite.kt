package com.orcagold.core.data.sites.egydead

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * ★★★ V1.0.112 — طلب المستخدم 2026-11-27: «ضف هذا المصدر كاملاً
 *   https://tv11.egydead.live/ ولا تخلط بينه وبين موقع آخر ولا
 *   مصدر آخر ولا سيرفرات أخرى. أريده أن يشغل كل الأعمال الموجودة
 *   فيه. اجلب كل الأقسام الموجودة في هذا الموقع كما هي» — ايجي ديد:
 *
 *   · العاصمة https://tv11.egydead.live وحدها (قياس حي 2026-11-27:
 *     ووردبريس بقالب egydeadc-taq — بلا تحدي حماية، كل الصفحات
 *     تجلب 200 مباشرة: الرئيسية 133KB والأقسام 114KB والفيلم 122KB).
 *
 * البنية المقيسة حياً 2026-11-27 (كل الأقسام كما في قائمة الموقع):
 *  - البطاقات في كل القوائم: li.movieItem > a[title] > img[src] +
 *    h1.BottomTitle (الرئيسية وقوائم الأقسام والبحث و«شاهد أيضا»)
 *  - الأفلام: روابطها مباشرة /{slug}/ (بلا بادئة مسار)
 *  - المسلسلات: /serie/{slug}/ → المواسم /season/{slug}/ →
 *    الحلقات /episode/{slug}/ — سلاسل الأفلام /assembly/ تُعرض ضمن
 *    تصفح الأفلام لكنها تعمل مثل فيلم (بوسترات متسلسلة داخلها)
 *  - الترقيم: ?page=N (مقيس: english-movies صفحة 2 = 48 بطاقة)
 *  - البحث: /?s={q} (مقيس «spider»: 48 نتيجة تعمل)
 *  - الأقسام أفلام /category/… والمسلسلات /series-category/… —
 *    القائمة الكاملة أسفل في SECTIONS (كل قسم وفرعه كما هي بأسمائها)
 *
 * السيرفرات (عزل صارم بطلب المستخدم — من صفحة العمل حصراً):
 *  1. صفحة الفيلم/الحلقة تحمل زر «المشاهده والتحميل» الذي يرسل
 *     POST View=1 إلى نفس رابط الصفحة (مقيس) فيعود HTML فيه قائمة
 *     mob-servers: li[data-link] — كل سيرفر رابط نطاق وسيط متغير
 *     (مثال مقيس q7v3k8m2p1.top/iframe/{hash} — النطاق يتغير فلا
 *     يُصلب أبداً) + قسم donwload-servers-list للتحميل (نتجاهله).
 *  2. صفحة iframe الوسيطة Vuetify/Inertia SSR تحمل حالة JSON في
 *     script[data-page="app"] وفيها «version» إلزامية للترويسة.
 *  3. ★ اكتشاف القياس: طلب نفس رابط الiframe بترويسات Inertia
 *     الجزئية (X-Inertia: true + X-Inertia-Version من JSON +
 *     X-Inertia-Partial-Component: files/mirror/video +
 *     X-Inertia-Partial-Data: streams + Accept: json) يعيد JSON
 *     كامل الجودات والمرايا (مقيس فيلم Animals 2026: جودتان ×
 *     10 مرايا لكل جودة: uqload/vidmoly/streamwish/mixdrop/
 *     doodstream/vidara/byse/earnvids/voe/streamruby) — بلا
 *     الترويسة Version يرد الموقع 409 (مقيس).
 *  4. المرايا كلها مضيفون معروفون يفكّهم الموزّع المركزي:
 *     uqload/vidmoly/mixdrop/streamwish → PACKER، doodstream →
 *     DOOD، voe/vidora → WEBVIEW، byse → BYSE، vidara → VIDARA —
 *     كل مرآة تُسلَّم بمرجعها الصحيح فيبقى التشغيل من ايجي ديد
 *     وحده بلا أي خلط بمصدر آخر.
 */
object EgyDeadSite : SiteModule {

    override val id = "egydeadtv"
    override val title = "ايجي ديد Tv11"
    override val tagline = "tv11.egydead.live — ووردبريس ايجي ديد بكل أقسامه (مستقل تماماً عن ايجي ديد كندا)"
    override val accentColor = 0xFF7B2D26L
    override val category = SiteCategory.GENERAL

    // ═══════════════════════════════════════════════════════════
    // الأقسام — كل قسم وفرع كما في قائمة الموقع (قياس 2026-11-27:
    // 115 عنصر قائمة — استخرجناها كلها بأسمائها ومساراتها الحرفية)
    // ═══════════════════════════════════════════════════════════
    private data class Section(val path: String, val label: String)

    private val MOVIE_SECTIONS = listOf(
        Section("/category/english-movies/", "أفلام أجنبي"),
        Section("/category/english-movies/english-movies-dubbed/", "أفلام أجنبية مدبلجة"),
        Section("/category/english-movies/united-states-movies/", "أفلام أمريكية"),
        Section("/category/english-movies/argentine-movies/", "أفلام أرجنتينية"),
        Section("/category/english-movies/spanish-movies/", "أفلام اسبانية"),
        Section("/category/english-movies/estonian-movies/", "أفلام استونية"),
        Section("/category/english-movies/uruguay-movies/", "أفلام الأاوروغوايانية"),
        Section("/category/english-movies/german-movies/", "أفلام المانية"),
        Section("/category/english-movies/افلام-ايطالية/", "أفلام ايطالية"),
        Section("/category/english-movies/افلام-برازيلية/", "أفلام برازيلية"),
        Section("/category/english-movies/افلام-بريطانية/", "أفلام بريطانية"),
        Section("/category/english-movies/افلام-بلجيكية/", "أفلام بلجيكية"),
        Section("/category/english-movies/افلام-بولندية/", "أفلام بولندية"),
        Section("/category/english-movies/german-movies/افلام-جورجية/", "أفلام جورجية"),
        Section("/category/english-movies/افلام-دنماركية/", "أفلام دنماركية"),
        Section("/category/english-movies/افلام-روسية/", "أفلام روسية"),
        Section("/category/english-movies/افلام-رومانية/", "أفلام رومانية"),
        Section("/category/english-movies/افلام-سويدية/", "أفلام سويدية"),
        Section("/category/english-movies/افلام-فرنسية/", "أفلام فرنسية"),
        Section("/category/english-movies/افلام-فنلندية/", "أفلام فنلندية"),
        Section("/category/english-movies/افلام-قصيرة/", "أفلام قصيرة"),
        Section("/category/english-movies/افلام-كندية/", "أفلام كندية"),
        Section("/category/english-movies/افلام-كولومبية/", "أفلام كولومبية"),
        Section("/category/english-movies/افلام-ليتوانيا/", "أفلام ليتوانيا"),
        Section("/category/english-movies/افلام-مكسيكية/", "أفلام مكسيكية"),
        Section("/category/english-movies/افلام-نرويجية/", "أفلام نرويجية"),
        Section("/category/english-movies/افلام-نمساوية/", "أفلام نمساوية"),
        Section("/category/english-movies/افلام-هولندية/", "أفلام هولندية"),
        Section("/category/english-movies/افلام-يونانية/", "أفلام يونانية"),
        Section("/category/hindi-movies/", "أفلام هندية"),
        Section("/category/hindi-movies/hindi-movies-dubbed/", "أفلام هندية مدبلجة"),
        Section("/category/افلام-اسيوية/", "أفلام آسيوية"),
        Section("/category/افلام-اسيوية/افلام-اندونيسيا/", "أفلام اندونيسيا"),
        Section("/category/افلام-اسيوية/افلام-ايرانية/", "أفلام ايرانية"),
        Section("/category/افلام-اسيوية/افلام-تايلندية/", "أفلام تايلندية"),
        Section("/category/افلام-اسيوية/افلام-تايوانية/", "أفلام تايوانية"),
        Section("/category/افلام-اسيوية/افلام-صينية/", "أفلام صينية"),
        Section("/category/افلام-اسيوية/افلام-فلبينية/", "أفلام فلبينية"),
        Section("/category/افلام-اسيوية/افلام-فيتنامية/", "أفلام فيتنامية"),
        Section("/category/افلام-اسيوية/افلام-كورية/", "أفلام كورية"),
        Section("/category/افلام-اسيوية/افلام-يابانية/", "أفلام يابانية"),
        Section("/category/افلام-افريقية/", "أفلام افريقية"),
        Section("/category/افلام-انمي/", "أفلام انمي"),
        Section("/category/افلام-انمي/افلام-انمي-صينية/", "أفلام انمي صينية"),
        Section("/category/افلام-انمي/افلام-انمي-كورية/", "أفلام انمي كورية"),
        Section("/category/افلام-انمي/افلام-انمي-مدبلجة/", "أفلام انمي مدبلجة"),
        Section("/category/افلام-تركية/", "أفلام تركية"),
        Section("/category/افلام-تركية/افلام-تركية-مدبلجة/", "أفلام تركية مدبلجة"),
        Section("/category/افلام-عربي/", "أفلام عربي"),
        Section("/category/افلام-عربي/saudi-arabia-movies/", "أفلام سعودية"),
        Section("/category/افلام-عربي/افلام-عراقية/", "أفلام عراقية"),
        Section("/category/افلام-عربي/افلام-فلسطينية/", "أفلام فلسطينية"),
        Section("/category/افلام-عربي/افلام-كويتية/", "أفلام كويتية"),
        Section("/category/افلام-عربي/افلام-لبنانية/", "أفلام لبنانية"),
        Section("/category/افلام-عربي/افلام-مصرية/", "أفلام مصرية"),
        Section("/category/افلام-عربي/افلام-مغربية/", "أفلام مغربية"),
        Section("/category/افلام-كرتون/", "أفلام كرتون"),
        Section("/category/افلام-كرتون/افلام-كرتون-ديزني-باللهجة-المصرية/", "أفلام كرتون ديزني باللهجة المصرية"),
        Section("/category/افلام-وثائقية/", "أفلام وثائقية"),
        Section("/category/افلام-وثائقية/افلام-وثائقية-مدبلجة/", "أفلام وثائقية مدبلجة"),
        Section("/category/رياضة/", "رياضة"),
        Section("/category/عروض-وحفلات/", "عروض وحفلات"),
        Section("/category/eslamgizawy-movies/", "أفلام اسلام الجيزاوي")
    )

    private val SERIES_SECTIONS = listOf(
        Section("/series-category/english-series/", "مسلسلات أجنبي"),
        Section("/series-category/english-series-dubbed/", "مسلسلات أجنبي مدبلجة"),
        Section("/series-category/german-series/", "مسلسلات المانية"),
        Section("/series-category/italian-series/", "مسلسلات ايطالية"),
        Section("/series-category/danish-series/", "مسلسلات دنماركية"),
        Section("/series-category/russian-series/", "مسلسلات روسية"),
        Section("/series-category/swedish-series/", "مسلسلات سويدية"),
        Section("/series-category/marvel-universe-series/", "مسلسلات عالم مارفل"),
        Section("/series-category/french-series/", "مسلسلات فرنسية"),
        Section("/series-category/finnish-series/", "مسلسلات فنلندية"),
        Section("/series-category/short-series/", "مسلسلات قصيرة"),
        Section("/series-category/norwegian-series/", "مسلسلات نرويجية"),
        Section("/series-category/austrian-series/", "مسلسلات نمساوية"),
        Section("/series-category/dutch-series/", "مسلسلات هولندية"),
        Section("/series-category/greek-series/", "مسلسلات يونانية"),
        Section("/series-category/asian-series/", "مسلسلات آسيوية"),
        Section("/series-category/asian-series-dubbed/", "مسلسلات آسيوية مدبلجة"),
        Section("/series-category/indonesian-series/", "مسلسلات اندونيسية"),
        Section("/series-category/thai-series/", "مسلسلات تايلندية"),
        Section("/series-category/taiwanese-series/", "مسلسلات تايوانية"),
        Section("/series-category/chinese-series/", "مسلسلات صينية"),
        Section("/series-category/filipino-series/", "مسلسلات فلبينية"),
        Section("/series-category/korean-series/", "مسلسلات كورية"),
        Section("/series-category/japanese-series/", "مسلسلات يابانية"),
        Section("/series-category/african-series/", "مسلسلات افريقية"),
        Section("/series-category/anime-series/", "مسلسلات انمي"),
        Section("/series-category/american-anime/", "انميات أمريكية"),
        Section("/series-category/chinese-anime/", "انميات صينية"),
        Section("/series-category/korean-anime/", "انميات كورية"),
        Section("/series-category/hindi-anime/", "انميات هندية"),
        Section("/series-category/anime-series-dubbed/", "مسلسلات انمي مدبلجة"),
        Section("/series-category/turkish-series/", "مسلسلات تركية"),
        Section("/series-category/turkish-series-dubbed/", "مسلسلات تركية مدبلجة"),
        Section("/series-category/arabic-series/", "مسلسلات عربي"),
        Section("/series-category/cartoon-series/", "مسلسلات كرتون"),
        Section("/series-category/marvel-universe-animation-series/", "مسلسلات انيميشن عالم مارفل"),
        Section("/series-category/french-animation-series/", "مسلسلات انيميشن فرنسية"),
        Section("/series-category/cartoon-series-dubbed/", "مسلسلات كرتون مدبلجة"),
        Section("/series-category/latino-series/", "مسلسلات لاتينية"),
        Section("/series-category/latino-series-dubbed/", "مسلسلات لاتينية مدبلجة"),
        Section("/series-category/argentine-series/", "مسلسلات أرجنتينية"),
        Section("/series-category/spanish-series/", "مسلسلات اسبانية"),
        Section("/series-category/brazilian-series/", "مسلسلات برازيلية"),
        Section("/series-category/colombian-series/", "مسلسلات كولومبية"),
        Section("/series-category/mexican-series/", "مسلسلات مكسيكية"),
        Section("/series-category/indian-series/", "مسلسلات هندية"),
        Section("/series-category/indian-series-dubbed/", "مسلسلات هندية مدبلجة"),
        Section("/series-category/documentary-series/", "مسلسلات وثائقية"),
        Section("/series-category/documentary-series-dubbed/", "مسلسلات وثائقية مدبلجة"),
        Section("/series-category/tv-shows/", "برامج تلفزيونية")
    )

    override val browseTabs: List<BrowseTab> =
        listOf(BrowseTab("home", "الرئيسية")) +
            MOVIE_SECTIONS.map { BrowseTab("m|${it.path}", it.label) } +
            SERIES_SECTIONS.map { BrowseTab("s|${it.path}", it.label) }

    private fun home(): String = "https://tv11.egydead.live/"
    private fun isOurHost(u: String): Boolean =
        runCatching { URI(u).host?.lowercase() }.getOrNull()?.endsWith("egydead.live") == true

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = when {
                    tabId == "home" && page <= 1 -> home()
                    tabId == "home" -> null // الرئيسية بلا ترقيم — صفحة واحدة
                    tabId.startsWith("m|") || tabId.startsWith("s|") -> {
                        val path = tabId.substring(2)
                        if (page <= 1) home().trimEnd('/') + path
                        else home().trimEnd('/') + path + "?page=$page/"
                    }
                    else -> null
                } ?: return@withContext emptyList()
                val r = Http.fetch(url, referer = home())
                if (!r.isOk) {
                    Diag.w(Diag.Cat.NET, id, "تعذر فتح القسم ${tabId.substringAfter('|')}",
                        "الرابط: $url\nالرمز: ${r.code}")
                    return@withContext emptyList()
                }
                parseCards(r.body)
            }.getOrElse { e ->
                Diag.e(Diag.Cat.NET, id, "خطأ في جلب القسم",
                    "tabId: $tabId\nالاستثناء: ${e.message}")
                emptyList()
            }
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            runCatching {
                val q = URLEncoder.encode(query.trim(), "UTF-8")
                val url = if (page <= 1) "${home()}?s=$q"
                else "${home()}?s=$q&page=$page/"
                val r = Http.fetch(url, referer = home())
                if (!r.isOk) return@withContext emptyList()
                parseCards(r.body)
            }.getOrElse { emptyList() }
        }

    /**
     * فاكّ البطاقات الموحّد — li.movieItem في كل قوالب الموقع
     * (الرئيسية/الأقسام/البحث/المواسم/«شاهد أيضا» — مقيس مشترك).
     * الأنواع من نمط الرابط: /episode/ حلقة، /serie/ و/season/
     * مسلسل، وما عداهما (روابط الأفلام المباشرة و/assembly/) فيلم.
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val out = LinkedHashMap<String, CatalogItem>()
        for (li in doc.select("li.movieItem")) {
            val a = li.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (href.trimEnd('/') == home().trimEnd('/')) continue
            var title = a.attr("title").trim()
            if (title.isBlank()) {
                title = li.selectFirst("h1.BottomTitle")?.text()?.trim()
                    ?: a.selectFirst("h1.BottomTitle")?.text()?.trim() ?: ""
            }
            if (title.isBlank()) continue
            val poster = li.selectFirst("img[src]")?.attr("abs:src")
                ?.takeIf { it.startsWith("http") }
            val h = href.trimEnd('/') + "/"
            if (out.containsKey(h)) continue
            val type = when {
                h.contains("/episode/") -> ItemType.EPISODE
                h.contains("/serie/") || h.contains("/season/") -> ItemType.SERIES
                else -> ItemType.MOVIE
            }
            out[h] = CatalogItem(
                siteId = id,
                title = TitleCleaner.cleanTitle(title),
                url = h,
                posterUrl = poster,
                type = type
            )
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — فيلم: قصة/بوستر/سيرفرات مباشرة؛ مسلسل: مواسمه
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val r = Http.fetch(item.url, referer = home())
            if (!r.isOk) {
                return@withContext DetailInfo(
                    item = item,
                    sourcesNote = "تعذر فتح هذا العمل في ايجي ديد — أعد المحاولة"
                )
            }
            val doc = Jsoup.parse(r.body, item.url)

            // البوستر: og:image (مقيس — رابط كامل دائماً)
            val poster = doc.selectFirst("meta[property=og:image]")
                ?.attr("content")?.trim()?.takeIf { it.startsWith("http") }
                ?: doc.selectFirst(".singlePoster img[src]")?.attr("abs:src")
                ?: item.posterUrl

            // القصة: «القصه</span> <p>…</p>» (مقيس — النص العربي)
            val plot = doc.select("div.LeftBox li, .story p, p").asSequence()
                .mapNotNull { p ->
                    val t = p.text().trim()
                    if (t.length >= 40 && !t.startsWith("القسم") &&
                        !t.startsWith("النوع") && !t.startsWith("الجوده")
                    ) t else null
                }.firstOrNull()
                ?: doc.body().select("p").asSequence()
                    .map { it.text().trim() }
                    .firstOrNull { it.length in 40..1500 && "القصه" in r.body.substringBefore(it) }
                ?: run {
                    // المسار المؤكد: <span>القصه</span> <p>…</p>
                    val i = r.body.indexOf("القصه</span>")
                    if (i > 0) {
                        val seg = r.body.substring(i, minOf(i + 3000, r.body.length))
                        Regex("<p>(.*?)</p>", RegexOption.DOT_MATCHES_ALL)
                            .find(seg)?.groupValues?.get(1)
                            ?.replace(Regex("<[^>]+>"), "")?.trim()
                            ?.takeIf { it.isNotBlank() }
                    } else null
                }

            // معلومات السنة/الجودة من صندوق LeftBox (مقيس) — تُلحق
            // بالملاحظة كي تظهر في بطاقة التفاصيل (القالب لا يفصح
            // عن تقييم IMDb فلا نخترع واحداً)
            var year: String? = null
            var quality: String? = null
            for (li in doc.select(".LeftBox li")) {
                val t = li.text()
                if (t.startsWith("السنه")) {
                    year = li.selectFirst("a")?.text()?.trim()
                } else if (t.startsWith("الجوده")) {
                    quality = li.selectFirst("a")?.text()?.trim()
                }
            }
            val metaNote = listOfNotNull(year?.let { "سنة $it" }, quality)
                .takeIf { it.isNotEmpty() }?.joinToString(" · ")

            val isSeriePage = item.url.contains("/serie/") || item.url.contains("/season/")
            if (!isSeriePage) {
                // ★ فيلم (أو حلقة من البطاقات): سيرفرات المشاهدة مباشرة
                val sources = collectServers(item.url, r.body)
                DetailInfo(
                    item = item,
                    plot = plot,
                    posterUrl = poster,
                    sources = sources,
                    isSeries = false,
                    sourcesNote = when {
                        sources.isEmpty() ->
                            "لا تتوفر سيرفرات مشاهدة لهذا العمل في ايجي ديد حالياً"
                        metaNote != null -> metaNote
                        else -> null
                    }
                )
            } else {
                // ★ مسلسل/موسم: حلقاته من بطاقات movieItem (المواسم تعرض
                //   حلقاتها مباشرة — مقيس peacemaker s02)
                val episodes = parseEpisodes(doc)
                // إن كانت صفحة مسلسل بلا حلقات مباشرة → أول مواسمه (يفتحها
                //   المستخدم من فهرس الحلقات — نفس سلوك جيت أنيمركو)
                if (episodes.isEmpty() && item.url.contains("/serie/")) {
                    val firstSeason = doc.select("a[href]").map { it.attr("abs:href") }
                        .firstOrNull { it.contains("/season/") && isOurHost(it) }
                    if (firstSeason != null) {
                        val sr = Http.fetch(firstSeason.trimEnd('/') + "/", referer = item.url)
                        if (sr.isOk) {
                            val sDoc = Jsoup.parse(sr.body, firstSeason)
                            val eps = parseEpisodes(sDoc)
                            return@withContext DetailInfo(
                                item = item,
                                plot = plot,
                                posterUrl = poster,
                                episodes = eps,
                                isSeries = true,
                                sourcesNote = if (eps.isEmpty())
                                    "لا تتوفر حلقات لهذا المسلسل في ايجي ديد حالياً" else null
                            )
                        }
                    }
                }
                DetailInfo(
                    item = item,
                    plot = plot,
                    posterUrl = poster,
                    episodes = episodes,
                    isSeries = true,
                    sourcesNote = if (episodes.isEmpty())
                        "لا تتوفر حلقات لهذا المسلسل في ايجي ديد حالياً" else null
                )
            }
        }

    /**
     * حلقات الموسم بنمطي الموقع (كلاهما مقيس 2026-11-27):
     *  · صفحات المواسم: div.EpsList > li > a[title=«… الحلقة N …»]
     *    بنص «حلقه N» — بلا بطاقات movieItem إطلاقاً (peacemaker s02)
     *  · الرئيسية والقوائم: li.movieItem بروابط /episode/ (احتياطي)
     * الرقم من نص الرابط (-e04/s02e01) ثم العنوان.
     */
    private fun parseEpisodes(doc: Document): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()

        fun addEpisode(href: String, title: String) {
            val h = href.substringBefore("#").trim().trimEnd('/') + "/"
            if (!h.contains("/episode/") || !isOurHost(h) || out.containsKey(h)) return
            val dec = runCatching { URLDecoder.decode(h, "UTF-8") }.getOrDefault(h)
            val num = Regex("""-e(\d{1,3})(?:/|$)""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""الحلقة\s*(\d{1,3})""").find(title)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""حلقه\s*(\d{1,3})""").find(title)?.groupValues?.get(1)?.toIntOrNull()
                ?: return
            val season = Regex("""-s(\d{1,2})e\d{1,3}""").find(dec)?.groupValues?.get(1)?.toIntOrNull()
                ?: arabicSeasonOf(title)
            out[h] = EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = h,
                season = season
            )
        }

        // النمط الأول (المواسم): EpsList — الأصلي في القالب
        for (a in doc.select(".EpsList a[href]")) {
            addEpisode(a.attr("abs:href"), a.attr("title").ifBlank { a.text() })
        }
        // النمط الثاني (احتياطي): بطاقات movieItem بروابط حلقات
        if (out.isEmpty()) {
            for (li in doc.select("li.movieItem")) {
                val a = li.selectFirst("a[href]") ?: continue
                addEpisode(a.attr("abs:href"), a.attr("title").ifBlank {
                    li.selectFirst("h1.BottomTitle")?.text() ?: ""
                })
            }
        }
        return out.values.sortedWith(compareBy({ it.season ?: 0 }, { it.number }))
    }

    /** رقم الموسم من العنوان العربي («الموسم الثاني» → 2 — قياس القالب) */
    private fun arabicSeasonOf(title: String): Int? {
        val words = mapOf(
            "الاول" to 1, "الأول" to 1, "الثاني" to 2, "الثالثة" to 3,
            "الرابع" to 4, "الخامس" to 5, "السادس" to 6, "السابع" to 7,
            "الثامن" to 8, "التاسع" to 9, "العاشر" to 10
        )
        val m = Regex("""الموسم\s*(\S+)""").find(title) ?: return null
        val w = m.groupValues[1]
        return words[w] ?: Regex("""^(\d{1,2})$""").find(w)?.value?.toIntOrNull()
    }

    // ═══════════════════════════════════════════════════════════
    // السيرفرات — POST View=1 ثم API Inertia للجودات والمرايا
    // (الاكتشاف المقيس كاملاً 2026-11-27 — انظر رأس الملف)
    // ═══════════════════════════════════════════════════════════

    /**
     * يجلب سيرفرات المشاهدة لصفحة عمل (فيلم/حلقة):
     * POST View=1 → mob-servers li[data-link] (روابط iframe الوسيطة)
     * → لكل رابط: API Inertia يعطي الجودات ومراياها.
     * كل مرآة تصبح VideoSource باسم «الجودة · المضيف» مثل القالب
     * الأصلي («1080p · uqload») — حصراً من ايجي ديد بلا أي خلط.
     */
    private suspend fun collectServers(pageUrl: String, pageHtml: String): List<VideoSource> =
        withContext(Dispatchers.IO) {
            val out = ArrayList<VideoSource>()
            runCatching {
                // 1) POST View=1 — صفحة السيرفرات (مقيس: نفس رابط الصفحة)
                val vp = Http.post(
                    url = pageUrl,
                    body = "View=1",
                    referer = pageUrl,
                    contentType = "application/x-www-form-urlencoded"
                )
                if (!vp.isOk) {
                    Diag.w(Diag.Cat.VIDEO, id, "تعذر فتح صفحة السيرفرات (POST View=1)",
                        "الرابط: $pageUrl\nالرمز: ${vp.code}")
                    return@withContext out
                }
                val doc = Jsoup.parse(vp.body, pageUrl)
                // 2) روابط iframe الوسيطة — النطاق متغير فلا يُقبل إلا
                //    ما جاء في data-link نفسه (مقيس q7v3k8m2p1.top)
                val iframes = doc.select(".mob-servers li[data-link], .serversList li[data-link]")
                    .mapNotNull { it.attr("data-link").trim().takeIf { u -> u.startsWith("http") } }
                    .distinct()
                if (iframes.isEmpty()) {
                    Diag.i(Diag.Cat.VIDEO, id,
                        "لا سيرفرات مشاهدة ظاهرة في صفحة العمل",
                        "الرابط: $pageUrl — قد يكون العمل تحميلاً فقط أو محذوفاً")
                    return@withContext out
                }
                var rank = 0
                for (frameUrl in iframes) {
                    // 3) حالة Inertia من صفحة الiframe — version إلزامية
                    val page = Http.fetch(frameUrl, referer = home())
                    if (!page.isOk || page.body.isBlank()) continue
                    val version = Regex(""""version"\s*:\s*"([^"]+)"""")
                        .find(page.body)?.groupValues?.get(1) ?: continue
                    // 4) API الجودات والمرايا (مقيس — بلا Version يرد 409)
                    val api = Http.fetch(
                        url = frameUrl,
                        referer = home(),
                        extraHeaders = mapOf(
                            "X-Inertia" to "true",
                            "X-Inertia-Version" to version,
                            "X-Inertia-Partial-Component" to "files/mirror/video",
                            "X-Inertia-Partial-Data" to "streams",
                            "X-Requested-With" to "XMLHttpRequest",
                            "Accept" to "application/json"
                        )
                    )
                    if (!api.isOk) continue
                    // 5) إعراب الجودات والمرايا من JSON يدوياً (لا مكتبة
                    //    JSON هنا — نفس أسلوب بقية المصادر في تحليل نصي)
                    for (quality in Regex(
                        """\{"hashId":"[^"]+","label":"([^"]*)"[^\[]*"mirrors":\[([\s\S]*?)\]}"""
                    ).findAll(api.body)) {
                        val label = quality.groupValues[1].trim()
                        for (mirror in Regex(
                            """\{"driver":"([^"]+)","link":"([^"]+)""""
                        ).findAll(quality.groupValues[2])) {
                            val driver = mirror.groupValues[1]
                            var link = mirror.groupValues[2]
                                .replace("\\/", "/").replace("\\\"", "\"")
                            if (link.startsWith("//")) link = "https:$link"
                            if (!link.startsWith("http")) continue
                            out.add(
                                VideoSource(
                                    id = "$rank",
                                    label = driver.replaceFirstChar { it.uppercase() },
                                    quality = label.ifBlank { null },
                                    url = link,
                                    kind = EmbedResolver.kindOf(link),
                                    note = home()
                                )
                            )
                            rank++
                        }
                    }
                }
                Diag.i(Diag.Cat.VIDEO, id,
                    "جُمع ${out.size} سيرفر مشاهدة من ايجي ديد",
                    "الصفحة: $pageUrl")
            }.onFailure { e ->
                Diag.e(Diag.Cat.VIDEO, id, "خطأ في جمع السيرفرات",
                    "الصفحة: $pageUrl\nالاستثناء: ${e.message}")
            }
            out
        }

    /** حل السيرفر — المرايا كلها مضيفون معروفون لدى الموزّع المركزي */
    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // المرجع للمضيف الوسيط عند جلب صفحة embed هو ايجي ديد
            // (مقيس allow_domain يشترطه) ثم كل فاكّ مضيف يضبط مرجع
            // وسائطه النهائي بنفسه — العزل الكامل بلا خلط بمصدر آخر
            EmbedResolver.resolve(source, source.note ?: home())
        }
}
