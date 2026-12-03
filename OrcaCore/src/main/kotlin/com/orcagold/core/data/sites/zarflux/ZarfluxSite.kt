package com.orcagold.core.data.sites.zarflux

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ★★ v54 — المصدر 25 (طلب المستخدم 2026-10-28): زرفلكس —
 * www.zarflux.com «مشاهدة الأنمي والأفلام أونلاين».
 *
 * تطبيق Next.js (فيرسل) بواجهة تفاعلية — لكن كل بياناته مضمّنة في
 * حمولة RSC داخل HTML الصفحات (قياس حي كامل 2026-10-28 بلا أي حماية):
 *
 *  - الكتالوج كله (361 عملاً) داخل حمولة الصفحة الرئيسية:
 *      {"id":N,"product_name_link":"slug","seriesId":"conan","season":4,
 *       "name":"المحقق كونان الجزء الرابع (مدبلج) - Detective Conan",
 *       "image":"/images/pN.webp","views":"162M",
 *       "category":["Anime"],"type":["غموض",…],"complete":"مكتمل"}
 *    يُجلب مرة ويُخزّن 10 دقائق — الأقسام والبحث تصفية محلية فورية
 *    (لا يوجد بحث خادمي أصلاً — /find معالج اختيار لا بحث)
 *  - الفئات المقيسة: Movies (أفلام) · Anime (أنمي) · TV Shows
 *    (مسلسلات) · Horror (رعب)
 *  - صفحة العمل /show/{slug}: حمولتها تحمل الحلقات وسيرفرات كل حلقة
 *    جاهزة (لا نداءات إضافية إطلاقاً — قياس One Piece: 31 حلقة):
 *      "episodes":[{"id":1,"title":"الحلقة 1","servers":[
 *        {"name":"Uqload","url":"https://uqload.vc/embed-….html"},
 *        {"name":"Dood","url":"https://playmogo.com/e/…"},
 *        {"name":"Vidmoly","url":"https://vidmoly.org/embed-….html"}]}]
 *    والأفلام كذلك بحلقة واحدة — والوصف في "description" ووسوم
 *    og:title/og:image في الرأس
 *  - المضيفون المقيسون: uqload/vidmoly (packer) · playmogo/
 *    myvidplay (مرايا Dood) — كلها عائلات يفكها الموزّع الموحد
 *  - روابط الحلقات اصطناعية: {show}#ep={id} — التفاصيل تفك الوسم
 *    وتعيد سيرفرات تلك الحلقة مباشرة
 */
object ZarfluxSite : SiteModule {

