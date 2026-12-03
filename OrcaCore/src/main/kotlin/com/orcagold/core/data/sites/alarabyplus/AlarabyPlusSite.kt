package com.orcagold.core.data.sites.alarabyplus

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/**
 * ★★★ V1.0.78 — المصدر 57 (إصلاحان بعد سجلي تشخيص ss7w9os وssahjff):
 *
 * العربي بلس — منصة عربية فصحى للفيديو عند الطلب (فاديات ميديا).
 *
 * ▶ خطأ V76/V77 الجذري وسجل «المسلسلات تظهر كأفلام بلا حلقات»:
 *   ① V76 فتح مسار embed القديم الميت /ar/embed/show/{hex} (404).
 *   ② V77 (سجل ssahjff) اكتشف صفحة العمل الحقيقية لكن جلبها تكرر
 *      DNS انهيار (UnknownHostException بعد 5 محاولات watch/) —
 *      والمستخدم أكد: المسلسلات لها مواسم وحلقات والموقع مجاني
 *      بالكامل (بلا اشتراك ولا حتى بريد).
 *
 * ▶ قياس حي كامل 2026-11-22 (كل مسار مقيس برمجياً):
 *  - الرئيسية /ar: JSON-LD «ItemList» — 305 أعمال (94 فيلماً +
 *    211 مسلسلاً/برنامجاً) ببوسترات وأوصاف.
 *  - الرئيسية /en: نفس الفهرس بأسماء إنجليزية — مفتاح اشتقاق slug
 *    (قياس: 19-20 مسلسلاً ينجح؛ النمط lowercase بشرطات مع تقصير).
 *  - ★ صفحات العمل الحقيقية (روابط المستخدم):
 *      /ar/shows/{slug} → JSON-LD TVSeries كامل:
 *        numberOfEpisodes + numberOfSeasons + genre + description!
 *        (قياس: قهوة مرتدة 42 حلقة/موسمان؛ قلعة السماء 20/1)
 *      /ar/watch/{slug}/episode/season-N/{ep-slug} → صفحة الحلقة.
 *  - ★★ نمطا روابط الحلقات (مقيسان):
 *      {slug}-episode-N (قلعة السماء) و episode-N (مرايا 97)
 *      — نجرب النمطين ونتحقق بـ og:title (الرد الافتراضي
 *      «العربي بلس» = رابط خاطئ — مقيس).
 *  - ★★★ التشغيل (قياس سلسلة كاملة 200/200/206):
 *    og:video في صفحة shows = HLS kwikmotion مباشر يعمل كاملاً
 *    بلا جلسة (47% من المسلسلات + أفلام بأسماء بسيطة).
 *    الحلقة/العمل بلا og:video → WebView على صفحة العمل/الحلقة
 *    مع نقر زر التشغيل (embed_resolver V1.0.78: alarabyPage
 *    clickStartButton + clickServers + 100ث) — مشغل movie-web
 *    مجاني بالكامل (تأكيد المستخدم) فالبث kwikmotion m3u8
 *    يظهر بالنقر ويُعترض من حركة الشبكة.
 *
 * الترقيم: 58 — تسلسل متصل بلا فجوة (تحقق آلي: 1→58).
 */
object AlarabyPlusSite : SiteModule {

    override val id = "alarabyplus"
    // ★★★ V1.0.83 — جلسة ضيف منصة العربي بلس (قياس 2026-11-23):
    //  واجهات api.alarabyplus.com كلها تحتاج x-session-id حقيقية
    //  (عشوائية = 401). الجلسة تُنشأ داخل صفحة الموقع بـPOST
    //  /api/auth/guest (خارج المتصفح تحجبها Akamai — قياس curl).
    //  ننشئها مرة ونخزنها (بقاء مقيس ≥ 12 دقيقة؛ نُجددها كل 50).
    @Volatile private var guestSessionId: String? = null
    @Volatile private var guestSessionAt = 0L

    private suspend fun guestSession(): String? {
        guestSessionId?.let { cached ->
            if (System.currentTimeMillis() - guestSessionAt < 50 * 60_000L)
                return cached
        }
        val fresh = withContext(Dispatchers.IO) {
            runCatching {
                WebViewFetch.evaluateInPage(
                    base() + "/ar",
                    jsKick = "(function(){fetch('/api/auth/guest',{method:'POST'," +
                        "headers:{'Content-Type':'application/json','Accept':'application/json'}," +
                        "body:'{\"refreshSession\":false}'})" +
                        ".then(function(r){return r.json()})" +
                        ".then(function(j){window.__wtResult=JSON.stringify(j);" +
                        "window.__wtDone=true})" +
                        ".catch(function(e){window.__wtResult='{\"e\":\"'+e+'\"}';" +
                        "window.__wtDone=true});})()",
                    timeoutMs = 45_000L,
                    waitForJs = "!!(window.__wtDone===true)"
                )
            }.getOrNull()
        } ?: return guestSessionId // فشل التجديد: نستخدم القديمة إن وُجدت
        val sid = Regex("\"guestSession\":\"([0-9a-f-]{36})\"").find(fresh)
            ?.groupValues?.get(1)
        if (sid != null) {
            guestSessionId = sid
            guestSessionAt = System.currentTimeMillis()
            Diag.i(Diag.Cat.PARSE, id, "أنشئت جلسة ضيف للعربي بلس (واجهة API للحلقات)")
        }
        return sid ?: guestSessionId
    }

    /** ترويسات واجهة API المقيسة (قياس 2026-11-23 من متصفح حي) */
    private fun apiHeaders(sid: String): Map<String, String> = mapOf(
        "Referer" to "${base()}/",
        "accept-language" to "ar",
        "api-version" to "v1",
        "api_key" to "6ba7b811-9dad-11d1-80b4-00c04fd430c8",
        "platform" to "web",
        "video-format" to "mpd",
        "x-api-key" to "iams-primary",
        "x-device-name" to "OrcaGold - Android - WEB",
        "x-session-id" to sid,
        "x-tenant" to "araby"
    )

    private suspend fun apiGet(url: String): String? {
        val sid = guestSession() ?: return null
        val r = withContext(Dispatchers.IO) {
            runCatching {
                Http.fetch(url, extraHeaders = apiHeaders(sid) + ("User-Agent" to mobileUa), timeoutSec = 25)
            }.getOrNull()
        } ?: return null
        return if (r.isOk) r.body else null
    }

