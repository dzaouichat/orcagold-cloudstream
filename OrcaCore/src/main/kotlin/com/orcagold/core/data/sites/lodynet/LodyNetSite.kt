package com.orcagold.core.data.sites.lodynet
import com.orcagold.core.shim.Base64Shim

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ★ السيرفر 9 — لودي نت (lodynet.top → الواجهة lodynet.watch تحوّل إليه) — v2.4.0
 *
 * المسلسلات التركية والهندية (+ أفلامها) — ووردبريس بقالب Lodynet2020
 * بلا أي حماية (كل القياسات 200 مباشرة — 2026-10-06).
 *
 * البنية الحية المُقاسة بالكامل:
 *  - البطاقات: div.ItemNewly > a[title][href] + div.NewlyCover[data-src]
 *    (بوستر 220x220 — data-src وليس src!) + div.NewlyRibbon (مترجم/مدبلج)
 *    + div.NewlyEpNumber (رقم الحلقة) + div.NewlyTitle.
 *  - الأقسام (معرفات التصنيف الثابتة — قياس):
 *      مسلسلات تركية  = 36   (/category/مشاهدة-مسلسلات-تركية/  ★ v2.4.2:
 *                              الموقع غيّر السلاگ من مسلسلات-تركي بتحويل 301)
 *      مسلسلات هندية  = 3    (/category/مسلسلات-هنديه/ ⚠ هنديه بالهاء)
 *      أفلام هندية    = 6    (/category/أفلام-هندية/)
 *      أفلام تركية    = 4831 (/category/أفلام-تركية-مترجم/)
 *  - الترقيم: الصفحة 1 = HTML ثابت (21 بطاقة)، والصفحات التالية عبر
 *    POST (urlencoded) /wp-content/themes/Lodynet2020/Api/RequestExpansion.php
 *    بجسد: indicator={page} & type=Categories & id={catId}
 *    → JSON {Recall:bool, Items:[{name, url(نسبي), cover(نسبي), ribbon,
 *      Date, episode}]} — episode=0 لبطاقات المسلسلات و>0 للحلقات.
 *  - البحث: /?s={q} (صفحة واحدة — قياس 32 نتيجة).
 *  - المسلسل = صفحة /category/{slug} تسرد حلقاته (ItemNewly بترقيم
 *    تنازلي) + نفس آلية expansion لاستكمال البقية — نجلب الكل حتى
 *    نهايته (حل مشكلة «الحلقات لا تظهر كلها» من البداية).
 *
 *  ⚠ قياس 2026-10-07 (v2.4.1): سرد القالب نفسه مكسور من جهة الموقع!
 *    هوس: 60 حلقة فعلياً لكن RequestExpansion p2 يعيد حلقة واحدة
 *    وRecall=false فيتوقف السرد عند 21؛ أنيس دربي: السرد يقفز 147→95
 *    (فجوة القالب) بينما كل الحلقات موجودة وقابلة للتشغيل.
 *    → الحل الأمتن: ووردبريس REST مفتوح بلا حماية:
 *      /wp-json/wp/v2/categories?slug={slug} → {id, count} (count=العدد الحقيقي)
 *      /wp-json/wp/v2/posts?categories={id}&per_page=100&page={p}
 *        → [{title.rendered «… الحلقة N», link}] — كل الحلقات بلا فجوات
 *      (قياس: هوس 60/60 كاملة، أنيس دربي 166/166 كاملة، جوهي 71/71،
 *       عثمان 41/41، ترقيم أرقام عربية-هندية ١٠٨ يعمل بالتوحيد)
 *    مسار REST هو الأساس، والسرد القديم (HTML+expansion) احتياط عند فشله.
 *  - صفحة الحلقة/الفيلم تحمل جاهزة داخل <script>:
 *      const PostData = { ServersWatch: [{Name, Embed(base64), Id,
 *      Encrypted}, …], … }  ← فك Base64 = رابط embed مباشر
 *      window.PageData = {"TokenVidlo":"?st=…&e=…", "TokenPlus1":"…"}
 *      (يُلحق التوكن برابط vidlo.us / Plus1 — قياس SwitchServer في
 *      script_single.js)
 *    السيرفرات Encrypted=true (VIP / Lody Plus 1) embeds فارغة → تُتخطى.
 *
 * حل المضيفين (كلها عبر الموزّع الموحد + مساران خاصان):
 *  1) megamax.me/iframe/{code} → Inertia partial (نفس بروتوكول السيرفر 7
 *     المُقاس بالكامل) → مرايا الجودات (lulustream/streamwish/voe/
 *     streamtape/mixdrop/doodstream/uqload/byse/vidara…).
 *  2) lodynet.upns.live/#{id} → مشغل الموقع نفسه — نفس عائلة upns
 *     في risto: GET /api/v1/video?id= → هيكس AES-128-CBC (المفتاح
 *     والIV ثابتان) → cfNative = HLS 720p بلا أي مرجع (المرجع=403).
 *  3) streamhls.to (عائلة savefiles): POST /dl بجسد op=embed&file_code=
 *     {code}&auto=1&referer=lodynet → HTML فيه m3u8 مباشر (urlset) —
 *     يُشغَّل بمرجع lodynet (قياس: 200 بمرجع الموقع، 403 بدونه/بتوكن قديم).
 *  4) vidlo.us: embed + TokenVidlo (صفحة 404 من بيئة القياس — يُترك
 *     للمحاولة ويتجاوز المشغل تلقائياً إن فشل).
 *  5) البقية عبر EmbedResolver: vidmoly (PACKER ✓)، hgcloud/streamwish
 *     (STREAMHG ✓)، playmogo/dsvplay/doodstream (DOOD)، morencius
 *     (VidHide/vidhide)، mixdrop، uqload، adblocktape (STREAMTAPE)…
 *  - الموتى تاريخياً (openload/vev.io/streamango/vidup/thevideo) تُستثنى
 *    من القائمة كلياً (سياسة v2.3.3: لا طلبات عبثية).
 */
