package com.orcagold.core.data.sites.akwam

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
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Collections

/**
 * وحدة أكوام — CDN خاص (downet.net) بروابط MP4 مباشرة بلا أي تشفير.
 *
 * المسار المكتشف:
 *   /movies?section=N أو /series        (قوائم بعناصر h3.entry-title)
 *   /search?q=...                        (نفس بنية القوائم)
 *   /series/{id}/{slug}  -> شبكة حلقات /episode/{id}/.../الحلقة-N
 *   /episode/{id}/...    -> زر مشاهدة -> /watch/{fileId}/{movieId}/...
 *   صفحة المشاهدة        -> <source> لكل جودة (s202d1=720p / s203d1=480p)
 *                           + JSON-LD contentUrl احتياطياً
 *
 * ★ v1.0.1 — اكتشفنا أن الموقع يؤخر صفحات /watch/ عمداً (~60 ث) فمدّدنا
 * المهلة ووازينا الجلب.
 *
 * ★ v1.0.3 — الحل النهائي للبطء (قياس معمق 25 دولة/مرآة/جلسة/كوكيز):
 *   • التأخير ستون ثانية بالضبط على كل صفحة مشاهدة/تحميل، بغض النظر
 *     عن الكوكيز أو الجلسات أو إعادة الطلب أو معاملات الرابط، وعلى
 *     كل المرايا الحية (akwam.net لديها نفس التأخير حرفياً) — تأخير
 *     أصلي غير قابل للاختصار بأي حيلة شبكية.
 *   • لكن صفحة العمل نفسها فورية (<ثانية) — لذا صار التفاصيل مرحلياً:
 *       1) صفحة العمل تُجلب فوراً: بوستر/قصة/حلقات خلال ثانية
 *       2) السيرفرات تُجلب بالخلفية عبر sourcesLoader مع بث تدريجي —
 *          كل جودة تظهر في الشاشة لحظة وصولها، وموجة إعادة واحدة
 *          لأي رابط فشل فشلاً سريعاً (خطأ شبكة عابر/تحدي حماية)
 *       3) كاش دائم على القرص: رابط الملف يحمل تاريخ انتهائه في
 *          مساره (/download/{epoch}/ حيث epoch = وقت التوليد + 24 ساعة
 *          — أُكد قياساً بالحساب والاختبار) فمدة صلاحية كل مدخل
 *          تُشتق من الرابط نفسه — إعادة فتح أي عمل خلال يوم كامل
 *          فورية بلا أي طلب شبكة، حتى بعد إعادة تشغيل التطبيق
 *   • كذلك أُصلح خلل المعرفات: كان كل صفحة مشاهدة ترقم مصادرها من
 *     akwam-0 فتتكرر المعرفات بين الجودات ويهوى العرض — الآن تُرقم
 *     المجموعة النهائية كاملة بعد الدمج دائماً.
 */
object AkwamSite : SiteModule {

    override val id = "akwam"
    override val title = "3 · أكوام"
    override val tagline = "أفلام ومسلسلات وأنمي"
    override val accentColor = 0xFF2E86FF