    override val title = "34 · العربي بلس"
    override val tagline = "أفلام ومسلسلات ووثائقيات وبرامج — منصة العربي بلس"
    override val accentColor = 0xFF2E7D32L

    // ★★★ V1.0.90 (سجل stw6p85): HomeScreen يطلق 4 تبويبات متوازية
    //   وكلها تستدعي index() قبل أن يكتب أولها الكاش → 4 جلبات
    //   متطابقة للرئيسية (~1.2MB). قفل Mutex يوحّد الجلب الواحد.
    private val indexMutex = kotlinx.coroutines.sync.Mutex()

    @Volatile
    private var cachedIndex: List<CatalogItem>? = null
    @Volatile
    private var cachedEnNames: Map<String, String>? = null
    @Volatile
    private var indexAt: Long = 0L

    private fun base() = "https://www.alarabyplus.com"

    private val mobileUa by lazy { Http.androidChromeUa() }
    private fun arHeaders() = mapOf(
        "User-Agent" to mobileUa,
        "Accept-Language" to "ar,en;q=0.9"
    )

    override val browseTabs = listOf(
        BrowseTab("all", "الكل"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات وبرامج"),
        BrowseTab("docs", "وثائقيات")
    )

    private fun isDocumentary(item: CatalogItem): Boolean {
        val t = (item.title + " " + (item.note ?: "")).lowercase()
        return listOf("وثائق", "وثائقي", "مستوطنات", "تاريخ", "طبيعة", "علم", "معرفة").any { it in t }
    }

    private suspend fun index(): Pair<List<CatalogItem>, Map<String, String>> =
        indexMutex.withLock {
        cachedIndex?.let { c ->
            if (System.currentTimeMillis() - indexAt < 600_000L)
                return@withLock c to (cachedEnNames.orEmpty())
        }
        val ar = withContext(Dispatchers.IO) {
            runCatching { Http.fetch(base() + "/ar", extraHeaders = arHeaders()) }.getOrNull()
        }
        val en = withContext(Dispatchers.IO) {
            runCatching {
                Http.fetch(base() + "/en", extraHeaders = mapOf("User-Agent" to mobileUa))
            }.getOrNull()
        }
        var items: List<CatalogItem> = emptyList()
        var enNames: Map<String, String> = emptyMap()
        if (ar != null && ar.isOk) items = parseIndex(ar.body)
        if (en != null && en.isOk) enNames = parseEnIndex(en.body)
        if (items.isNotEmpty()) {
            cachedIndex = items
            cachedEnNames = enNames
            indexAt = System.currentTimeMillis()
        }
        (cachedIndex.orEmpty()) to (cachedEnNames.orEmpty())
        }

    internal fun parseIndex(html: String): List<CatalogItem> {
        val blob = flightBlob(html) ?: return emptyList()
        val raw = itemListBlock(blob) ?: return emptyList()
        return runCatching { parseItemList(raw) }.getOrDefault(emptyList())
    }

    internal fun parseEnIndex(html: String): Map<String, String> {
        val blob = flightBlob(html) ?: return emptyMap()
        val raw = itemListBlock(blob) ?: return emptyMap()
        return runCatching {
            val arr = JSONObject(raw).optJSONArray("itemListElement")
                ?: return@runCatching emptyMap<String, String>()
            val out = LinkedHashMap<String, String>()
            for (k in 0 until arr.length()) {
                val it = arr.optJSONObject(k)?.optJSONObject("item") ?: continue
                val hex = it.optString("@id").trim().substringAfterLast('/')
                    .takeIf { h -> h.length >= 20 } ?: continue
                val name = it.optString("name").trim().takeIf { n -> n.isNotEmpty() } ?: continue
                out[hex] = name
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun flightBlob(html: String): String? {
        val chunkRe = Regex("""self\.__next_f\.push\(\[1,("(?:[^"\\]|\\.)*")\]\)""")
        val blob = StringBuilder()
        for (m in chunkRe.findAll(html)) {
            runCatching {
                blob.append(JSONTokener(m.groupValues[1]).nextValue().toString())
            }
        }
        return if (blob.isEmpty()) null else blob.toString()
    }

    private fun itemListBlock(blob: String): String? {
        val i = blob.indexOf("\"@type\":\"ItemList\"")
        if (i < 0) return null
        val start = blob.lastIndexOf("{", i)
        var depth = 0
        var pos = start
        val n = blob.length
        while (pos < n) {
            when (val ch = blob[pos]) {
                '\\' -> pos += 2
                '"' -> {
                    pos++
                    while (pos < n) {
                        val c2 = blob[pos]
                        if (c2 == '\\') { pos += 2; continue }
                        if (c2 == '"') { pos++; break }
                        pos++
                    }
                }
                '{' -> { depth++; pos++ }
                '}' -> {
                    depth--; pos++
                    if (depth == 0) return blob.substring(start, pos)
                }
                else -> pos++
            }
        }
        return null
    }

    private fun parseItemList(json: String): List<CatalogItem> {
        val arr = JSONObject(json).optJSONArray("itemListElement") ?: return emptyList()
        val out = LinkedHashMap<String, CatalogItem>()
        for (k in 0 until arr.length()) {
            val el = arr.optJSONObject(k) ?: continue
            val it = el.optJSONObject("item") ?: continue
            val url = it.optString("@id").trim()
            if (url.isEmpty()) continue
            val type = it.optString("@type", "")
            val name = it.optString("name").trim()
            if (name.isEmpty()) continue
            val poster = it.optString("image").takeIf { p -> p.startsWith("http") }
            val rating = it.optString("contentRating").takeIf { r -> r.isNotBlank() }
            val date = it.optString("datePublished").take(10)
            val note = listOfNotNull(
                rating?.let { "تصنيف $it" },
                date.takeIf { d -> d.isNotBlank() }
            ).joinToString(" · ").ifBlank { null }
            out[url] = CatalogItem(
                siteId = id,
                title = name,
                url = url,
                posterUrl = poster,
                type = if (type == "TVSeries") ItemType.SERIES else ItemType.MOVIE,
                note = note
            )
        }
        return out.values.toList()
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val (all, _) = index()
        if (all.isEmpty()) throw IllegalStateException(
            "تعذر جلب فهرس العربي بلس — تحقق من الاتصال ثم أعد المحاولة"
        )
        if (page > 1) return emptyList()
        return when (tabId) {
            "movies" -> all.filter { it.type == ItemType.MOVIE }
            "series" -> all.filter { it.type == ItemType.SERIES }
            "docs" -> all.filter { isDocumentary(it) }
            else -> all
        }
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val (all, _) = index()
        if (all.isEmpty()) throw IllegalStateException(
            "تعذر جلب فهرس العربي بلس — تحقق من الاتصال ثم أعد المحاولة"
        )
        val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val hits = all.filter { item ->
            terms.all { t ->
                item.title.contains(t, ignoreCase = true) ||
                    (item.note ?: "").contains(t, ignoreCase = true)
            }
        }
        return hits.sortedWith(
            compareByDescending<CatalogItem> { it.title.length }.thenBy { it.title }
        )
    }

    // ─── اشتقاق slug وصفحة العمل الحقيقية ───

    private fun slugCandidates(enName: String): List<String> {
        val base = enName.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        if (base.isEmpty()) return emptyList()
        val words = base.split('-').filter { it.isNotBlank() }
        val out = LinkedHashSet<String>()
        out.add(base)
        // تقصير متدرج (قياس: «Jameel and Hana Diaries» → jameel-and-hana ✓)
        for (k in words.size - 1 downTo 1) out.add(words.subList(0, k).joinToString("-"))
        for (k in 1 until words.size) out.add(words.subList(k, words.size).joinToString("-"))
        return out.toList()
    }

    private fun hexOf(item: CatalogItem): String = item.url.substringAfterLast('/')

    /** صفحة العمل الحقيقية المكتشفة عبر slug */
    internal data class WorkPage(
        val pageUrl: String,
        val slug: String,
        val m3u8: String?,
        val poster: String?,
        val description: String?,
        val genres: List<String>,
        val numEpisodes: Int,
        val numSeasons: Int
    )

    private suspend fun findWorkPage(item: CatalogItem, enNames: Map<String, String>): WorkPage? {
        val hex = hexOf(item)
        val isSeries = item.type == ItemType.SERIES
        val headers = mapOf("User-Agent" to mobileUa) +
            if (isSeries) mapOf("Accept-Language" to "ar,en;q=0.9") else emptyMap()
        // ★★★ V1.0.91 (سجل stydsqw ×2 + stw6p85 ×2): كل صفحات
        //   /ar/watch/* تعيد قشرة SPA موحدة 89.6KB لأي slug (حتى
        //   «how» المقطوعة عادت 200!) — og:title «العربي بلس» دائماً
        //   فتفشل 10 محاولات سلساً. صفحة العمل المباشرة من الفهرس
        //   item.url (movie/{hex} أو show/{hex}) تُجلب أولاً — هي
        //   الرابط الحقيقي الذي أعطته المنصة نفسها في JSON-LD.
        if (!item.url.contains("/ar/watch/")) {
            // ★★★ V1.0.93 (سجل suk4m7x: movie/{hex} جُلبت 94.4KB لكن
            //   parseWorkPageAt أعاد null — قياس عينتين حقيقيتين hate +
            //   david-foster: القشرة بلا og:meta لكن BreadcrumbList فيها
            //   /ar/movies/{slug} نصاً في HTML الخام! الـslug يفتح صفحة
            //   watch الحقيقية ~108KB بـog:video m3u8 مباشر — قياس
            //   جنين جنين: kwikmotion …smil/playlist.m3u8). جلب واحد
            //   يخدم المحلل واستخراج الـslug معاً.
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    Http.fetch(item.url, extraHeaders = headers, timeoutSec = 25)
                }.getOrNull()
            }
            if (r != null && r.isOk) {
                parseWorkPageHtml(item.url, r.body)?.let { return it }
                if (!isSeries) {
                    Regex("""/ar/movies/([a-z0-9][a-z0-9-]{2,})""")
                        .find(r.body)?.groupValues?.get(1)?.let { movieSlug ->
                        Diag.i(Diag.Cat.PARSE, id,
                            "slug الفيلم من صفحة المنصة: $movieSlug ← جلب watch الحقيقية")
                        parseWorkPageAt("${base()}/ar/watch/$movieSlug", headers)?.let { return it }
                    }
                }
            }
        }
        val enName = enNames[hex]
        if (enName == null) {
            Diag.w(Diag.Cat.PARSE, id,
                "لا اسم إنجليزي في الفهرس للعمل «${item.title.take(40)}»", null, 0)
            return null
        }
        val pathKind = "shows"
        // ★★★ V1.0.94 (سجل sulsu3i): مرشحو صفحات watch للأفلام
        //   فاشلون 100% في كل السجلات (15+19+7 — قشور 89.6KB بلا
        //   og:meta) — حل الأفلام انتقل إلى واجهة showPlayButton
        //   في detail() مباشرة. هنا نبقي المحاولة للمسلسلات فقط
        //   (نمط shows/{slug} SSR حقيقي قائم وقياس نجاحه ثابت).
        if (isSeries) {
            for (slug in slugCandidates(enName).take(10)) {
                val pageUrl = "${base()}/ar/$pathKind/$slug"
                parseWorkPageAt(pageUrl, headers)?.let { return it }
            }
        }
        // ★ V1.0.90 — تسجيل سبب الفشل (كان صامتاً فلا يُعرف لماذا سقط
        //   العمل إلى «بحث بالمنصة»)
        Diag.w(Diag.Cat.PARSE, id,
            "لم تُعثر صفحة العمل «${item.title.take(40)}» عبر ${slugCandidates(enName).size} مرشحاً",
            null, 0)
        return null
    }

    /** ★★★ V1.0.91 — تحليل صفحة عمل واحدة (og:meta + JSON-LD TVSeries)
     *  من أي مسار: يستخدمه findWorkPage لصفحة الفهرس المباشرة وللمرشحين. */
    private suspend fun parseWorkPageAt(pageUrl: String, headers: Map<String, String>): WorkPage? {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                Http.fetch(pageUrl, extraHeaders = headers, timeoutSec = 25)
            }.getOrNull()
        } ?: return null
        if (!r.isOk) return null
        return parseWorkPageHtml(pageUrl, r.body)
    }

