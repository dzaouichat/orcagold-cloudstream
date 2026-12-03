package com.orcagold.core.data.sites.carateen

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
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.extract.CarateenCrypto
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * وحدة كراتين (carateen.tv) — كرتون سبيستون + أرشيف النوستالجيا:
 *
 *  الموقع يضم كتالوغين منفصلين:
 *   ★ سبيستون الحديث (SP): 441 برنامجاً — /api/sp/tvshows
 *   ★ أرشيف النوستالجيا (TG): 336 برنامجاً كلاسيكياً كاملاً — /api/tvshows
 *     (عدنان ولينا، غرندايزر، ساندي بل، النمر المقنع، ليدي أوسكار، جزيرة الكنز…)
 *
 *  كل واجهات API مشفرة AES-256-CBC ({iv, encryptedData})
 *  والمفتاح مستخرج من حزمة الويب — قابل للتحديث من rules.json:
 *
 *   GET  /api/sp/tvshows                        → قائمة برامج سبيستون (441)
 *   GET  /api/sp/episodes?id={showId}           → حلقات سبيستون (id/number/cost)
 *   POST /api/sp/episode/link  {"episodeId":id} → رابط HLS لسبيستون
 *   GET  /api/tvshows                           → قائمة النوستالجيا (336)
 *   GET  /api/episodes?id={showId}              → حلقات النوستالجيا (id/title/order_id)
 *   GET  /api/episode?episodeId=&showId=        → رابط HLS للنوستالجيا
 *
 *  بوسترات النوستالجيا: {base}/assets/img/posters/{poster_cover}
 *  التشغيل يتطلب Referer: https://carateen.tv/
 *
 *  مصدر بيانات الوسائط النهائي (pegasus.5387692.xyz/api/hls/…)
 *  يخدم قائمة رئيسية 1080p/720p/480p/270p بدون توكن — فقط بالمرجع.
 */
object CarateenSite : SiteModule {