    override val browseTabs = listOf(
        BrowseTab("foreign", "أفلام أجنبية"),
        BrowseTab("arabic", "أفلام عربية"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("anime", "أنمي"),
    )

    private val tabPaths = mapOf(
        "foreign" to "/movies?section=30",
        "arabic" to "/movies?section=29",
        "series" to "/series",
        "anime" to "/movies?section=30&category=30",
    )

    /**
     * مهلة قراءة صفحات المشاهدة — التأخير المرصود ثابت 60-61.5 ثانية
     * (المهلة سقف أقصى لا انتظار؛ الصفحة تصل فور انتهاء تأخير الأصل).
     */
    private const val WATCH_TIMEOUT_S = 165

    /** فشل أسرع من هذا الحد = خطأ عابر يستحق موجة إعادة؛ الأبطأ = مهلة قراءة لا فائدة من إعادتها */
    private const val FAST_FAIL_MS = 120_000L

    /** هامش أمان قبل انتهاء صلاحية رابط مخزّن */
    private const val EXPIRY_MARGIN_MS = 5 * 60_000L

    private val SLOW_NOTE =
        "موقع أكوام يؤخر صفحات المشاهدة عمداً (نحو دقيقة لكل جودة) " +
            "وقد يحجب روابط بعض الأعمال من المصدر — أعد المحاولة بعد قليل أو جرّب سيرفراً آخر"

    /** ★ v1.0.3 — كاش دائم على القرص (صلاحية مشتقة من الرابط نفسه) */
    private val diskCache = WatchDiskCache()

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "akwam.ss" })

    private fun typeOf(url: String) = when {
        url.contains("/series/") -> ItemType.SERIES
        url.contains("/episode/") -> ItemType.EPISODE
        else -> ItemType.MOVIE
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        val path = tabPaths[tabId] ?: return emptyList()
        val url = base() + paged(path, page)
        val r = Http.fetchWithRetry(url, base() + "/")
        return parseList(r.body, url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        val path = rules.searchPath ?: "/search?q={q}"
        val url = base() + paged(
            path.replace("{q}", URLEncoder.encode(query, "UTF-8")),
            page
        )
        val r = Http.fetchWithRetry(url, base() + "/")
        return parseList(r.body, url)
    }

    /**
     * ★ v1.0.3 — التفاصيل المرحلية: صفحة العمل تُجلب فوراً وتُعرض كاملة
     * (بوستر/قصة/حلقات) بلا أي انتظار للسيرفرات. الجودات المتوفرة في
     * الكاش الدائم تُعرض في نفس اللحظة، والبقية تصل تدريجياً بالخلفية
     * عبر sourcesLoader — كل جودة لحظة جاهزيتها.
     */
    override suspend fun detail(item: CatalogItem): DetailInfo {
        val r = Http.fetchWithRetry(item.url, base() + "/")
        val doc = Jsoup.parse(r.body, item.url)
        val plot = plotOf(doc)
        val poster = posterOf(doc) ?: item.posterUrl
        // حلقات المسلسل فقط — روابط /episode/ داخل صفحات الحلقات مجرد
        // تنقل (السابق/التالي) وليست قائمة حقيقية
        val episodes = if (item.type == ItemType.SERIES) extractEpisodes(doc) else emptyList()

        // 1) صفحة مشاهدة فيها مصادر مباشرة (نادر بعد تحديث الموقع)
        extractSources(doc).takeIf { it.isNotEmpty() }?.let { direct ->
            return DetailInfo(
                item = item,
                plot = plot,
                posterUrl = poster,
                sources = direct,
                episodes = episodes,
                isSeries = episodes.isNotEmpty()
            )
        }

        // 2) صفحة فيلم/حلقة -> أزرار المشاهدة (زر لكل جودة)
        val watchUrls = doc.select("a[href*=\"/watch/\"]")
            .mapNotNull { it.absUrl("href").takeIf(String::isNotBlank) }
            .map { it.substringBefore("#") }
            .distinct()
        if (watchUrls.isNotEmpty()) {
            val perUrl: Map<String, List<VideoSource>?> =
                watchUrls.associateWith { diskCache.get(it) }
            val cached = perUrl.values.filterNotNull().flatten().distinctBy { it.url }
            val missing = perUrl.filterValues { it == null }.keys.toList()

            // كل الجودات بالكاش الدائم — استجابة فورية بالكامل بلا شبكة
            if (missing.isEmpty()) {
                return DetailInfo(
                    item = item,
                    plot = plot,
                    posterUrl = poster,
                    sources = cached.reindexed(),
                    episodes = episodes,
                    isSeries = episodes.isNotEmpty()
                )
            }
            // بعض الجودات مخزنة والبقية تُجلب خلفياً (أو لا شيء مخزناً)
            return DetailInfo(
                item = item,
                plot = plot,
                posterUrl = poster,
                sources = cached.reindexed(),
                episodes = episodes,
                isSeries = episodes.isNotEmpty(),
                sourcesNote = if (cached.isEmpty()) SLOW_NOTE else null,
                sourcesLoader = { emit ->
                    fetchWatchSources(missing, item.url, cached, emit)
                }
            )
        }

        // 3) صفحة مسلسل -> قائمة حلقات فقط
        if (episodes.isNotEmpty()) {
            return DetailInfo(
                item = item,
                plot = plot,
                posterUrl = poster,
                episodes = episodes,
                isSeries = true
            )
        }
        throw IllegalStateException("لم يُعثر على سيرفرات أو حلقات — جرّب عنواناً آخر")
    }

    /**
     * ★ v1.0.3 — جلب خلفي تدريجي لصفحات المشاهدة:
     *   • موجة أولى: كل الروابط الناقصة دفعة واحدة بالتوازي (ستون ثانية
     *     مهما كان عدد الجودات — لا ستين لكل جودة)
     *   • كل صفحة تصل → تُخزّن فوراً في الكاش الدائم وتُبث للشاشة لحظياً
     *   • موجة إعادة واحدة للروابط التي فشلت فشلاً سريعاً فقط (خطأ شبكة
     *     عابر أو تحدي حماية) — المهلات الطويلة لا تُعاد (لا جدوى)
     */
    private suspend fun fetchWatchSources(
        missingUrls: List<String>,
        referer: String,
        cached: List<VideoSource>,
        emit: (List<VideoSource>) -> Unit
    ): List<VideoSource> {
        val collected: MutableList<VideoSource> =
            Collections.synchronizedList(ArrayList(cached))

        fun publish() {
            // البث أيضاً متزامن — لا ضياع تحديث عند وصول جودتين بلحظة واحدة
            synchronized(collected) {
                emit(collected.toList().distinctBy { it.url }.reindexed())
            }
        }

        val failedFast = wave(missingUrls, referer, collected) { publish() }
        if (failedFast.isNotEmpty()) {
            wave(failedFast, referer, collected) { publish() }
        }
        return collected.toList().distinctBy { it.url }.reindexed()
    }

    /** موجة جلب متوازية — تعيد روابط الفشل السريع فقط (مرشحات الإعادة) */
    private suspend fun wave(
        urls: List<String>,
        referer: String,
        collected: MutableList<VideoSource>,
        onArrived: () -> Unit
    ): List<String> = coroutineScope {
        if (urls.isEmpty()) return@coroutineScope emptyList()
        urls.map { wu ->
            async(Dispatchers.IO) {
                val t0 = System.currentTimeMillis()
                val page = runCatching {
                    Http.fetchWithRetry(wu, referer, retries = 0, timeoutSec = WATCH_TIMEOUT_S)
                }.getOrNull()
                val elapsed = System.currentTimeMillis() - t0
                val srcs = if (page != null && page.isOk && !Http.isChallenge(page.body))
                    extractSources(Jsoup.parse(page.body, wu))
                else emptyList()
                if (srcs.isNotEmpty()) {
                    diskCache.put(wu, srcs)
                    collected.addAll(srcs)
                    onArrived()
                    null
                } else if (elapsed < FAST_FAIL_MS) {
                    wu // فشل سريع — يستحق محاولة ثانية
                } else {
                    null // مهلة قراءة طويلة — الإعادة مضيعة وقت
                }
            }
        }.awaitAll().filterNotNull()
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink = ResolvedLink(
        url = source.url,
        headers = mapOf("Referer" to (rules.referer ?: base() + "/")),
        mediaKind = MediaKind.MP4,
        ttlSeconds = null, // روابط CDN أكوام صالحة 24 ساعة من التوليد
        resolvedAtEpochMs = System.currentTimeMillis(),
        canSeek = true
    )

    // ---------- أدوات التحليل ----------

    /**
     * ★ v1.0.3 — ترقيم المعرفات بعد الدمج دائماً: كل صفحة مشاهدة ترقم
     * مصادرها من الصفر فيتكرر akwam-0 بين جودتين حيتين — تكرار المعرف
     * كان يهوي شبكة العرض (مفاتيح LazyGrid مكررة). الدمج+الترقيم هنا
     * يضمان فرادة المعرف أياً كان مصدر القائمة (كاش/جلب/خليط).
     */
    private fun List<VideoSource>.reindexed(): List<VideoSource> =
        mapIndexed { i, v -> if (v.id == "akwam-$i") v else v.copy(id = "akwam-$i") }

    private fun paged(path: String, page: Int): String =
        if (page <= 1) path
        else if (path.contains('?')) "$path&page=$page" else "$path?page=$page"

    private fun parseList(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()

        // النمط الأساسي: h3.entry-title > a
        for (a in doc.select("h3.entry-title a[href]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (href.isBlank() || !href.startsWith("http")) continue
            val title = a.text().trim()
            if (title.isBlank()) continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = posterNear(a),
                type = typeOf(href)
            )
        }
        // نمط احتياطي: a.box
        for (a in doc.select("a.box[href]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (href.isBlank() || out.containsKey(href)) continue
            val h3 = a.selectFirst("h3")?.text()?.trim().orEmpty()
            val title = h3.ifBlank { a.attr("title").trim() }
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

    /** يتسلق شجرة العناصر حتى 6 مستويات بحثاً عن صورة البوستر الحقيقية */
    private fun posterNear(el: Element): String? {
        var node: Element? = el.parent()
        var depth = 0
        while (node != null && depth < 6) {
            val img = node.selectFirst("img")
            if (img != null) {
                // فضّل data-src (التحميل الكسول يحمل placeholder في src)
                val src = img.attr("abs:data-src").ifBlank { img.attr("abs:src") }
                if (src.isNotBlank() && !src.contains("placeholder") &&
                    !src.contains("blank") && !src.contains("default.jpg") &&
                    !src.contains("cover.jpg")
                ) return src
            }
            node = node.parent()
            depth++
        }
        return null
    }

    private fun extractSources(doc: Document): List<VideoSource> {
        // url -> سمة size (الجودة كما يعلنها الموقع نفسه)
        val urls = LinkedHashMap<String, String?>()
        for (s in doc.select("source[src]")) {
            // ★ v1.0.1 — الفحص على السمة الخام إلزامي: الموقع يضع وسماً
            // فارغاً (src="" size="720") للجودات المحجوبة، و absUrl
            // للمصدر الفارغ يعيد رابط الصفحة نفسها (وليس فراغاً!)
            val raw = s.attr("src").trim()
            if (raw.isEmpty()) continue
            val src = s.absUrl("src").ifBlank { raw }
            if (!src.startsWith("http")) continue
            if (!(src.contains(".mp4") || src.contains(".mkv") || src.contains("downet.net"))) continue
            urls[src] = s.attr("size").trim().ifBlank { null }
        }
        // احتياطي: JSON-LD VideoObject.contentUrl
        if (urls.isEmpty()) {
            for (script in doc.select("script[type=application/ld+json]")) {
                Regex("\"contentUrl\"\\s*:\\s*\"([^\"]+)\"").find(script.data())?.let { m ->
                    val u = m.groupValues[1].replace("\\/", "/")
                    if (u.startsWith("http")) urls[u] = null
                }
            }
        }
        return urls.entries.mapIndexed { i, (u, sizeAttr) ->
            VideoSource(
                id = "akwam-$i",
                label = "سيرفر ${i + 1}",
                quality = sizeAttr?.let { if (it.endsWith("p")) it else "${it}p" }
                    ?: qualityOf(u),
                url = u,
                kind = SourceKind.DIRECT
            )
        }
    }

    private fun qualityOf(url: String): String? {
        val host = runCatching { URI(url).host }.getOrNull() ?: return null
        val sub = host.substringBefore('.')
        rules.qualityBySubdomain[sub]?.let { return it }
        Regex("(2160p|1080p|720p|480p|360p)").find(url)?.let { return it.groupValues[1] }
        return null
    }

    private fun extractEpisodes(doc: Document): List<EpisodeRef> {
        val seen = LinkedHashMap<String, EpisodeRef>()
        // ★ v54 — رقم الموسم من مسار صفحة المسلسل نفسها (بطاقة الموسم
        //   التي فُتحت): slug نمطه «…-الموسم-السادس» أو «الموسم-6» —
        //   فيُرفق مع كل حلقة فتعرض «S06 E01» بدل «E01» وحيدة
        val pageSeason = seasonFromSlug(doc.location().ifBlank { "" })
        for (a in doc.select("a[href*=\"/episode/\"]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (href.isBlank() || seen.containsKey(href)) continue
            val num = Regex("الحلقة[-_ ]*(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("(\\d+)").find(a.text().trim())?.groupValues?.get(1)?.toIntOrNull()
                ?: (seen.size + 1)
            // ★ v54 — تسمية نظيفة «الحلقة N» حصراً: نص المرساة الخام كان
            //   يحمل العنوان الكامل «حلقة 6 : مسلسل Slow Horses الموسم
            //   السادس 6» فيحتوي كلمة «الموسم» — فكانت شاشة التفاصيل
            //   تصنف الحلقات مواسمَ (isSeasonRef) وتعرضها بطاقات
            //   مواسم ضخمة، والضغط عليها يفتح صفحة الحلقة كمسلسل
            //   فتظهر «روابط التنقل» السابق/التالي كأنها حلقات عشوائية
            //   (طلب المستخدم: slow horses) — التسمية النظيفة + season
            //   الصريح يحلّان المشكلة من جذرها لكل أعمال أكوام
            val sn = pageSeason ?: seasonFromSlug(href)
            seen[href] = EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = href,
                season = sn
            )
        }
        // ★ v51 — الموقع يعرض الأحدث أولاً (22→1)؛ نرتب تصاعدياً ليعرض
        // المشاهد الحلقة 1 أول القائمة ويصل «التالي» للرقم الأعلى مباشرة
        // (فرز مستقر: أرقام متساوية تحافظ على نسق الموقع الداخلي)
        return seen.values.sortedBy { it.number }
    }

    /** ★ v54 — رقم الموسم من سلافة رابط أكوام «…-الموسم-السادس/الاول/2»
     *  (بأي ترميز) — الترتيب العربي ثم الرقمي، وإلا null */
    private fun seasonFromSlug(url: String): Int? {
        val dec = runCatching { java.net.URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        val m = Regex("""الموسم[-_(\s]*(\d{1,2})""").find(dec)
            ?: return com.orcagold.core.data.TitleCleaner.seasonOf(
                dec.trimEnd('/').substringAfterLast('/').replace('-', ' '), null
            )
        return m.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
    }

    private fun plotOf(doc: Document): String? =
        doc.selectFirst("meta[name=description]")?.attr("content")?.takeIf { it.isNotBlank() }

    private fun posterOf(doc: Document): String? =
        doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("[poster]")?.attr("abs:poster")?.takeIf { it.isNotBlank() }

    /**
     * ★ v1.0.3 — كاش سيرفرات المشاهدة الدائم (قرص + ذاكرة):
     *
     * رابط ملف أكوام يحمل تاريخ انتهائه في مساره:
     *   https://sXXXd1.downet.net/download/{epoch}/{token}/{file}
     * حيث epoch = وقت توليد الرابط + 86400 (24 ساعة) — أُكد قياساً:
     * رابط مولد أمس عاد 206 بعد يوم، والحساب الرقمي للطابعين (مساراً
     * وتوكن) يطابق التوليد+24س بدقة الثانية. لذا تُشتق صلاحية كل مدخل
     * من روابطه نفسها لا من تقدير زمني أعمى — مدخل صالح حتى أقرب
     * انتهاء بين روابطه (بهامش 5 دقائق)، وإلا 20 ساعة احتياطاً لروابط
     * بلا طابع.
     *
     * خريطة LRU في الذاكرة (120 مدخلاً) + إسقاط JSON فوري بعد كل كتابة
     * في ملف خاص بمجلد الملفات — بقاء الكاش عبر إعادة تشغيل التطبيق.
     */
    private class WatchDiskCache(private val maxEntries: Int = 120) {

        @Serializable
        private data class Src(val url: String, val quality: String?)

        @Serializable
        private data class Entry(
            val watchUrl: String,
            val expiryMs: Long,
            val sources: List<Src>
        )

        private val map = LinkedHashMap<String, Entry>(32, 0.75f, true)
        private val json = Json { ignoreUnknownKeys = true }

        private val file: File? by lazy {
            runCatching {
                File(AppContext.instance.filesDir, "akwam_watch_cache.json")
            }.getOrNull()
        }

        init {
            loadFromDisk()
        }

        @Synchronized
        private fun loadFromDisk() {
            val f = file ?: return
            runCatching {
                if (!f.exists()) return
                val entries = json.decodeFromString<List<Entry>>(f.readText())
                val now = System.currentTimeMillis()
                map.clear()
                entries.forEach { e ->
                    if (now < e.expiryMs - EXPIRY_MARGIN_MS) map[e.watchUrl] = e
                }
            }.onFailure {
                // ملف تالف — نمسحه ونبدأ من جديد (الكاش تحسين لا مصدر حقيقة)
                runCatching { f.delete() }
            }
        }

        @Synchronized
        fun get(watchUrl: String): List<VideoSource>? {
            val e = map[watchUrl] ?: return null
            if (System.currentTimeMillis() > e.expiryMs - EXPIRY_MARGIN_MS) {
                map.remove(watchUrl)
                persist()
                return null
            }
            return e.sources.mapIndexed { i, s ->
                VideoSource(
                    id = "akwam-$i",
                    label = "سيرفر ${i + 1}",
                    quality = s.quality,
                    url = s.url,
                    kind = SourceKind.DIRECT
                )
            }
        }

        @Synchronized
        fun put(watchUrl: String, sources: List<VideoSource>) {
            if (sources.isEmpty()) return
            val expiry = sources.mapNotNull { expiryOfUrl(it.url) }.minOrNull()
                ?: (System.currentTimeMillis() + 20L * 3_600_000L)
            map[watchUrl] = Entry(
                watchUrl = watchUrl,
                expiryMs = expiry,
                sources = sources.map { Src(it.url, it.quality) }
            )
            while (map.size > maxEntries) {
                map.remove(map.keys.firstOrNull() ?: break)
            }
            persist()
        }

        /** طابع الانتهاء من مسار الرابط: /download/{epoch}/ حيث epoch = التوليد+24 ساعة */
        private fun expiryOfUrl(url: String): Long? =
            Regex("/download/(\\d{9,})/").find(url)
                ?.groupValues?.get(1)?.toLongOrNull()?.times(1000L)

        @Synchronized
        private fun persist() {
            val f = file ?: return
            runCatching { f.writeText(json.encodeToString(map.values.toList())) }
        }
    }
}