    /** ★ V1.0.93 — التحليل منفصل عن الجلب: (أ) og:meta من flight blob
     *  (نمط المسلسلات) ثم (ب) وسوم <meta> حقيقية من HTML (نمط الأفلام —
     *  قياس جنين جنين: og:title/og:video/og:image وسوم معيارية في head)
     *  مع فك كيانات HTML. */
    private fun parseWorkPageHtml(pageUrl: String, rawHtml: String): WorkPage? {
        val raw = rawHtml
        val blob = flightBlob(raw) ?: ""
        var title = Regex("\"property\":\"og:title\",\"content\":\"([^\"]+)\"")
            .find(blob)?.groupValues?.get(1)
        var m3u8 = Regex("\"property\":\"og:video\",\"content\":\"([^\"]+)\"")
            .find(blob)?.groupValues?.get(1)
        var poster = Regex("\"property\":\"og:image\",\"content\":\"([^\"]+)\"")
            .find(blob)?.groupValues?.get(1)
        var desc = Regex("\"property\":\"og:description\",\"content\":\"([^\"]+)\"")
            .find(blob)?.groupValues?.get(1)
        fun metaTag(prop: String): String? {
            val m1 = Regex(
                """<meta[^>]+property=["']$prop["'][^>]+content=["']([^"']+)["']""",
                RegexOption.DOT_MATCHES_ALL
            ).find(raw)
            val m2 = Regex(
                """<meta[^>]+content=["']([^"']+)["'][^>]+property=["']$prop["']""",
                RegexOption.DOT_MATCHES_ALL
            ).find(raw)
            return (m1 ?: m2)?.groupValues?.get(1)?.unescapeHtml()
        }
        if (title.isNullOrBlank() || title == "العربي بلس") {
            title = metaTag("og:title")?.takeIf { it.isNotBlank() && it != "العربي بلس" }
        }
        if (m3u8.isNullOrBlank()) m3u8 = metaTag("og:video")
        if (poster.isNullOrBlank()) poster = metaTag("og:image")
        if (desc.isNullOrBlank()) desc = metaTag("og:description")
        if (title.isNullOrBlank() || title == "العربي بلس") return null
        var eps = 0; var seasons = 0; var genres: List<String> = emptyList()
        tvSeriesBlock(blob)?.let { raw ->
            runCatching {
                val j = JSONObject(raw)
                eps = j.optInt("numberOfEpisodes", 0)
                seasons = j.optInt("numberOfSeasons", 0)
                genres = runCatching {
                    j.optJSONArray("genre")?.let { a ->
                        (0 until a.length()).mapNotNull { a.optString(it).takeIf { g -> g.isNotBlank() } }
                    }.orEmpty()
                }.getOrDefault(emptyList())
            }
        }
        val slug = pageUrl.trimEnd('/').substringAfterLast('/')
        return WorkPage(pageUrl, slug, m3u8, poster, desc, genres, eps, seasons)
    }