    override val id = "carateen"
    override val title = "48 · كراتين"
    override val tagline = "نوستالجيا وأنمي"
    override val accentColor = 0xFF7E57C2
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("all", "الكل"),
        BrowseTab("nostalgia", "نوستالجيا"),
        BrowseTab("spacetoon", "سبيستون"),
        BrowseTab("movies", "أفلام"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "carateen.tv" })

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** ★ v29 — سقف طبقة الاحتياط «أي كلمة»: نتائجها ضجيج غالباً فلا تُغرق الشاشة أبداً */
    private const val PARTIAL_CAP = 40

    // ---------- الكاش ----------

    /** ★ v46 — عمر كتالوجي الذاكرة: كانا بلا سقف فيبقيان «عمر التطبيق
     *  كله» (ملاحظة المستخدم الدقيقة — علب التلفاز تبقى حية أسابيع):
     *  البرامج الجديدة لم تكن تظهر أبداً دون إعادة تشغيل التطبيق.
     *  الآن يُعاد الجلب تلقائياً كل 6 ساعات — توازن بين نضارة الكتالوج
     *  (777 برنامجاً) وعدم إحراق الشبكة في كل فتح شاشة. */
    private const val CATALOG_TTL_MS = 6L * 3_600_000L

    /** كتالوج سبيستون (441) + نص البحث لكل برنامج */
    @Volatile
    private var spCache: List<CatalogItem>? = null
    @Volatile
    private var spCacheAt = 0L
    @Volatile
    private var spSearchText: Map<String, String> = emptyMap()

    /** كتالوج النوستالجيا (336) + نص البحث + الوصف لكل برنامج */
    @Volatile
    private var tgCache: List<CatalogItem>? = null
    @Volatile
    private var tgCacheAt = 0L
    @Volatile
    private var tgSearchText: Map<String, String> = emptyMap()
    @Volatile
    private var tgPlot: Map<String, String> = emptyMap()

    private fun ensureKey() {
        rules.apiKey?.takeIf { it.length >= 16 }?.let { CarateenCrypto.apiKey = it }
    }

    // ---------- تطبيع النص العربي للبحث ----------
    // يوحّد الهمزات والتاء المربوطة والألف المقصورة ويحذف التشكيل والتطويل،
    // حتى يجد البحث «غرندايزر» و«جريندايزر» و«جٌرنداير» بنفس السهولة.

    private fun norm(s: String): String = buildString {
        for (ch in s) {
            val c = when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ة' -> 'ه'
                'ى' -> 'ي'
                'ؤ' -> 'و'
                'ئ' -> 'ي'
                else -> ch
            }
            if (c in '\u064B'..'\u0652' || c == '\u0670' || c == '\u0640') continue
            append(c.lowercaseChar())
        }
    }

    // ---------- واجهة الموقع ----------

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList() // القوائم كاملة دفعة واحدة
        return when (tabId) {
            "nostalgia" -> tgShows()
            "spacetoon" -> spShows()
            "movies" -> spShows().filter { it.type == ItemType.MOVIE }
            else -> {
                // الكل: النوستالجيا أولاً (الكنز المخفي) ثم سبيستون —
                // لو فشل أحد الكتالوغين نُكمل بالآخر بدل الانهيار الكامل
                val (tg, sp) = coroutineScope {
                    val tgD = async { runCatching { tgShows() } }
                    val spD = async { runCatching { spShows() } }
                    (tgD.await().getOrNull() ?: emptyList()) to (spD.await().getOrNull() ?: emptyList())
                }
                if (tg.isEmpty() && sp.isEmpty())
                    throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")
                tg + sp
            }
        }
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()

        // نتائج الكتالوغين معاً — لا نهار إن فشل أحدهما
        val (tg, sp) = coroutineScope {
            val tgD = async { runCatching { tgShows() } }
            val spD = async { runCatching { spShows() } }
            (tgD.await().getOrNull() ?: emptyList()) to (spD.await().getOrNull() ?: emptyList())
        }
        if (tg.isEmpty() && sp.isEmpty())
            throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")

        val nq = norm(q)
        // ★ v29 — كلمات المطابقة ≥3 أحرف: كلمة بحرفين («ون») تظهر داخل
        //   مئات الأسماء («كونان»، «سبيستون»…) ولا تصلح أساس مطابقة إطلاقاً
        val tokens = nq.split(Regex("\\s+")).filter { it.length >= 3 }

        data class Hit(val item: CatalogItem, val score: Int)

        fun collect(score: (String) -> Int): List<Hit> {
            val hits = ArrayList<Hit>(tg.size + sp.size)
            tg.forEach { c -> tgSearchText[c.url]?.let { t -> score(t).takeIf { s -> s > 0 }?.let { hits.add(Hit(c, it)) } } }
            sp.forEach { c -> spSearchText[c.url]?.let { t -> score(t).takeIf { s -> s > 0 }?.let { hits.add(Hit(c, it)) } } }
            return hits
        }

        // ★★★ v29 — طبقات تنازلية صارمة بدل المزج الفضفاض (طلب:
        //   «صحح كل الأخطاء في اللوغ»): قياس فك الكتالوج الحي 2026-10-20
        //   أثبت أن استعلام «ون بيس» كان يطابق 575/777 عملاً بطبقة «أي
        //   كلمة» (كلمة «ون» وحدها داخل «كونان» وأغلب الأسماء!) بينما
        //   العبارة الكاملة تطابق العمل الحقيقي الواحد فقط. الآن:
        //   ① العبارة الكاملة (100) — إن وُجدت فهي الجواب
        //   ② كل الكلمات ≥3 أحرف (60) — لصياغات مختلفة للاسم نفسه
        //   ③ أي كلمة كاحتياط أخير بسقف 40 — للاستعلامات الطويلة
        //      بوصف زائد أو الخطأ الإملائي في كلمة
        val phrase = collect { text -> if (nq.length >= 3 && norm(text).contains(nq)) 100 else 0 }
        val hits = phrase.ifEmpty {
            collect { text ->
                if (tokens.isNotEmpty() && tokens.all { norm(text).contains(it) }) 60 else 0
            }
        }.ifEmpty {
            collect { text -> tokens.count { norm(text).contains(it) }.let { h -> if (h > 0) h * 10 else 0 } }
                .take(PARTIAL_CAP)
        }
        return hits.sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.item.title })
            .map { it.item }
    }

    /** ★ v51 — حلقة نوستالجيا خام كما تصل من الـAPI قبل اشتقاق الترقيم */
    private data class RawTgEpisode(
        val epId: String,
        val title: String,
        val order: Int,
        val season: Int?
    )

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // URL حلقة بصيغة {..}|{poster}|{label} → بطاقات السيرفر مباشرة
        if (item.url.contains("|")) {
            val parts = item.url.split("|", limit = 3)
            val head = parts.getOrNull(0).orEmpty()
            if (head.isBlank()) throw IllegalStateException("معرف حلقة غير صالح")
            val cover = parts.getOrNull(1)?.takeIf { it.startsWith("http") }
            val label = parts.getOrNull(2).orEmpty().ifBlank { "الحلقة" }

            // حلقة نوستالجيا: tg:{epId}:{showId}
            return if (head.startsWith("tg:")) {
                val ids = head.removePrefix("tg:").split(":", limit = 2)
                val epId = ids.getOrNull(0).orEmpty()
                val showId = ids.getOrNull(1).orEmpty()
                if (epId.isBlank() || showId.isBlank())
                    throw IllegalStateException("معرف حلقة غير صالح")
                DetailInfo(
                    item = item,
                    plot = label,
                    posterUrl = cover ?: item.posterUrl,
                    sources = listOf(
                        VideoSource(
                            id = "ctg:$epId",
                            label = "سيرفر 1",
                            quality = "1080p",
                            url = "tg:$epId:$showId",
                            kind = SourceKind.HLS,
                            ttlSeconds = null,
                            note = "قائمة رئيسية بكل الجودات"
                        )
                    ),
                    episodes = emptyList(),
                    isSeries = false
                )
            } else {
                // حلقة سبيستون: epId مجرداً
                DetailInfo(
                    item = item,
                    plot = label,
                    posterUrl = cover ?: item.posterUrl,
                    sources = listOf(
                        VideoSource(
                            id = "ct:${head}",
                            label = "سيرفر 1",
                            quality = "1080p",
                            url = head,
                            kind = SourceKind.HLS,
                            ttlSeconds = null,
                            note = "قائمة رئيسية بكل الجودات"
                        )
                    ),
                    episodes = emptyList(),
                    isSeries = false
                )
            }
        }

        // برنامج نوستالجيا → قائمة الحلقات
        if (item.url.startsWith("carateen://tg/")) {
            val showId = item.url.substringAfter("carateen://tg/", "").ifBlank {
                throw IllegalStateException("معرف برنامج غير صالح")
            }
            val epsData = apiGet("${base()}/api/episodes?id=$showId")
            val episodes = runCatching { epsData.jsonArray }.getOrNull()
                ?: throw IllegalStateException("تعذر جلب قائمة الحلقات — أعد المحاولة")

            // ★ v51 — قياس مباشر على API الحي كشف عدم اتساق order_id:
            //   «باكي هانما» (1129): order_id 1..39 والعناوين «1. الحلقة…»
            //   «غرندايزر» (21): order_id 0..75 والعناوين «1. …» + «شارة البداية»
            //   أي أن +1 الأصلية تصيب القوائم الصفرية وتخطئ الأحادية —
            //   الرقم الحقيقي دائماً في مقدمة عنوان الموقع نفسه.
            // الخطة: رقم العنوان أولاً، وإلا order+1؛ فإن تصادمت الأرقام
            // (شارة البداية=1 مع «1. كوجي»=1) رجعنا الكل لسلوك order+1
            // القديم المتسق — لا تكرار ولا فجوات زوراً في أي حالة.
            val raw = episodes.mapNotNull { el ->
                runCatching {
                    val o = el.jsonObject
                    val epId = o["id"]?.jsonPrimitive?.content ?: return@runCatching null
                    val title = o["title"]?.jsonPrimitive?.content.orEmpty()
                    val order = o["order_id"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                    // ★ v51 — حقل الموسم صار يفصح عنه الـAPI («season»):
                    // باكي: 1 للحلقات 1-37 و2 للحلقتين 38-39؛ 0 = بلا موسم
                    val seasonNo = o["season"]?.jsonPrimitive?.content?.toIntOrNull()
                        ?.takeIf { it >= 1 }
                    RawTgEpisode(epId, title, order, seasonNo)
                }.getOrNull()
            }
            val titleNum = { t: String ->
                Regex("""^\s*(\d+)\s*[\.\-\)]""").find(t)?.groupValues?.get(1)?.toIntOrNull()
            }
            val mixed = raw.map { titleNum(it.title) ?: (it.order + 1) }
            val nums = if (mixed.size == mixed.distinct().size) mixed
            else raw.map { it.order + 1 } // تصادم — النسق القديم المتسق
            val eps = raw.mapIndexed { i, e ->
                val meaningful = e.title.isNotBlank() &&
                        !e.title.equals("اضغط للمشاهدة", ignoreCase = true) &&
                        !e.title.equals("إضغط للمشاهدة", ignoreCase = true)
                val label = if (meaningful) e.title else "الحلقة ${nums[i]}"
                EpisodeRef(
                    number = nums[i],
                    season = e.season,
                    label = label,
                    url = "tg:${e.epId}:$showId|${item.posterUrl ?: ""}|$label"
                )
            }.sortedWith(compareBy({ it.season ?: 0 }, { it.number }, { it.label }))

            if (eps.isEmpty()) throw IllegalStateException("لا حلقات متاحة لهذا البرنامج حالياً")

            val plot = tgPlot["carateen://tg/$showId"]
                ?: (if (eps.size == 1) "فيلم كرتون كلاسيكي كامل." else "مسلسل كرتون كلاسيكي كامل — ${eps.size} حلقة متاحة.")

            return DetailInfo(
                item = item,
                plot = plot,
                posterUrl = item.posterUrl,
                episodes = eps,
                isSeries = eps.size > 1
            )
        }

        // برنامج سبيستون → قائمة الحلقات
        val showId = showIdOf(item)
        val epsData = apiGet("${base()}/api/sp/episodes?id=$showId")
        val episodes = runCatching { epsData.jsonArray }.getOrNull()
            ?: throw IllegalStateException("تعذر جلب قائمة الحلقات — أعد المحاولة")

        val eps = episodes.mapNotNull { el ->
            runCatching {
                val o = el.jsonObject
                val num = o["number"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@runCatching null
                val epId = o["id"]?.jsonPrimitive?.content ?: return@runCatching null
                val pref = o["pref"]?.jsonPrimitive?.content.orEmpty()
                val cost = o["cost"]?.jsonPrimitive?.content.orEmpty()
                val cover = o["cover_full_path"]?.jsonPrimitive?.content
                // رقم الحلقة دائماً ظاهر 100% + الوصف (اللغة) تبعاً
                val label = "الحلقة $num" +
                        (if (pref.isNotBlank()) " — $pref" else "") +
                        (if (cost.equals("Premium", true)) " ⭐" else "")
                EpisodeRef(
                    number = num,
                    label = label,
                    url = "$epId|${cover ?: ""}|الحلقة $num${if (pref.isNotBlank()) " — $pref" else ""}"
                )
            }.getOrNull()
        }.sortedBy { it.number }

        if (eps.isEmpty()) throw IllegalStateException("لا حلقات متاحة لهذا البرنامج حالياً")

        return DetailInfo(
            item = item,
            plot = item.note ?: "برنامج كرتون كامل — ${eps.size} حلقة متاحة.",
            posterUrl = item.posterUrl,
            episodes = eps,
            isSeries = true
        )
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        // حلقة نوستالجيا: GET /api/episode?episodeId=&showId=
        if (source.url.startsWith("tg:")) {
            val ids = source.url.removePrefix("tg:").split(":", limit = 2)
            val epId = ids.getOrNull(0).orEmpty()
            val showId = ids.getOrNull(1).orEmpty()
            if (epId.isBlank() || showId.isBlank())
                throw IllegalStateException("معرف حلقة غير صالح")
            ensureKey()
            val r = Http.fetch(
                "${base()}/api/episode?episodeId=$epId&showId=$showId",
                referer = base() + "/"
            )
            val body = if (!r.isOk || Http.isChallenge(r.body)) {
                runCatching {
                    WebViewFetch.fetch(AppContext.instance, "${base()}/api/episode?episodeId=$epId&showId=$showId", rawText = true)
                }.getOrNull() ?: throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")
            } else r.body
            val decrypted = CarateenCrypto.decryptResponse(body)
            val obj = runCatching { json.parseToJsonElement(decrypted).jsonObject }
                .getOrNull() ?: throw IllegalStateException("فشل فك استجابة رابط الحلقة")
            val link = obj["streamUrl"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("هذه الحلقة غير متاحة حالياً")

            return ResolvedLink(
                url = link,
                headers = mapOf(
                    "User-Agent" to Http.userAgent,
                    "Referer" to base() + "/"
                ),
                mediaKind = MediaKind.HLS,
                ttlSeconds = null,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
        }

        // حلقة سبيستون: POST /api/sp/episode/link
        val epId = source.url
        val r = Http.post(
            url = "${base()}/api/sp/episode/link",
            body = """{"episodeId":"$epId"}""",
            referer = base() + "/",
            origin = base()
        )
        val decrypted = CarateenCrypto.decryptResponse(r.body)
        val obj = runCatching { json.parseToJsonElement(decrypted).jsonObject }
            .getOrNull() ?: throw IllegalStateException("فشل فك استجابة رابط الحلقة")

        val ok = obj["success"]?.jsonPrimitive?.content?.toBoolean() ?: false
        if (!ok) {
            val msg = obj["message"]?.jsonPrimitive?.content ?: "رفض الخادم"
            throw IllegalStateException("فشل جلب الرابط: $msg")
        }
        val link = obj["link"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("تعذر الحصول على رابط الحلقة")

        return ResolvedLink(
            url = link,
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to base() + "/"
            ),
            mediaKind = MediaKind.HLS,
            ttlSeconds = null, // روابط HLS الخادمية بلا توكن منتهٍ — دائمة عملياً
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    // ---------- طبقة API المشفرة ----------

    /** GET + فك AES — مع سقوط تلقائي إلى WebView عند تحدي Cloudflare */
    private suspend fun apiGet(url: String): JsonElement {
        ensureKey()
        val r = Http.fetch(url, referer = base() + "/")
        val body = if (!r.isOk || Http.isChallenge(r.body)) {
            // تحدي حماية — محرك المتصفح الخفي يحله ويجلب الجسد الصحيح.
            // rawText: واجهة JSON تُعرض داخل <pre> في المتصفح — نلتقط
            // النص الخادم كما هو لا outerHTML الذي يفسد التحليل (v2.2.3)
            val html = runCatching {
                WebViewFetch.fetch(AppContext.instance, url, rawText = true)
            }.getOrNull()
                ?: throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")
            html
        } else r.body
        val decrypted = CarateenCrypto.decryptResponse(body)
        return json.parseToJsonElement(decrypted)
    }

    // ---------- كتالوج سبيستون (SP) ----------

    private suspend fun spShows(): List<CatalogItem> {
        spCache?.takeIf { System.currentTimeMillis() - spCacheAt < CATALOG_TTL_MS }?.let { return it }
        val data = apiGet("${base()}/api/sp/tvshows")
        val arr = runCatching { data.jsonArray }.getOrNull() ?: emptyList()
        val items = ArrayList<CatalogItem>(arr.size)
        val texts = HashMap<String, String>(arr.size)
        for (el in arr) {
            runCatching {
                val o = el.jsonObject
                val sid = o["id"]?.jsonPrimitive?.content ?: return@runCatching
                val name = o["name"]?.jsonPrimitive?.content ?: return@runCatching
                val cover = o["cover_full_path"]?.jsonPrimitive?.content
                val pref = o["pref"]?.jsonPrimitive?.content.orEmpty()
                val planet = o["planet_name"]?.jsonPrimitive?.content.orEmpty()
                val tags = o["tags"]?.jsonPrimitive?.content.orEmpty()
                val isMovie = o["is_movie"]?.jsonPrimitive?.content == "1"
                val epCount = o["ep_count"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                val url = "carateen://show/$sid"
                items.add(
                    CatalogItem(
                        siteId = id,
                        title = name,
                        url = url,
                        posterUrl = cover?.takeIf { it.startsWith("http") },
                        type = if (isMovie) ItemType.MOVIE else ItemType.SERIES,
                        note = buildString {
                            if (planet.isNotBlank()) append("$planet — ")
                            append(if (epCount > 0) "$epCount حلقة" else "فيلم")
                            if (pref.isNotBlank()) append("\n$pref")
                        }
                    )
                )
                // نص البحث: الاسم + الفئة + الوسوم + الوصف
                texts[url] = "$name $planet $tags $pref"
            }
        }
        spCache = items
        spCacheAt = System.currentTimeMillis()
        spSearchText = texts
        return items
    }

    // ---------- كتالوج النوستالجيا (TG) ----------

    private suspend fun tgShows(): List<CatalogItem> {
        tgCache?.takeIf { System.currentTimeMillis() - tgCacheAt < CATALOG_TTL_MS }?.let { return it }
        val data = apiGet("${base()}/api/tvshows")
        val arr = runCatching { data.jsonArray }.getOrNull() ?: emptyList()
        val items = ArrayList<CatalogItem>(arr.size)
        val texts = HashMap<String, String>(arr.size)
        val plots = HashMap<String, String>(arr.size)
        for (el in arr) {
            runCatching {
                val o = el.jsonObject
                val sid = o["id"]?.jsonPrimitive?.content ?: return@runCatching
                val name = o["title"]?.jsonPrimitive?.content ?: return@runCatching
                val poster = o["poster_cover"]?.jsonPrimitive?.content.orEmpty()
                val desc = o["description"]?.jsonPrimitive?.content.orEmpty()
                val year = o["release_year"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                val epsReal = o["episodes_count_real"]?.jsonPrimitive?.content?.toIntOrNull()
                    ?: o["episodes_count"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                val quality = o["quality"]?.jsonPrimitive?.content.orEmpty()
                val category = o["category"]?.jsonPrimitive?.content.orEmpty()
                val url = "carateen://tg/$sid"
                val isMovie = epsReal <= 1
                items.add(
                    CatalogItem(
                        siteId = id,
                        title = name,
                        url = url,
                        posterUrl = poster.takeIf { it.isNotBlank() }?.let { "${base()}/assets/img/posters/$it" },
                        type = if (isMovie) ItemType.MOVIE else ItemType.SERIES,
                        note = buildString {
                            if (year > 0) append("${year}س — ")
                            append(if (isMovie) "فيلم" else "$epsReal حلقة")
                            if (quality.isNotBlank()) append(" — $quality")
                        }
                    )
                )
                // نص البحث: العنوان + الوصف + الفئة (الوصف يذكر الأسماء الشهيرة!)
                texts[url] = "$name $category $desc"
                if (desc.isNotBlank()) plots[url] = desc
            }
        }
        tgCache = items
        tgCacheAt = System.currentTimeMillis()
        tgSearchText = texts
        tgPlot = plots
        return items
    }

    private fun showIdOf(item: CatalogItem): String =
        item.url.substringAfter("carateen://show/", "").ifBlank {
            throw IllegalStateException("معرف برنامج غير صالح")
        }
}
