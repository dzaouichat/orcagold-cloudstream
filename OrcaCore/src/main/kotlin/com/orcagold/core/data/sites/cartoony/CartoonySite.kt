package com.orcagold.core.data.sites.cartoony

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
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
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
 * ★★★ المصدر 39: كرتوني — https://cartoony.net حصراً
 *   (طلب المستخدم الحرفي 2026-11-11: «ضف هذه المصادر كما هي
 *   https://cartoony.net … ولا تغير المواقع لمواقع أخرى ولا تخلط
 *   سيرفراته مع موقع اخر») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://cartoony.net وحدها: الرابط الذي أعطاه
 *     المستخدم بذاته (قياس مباشر 2026-11-11: يرد 200 سليماً).
 *   · لا بديل ولا شبيه: لا يُطلب أي مضيف في الجلب والتحليل غير
 *     cartoony.net نفسه (توكن النطاقات الأخرى في حزمة الويب — مثل
 *     carateen.tv — لا يُطلب أبداً: قيمتها محلية تخزينية فقط).
 *   · السيرفرات معزولة عزلاً صارماً: كل حلقة لها سيرفر واحد من
 *     بوابة الموقع نفسها (API التشغيل في cartoony.net يرد رابط HLS
 *     من مزوّد الموقع الصريح pegasus.5387692.xyz — لا سيرفر من
 *     أي موقع آخر ولا إطار دخيل).
 *
 * القياس الحي الكامل (قياس 2026-11-11): الموقع تطبيق ويب (Vue/Vite
 * PWA بعنوان «موقع كرتوني الرسمي - مشاهدة مسلسلات وأفلام الكرتون
 * بجودة عالية») بمنصة نفس كود كراتين (carateen.tv) نفسها تماماً —
 * كل واجهات API مشفرة AES-256-CBC بالبنية {iv, encryptedData}
 * ونفس المفتاح المقيس من حزمة الويب المبهمة
 * ("7annaba3l_loves_crypto_safe_key!" — قابل للتحديث من rules.json):
 *
 *   GET  /api/sp/tvshows                        → قائمة برامج سبيستون (443)
 *   GET  /api/sp/episodes?id={showId}           → حلقات سبيستون (number/pref/cost/season)
 *   POST /api/sp/episode/link  {"episodeId":id}  → رابط HLS لسبيستون
 *   GET  /api/tvshows                           → أرشيف النوستالجيا (336)
 *   GET  /api/episodes?id={showId}              → حلقات النوستالجيا (title/order_id/season)
 *   GET  /api/episode?episodeId=&showId=         → رابط HLS للنوستالجيا
 *
 * بوسترات سبيستون من مزوّد الموقع cdn.spacetoongo.com، وبوسترات
 * النوستالجيا من {base}/assets/img/posters/{poster_cover} — والتشغيل
 * يتطلب Referer: https://cartoony.net/ (قياس: قائمة رئيسية
 * 1080p/480p/270p بلا توكن — فقط بالمرجع).
 */
object CartoonySite : SiteModule {