    /** ★ V1.0.93 — فك كيانات HTML الشائعة في نصوص og: */
    private fun String.unescapeHtml(): String = this
        .replace("&amp;", "&").replace("&#039;", "'").replace("&#x27;", "'")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")

/** كتلة JSON-LD TVSeries (مهارب مزدوجة داخل flight) */
    private fun tvSeriesBlock(blob: String): String? {
        val i = blob.indexOf("\\\"@type\\\":\\\"TVSeries\\\"")
        if (i < 0) return null
        val start = blob.lastIndexOf("{", i)
        var depth = 0
        var pos = start
        val n = blob.length
        while (pos < n) {
            when (val ch = blob[pos]) {
                '\\' -> pos += 2
                '"' -> {
                    pos++
                    while (pos < n) {
                        val c2 = blob[pos]
                        if (c2 == '\\') { pos += 2; continue }
                        if (c2 == '"') { pos++; break }
                        pos++
                    }
                }
                '{' -> { depth++; pos++ }
                '}' -> {
                    depth--; pos++
                    if (depth == 0) {
                        return runCatching {
                            blob.substring(start, pos).replace("\\\"", "\"").replace("\\\\", "\\")
                        }.getOrNull()
                    }
                }
                else -> pos++
            }
        }
        return null
    }

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // ★★★ V1.0.80 — سجل ssea8we (V79): عند تشغيل حلقة كان detail
        //   (item الحلقة) يمر عبر hexOf فيقطع رابط الحلقة
        //   «.../episode/season-1/{slug}-episode-1» إلى slug غير مفهوم →
        //   findWorkPage يفشل → سيرفر «بحث بالمنصة» = الرئيسية →
        //   «لا أزرار سيرفرات في الصفحة» وفشل 27 ثانية (مقيس في السجل ×7).
        //   القياس: روابط الحلقات تعيد og:title «العربي بلس» خارج جلسة
        //   المتصفح (توجيه SPA) لكن داخل WebView بجلسة كاملة تعمل SPA
        //   الحقيقية. الآن نمرر رابط الحلقة نفسه إلى WebView.
        val epUrl = Regex("""https?://\S+/ar/watch/\S+/episode/season-\d+/\S+""")
            .find(item.url)?.value
        if (epUrl != null) {
            return episodePageDetail(item, epUrl)
        }
        val (all, enNames) = index()
        val fromIndex = all.firstOrNull { it.url == item.url }
        val full = if (fromIndex != null) {
            item.copy(
                posterUrl = item.posterUrl ?: fromIndex.posterUrl,
                note = fromIndex.note ?: item.note
            )
        } else item
        val page = findWorkPage(full, enNames)
        val plot = page?.description ?: fromIndex?.note
        val poster = page?.poster ?: full.posterUrl
        val sources = ArrayList<VideoSource>()