    override val id = "zarflux"
    override val title = "28 · زرفلكس"
    override val tagline = "أنمي وأفلام ومسلسلات"
    override val accentColor = 0xFF00E5FF

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("anime", "أنمي"),
        BrowseTab("tv", "مسلسلات"),
        BrowseTab("horror", "رعب")
    )

    private const val DOMAIN = "www.zarflux.com"
    private fun base() = "https://$DOMAIN"
    private fun home() = base() + "/"

    /** كتالوج كامل: 361 عملاً داخل حمولة الرئيسية (قياس) */
    private const val CATALOG_TTL_MS = 10L * 60_000L
    private const val MAX_CARDS = 120
    private const val MAX_SERVERS = 8

    // ═══════════════════════════════════════════════════════════
    // كتالوج الصفحة الرئيسية (مضمّن في حمولة RSC)
    // ═══════════════════════════════════════════════════════════

    @Volatile
    private var catalogAt: Long = 0L

    @Volatile
    private var catalog: List<CatalogItem> = emptyList()

    private suspend fun catalog(): List<CatalogItem> {
        val fresh = synchronized(this) {
            catalog.takeIf { System.currentTimeMillis() - catalogAt < CATALOG_TTL_MS }
        }
        if (fresh != null) return fresh
        // ★ v55 — سلسلة جلب محصّنة: المباشر على www ثم بلا www ثم صفحة
        //   /find (نفس حمولة الكتالوج — قياس) ثم المتصفح الخفي أخيراً
        //   (شكوى المستخدم «لا يشتغل»: بعض الشبكات ترد بجسم مختلف/تحدٍّ
        //   للطلب المباشر — المتصفح الحقيقي يجتاز ذلك دوماً)
        for (url in listOf(home(), "https://zarflux.com/", base() + "/find")) {
            val html = runCatching {
                val r = Http.fetch(url, referer = home())
                if (r.isOk) r.body else ""
            }.getOrDefault("")
            val parsed = parseCatalog(html)
            if (parsed.isNotEmpty()) {
                synchronized(this) {
                    catalog = parsed
                    catalogAt = System.currentTimeMillis()
                }
                return parsed
            }
        }
        // المتصفح الخفي — آخر احتياط (صفحة تفاعلية حقيقية تُحمّل الـRSC)
        runCatching {
            WebViewFetch.fetch(AppContext.instance, home())
        }.getOrNull()?.let { html ->
            val parsed = parseCatalog(html)
            if (parsed.isNotEmpty()) {
                synchronized(this) {
                    catalog = parsed
                    catalogAt = System.currentTimeMillis()
                }
                return parsed
            }
        }
        // فشل الجلب — الكتالوج المتقادم إن وُجد خير من الفراغ
        return synchronized(this) { catalog }
    }

    /** عناصر الكتالوج من حمولة RSC للرئيسية (قياس البنية) */
    private fun parseCatalog(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val payload = rscPayload(html)
        val out = LinkedHashMap<String, CatalogItem>()
        for (m in Regex("""\{"id":\d+,?"(?:seriesId|product_name_link)"[^{}]*?"complete":"[^"]*"\}""")
            .findAll(payload)) {
            val o = runCatching { JSONObject(m.value) }.getOrNull() ?: continue
            val slug = o.optString("product_name_link").trim()
            if (slug.isBlank()) continue
            val name = o.optString("name").trim()
            if (name.isBlank()) continue
            val image = o.optString("image").trim()
            val poster = when {
                image.startsWith("http") -> image
                image.startsWith("/") -> base() + image
                else -> null
            }
            val cats = runCatching {
                val arr = o.optJSONArray("category")
                (0 until (arr?.length() ?: 0)).map { arr!!.optString(it) }
            }.getOrDefault(emptyList())
            val url = base() + "/show/" + slug
            if (out.containsKey(url)) continue
            out[url] = CatalogItem(
                siteId = id,
                title = name,
                url = url,
                posterUrl = poster,
                // فيلم؟ (عناوين أفلام الموقع تحمل كلمة «فيلم» — قياس)
                type = if (name.contains("فيلم")) ItemType.MOVIE else ItemType.SERIES,
                note = cats.joinToString("،").ifBlank { null }
            )
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val cat = when (tabId) {
                "movies" -> "Movies"
                "anime" -> "Anime"
                "tv" -> "TV Shows"
                "horror" -> "Horror"
                else -> return@withContext emptyList()
            }
            // ★ v54 — ترقيم محلي على الكتالوج المضمّن («كل الأعمال» لا
            //   أول 120 فقط — الأنمي 173 عملاً مثلاً)
            catalog().filter { c ->
                c.note?.contains(cat) == true || cat == "Movies" && c.type == ItemType.MOVIE
            }.drop((page - 1) * MAX_CARDS).take(MAX_CARDS)
        }

    /** بحث محلي فوري على الكتالوج المضمّن (لا يوجد بحث خادمي بالموقع) */
    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val nq = TitleCleaner.normalizeDigits(q).lowercase()
            catalog().filter { c ->
                val t = TitleCleaner.normalizeDigits(c.title).lowercase()
                t.contains(nq)
            }.take(MAX_CARDS)
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val showUrl = item.url.substringBefore("#ep=")
            val epTag = item.url.substringAfter("#ep=", "")

            var html = runCatching {
                val r = Http.fetch(showUrl, referer = home())
                if (r.isOk) r.body else ""
            }.getOrDefault("")
            // ★ v55 — متصفح خفي احتياطاً عند فشل المباشر
            if (html.isBlank() || "\"episodes\":[" !in rscPayload(html)) {
                html = runCatching {
                    WebViewFetch.fetch(AppContext.instance, showUrl)
                }.getOrNull() ?: html
            }
            if (html.isBlank()) {
                return@withContext DetailInfo(
                    item = item,
                    sourcesNote = "تعذر تحميل هذا العمل من موقع المصدر — أعد المحاولة"
                )
            }

            val title = Regex(
                """<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']"""
            ).find(html)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() } ?: item.title
            val poster = Regex(
                """<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']"""
            ).find(html)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl

            val payload = rscPayload(html)
            val eps = episodesOf(payload)
            // الموسم من اسم العمل أو سلافته («الجزء الرابع»/«season-4»)
            val season = TitleCleaner.seasonOf(title)
                ?: Regex("""season[-_](\d{1,2})""", RegexOption.IGNORE_CASE)
                    .find(showUrl)?.groupValues?.get(1)?.toIntOrNull()

            // حلقة محددة (#ep=N) — سيرفراتها مباشرة
            if (epTag.isNotBlank()) {
                val wantId = epTag.toIntOrNull()
                val ep = eps.firstOrNull { wantId == null || it.first == wantId }
                    ?: eps.firstOrNull()
                val servers = ep?.second ?: emptyList()
                return@withContext DetailInfo(
                    item = item.copy(title = title),
                    posterUrl = poster,
                    sources = servers,
                    isSeries = false,
                    sourcesNote = if (servers.isEmpty())
                        "لا سيرفرات مشاهدة لهذه الحلقة حالياً — جرّب سيرفراً آخر أو عملاً آخر" else null
                )
            }

            // فيلم (حلقة وحيدة) — سيرفراته مباشرة بلا شبك حلقات
            if (eps.size == 1) {
                val servers = eps.first().second
                return@withContext DetailInfo(
                    item = item.copy(title = title),
                    posterUrl = poster,
                    sources = servers,
                    isSeries = false,
                    sourcesNote = if (servers.isEmpty())
                        "لا سيرفرات مشاهدة لهذا العمل حالياً — جرّب عملاً آخر" else null
                )
            }

            // مسلسل/أنمي — شبك الحلقات كاملاً بترتيب أرقامها
            val refs = eps.sortedBy { it.first }.mapIndexed { i, (epId, _) ->
                EpisodeRef(
                    number = epId,
                    label = "الحلقة $epId",
                    url = showUrl + "#ep=$epId",
                    season = season ?: 1
                )
            }
            val plot = Regex(""""description":"((?:[^"\\]|\\.)*)"""")
                .find(payload)?.groupValues?.get(1)
                ?.replace("\\n", " ")?.trim()?.takeIf { it.length > 10 }

            return@withContext DetailInfo(
                item = item.copy(title = title),
                plot = plot,
                posterUrl = poster,
                episodes = refs,
                isSeries = refs.isNotEmpty(),
                sourcesNote = if (refs.isEmpty())
                    "لم تُعثر على حلقات هذا العمل في موقع المصدر" else null
            )
        }

    /**
     * الحلقات وسيرفراتها من حمولة RSC: مصفوفة "episodes":[{id,title,
     * servers:[{name,url}]}] — تُستخرج بمسح أقواس متوازن ثم JSON
     */
    private fun episodesOf(payload: String): List<Pair<Int, List<VideoSource>>> {
        val start = payload.indexOf("\"episodes\":[")
        if (start < 0) return emptyList()
        val arrStart = payload.indexOf('[', start)
        val arrEnd = balancedEnd(payload, arrStart)
        if (arrEnd <= arrStart) return emptyList()
        val arrText = payload.substring(arrStart, arrEnd + 1)
        val arr = runCatching { JSONArray(arrText) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Pair<Int, List<VideoSource>>>()
        for (i in 0 until arr.length()) {
            val o = runCatching { arr.getJSONObject(i) }.getOrNull() ?: continue
            val epId = o.optInt("id", i + 1)
            val serversArr = o.optJSONArray("servers") ?: continue
            val servers = ArrayList<VideoSource>()
            val seen = LinkedHashSet<String>()
            for (j in 0 until serversArr.length()) {
                val s = runCatching { serversArr.getJSONObject(j) }.getOrNull() ?: continue
                val url = s.optString("url").trim()
                if (!url.startsWith("http") || !seen.add(url)) continue
                val name = s.optString("name").trim()
                servers += VideoSource(
                    id = "$id:$epId:$j",
                    label = "سيرفر ${servers.size + 1}",
                    quality = name.take(14).ifBlank { null },
                    url = url,
                    kind = EmbedResolver.kindOf(url),
                    note = home()
                )
                if (servers.size >= MAX_SERVERS) break
            }
            if (servers.isNotEmpty()) out += epId to servers
        }
        return out
    }

    /** نهاية القوس المتوازن لبداية مصفوفة JSON داخل نص حمولة */
    private fun balancedEnd(s: String, open: Int): Int {
        var depth = 0
        var inStr = false
        var i = open
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                if (c == '\\') i++
                else if (c == '"') inStr = false
            } else when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    /**
     * نص حمولة RSC من صفحة Next.js: قطع self.__next_f.push([1,"…"])
     * تُفك هروباتها ببارسر JSON (يفك \\" و\\n و\\uXXXX بدقة) ثم تُجمع
     */
    private fun rscPayload(html: String): String {
        // ★★★ V1.0.8 — إصلاح صيانة: الماسك القديم كان مجموعة كسولة
        //   تكرارية ((?:[^"\\]|\\.)*) على دفعات RSC الضخمة (قياس حي:
        //   دفعة واحدة 113 ألف حرف) — كل محرف إطار مكدس في java.util
        //   regex فتنفجر StackOverflowError ويتعطل المصدر كلياً.
        //   الاستخراج الآن بمسح يدوي تكراري (بلا تعمق إطلاقاً):
        //   البحث عن البادئة الحرفية ثم التقدم حتى علامة الإغلاق
        //   مع احترام الهروبات — ثم فك الهروبات ببارسر JSON كما كان.
        val sb = StringBuilder()
        val marker = "self.__next_f.push([1,\""
        var i = html.indexOf(marker)
        while (i >= 0) {
            val start = i + marker.length
            var j = start
            while (j < html.length) {
                val c = html[j]
                if (c == '\\') { j += 2; continue }
                if (c == '"') break
                j++
            }
            if (j >= html.length) break
            val raw = html.substring(start, j)
            val unescaped = runCatching {
                JSONObject("{\"s\":\"$raw\"}").getString("s")
            }.getOrElse {
                raw.replace("\\\"", "\"")
            }
            sb.append(unescaped)
            i = html.indexOf(marker, j)
        }
        return sb.toString()
    }

    // ═══════════════════════════════════════════════════════════
    // الحل
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