    override val id = "cartoony"
    override val title = "49 · كرتوني"
    override val tagline = "كرتوني — سبيستون ونوستالجيا"
    override val accentColor = 0xFF009688
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("all", "الكل"),
        BrowseTab("spacetoon", "سبيستون"),
        BrowseTab("nostalgia", "نوستالجيا"),
        BrowseTab("movies", "أفلام"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "cartoony.net" })

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** ★ سقف طبقة الاحتياط «أي كلمة» (مطابق سلوك المصدر 5) */
    private const val PARTIAL_CAP = 40

    // ---------- الكاش ----------

    /** عمر كتالوجي الذاكرة: يُعاد الجلب تلقائياً كل 6 ساعات */
    private const val CATALOG_TTL_MS = 6L * 3_600_000L

    /** كتالوج سبيستون (443) + نص البحث لكل برنامج */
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

    /** ★ مفتاح فكّ API كرتوني المستقل (نفس المنصة والمفتاح المقيس
     *   من حزمة الويب — يُدار من rules.json خاصته بلا مساس بكراتين) */
    private fun cryptoKey(): String =
        rules.apiKey?.takeIf { it.length >= 16 } ?: "7annaba3l_loves_crypto_safe_key!"

    // ---------- تطبيع النص العربي للبحث ----------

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
            "spacetoon" -> spShows()
            "nostalgia" -> tgShows()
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

        // نتائج الكتالوغين معاً — لا انهيار إن فشل أحدهما
        val (tg, sp) = coroutineScope {
            val tgD = async { runCatching { tgShows() } }
            val spD = async { runCatching { spShows() } }
            (tgD.await().getOrNull() ?: emptyList()) to (spD.await().getOrNull() ?: emptyList())
        }
        if (tg.isEmpty() && sp.isEmpty())
            throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")

        val nq = norm(q)
        val tokens = nq.split(Regex("\\s+")).filter { it.length >= 3 }

        data class Hit(val item: CatalogItem, val score: Int)

        fun collect(score: (String) -> Int): List<Hit> {
            val hits = ArrayList<Hit>(tg.size + sp.size)
            tg.forEach { c -> tgSearchText[c.url]?.let { t -> score(t).takeIf { s -> s > 0 }?.let { hits.add(Hit(c, it)) } } }
            sp.forEach { c -> spSearchText[c.url]?.let { t -> score(t).takeIf { s -> s > 0 }?.let { hits.add(Hit(c, it)) } } }
            return hits
        }

        // طبقات تنازلية صارمة (نفس سلوك المصدر 5):
        // ① العبارة الكاملة (100) ② كل الكلمات ≥3 (60) ③ أي كلمة بسقف 40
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

    /** ★ حلقة خام كما تصل من الـAPI قبل اشتقاق الترقيم */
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
        if (item.url.startsWith("cartoony://tg/")) {
            val showId = item.url.substringAfter("cartoony://tg/", "").ifBlank {
                throw IllegalStateException("معرف برنامج غير صالح")
            }
            val epsData = apiGet("${base()}/api/episodes?id=$showId")
            val episodes = runCatching { epsData.jsonArray }.getOrNull()
                ?: throw IllegalStateException("تعذر جلب قائمة الحلقات — أعد المحاولة")

            // ★ نفس منطق المصدر 5 (قياس API): order_id غير متسق بين
            //   البرامج — الرقم الحقيقي دائماً في مقدمة عنوان الموقع
            //   نفسه، وإلا order+1؛ عند التصادم نرجع الكل للسلوك المتسق
            val raw = episodes.mapNotNull { el ->
                runCatching {
                    val o = el.jsonObject
                    val epId = o["id"]?.jsonPrimitive?.content ?: return@runCatching null
                    val title = o["title"]?.jsonPrimitive?.content.orEmpty()
                    val order = o["order_id"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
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
            else raw.map { it.order + 1 }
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

            val plot = tgPlot["cartoony://tg/$showId"]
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
                    season = o["season"]?.jsonPrimitive?.content?.toIntOrNull()?.takeIf { it >= 1 },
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
            val r = Http.fetch(
                "${base()}/api/episode?episodeId=$epId&showId=$showId",
                referer = base() + "/"
            )
            val body = if (!r.isOk || Http.isChallenge(r.body)) {
                runCatching {
                    WebViewFetch.fetch(AppContext.instance, "${base()}/api/episode?episodeId=$epId&showId=$showId", rawText = true)
                }.getOrNull() ?: throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")
            } else r.body
            val decrypted = CarateenCrypto.decryptResponseWith(body, cryptoKey())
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
        val decrypted = CarateenCrypto.decryptResponseWith(r.body, cryptoKey())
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

    /** GET + فك AES — مع سقوط تلقائي إلى WebView عند تحدي الحماية */
    private suspend fun apiGet(url: String): JsonElement {
        val r = Http.fetch(url, referer = base() + "/")
        val body = if (!r.isOk || Http.isChallenge(r.body)) {
            // تحدي حماية — محرك المتصفح الخفي يحله ويجلب الجسد الصحيح
            // rawText: واجهة JSON تُعرض داخل <pre> في المتصفح
            runCatching {
                WebViewFetch.fetch(AppContext.instance, url, rawText = true)
            }.getOrNull()
                ?: throw IllegalStateException("تعذر الوصول إلى الخدمة — أعد المحاولة")
        } else r.body
        val decrypted = CarateenCrypto.decryptResponseWith(body, cryptoKey())
        return json.parseToJsonElement(decrypted)
    }

    // ---------- كتالوج سبيستون (SP — 443) ----------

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
                val url = "cartoony://show/$sid"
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

    // ---------- كتالوج النوستالجيا (TG — 336) ----------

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
                val url = "cartoony://tg/$sid"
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
        item.url.substringAfter("cartoony://show/", "").ifBlank {
            throw IllegalStateException("معرف برنامج غير صالح")
        }
}