object LodyNetSite : SiteModule {

    private const val TAG = "LODYNET"

    override val id = "lodynet"
    override val title = "19 · لودي نت"
    override val tagline = "أفلام ومسلسلات تركية وهندية" // v2.4.2 — تسمية المستخدم
    override val accentColor = 0xFF00BCD4

    override val browseTabs = listOf(
        BrowseTab("tr_series", "مسلسلات تركية"),
        BrowseTab("in_series", "مسلسلات هندية"),
        BrowseTab("in_movies", "أفلام هندية"),
        BrowseTab("tr_movies", "أفلام تركية"),
    )

    /** تعريف تبويب: مسار الصفحة الأولى + معرف التصنيف لترقيم expansion */
    private data class TabDef(val path: String, val catId: String)

    private val tabs = mapOf(
        // ⚠ المسارات حرفياً كما في القائمة العلوية للموقع
        // ★ v2.4.2: الموقع غيّر سلاگ التركية (301 → مشاهدة-مسلسلات-تركية)
        //   (معرف التصنيف ثابت 36 — تأكد قياساً بعد تغيير السلاگ)
        // ★ V1.0.34 — قياس حي 2026-11-16: سلاة «مشاهدة-مسلسلات-تركية» القديم صار
            //   صفحة فارغة (200 بلا أي بطاقة) — السلاة الحالي «مسلسلات-تركي»
            //   (معرف التصنيف 36 ثابت — من قائمة الموقع الرسمية)
            "tr_series" to TabDef("/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a/", "36"),
        "in_series" to TabDef("/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%87%d9%86%d8%af%d9%8a%d9%87/", "3"),
        "in_movies" to TabDef("/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%87%d9%86%d8%af%d9%8a%d8%a9/", "6"),
        "tr_movies" to TabDef("/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/", "4831"),
    )

    /** أقصى صفحات expansion لتفاصيل المسلسل (20 حلقة/صفحة → 280 حلقة) */
    private const val MAX_EXPANSION_PAGES = 14

    /** أقصى صفحات منشورات REST للمسلسل (100 حلقة/صفحة → 500 حلقة) */
    private const val MAX_REST_PAGES = 5

    /** سقف قائمة السيرفرات في صفحة المشاهدة */
    private const val SOURCES_CAP = 14

    /**
     * ★ v2.4.2 — رسائل سبب غياب السيرفرات (قياس 2026-10-07):
     * أغلب حلقات المسلسلات الهندية على لودي نت صارت VIP في الموقع نفسه
     * (Encrypted=true وصفحة الموقع تعرض «هذه الحلقة غير متوفرة حالياً») —
     * التركية والأفلام الهندية/التركية كلها سيرفرات حرة.
     */
    private const val VIP_NOTE =
        "هذه الحلقة متاحة لمشتركي VIP فقط في موقع المصدر (لودي نت) — " +
            "الموقع نفسه لا يعرض لها أي سيرفر مجاني حالياً وليست مشكلة في التطبيق. " +
            "جرّب الحلقات المتاحة أو المسلسلات التركية والأفلام في هذا السيرفر، " +
            "أو ابحث عن العمل في السيرفرات الأخرى."

    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا السيرفر حالياً — " +
            "جرّب سيرفراً آخر من القائمة الرئيسية."