        // ★★★ حلقات المسلسل الحقيقية (إصلاح طلب المستخدم ssahjff:
        //   «المسلسلات تظهر على شكل فيلم وهي أصلاً لها مواسم وكل
        //   موسم بحلقاته»): numberOfEpisodes/Seasons من TVSeries
        //   JSON-LD (قياس: قهوة مرتدة 42/2، قلعة السماء 20/1) وروابط
        //   الحلقات بنمطين مقيسين ({slug}-episode-N / episode-N).
        val episodes = ArrayList<EpisodeRef>()
        if (full.type == ItemType.SERIES) {
            // ★★★ V1.0.83 — الحلقات الحقيقية من واجهة المنصة العلنية
            //   showSeasonsEpisodesList (قياس 2026-11-23 بمتصفح حي):
            //   مواسم بأسمائها الفعلية وحلقات بأسمائها وslugs الحقيقية
            //   (مرايا: 5 مواسم — 2011/98/حكايا/عشنا وشفنا/2003 — كل
            //   موسم بثلاثين حلقة بأسماء مثل «معونات أمجد بيك»).
            //   الرابط: /ar/watch/{show}/episode/{season-slug}/{ep-slug}
            //   وبثه المباشر من showPlayButton (انظر episodePageDetail).
            val showSlugForEps = page?.slug ?: enSlugOf(full, enNames)
            var listJson = showSlugForEps?.let {
                apiGet("https://api.alarabyplus.com/data-source/showSeasonsEpisodesList?id=" + pe(it))
            }
            // ★ V1.0.96 (قياس V96): المعرّف السداسي عشري للعمل يُقبل مباشرة
            //   في showSeasonsEpisodesList — لا حاجة لتخمين slug
            val lj = listJson
            if (lj == null || parseSeasonsEpisodes(lj).isEmpty()) {
                val hexShow = hexOf(full)
                if (!hexShow.isNullOrBlank()) {
                    listJson = apiGet(
                        "https://api.alarabyplus.com/data-source/showSeasonsEpisodesList?id=" + pe(hexShow)
                    )
                }
            }
            val apiEps = listJson?.let { parseSeasonsEpisodes(it) }
            if (apiEps != null && apiEps.isNotEmpty()) {
                episodes.addAll(apiEps)
                Diag.i(Diag.Cat.PARSE, id,
                    "حلقات من واجهة المنصة: ${apiEps.size} حلقة عبر " +
                        "${apiEps.map { it.season }.distinct().size} مواسم")
            } else if (page != null && page.numEpisodes > 0) {
                // احتياط V1.0.79 (فهرس /en غائب): توزيع JSON-LD التراكمي
                val seasons = if (page.numSeasons > 0) page.numSeasons else 1
                val basePerSeason = page.numEpisodes / seasons
                val remainder = page.numEpisodes % seasons
                for (sn in 1..seasons) {
                    val count = basePerSeason + (if (sn <= remainder) 1 else 0)
                    for (e in 1..count) {
                        episodes.add(
                            EpisodeRef(
                                number = e,
                                label = if (seasons > 1) "الموسم $sn · حلقة $e" else "حلقة $e",
                                url = "${base()}/ar/watch/${page.slug}/episode/season-$sn/${page.slug}-episode-$e",
                                season = sn
                            )
                        )
                    }
                }
            }
        }

        // ★★★ V1.0.94 (سجل sulsu3i ×2 + suk4m7x: الأفلام الجديدة
        //   كلها قشور — movie/{hex} 94.4KB بلا Breadcrumb وwatch/{slug}
        //   89.6KB بلا og:video؛ خريطة API من JS للمنصة تكشف أن
        //   المشغّل يستدعي showPlayButton?id={slug}&platform=web للأفلام
        //   تماماً كالحلقات — بلا موسم/حلقة. جهاز المستخدم يصل الـAPI
        //   بجلسة الضيف ✓. نجرب مرشحي slug مباشرة على الـAPI —
        //   استجابة واحدة 200 صغيرة تكشف الـslug الصحيح فوراً (بدل
        //   جلب 3 صفحات HTML عقيمة).
        var moviePlay: PlayLinks? = null
        var movieSlugHit: String? = null
        var movieLocked = false
        if (page == null && full.type != ItemType.SERIES) {
            // ★★★ V1.0.96 (قياس V96): المعرّف السداسي عشري للفيلم يعمل مباشرة
            //   في showPlayButton (نجح في 97.7% من العيّنة) — قبل تخمين الـslug
            val hexMovie = hexOf(full)
            if (!hexMovie.isNullOrBlank()) {
                val pbHex = apiGet(
                    "https://api.alarabyplus.com/data-source/showPlayButton?id=" + pe(hexMovie) +
                        "&platform=web"
                )
                val linksHex = pbHex?.let { parsePlayButton(it) }
                if (linksHex != null) {
                    if (linksHex.m3u8 != null || linksHex.mpd != null) {
                        moviePlay = linksHex
                        movieSlugHit = linksHex.slug
                        Diag.i(Diag.Cat.PARSE, id,
                            "بث الفيلم من واجهة المنصة بالمعرّف: ${linksHex.title ?: full.title.take(35)} " +
                                "(${linksHex.duration / 60}د) — m3u8${if (linksHex.m3u8 != null) "✓" else "✗"} " +
                                "mpd${if (linksHex.mpd != null) "✓" else "✗"}")
                    } else if (linksHex.requiresLogin) {
                        movieLocked = true
                        Diag.w(Diag.Cat.PARSE, id,
                            "الفيلم «${full.title.take(35)}» يتطلب تسجيل الدخول في المنصة — لا بث للضيف",
                            null, 0)
                    }
                }
            }
            val enName = enNames[hexOf(full)]
            if (moviePlay == null && !movieLocked && enName != null) {
                for (slug in slugCandidates(enName).take(5)) {
                    val pb = apiGet(
                        "https://api.alarabyplus.com/data-source/showPlayButton" +
                            "?id=$slug&platform=web"
                    )
                    val links = pb?.let { parsePlayButton(it) }
                    if (links != null && (links.m3u8 != null || links.mpd != null)) {
                        moviePlay = links; movieSlugHit = slug
                        Diag.i(Diag.Cat.PARSE, id,
                            "بث الفيلم من واجهة المنصة: ${links.title ?: slug} " +
                                "(${links.duration / 60}د) — m3u8${if (links.m3u8 != null) "✓" else "✗"} " +
                                "mpd${if (links.mpd != null) "✓" else "✗"}")
                        break
                    }
                }
                if (moviePlay == null) {
                    Diag.w(Diag.Cat.PARSE, id,
                        "لم يعطِ showPlayButton بثاً لأي مرشح من «${full.title.take(35)}»", null, 0)
                }
            }
        }
        // (أ) ★ HLS المباشر من og:video (قياس سلسلة كاملة 200/200/206
        //     بلا جلسة) — تشغيل فوري بالمشغل الداخلي
        //     ★★ V1.0.82: إن غاب og:video عن كتلة findWorkPage (فهرس /en
        //     متقلب أو تغيّر بنية flight) نجلب الصفحة مباشرة عبر
        //     slug المقيس — لا يبقى عمل بلا «بث مباشر» أبداً.
        val m3u8 = moviePlay?.m3u8 ?: page?.m3u8 ?: page?.let { ogVideoOf(it.slug) }
        if (m3u8 != null && moviePlay == null) {
            sources.add(
                VideoSource(
                    id = "$id:hls",
                    // ★★ V1.0.83: تسمية صادقة — og:video دعائي العمل (~1د)
                    //   وليس بث العمل الكامل (قياس ssjcuem)
                    label = "دعائي العمل",
                    quality = "HLS · العربي بلس",
                    url = m3u8,
                    kind = SourceKind.HLS,
                    note = page?.pageUrl
                )
            )
        }
        // ★ V1.0.94 — بث الفيلم الكامل من واجهة المنصة (HLS أولاً ثم DASH):
        if (moviePlay != null) {
            moviePlay.m3u8?.let { u ->
                sources.add(
                    VideoSource(
                        id = "$id:movieapi",
                        label = "بث الفيلم",
                        quality = "HLS · العربي بلس",
                        url = u,
                        kind = SourceKind.HLS,
                        note = movieSlugHit?.let { "${base()}/ar/watch/$it" }
                    )
                )
            }
            moviePlay.mpd?.let { u ->
                if (u != moviePlay.m3u8) {
                    sources.add(
                        VideoSource(
                            id = "$id:movieapd",
                            label = "بث الفيلم (DASH)",
                            quality = "DASH · العربي بلس",
                            url = u,
                            kind = SourceKind.DIRECT,
                            note = movieSlugHit?.let { "${base()}/ar/watch/$it" }
                        )
                    )
                }
            }
        }
        // (ب) ★ WebView على صفحة العمل الحقيقية — embed_resolver
        //     V1.0.78 ينقر زر ▶ (clickStartButton) فيظهر البث المجاني
        //     (تأكيد المستخدم: الموقع بلا اشتراك إطلاقاً)
        //     ★★ V1.0.80: صفحة العرض فيها قائمة الحلقات (تُحمّل بعد
        //     جلسة WebView) — ينقر المستخدم الحلقة ثم ▶ فيُلتقط البث
        if (page != null) {
            sources.add(
                VideoSource(
                    id = "$id:web",
                    label = "مشغّل المنصة",
                    quality = "الموقع الرسمي",
                    url = page.pageUrl,
                    kind = SourceKind.WEBVIEW,
                    note = page.pageUrl
                )
            )
        }
        // ★ V1.0.96 — عمل مقفل بتسجيل الدخول: لا نضيّع وقت المستخدم في WebView
        if (movieLocked) {
            return DetailInfo(
                item = full,
                plot = plot,
                posterUrl = poster,
                isSeries = full.type == ItemType.SERIES,
                episodes = episodes,
                sources = sources,
                sourcesNote = "هذا العمل يتطلب تسجيل الدخول في منصة العربي بلس — لا يتوفر بث مجاني للضيف"
            )
        }

        // (ج) احتياط ★ V1.0.90 (سجل stw6p85): كان يفتح الرئيسية فتضيع
        //     28 ثانية في WebView بلا بث («لم يظهر بث العمل») — الآن
        //     صفحة بحث الموقع بعنوان العمل جاهزاً (المستخدم يضغط أول
        //     نتيجة فيظهر البث) بدل الرئيسية الميتة.
        if (page == null) {
            // ★ V1.0.93 (سجل suk4m7x: صفحة البحث بلا مشغّل — «لا أزرار
            //   سيرفرات» ثم 21-23 ثانية ميتة): صفحة الفيلم من الفهرس
            //   أفضل — فيها زر ▶ حقيقي. البحث آخر خيار نظري فقط.
            // ★ V1.0.96 (قياس V96): /ar/movie/{hex} ليس صفحة (ينتهي في 404) —
            //   صفحة العرض الحقيقية /ar/watch/{slug أو hex}
            val wvTarget = movieSlugHit?.let { "${base()}/ar/watch/$it" }
                ?: hexOf(full)?.takeIf { it.isNotBlank() }?.let { "${base()}/ar/watch/$it" }
                ?: full.url.takeIf { it.startsWith("http") && !it.contains("/ar/movie/") }
                ?: base() + "/ar/search?query=" +
                    java.net.URLEncoder.encode(full.title, "UTF-8")
            sources.add(
                VideoSource(
                    id = "$id:home",
                    label = "الموقع الرسمي",
                    quality = if (wvTarget.contains("/search?")) "بحث بالمنصة" else "مشغّل المنصة",
                    url = wvTarget,
                    kind = SourceKind.WEBVIEW,
                    note = base() + "/ar"
                )
            )
        }
        return DetailInfo(
            item = full,
            plot = plot,
            posterUrl = poster,
            isSeries = full.type == ItemType.SERIES,
            episodes = episodes,
            sources = sources,
            sourcesNote = if (page == null && moviePlay == null)
                "لم تعطِ منصة العربي بلس بثاً مباشراً لهذا العمل للضيف — سنبحث عنه في المصادر الأخرى"
                else null
        )
    }

    /**
     * ★★★ V1.0.82 — تفاصيل الحلقة المحددة (سجل sshvxsx):
     *  V80/81 كانت تعرض وسيطي WebView فقط — فشلا على «مرايا»
     *  («لم يظهر بث بعد الإعلان التمهيدي» ×3 محاولات). القياس الحاسم
     *  2026-11-23: صفحة العرض shows/{slug} تعمل SSR وتحمل og:video
     *  HLS مباشراً (مرايا: vod.kwikmotion.com …smil/playlist.m3u8 —
     *  وقهوة مرتدة كذلك). الآن نضيفه سيرفراً أول «بث مباشر» يتشغّل
     *  فورياً بالمشغل الداخلي بلا WebView إطلاقاً؛ WebView الحلقة
     *  يبقى احتياطاً ثانياً.
     */
    private suspend fun episodePageDetail(item: CatalogItem, epUrl: String): DetailInfo {
        // ★★★ V1.0.83 — بث الحلقة الحقيقي من واجهة المنصة showPlayButton
        //   (سجل ssjcuem: بث V82 «1:11 دقيقة» كان إعلان العمل الدعائي
        //   من og:video وليس الحلقة). الواجهة تعطي لل حلقة نفسها
        //   videoLinks.m3u8/mpd بمدتها الحقيقية (قياس: معونات أمجد
        //   بيك 3032ث/48د). نمط المعرّف: {show}:{season-slug}:{ep-slug}.
        val m = Regex("/ar/watch/([^/]+)/episode/([^/]+)/([^/?#]+)").find(epUrl)
        val showSlug = m?.groupValues?.get(1)
        val seasonSlug = m?.groupValues?.get(2)
        val epSlug = m?.groupValues?.get(3)
        val sources = ArrayList<VideoSource>()

        // ① البث المباشر للحلقة (m3u8 + mpd) من showPlayButton:
        var episodeTitle: String? = null
        var episodePlot: String? = null
        if (showSlug != null && seasonSlug != null && epSlug != null) {
            val pb = apiGet(
                "https://api.alarabyplus.com/data-source/showPlayButton" +
                    "?id=" + pe(showSlug) + ":" + pe(seasonSlug) + ":" + pe(epSlug) + "&platform=web"
            )
            val links = pb?.let { parsePlayButton(it) }
            // ★★★ V1.0.96 (قياس: مشاعر الموسم 1 الحلقة 4): حلقة مقفلة بتسجيل
            //   الدخول تعطي requiresLogin=true بلا روابط — رسالة صادقة بدل
            //   20 ثانية WebView ميتة
            // ★★★ V1.0.97: الترتيب معكوس — الروابط الفارغة مع requiresLogin
            //   صادقة الآن، وغياب كل روابط مع requiresLogin=true = جدار دخول
            if (links != null && links.requiresLogin) {
                Diag.w(Diag.Cat.PARSE, id,
                    "الحلقة «${links.title ?: epSlug}» تتطلب تسجيل الدخول في المنصة — لا بث للضيف",
                    null, 0)
                return DetailInfo(
                    item = item,
                    plot = links.plot,
                    posterUrl = item.posterUrl,
                    isSeries = true,
                    episodes = emptyList(),
                    sources = emptyList(),
                    sourcesNote = "هذه الحلقة تتطلب تسجيل الدخول في منصة العربي بلس — الحلقات الأولى فقط متاحة للزوار في هذا العمل"
                )
            }
            if (links != null) {
                episodeTitle = links.title
                episodePlot = links.plot
                links.m3u8?.let { u ->
                    sources.add(
                        VideoSource(
                            id = "$id:epapi",
                            label = "بث الحلقة",
                            quality = "HLS · العربي بلس",
                            url = u,
                            kind = SourceKind.HLS,
                            note = epUrl
                        )
                    )
                }
                // mpd احتياط ثانٍ (نفس البث بتقنية MPEG-DASH):
                links.mpd?.let { u ->
                    if (u != links.m3u8) {
                        sources.add(
                            VideoSource(
                                id = "$id:epapd",
                                label = "بث الحلقة (DASH)",
                                quality = "DASH · العربي بلس",
                                url = u,
                                kind = SourceKind.DIRECT,
                                note = epUrl
                            )
                        )
                    }
                }
                Diag.i(Diag.Cat.PARSE, id,
                    "بث الحلقة من واجهة المنصة: ${links.title ?: epSlug} " +
                        "(${links.duration / 60}د) — m3u8${if (links.m3u8 != null) "✓" else "✗"} " +
                        "mpd${if (links.mpd != null) "✓" else "✗"}")
            }
        }
        // ② إعلان/دعائي العمل (og:video من صفحة العرض — 1:11):
        //    احتياط أخير فقط بوسم صريح (كان يُقدَّم أولاً في V82 فيظن
        //    المستخدم أنه الحلقة)
        showSlug?.let { sl ->
            ogVideoOf(sl)?.let { og ->
                sources.add(
                    VideoSource(
                        id = "$id:eptrailer",
                        label = "دعائي العمل",
                        quality = "HLS · 1:11 دقيقة",
                        url = og,
                        kind = SourceKind.HLS,
                        note = "${base()}/ar/shows/$sl"
                    )
                )
            }
        }
        // ③ WebView صفحة الحلقة (المنصة نفسها — إن غابت واجهات API):
        if (sources.none { it.kind == SourceKind.HLS || it.kind == SourceKind.DIRECT }) {
            sources.add(
                VideoSource(
                    id = "$id:ep",
                    label = "مشغّل المنصة",
                    quality = "الحلقة داخل الموقع",
                    url = epUrl,
                    kind = SourceKind.WEBVIEW,
                    note = epUrl
                )
            )
            showSlug?.let { sl ->
                sources.add(
                    VideoSource(
                        id = "$id:epshow",
                        label = "صفحة العمل",
                        quality = "اختر الحلقة يدوياً",
                        url = "${base()}/ar/shows/$sl",
                        kind = SourceKind.WEBVIEW,
                        note = "${base()}/ar/shows/$sl"
                    )
                )
            }
        }
        return DetailInfo(
            item = item,
            plot = episodePlot,
            posterUrl = item.posterUrl,
            isSeries = true,
            episodes = emptyList(),
            sources = sources,
            sourcesNote = if (sources.none { it.kind == SourceKind.HLS || it.kind == SourceKind.DIRECT })
                "بث هذه الحلقة متاح فقط داخل موقع العربي بلس — يُفتح المشغّل داخل التطبيق"
            else null
        )
    }

    /** ★ V1.0.96 — ترميز مقطع معرّف داخل الاستعلام (الفاصل «:» يبقى كما هو) */
    private fun pe(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** نتيجة تحليل showPlayButton */
    internal data class PlayLinks(
        val m3u8: String?,
        val mpd: String?,
        val duration: Long,
        val title: String?,
        val plot: String?,
        val slug: String? = null,
        val requiresLogin: Boolean = false
    )

    /** ★★★ V1.0.83 — تحليل showPlayButton: روابط الحلقة ومدتها وعنوانها */
    internal fun parsePlayButton(json: String): PlayLinks? {
        return runCatching {
            val root = JSONObject(json)
            if (!root.optBoolean("success", false)) return null
            val d = root.optJSONObject("result")?.optJSONArray("data")?.optJSONObject(0)
                ?: return null
            val links = d.optJSONObject("videoLinks")
            val player = d.optJSONObject("player")
            val card = d.optJSONObject("card")
            PlayLinks(
                // ★ V1.0.96 (قياس V96): احتياط player.url عندما تغيب videoLinks
                m3u8 = (links?.optString("m3u8")?.takeIf { it.startsWith("http") }
                    ?: player?.optString("url")?.takeIf { it.startsWith("http") && !it.contains(".mpd") }
                    ?: d.optString("video").takeIf { it.startsWith("http") && !it.contains(".mpd") }),
                mpd = links?.optString("mpd")?.takeIf { it.startsWith("http") }
                    ?: player?.optString("url")?.takeIf { it.startsWith("http") && it.contains(".mpd") },
                duration = player?.optLong("duration", 0L) ?: 0L,
                title = d.optString("title").takeIf { it.isNotBlank() },
                plot = card?.optString("caption")?.takeIf { it.isNotBlank() },
                slug = d.optString("slug").takeIf { it.isNotBlank() && it != "null" },
                // ★★★ V1.0.97 (قياس 2026-11-24: قلعة السماء 3-20، نزيف
                //   التراب كامل الموسمين 1-2، مشاعر 4-30): الخادم يرد
                //   requiresLogin=true مع hasAccess=true وروابط فارغة —
                //   قاعدة الموقع نفسها: requiresLogin وحده يقرر، وhasAccess
                //   لا تُستشار لحالة الدخول. الروابط الفارغة "" تعدم
                //   احتياط player.url (كان يوقف السلسلة عند "").
                requiresLogin = d.optBoolean("requiresLogin", false) ||
                    (d.optBoolean("paid", false) && !d.optBoolean("hasAccess", false))
            )
        }.getOrNull()
    }

    /**
     * ★★★ V1.0.82 — og:video HLS من صفحة العرض (قياس 2026-11-23:
     * shows/maraya و shows/rebound-coffee كلاهما يحمله). صفحة العرض
     * SSR مضمونة — بلا جلسة ولا كوكيز (فشلنا فقط مع روابط الحلقات
     * وAPI خلف كلاودفلير). هذا البث هو ما تشغّله منصة العربي بلس
     * نفسها للعرض الترويجي ويعمل بالمشغل الداخلي مباشرة.
     */
    private suspend fun ogVideoOf(slug: String): String? {
        val pageUrl = "${base()}/ar/shows/$slug"
        val r = withContext(Dispatchers.IO) {
            runCatching {
                Http.fetch(pageUrl, extraHeaders = arHeaders(), timeoutSec = 20)
            }.getOrNull()
        } ?: return null
        if (!r.isOk) return null
        val blob = flightBlob(r.body) ?: return null
        return Regex(""""property":"og:video","content":"([^"]+)"""")
            .find(blob)?.groupValues?.get(1)
    }

    /** ★★★ V1.0.83 — slug إنجليزي من فهرس /en (احتياط غياب findWorkPage) */
    private fun enSlugOf(item: CatalogItem, enNames: Map<String, String>): String? {
        val hex = hexOf(item)
        return enNames[hex]?.let { slugCandidates(it).firstOrNull() }
    }

    /** ★★★ V1.0.83 — تحليل showSeasonsEpisodesList: مواسم/حلقات حقيقية
     *  بنمط الرابط الصحيح /ar/watch/{show}/episode/{season}/{ep} */
    internal fun parseSeasonsEpisodes(json: String): List<EpisodeRef> {
        return runCatching {
            val root = JSONObject(json)
            val seasons = root.optJSONObject("result")?.optJSONArray("data")
                ?: return emptyList()
            val out = ArrayList<EpisodeRef>()
            // ★ قياس البنية 2026-11-23: showSlug = suid الموسم (مواسم مرايا
            //   كلها suid=maraya) وترتيب الحلقة في مفتاح order
            var showSlug: String? = null
            for (i in 0 until seasons.length()) {
                val seasonObj = seasons.optJSONObject(i) ?: continue
                seasonObj.optString("suid").takeIf { it.isNotBlank() }?.let { showSlug = it }
                val seasonSlug = seasonObj.optString("slug").takeIf { it.isNotBlank() } ?: continue
                val seasonTitle = seasonObj.optString("title").ifBlank { seasonSlug }
                val eps = seasonObj.optJSONArray("episodes") ?: continue
                for (k in 0 until eps.length()) {
                    val ep = eps.optJSONObject(k) ?: continue
                    val epSlug = ep.optString("slug").takeIf { it.isNotBlank() } ?: continue
                    var title = ep.optString("title").ifBlank { epSlug }
                    // ★★★ V1.0.97 — وسم الحلقات المقفلة في القائمة قبل فتحها
                    //   (قياس: علم requiresLogin في قائمة الحلقات طابق نتيجة
                    //   showPlayButton في 51/51 حلقة مقيسة)
                    if (ep.optBoolean("requiresLogin", false)) {
                        title = "🔒 $title"
                    }
                    val num = if (ep.optInt("order", 0) > 0) ep.optInt("order") else k + 1
                    out.add(
                        EpisodeRef(
                            number = num,
                            label = if (seasons.length() > 1) "$seasonTitle · $title" else title,
                            url = base() + "/ar/watch/" + pe(showSlug ?: continue) + "/episode/" + pe(seasonSlug) + "/" + pe(epSlug),
                            season = i + 1
                        )
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    /** فحص وجود صفحة الحلقة (og:title حقيقي — بسرعة، بلا جسم كامل) */
    private suspend fun probeEpisode(url: String): Boolean {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                Http.fetch(url, extraHeaders = arHeaders(), timeoutSec = 20)
            }.getOrNull()
        } ?: return false
        if (!r.isOk) return false
        val blob = flightBlob(r.body) ?: return false
        val t = Regex("\"property\":\"og:title\",\"content\":\"([^\"]+)\"")
            .find(blob)?.groupValues?.get(1)
        return !t.isNullOrBlank() && t != "العربي بلس"
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // ★ HLS المباشر: السلسلة كاملة تعمل بلا مرجع (قياس TS 206)
            if (source.kind == SourceKind.HLS) {
                return@withContext ResolvedLink(
                    url = source.url,
                    headers = emptyMap(),
                    mediaKind = MediaKind.HLS,
                    ttlSeconds = 3600L,
                    resolvedAtEpochMs = System.currentTimeMillis(),
                    canSeek = true
                )
            }
            // WEBVIEW — الموزّع الموحد V1.0.78 (alarabyPage): يفتح صفحة
            // العمل وينقر ▶ فيعترض بث kwikmotion m3u8 من حركة الشبكة
            EmbedResolver.resolve(source, source.note ?: base() + "/ar")
        }
}