    /** مضيفون موتى تاريخياً — لا طلبات عبثية */
    private val DEAD_HOSTS = listOf(
        "openload", "vev.io", "streamango", "vidup.io", "thevideo.me",
        "vidoza", "rapidvideo"
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "lodynet.top" }).trimEnd('/')

    private fun expansionApi(): String =
        base() + "/wp-content/themes/Lodynet2020/Api/RequestExpansion.php"

    // =====================================================================
    //  القوائم والبحث
    // =====================================================================

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val tab = tabs[tabId] ?: return@withContext emptyList()
            val items = if (page <= 1) {
                val html = runCatching {
                    Http.fetch(base() + tab.path, referer = base() + "/").body
                }.getOrDefault("")
                parseCards(html)
            } else {
                expansionItems(tab.catId, page)
            }
                        items
        }

    /**
     * ★ v45 — البحث عبر واجهة AJAX الحقيقية للقالب:
     * قياس حي 2026-10-26 — بحث ووردبريس القديم «/?s={q}» صار يعيد
     * صفحة قالب جديدة (Lodynet2020) بلا أي بطاقة ItemNewly: نتائج
     * البحث في المتصفح نفسه تُجلَب حصراً من نداء XHR الذي كشفناه في
     * مصدر الصفحة:
     *
     *   GET /wp-content/themes/Lodynet2020/Api/RequestSearch.php?value={q}
     *   → JSON [ "{q}", [ { "Title", "Url", "Category", "Cover" } … ] ]
     *
     * (Url نسبي بصيغة category/{slug} — يُسبق بعاصمة الموقع، وCover
     * مطلق جاهز. النتائج مستوى مسلسل/فيلم — التفاصيل تفصل الحلقات.)
     * الفشل الصامت = قائمة فارغة (لا يكسر البحث الشامل أبداً).
     */
    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList() // بحث بلا ترقيم (قياس)
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            runCatching {
                val url = base() + "/wp-content/themes/Lodynet2020/Api/RequestSearch.php?value=" +
                    URLEncoder.encode(q, "UTF-8")
                val r = Http.fetch(url, referer = base() + "/")
                if (!r.isOk) return@runCatching emptyList<CatalogItem>()
                val resultsJson: org.json.JSONArray? = extractSearchRows(r.body)
                if (resultsJson == null) return@runCatching emptyList<CatalogItem>()
                val out = LinkedHashMap<String, CatalogItem>()
                for (i in 0 until resultsJson.length()) {
                    val o = resultsJson.optJSONObject(i) ?: continue
                    val rel = o.optString("Url").trim()
                    if (rel.isBlank()) continue
                    val href = if (rel.startsWith("http")) rel else base() + "/" + rel.trimStart('/')
                    val title = clean(o.optString("Title"))
                    if (title.isBlank()) continue
                    val cover = o.optString("Cover").trim()
                    val poster = cover.takeIf { it.startsWith("http") }
                    val category = clean(o.optString("Category")).ifBlank { null }
                    out[href] = CatalogItem(
                        siteId = id,
                        title = title,
                        url = href,
                        posterUrl = poster,
                        type = if (href.contains("/category/")) ItemType.SERIES else ItemType.MOVIE,
                        note = category
                    )
                }
                out.values.toList()
            }.getOrDefault(emptyList())
        }

    /** يستخرج مصفوفة نتائج RequestSearch من أي شكل رد (كائن أو مصفوفة خام) */
    private fun extractSearchRows(body: String): org.json.JSONArray? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            when {
                trimmed.startsWith("[") ->
                    org.json.JSONArray(trimmed).optJSONArray(1)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("1") ?: obj.optJSONArray("results")
                        ?: obj.optJSONArray("data")
                }
                else -> {
                    // شكل مختلط: أول [ ... آخر ]
                    val start = trimmed.indexOf('[')
                    val end = trimmed.lastIndexOf(']')
                    if (start < 0 || end <= start) null
                    else org.json.JSONArray(trimmed.substring(start, end + 1)).optJSONArray(1)
                }
            }
        }.getOrNull()
    }

    /** صفحة 2+ عبر نقطة AJAX الخاصة بالقالب (urlencoded — قياس) */
    private fun expansionItems(catId: String, indicator: Int): List<CatalogItem> =
        runCatching {
            val r = Http.postForm(
                expansionApi(),
                mapOf(
                    "indicator" to indicator.toString(),
                    "type" to "Categories",
                    "id" to catId
                ),
                referer = base() + "/"
            )
            if (!r.isOk) return@runCatching emptyList()
            val obj = JSONObject(r.body)
            jsonItems(obj).also {
                            }
        }.getOrElse {
                        emptyList()
        }

    /** تحويل Items[] من JSON إلى بطاقات */
    private fun jsonItems(obj: JSONObject): List<CatalogItem> {
        val arr = obj.optJSONArray("Items") ?: return emptyList()
        val out = LinkedHashMap<String, CatalogItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rel = o.optString("url").trim()
            if (rel.isBlank()) continue
            val href = if (rel.startsWith("http")) rel else base() + rel
            val title = clean(o.optString("name"))
            if (title.isBlank()) continue
            val cover = o.optString("cover").trim()
            val poster = cover.takeIf { it.isNotBlank() }
                ?.let { if (it.startsWith("http")) it else base() + it }
            val ep = o.optInt("episode", 0)
            val ribbon = o.optString("ribbon").trim()
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = if (ep > 0) ItemType.EPISODE else ItemType.SERIES,
                note = ribbon.ifBlank { null }
            )
        }
        return out.values.toList()
    }

    /** فك بطاقات div.ItemNewly من أي صفحة قائمة/بحث/مسلسل */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("div.ItemNewly > a")) {
            val href = a.attr("abs:href").trim()
            if (href.isBlank() || !href.contains("lodynet")) continue
            val title = clean(a.attr("title"))
                .ifBlank { clean(a.selectFirst("div.NewlyTitle")?.text()) }
            if (title.isBlank()) continue
            // البوستر في data-src (تحميل كسول — وليس src!)
            val poster = a.selectFirst("div.NewlyCover")
                ?.attr("abs:data-src")?.takeIf { it.isNotBlank() }
            val ribbon = clean(a.selectFirst("div.NewlyRibbon")?.text())
            val type = when {
                href.contains("/category/") -> ItemType.SERIES
                title.startsWith("فيلم") -> ItemType.MOVIE
                else -> ItemType.EPISODE
            }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = type,
                note = ribbon.ifBlank { null }
            )
        }
        // ★★★ V1.0.34 — قالب Lodynet2020 صار SPA: صفحات التصنيف تعرض هيكل
        //   قوائم فقط بلا بطاقات HTML — البيانات كاملة داخل var
        //   TheRequesterData = {Encrypted, Breadcrumbs, Items[]} (قياس حي
        //   2026-11-16: تصنيف مسلسلات-تركي = 499 عملاً بـname/url/cover —
        //   المحلل القديم div.ItemNewly يرى صفراً!)
        if (out.isEmpty()) parseRequesterItems(html, out)
        return out.values.toList()
    }

    /**
     * ★ V1.0.34 — حصاد Items من TheRequesterData المضمّنة:
     * بطاقة العمل (type=category) url=صفحة المسلسل، وبطاقة الحلقة
     * post_title/post_url — نفس خريطة المحلل القديم تماماً
     */
    private fun parseRequesterItems(
        html: String,
        out: LinkedHashMap<String, CatalogItem>
    ) {
        val m = Regex("""var\s+TheRequesterData\s*=\s*(\{.*?\})\s*;""",
            RegexOption.DOT_MATCHES_ALL).find(html) ?: return
        val root = runCatching { JSONObject(m.groupValues[1]) }.getOrNull() ?: return
        val items = root.optJSONArray("Items") ?: return
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val name = clean(it.optString("name")).ifBlank {
                clean(it.optString("post_title"))
            }
            if (name.isBlank()) continue
            val href = it.optString("url").ifBlank { it.optString("post_url") }
            if (!href.startsWith("http")) continue
            if (out.containsKey(href)) continue
            val isCategory = it.optString("type") == "category" ||
                href.contains("/category/")
            out[href] = CatalogItem(
                siteId = id,
                title = name,
                url = href,
                posterUrl = it.optString("cover").takeIf { p -> p.startsWith("http") },
                type = when {
                    isCategory -> ItemType.SERIES
                    name.startsWith("فيلم") -> ItemType.MOVIE
                    else -> ItemType.EPISODE
                },
                note = it.optString("ribbon").takeIf { r -> r.isNotBlank() }
            )
        }
    }

    private fun clean(s: String?): String =
        (s ?: "").replace("\uFEFF", "").replace(Regex("\\s+"), " ").trim()

    // =====================================================================
    //  صفحة التفاصيل
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            when {
                // مسلسل (صفحة تصنيف تسرد حلقاته)
                item.url.contains("/category/") -> seriesDetail(item)
                // حلقة أو فيلم — صفحة مشاهدة جاهزة
                else -> watchDetail(item)
            }
        }

    private fun readMeta(doc: Document): Triple<String, String?, String?> {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: doc.title().substringBefore("- لودي نت").trim()
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        return Triple(title, poster, plot)
    }

    /**
     * صفحة مسلسل: الأساس = كل الحلقات عبر ووردبريس REST (سرد القالب
     * نفسه مكسور من جهة الموقع — انظر الترويسة)، والاحتياط = الحلقات
     * الأولى في HTML + استكمالها عبر expansion — ثم ترتيب تصاعدي.
     */
    private suspend fun seriesDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = runCatching {
                Http.fetch(item.url, referer = base() + "/").body
            }.getOrDefault("")
            if (html.isBlank()) {
                                return@withContext DetailInfo(item = item, isSeries = true)
            }
            val doc = Jsoup.parse(html, item.url)
            val (metaTitle, poster, plot) = readMeta(doc)

            // ① REST: كل حلقات التصنيف بلا فجوات القالب
            val ordered = restEpisodes(item.url).ifEmpty {
                legacySeriesEpisodes(html, doc).also {
                    if (it.isNotEmpty()) {
                                            }
                }
            }
            val nums = ordered.map { it.number }.filter { it > 0 }
                        DetailInfo(
                item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
                plot = plot,
                posterUrl = poster ?: item.posterUrl,
                episodes = ordered,
                sources = emptyList(),
                isSeries = true
            )
        }

    /**
     * كل حلقات المسلسل من ووردبريس REST:
     *   categories?slug={slug من الرابط} → {id, count}
     *   posts?categories={id}&per_page=100&page={p} → [{title, link}]
     * رقم الحلقة من العنوان «الحلقة N» (مع توحيد ٠-٩) ومن الرابط احتياطاً؛
     * المنشورات بلا ترقيم (إعلانات/تعريفات) تُسقط متى وُجدت حلقات مرقمة.
     */
    private fun restEpisodes(url: String): List<EpisodeRef> = runCatching {
        // السلاگ خام كما في الرابط (مشفراً %XX) — وهو حرفياً ما تتوقعه REST
        val slug = Regex("""/category/([^/?#]+)""").find(url)?.groupValues?.get(1)
        if (slug.isNullOrBlank()) return emptyList()

        val catR = Http.fetch(
            base() + "/wp-json/wp/v2/categories?slug=" + slug + "&_fields=id,count",
            referer = base() + "/"
        )
        if (!catR.isOk) return emptyList()
        val catArr = runCatching { JSONArray(catR.body) }.getOrNull() ?: return emptyList()
        if (catArr.length() == 0) return emptyList()
        val cat = catArr.optJSONObject(0) ?: return emptyList()
        val catId = cat.optInt("id")
        val count = cat.optInt("count")
        if (catId <= 0 || count <= 0) return emptyList()

        val eps = LinkedHashMap<String, EpisodeRef>()
        val pages = ((count + 99) / 100).coerceIn(1, MAX_REST_PAGES)
        for (pg in 1..pages) {
            val r = Http.fetch(
                base() + "/wp-json/wp/v2/posts?categories=" + catId +
                    "&per_page=100&page=" + pg + "&_fields=title,link",
                referer = base() + "/"
            )
            if (!r.isOk) break
            val arr = runCatching { JSONArray(r.body) }.getOrNull() ?: break
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val link = o.optString("link").trim()
                if (link.isBlank()) continue
                val rawTitle = o.optJSONObject("title")?.optString("rendered").orEmpty()
                val title = clean(Jsoup.parse(rawTitle).text())
                val num = epNumber(null, title).takeIf { it > 0 } ?: numFromLink(link)
                if (eps.containsKey(link)) continue
                eps[link] = EpisodeRef(
                    number = num,
                    label = if (num > 0) "الحلقة $num" else title.ifBlank { "حلقة" },
                    url = link
                )
            }
        }
        // إسقاط بلا ترقيم (إعلانات/تعريفات) متى وُجدت حلقات مرقمة
        val numbered = eps.values.filter { it.number > 0 }
        val list = if (numbered.isNotEmpty()) numbered else eps.values.toList()
        list.sortedWith(compareBy({ it.number <= 0 }, { it.number }))
    }.getOrElse {
                emptyList()
    }

    /** المسار القديم: بطاقات HTML + expansion — احتياط عند سقوط REST */
    private fun legacySeriesEpisodes(html: String, doc: Document): List<EpisodeRef> {
        val eps = LinkedHashMap<String, EpisodeRef>()
        // حلقات الصفحة الأولى
        for (a in doc.select("div.ItemNewly > a")) {
            val href = a.attr("abs:href").trim()
            if (href.isBlank() || href.contains("/category/")) continue // بطاقة مسلسل وليس حلقة
            val title = clean(a.attr("title"))
            val num = epNumber(a.selectFirst("div.NewlyEpNumber")?.text(), title)
            eps[href] = EpisodeRef(
                number = num,
                label = if (num > 0) "الحلقة $num" else title.ifBlank { "حلقة" },
                url = href
            )
        }
        // استكمال البقية عبر نقطة الترقيم (معرف التصنيف من الصفحة نفسها)
        val catId = Regex("""GetExpansion\(\d+,\s*'Categories',\s*'(\d+)'""")
            .find(html)?.groupValues?.get(1) ?: return sortEps(eps)
        for (p in 2..MAX_EXPANSION_PAGES) {
            val obj = runCatching {
                val r = Http.postForm(
                    expansionApi(),
                    mapOf(
                        "indicator" to p.toString(),
                        "type" to "Categories",
                        "id" to catId
                    ),
                    referer = base() + "/"
                )
                if (r.isOk) JSONObject(r.body) else null
            }.getOrNull() ?: break
            val arr = obj.optJSONArray("Items") ?: break
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val rel = o.optString("url").trim()
                if (rel.isBlank() || rel.contains("/category/")) continue
                val href = if (rel.startsWith("http")) rel else base() + rel
                if (eps.containsKey(href)) continue
                val name = clean(o.optString("name"))
                val num = o.optInt("episode", 0)
                eps[href] = EpisodeRef(
                    number = num,
                    label = if (num > 0) "الحلقة $num" else name.ifBlank { "حلقة" },
                    url = href
                )
            }
            if (!obj.optBoolean("Recall", false) || arr.length() == 0) break
        }
        return sortEps(eps)
    }

    /** ترتيب تصاعدي (أرقام مجهولة تبقى بأخير القائمة بترتيب الظهور) */
    private fun sortEps(eps: Map<String, EpisodeRef>): List<EpisodeRef> =
        eps.values.sortedWith(compareBy({ it.number <= 0 }, { it.number }))

    /** استخراج رقم الحلقة من شارة البطاقة أو من العنوان (مع توحيد ٠١٢..) */
    private fun epNumber(badge: String?, title: String): Int {
        val b = normDigits(badge?.replace("حلقة رقم", "")?.trim().orEmpty())
        b.toIntOrNull()?.let { return it }
        Regex("""(?:الحلقة|حلقة)\s*(\d+)""").find(normDigits(title))?.let {
            return it.groupValues[1].toIntOrNull() ?: 0
        }
        return 0
    }

    /** رقم الحلقة من رابط المنشور «…-الحلقة-60» أو آخر رقم في المسار */
    private fun numFromLink(link: String): Int {
        val dec = normDigits(
            runCatching { java.net.URLDecoder.decode(link, "UTF-8") }.getOrDefault(link)
        )
        Regex("""(?:الحلقة|حلقة)[-_(\s]*(\d+)""").find(dec)?.let {
            return it.groupValues[1].toIntOrNull() ?: 0
        }
        Regex("""[-/](\d+)/?$""").find(dec)?.let {
            return it.groupValues[1].toIntOrNull() ?: 0
        }
        return 0
    }

    /** توحيد الأرقام العربية-الهندية ٠١٢٣٤٥٦٧٨٩ إلى 0-9 */
    private fun normDigits(s: String): String = buildString(s.length) {
        for (c in s) {
            append(
                when (c) {
                    '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                    '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                    else -> c
                }
            )
        }
    }

    /**
     * صفحة حلقة/فيلم: PostData.ServersWatch (embeds بـ base64) +
     * توكنات vidlo — ثم megamax يتوسّع لمرايا جوداته.
     */
    private suspend fun watchDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val html = runCatching {
                val r = Http.fetch(item.url, referer = base() + "/")
                if (r.isOk) r.body else ""
            }.getOrDefault("")
            if (html.isBlank()) {
                                return@withContext DetailInfo(item = item)
            }
            val doc = Jsoup.parse(html, item.url)
            val (metaTitle, poster, plot) = readMeta(doc)

            val serversJson = extractBracketArray(html, "ServersWatch")
            if (serversJson == null) {
                                return@withContext DetailInfo(
                    item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
                    plot = plot,
                    posterUrl = poster ?: item.posterUrl,
                    sourcesNote = NO_SERVERS_NOTE
                )
            }
            val tokenVidlo = Regex(""""TokenVidlo"\s*:\s*"([^"]*)"""")
                .find(html)?.groupValues?.get(1).orEmpty()
            val tokenPlus1 = Regex(""""TokenPlus1"\s*:\s*"([^"]*)"""")
                .find(html)?.groupValues?.get(1).orEmpty()

            // ★ v2.4.2 — عدّادات تشخيص غياب السيرفرات:
            // الموقع يحجب حلقات كاملة خلف VIP (Encrypted=true بلا Embed —
            // حتى مشغل الموقع نفسه يعرض «هذه الحلقة غير متوفرة حالياً»)،
            // فنشرح السبب للمستخدم بدل قائمة فارغة صامتة.
            var vipCount = 0
            var deadSkipped = 0
            val direct = mutableListOf<VideoSource>()
            val mirrors = mutableListOf<VideoSource>()
            runCatching {
                val arr = JSONArray(serversJson)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optBoolean("Encrypted")) { vipCount++; continue } // VIP/Plus مشفّر بلا embed
                    var embed = b64(o.optString("Embed").trim())
                    if (embed.isBlank()) continue
                    val name = clean(o.optString("Name"))
                    val serverId = o.optLong("Id", 0)
                    val host = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()
                    if (host.isEmpty() || DEAD_HOSTS.any { host.contains(it) }) { deadSkipped++; continue }
                    // ★ v1.0.8 — نطاقات megamax تتقلب (قياس حي:
                    // تحوّل من megamax.me إلى q7v3k8m2p1.top) فيكفينا
                    // توقيع المسار /iframe/ — بروتوكول Inertia نفسه على
                    // أي نطاق دوّار. فشله = المضيف يعامل كالمعتاد.
                    val inertia = if (host.contains("megamax") ||
                        embed.contains("/iframe/")
                    ) megamaxMirrors(embed) else emptyList()
                    if (inertia.isNotEmpty()) {
                        val embedOrigin = runCatching {
                            val u = URI(embed)
                            (u.scheme ?: "https") + "://" + u.host + "/"
                        }.getOrDefault("https://megamax.me/")
                        // يتوسّع إلى مرايا جودات (نفس بروتوكول السيرفر 7)
                        for (m in inertia) {
                            mirrors += VideoSource(
                                id = "ld-m${m.driver}-${m.quality}",
                                label = "${m.quality} · ${m.driverName}",
                                quality = m.quality,
                                url = m.link,
                                kind = EmbedResolver.kindOf(m.link),
                                note = embedOrigin
                            )
                        }
                    } else when {
                        host.endsWith("upns.live") || host.endsWith("upns.online") ||
                            host.contains(".upns.") -> {
                            // مشغل الموقع نفسه — HLS عبر upns (يُحل في resolve)
                            // (قياس: lodynet.upns.live و lody.upns.pro — نطاقات عائلة upns متعددة)
                            direct += VideoSource(
                                id = "ld-upns",
                                label = "Lody Player",
                                url = embed,
                                kind = SourceKind.HLS,
                                note = base() + "/"
                            )
                        }
                        host.contains("streamhls") || host.contains("savefiles") -> {
                            // عائلة savefiles — POST /dl (يُحل في resolve)
                            direct += VideoSource(
                                id = "ld-sf-$serverId",
                                label = name.ifBlank { "Stream HLS" },
                                url = embed,
                                kind = SourceKind.HLS,
                                note = base() + "/"
                            )
                        }
                        host.contains("vidlo") -> {
                            // embed + التوكن المُقاس في صفحة المشاهدة
                            if (tokenVidlo.isNotBlank() && !embed.contains("?st=")) embed += tokenVidlo
                            direct += VideoSource(
                                id = "ld-v-$serverId",
                                label = name.ifBlank { "ViD LO" },
                                url = embed,
                                kind = EmbedResolver.kindOf(embed),
                                note = base() + "/"
                            )
                        }
                        serverId == 73L -> {
                            // Lody Plus 1 — نفس نمط التوكن
                            if (tokenPlus1.isNotBlank() && !embed.contains("?st=")) embed += tokenPlus1
                            direct += VideoSource(
                                id = "ld-p1",
                                label = name.ifBlank { "Lody Plus" },
                                url = embed,
                                kind = EmbedResolver.kindOf(embed),
                                note = base() + "/"
                            )
                        }
                        else -> direct += VideoSource(
                            id = "ld-$serverId",
                            label = name.ifBlank { "سيرفر" },
                            url = embed,
                            kind = EmbedResolver.kindOf(embed),
                            note = base() + "/"
                        )
                    }
                }
            }.onFailure {
                            }

            // الأفضلية: مشغل الموقع ثم المرايا ثم المضيفون الخارجيون
            val sources = (
                direct.filter { it.url.contains("upns.") } +
                    mirrors.sortedBy { m -> mirrorRank(m.url) } +
                    direct.filter { !it.url.contains("upns.") }.sortedBy { hostRank(it.url) }
                ).distinctBy { it.url }.take(SOURCES_CAP)

            // ★ v2.4.2 — سبب واضح عند غياب السيرفرات (قياس 2026-10-07:
            // الموقع نفسه يحجب أغلب حلقات المسلسلات الهندية خلف VIP)
            val sourcesNote = when {
                sources.isNotEmpty() -> null
                vipCount > 0 -> VIP_NOTE
                else -> NO_SERVERS_NOTE
            }
                        DetailInfo(
                item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
                plot = plot,
                posterUrl = poster ?: item.posterUrl,
                episodes = emptyList(),
                sources = sources,
                isSeries = false,
                sourcesNote = sourcesNote
            )
        }

    /** استخراج مصفوفة JSON متوازنة الأقواس بعد مفتاح معين (آمن ضد النصوص) */
    private fun extractBracketArray(html: String, key: String): String? {
        val k = html.indexOf(key)
        if (k < 0) return null
        val start = html.indexOf('[', k)
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until html.length) {
            val c = html[i]
            if (esc) { esc = false; continue }
            when {
                c == '\\' && inStr -> esc = true
                c == '"' -> inStr = !inStr
                !inStr && c == '[' -> depth++
                !inStr && c == ']' -> {
                    depth--
                    if (depth == 0) return html.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun b64(s: String): String = runCatching {
        if (s.isBlank()) return ""
        val padded = s + "=".repeat((-s.length) % 4)
        String(Base64Shim.decode(padded), Charsets.UTF_8).trim()
    }.getOrDefault("")

    // =====================================================================
    //  megamax — Inertia partial reload (نفس بروتوكول السيرفر 7)
    // =====================================================================

    private data class Mirror(
        val quality: String,
        val driver: String,
        val driverName: String,
        val link: String
    )

    /** اسم عرضي أنيق لكل مضيف */
    private fun driverName(driver: String): String = when (driver.lowercase()) {
        "uqload" -> "Uqload"
        "vidmoly" -> "Vidmoly"
        "streamhg", "streamwish" -> "StreamHG"
        "lulustream", "lulu" -> "Lulu"
        "mixdrop" -> "MixDrop"
        "doodstream", "dood" -> "Dood"
        "vidara" -> "Vidara"
        "earnvids", "vidhide" -> "VidHide"
        "byse" -> "Byse"
        "voe" -> "Voe"
        "streamtape" -> "StreamTape"
        else -> driver.replaceFirstChar { it.uppercase() }.take(12)
    }

    /** أولوية المضيفين — الأكثر موثوقية أولاً (قياسات 2026-10) */
    private fun driverPriority(driver: String): Int = when (driver.lowercase()) {
        "vidmoly" -> 0
        "streamhg", "streamwish" -> 1
        "vidhide", "earnvids", "lulustream", "lulu" -> 2
        "vidara" -> 3
        "streamtape" -> 4
        "uqload" -> 5
        "doodstream", "dood" -> 6
        "mixdrop" -> 7
        "rpmshare", "streamp2p" -> 8
        "byse" -> 9
        "voe" -> 10
        else -> 11
    }

    private fun mirrorRank(link: String): Int =
        hostRank0(runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty())

    private fun hostRank(link: String): Int =
        hostRank0(runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty())

    private fun hostRank0(host: String): Int = when {
        host.contains("vidmoly") || host.contains("listeamed") -> 0
        host.contains("streamwish") || host.contains("hgcloud") -> 1
        host.contains("morencius") || host.contains("vidhide") || host.contains("lulustream") -> 2
        host.contains("vidara") -> 3
        host.contains("tape") -> 4 // streamtape/adblocktape
        host.contains("streamhls") || host.contains("savefiles") -> 5
        host.contains("dood") || host.contains("dsvplay") || host.contains("playmogo") -> 6
        host.contains("uqload") -> 7
        host.contains("vinovo") || host.contains("vidlo") -> 8
        host.contains("ok.ru") || host.contains("vkvideo") || host.contains("rpmplay") -> 9
        host.contains("mixdrop") || host.contains("mxdrop") -> 10
        host.contains("byse") -> 11
        host.contains("voe") -> 12
        else -> 13
    }

    /** megamax iframe → Inertia → مرايا الجودات (فشل أي مرحلة = قائمة فارغة) */
    private fun megamaxMirrors(iframeUrl: String): List<Mirror> = runCatching {
        val page = Http.fetch(iframeUrl).body
        if (page.isBlank()) return@runCatching emptyList<Mirror>()
        val version = Regex(""""version"\s*:\s*"([^"]+)"""")
            .find(page)?.groupValues?.get(1)
            ?: return@runCatching emptyList<Mirror>()
        val resp = Http.fetch(
            iframeUrl,
            extraHeaders = mapOf(
                "X-Inertia" to "true",
                "X-Inertia-Version" to version,
                "X-Inertia-Partial-Component" to "files/mirror/video",
                "X-Inertia-Partial-Data" to "streams",
                "Accept" to "application/json"
            )
        )
        if (!resp.isOk) return@runCatching emptyList<Mirror>()
        val streams = JSONObject(resp.body)
            .optJSONObject("props")?.optJSONObject("streams")
            ?: return@runCatching emptyList<Mirror>()
        if (streams.optString("status") != "success") {
            return@runCatching emptyList<Mirror>()
        }
        val groups = streams.optJSONArray("data")
            ?: return@runCatching emptyList<Mirror>()
        val out = mutableListOf<Mirror>()
        for (g in 0 until groups.length()) {
            val group = groups.optJSONObject(g) ?: continue
            val quality = group.optString("label").substringBefore(" (").ifBlank { "Auto" }
            val mirrors = group.optJSONArray("mirrors") ?: continue
            val sorted = (0 until mirrors.length())
                .mapNotNull { mirrors.optJSONObject(it) }
                .sortedBy { driverPriority(it.optString("driver")) }
            for (m in sorted) {
                var link = m.optString("link").trim()
                if (link.startsWith("//")) link = "https:$link"
                if (!link.startsWith("http")) continue
                val driver = m.optString("driver").ifBlank { "host" }
                out += Mirror(quality, driver, driverName(driver), link)
            }
        }
        out
    }.getOrElse {
                emptyList()
    }

    // =====================================================================
    //  الحل النهائي
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        val host = runCatching { URI(source.url).host?.lowercase() }.getOrNull().orEmpty()
        return when {
            host.contains(".upns.") || host.endsWith("upns.online") ->
                resolveUpns(source.url)
            host.contains("streamhls") || host.contains("savefiles") ->
                resolveSavefiles(source.url)
            else -> EmbedResolver.resolve(source, base() + "/")
        }
    }

    /**
     * مشغل lodynet نفسه (عائلة upns) — نفس عائلة risto بالضبط (قياس):
     * GET /api/v1/video?id={fragment} → هيكس AES-128-CBC → cfNative
     * (HLS 720p) — ⚠ بلا Referer إطلاقاً (المرجع الأجنبي = 403).
     * بعض النطاقات (upns.pro) قد ترد JSON مباشرة — نقبله أيضاً،
     * ورسائل «Video not found» تُترجم لخطأ واضح.
     */
    private fun resolveUpns(embedUrl: String): ResolvedLink {
        val frag = embedUrl.substringAfter('#', "").substringBefore('&').trim()
        if (frag.isBlank()) throw IllegalStateException("رابط مشغل lodynet تالف — جرّب سيرفرا آخر")
        val origin = runCatching { URI(embedUrl) }.getOrNull()
            ?.let { "${it.scheme}://${it.host}" }
            ?: throw IllegalStateException("رابط مشغل lodynet تالف — جرّب سيرفرا آخر")

        // ★★★ V1.0.8 — صيانة شاملة: عائلة upns هجرت API القديم
        //   /api/v1/video?id= كلياً (يرد 404 «Cannot GET /api/v1/video»
        //   قياس 2026-11-12) واستبدلته ببروتوكول عام مفتوح: صفحة
        //   المشغل تستدعي fetch('/api/public/resolve?file1={hash}')
        //   فترد JSON {ok, url} فيه رابط الوسائط النهائي مباشرة.
        //   نحاول الجديد أولاً ثم القديم احتياطاً (إن عاد يوماً).
        val v2 = runCatching {
            Http.fetch(
                "$origin/api/public/resolve?file1=${java.net.URLEncoder.encode(frag, "UTF-8")}",
                referer = "$origin/"
            )
        }.getOrNull()
        // ★ البروتوكول يرد 404 كرمز حالة حتى لردود JSON الصحيحة —
        //   نقرأ الجسد دائماً (وليس فقط عند 2xx).
        if (v2 != null && v2.body.trim().startsWith("{")) {
            val o2 = runCatching { JSONObject(v2.body.trim()) }.getOrNull()
            if (o2 != null) {
                val u2 = o2.optString("url").trim()
                if (u2.startsWith("http")) {
                    return ResolvedLink(
                        url = u2,
                        headers = mapOf(
                            "User-Agent" to Http.userAgent,
                            "Referer" to "$origin/"
                        ),
                        mediaKind = if (u2.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                        ttlSeconds = 6 * 3600L,
                        resolvedAtEpochMs = System.currentTimeMillis(),
                        canSeek = true
                    )
                }
                if (o2.optString("error").contains("not found", ignoreCase = true)) {
                    throw IllegalStateException("هذا المقطع محذوف من مشغل lodynet — جرّب سيرفرا آخر")
                }
            }
        }

        val raw = runCatching { Http.fetch("$origin/api/v1/video?id=$frag").body.trim() }.getOrNull()
        if (raw.isNullOrBlank()) {
            throw IllegalStateException("تعذر جلب بيانات مشغل lodynet — جرّب سيرفرا آخر")
        }
        val obj = runCatching { JSONObject(raw) } // JSON مباشر (upns.pro)
            .recoverCatching {
                if (!raw.matches(Regex("[0-9a-fA-F]{64,}"))) throw it
                JSONObject(decryptUpnsHex(raw)) // هيكس مشفّر (upns.live)
            }.getOrNull()
            ?: throw IllegalStateException("تعذر فك تشفير مشغل lodynet")
        if (obj.optString("message").contains("not found", ignoreCase = true)) {
            throw IllegalStateException("هذا المقطع محذوف من مشغل lodynet — جرّب سيرفرا آخر")
        }
        val cf = obj.optString("cfNative").ifBlank { obj.optString("source") }
            // ★ v31 — مسح عميق: حمولات upns تختلف جغرافياً (قياس
            //   2026-10-20) — أي رابط وسائط تحت أي اسم حقل جديد
            .ifBlank {
                com.orcagold.core.extract.UpnsPayload.deepMediaLink(obj) ?: ""
            }
        if (cf.isBlank()) throw IllegalStateException("لا روابط في مشغل lodynet — جرّب سيرفرا آخر")
        val ttl = obj.optJSONObject("pk")?.optLong("kx", 0L)?.let { kx ->
            (kx - System.currentTimeMillis() / 1000).coerceIn(60L, 14400L)
        } ?: 10800L
                return ResolvedLink(
            url = cf,
            // ★ v1.0.0 — قياس حي 2026-10-15 (Sevdam Karadeniz): القطع على
            //   دومين خارجي (shky.…store بلاحقة .woff2!) ترفض العاري 403
            //   وتقبل مرجع أصل المشغل — القوائم نفسها تقبل المرجع أيضاً
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to "$origin/"
            ),
            mediaKind = if (cf.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** فك هيكس upns — AES-128-CBC بمفتاح وIV ثابتين (نفس مشغل risto — قياس حي) */
    private fun decryptUpnsHex(hex: String): String = runCatching {
        val key = SecretKeySpec("kiemtienmua911ca".toByteArray(Charsets.UTF_8), "AES")
        val iv = IvParameterSpec("1234567890oiuytr".toByteArray(Charsets.UTF_8))
        val data = ByteArray(hex.length / 2) {
            hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, key, iv)
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrThrow()

    /**
     * عائلة savefiles (streamhls.to):
     * POST /dl (op=embed&file_code&auto=1&referer=lodynet) → HTML
     * يحمل m3u8 مباشر (urlset) — يُشغَّل بمرجع الموقع (قياس: 200
     * بمرجع lodynet، 403 بدونه وبالتوكن المنتهي).
     */
    private fun resolveSavefiles(embedUrl: String): ResolvedLink {
        val host = runCatching { URI(embedUrl).host }.getOrNull()
            ?: throw IllegalStateException("رابط سيرفر تالف — جرّب سيرفرا آخر")
        val code = embedUrl.substringAfter("/e/").substringBefore('?').substringBefore('/')
        if (code.isBlank()) throw IllegalStateException("رابط سيرفر تالف — جرّب سيرفرا آخر")
        val r = Http.postForm(
            "https://$host/dl",
            mapOf(
                "op" to "embed",
                "file_code" to code,
                "auto" to "1",
                "referer" to base() + "/"
            ),
            referer = embedUrl
        )
        val body = if (r.isOk) r.body else ""
        val media = Regex("""(https?://[^\s"'<>]+\.(?:m3u8|mp4|mkv)[^\s"'<>]*)""")
            .findAll(body).map { it.groupValues[1] }
            .firstOrNull { !JwPlayerExtractor.isAdLink(it) }
            ?: throw IllegalStateException("تعذر جلب رابط هذا السيرفر — جرّب سيرفرا آخر")
                return JwPlayerExtractor.toLink(media, referer = base() + "/")
    }
}

/* ★ V1.0.34 صيانة شاملة (قياس حي 2026-11-16): قالب Lodynet2020 صار SPA —
 *   صفحات التصنيف تعرض هيكل القوائم فقط (صفر div.ItemNewly!) والبيانات
 *   كاملة في var TheRequesterData المضمّنة (تصنيف مسلسلات-تركي = 499
 *   عملاً بـname/url/cover) → parseRequesterItems حصاد JSON عند خلوّ
 *   المحلل القديم · سلاة التركية صار «مسلسلات-تركي» (القديم
 *   «مشاهدة-مسلسلات-تركية» صفحة فارغة) · REST الحلقات + بحث AJAX
 *   مُحقّقان حياً (حبي البحر: 4 حلقات عبر REST)
 */

