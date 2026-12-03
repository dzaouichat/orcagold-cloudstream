package com.orcagold.core.data.sites.dawwirli

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/**
 * ★★★ V1.0.96 — المصدر 56 «دورلي» — إصلاح جذري بعد سجل V1.0.95 من المستخدم
 * (كل جذر قيس برمجياً على الموقع 2026-11-24 قبل أي تعديل):
 *
 *  ① روابط HLS كانت تُرمَّز بـURLEncoder فيصير `~` = `%7E` → الخادم يردّ
 *     400 «bad» (مقيس: %7E→400 · ~ خام→200). الآن المعرفات تمرّ خاماً
 *     ولا يُرمَّز سوى نص البحث/العنوان.
 *  ② قسم الأنمي استعمل معرّفات لم تُقس → 400 «bad id». الصحيح: صفوف
 *     /api/anime التسعة (يعرض الآن/مترجم/مدبلج/أفلام أنمي/عربي/أجنبي/
 *     صيني/فائقة الوضوح/قصير = 185 عملاً مقيساً) + قسما 1552 وb~428.
 *  ③ الحلقات لم تُفتح: detail() لم يكن يفهم dawwirli://e/… . الآن
 *     «تفاصيل الحلقة» تعطي سيرفرها (/vod?kind=series — مقيس 206 على
 *     حلقات رقمية وa~ وb~).
 *  ④ MKV يُحوَّل خادمياً عند أول طلب: سلسلة player.js الحقيقية
 *     (بديل altsource → انتظار قائمة hlsvod حتى جهوز أول مقطع)
 *     مع تحضير مسبق منذ فتح صفحة العمل.
 *  ⑤ العنوان يُنظَّف بدالة clean() نفسها التي يستعملها الموقع، ورقم
 *     الترتيب في «أفضل 500» يظهر بالملاحظة (الترتيب N من 500).
 *  ⑥ القصة العربية من واجهة الموقع /api/ar/plot (مقيس 0.8-1.1 ث)
 *     بدل مطابقة عناوين عابرة بين المواقع أعطت قصصاً لأعمال أخرى.
 */
object DawwirliSite : SiteModule {

    override val id = "dawwirli"
    override val title = "57 · دورلي"
    override val tagline = "أفضل 500 فيلم عالمي وأفلام ومسلسلات وأنمي بجودات عالية"
    override val accentColor = 0xFFE2445CL

    private const val SITE = "https://premium.dawwirli.watch"
    private const val TTL = 6L * 3600L

    /** سقف انتظار تجهيز العمل الخادمي (أول تشغيل لملف MKV) */
    private const val WAIT_MS = 48_000L

    /** معرّفات المكتبة: 157633 · b~157633 · a~1616934 — لا شيء غيرها */
    private val ID_OK = Regex("""^[ab]?~?\d+$""")

    /** قسم قابل للتصفح: معرف /api/cat + النوع */
    private data class Cat(
        val id: String,
        val label: String,
        val catId: String,
        val kind: String // movies | series | mixed
    )

    /**
     * كل أقسام الموقع (من /api/section + بطاقات الرئيسية المقيسة).
     * ★ القسم الأول حرفياً = «أفضل 500 فيلم عالمي» بطلب المستخدم.
     * V96: حُذفت معرّفات الأنمي الثلاثة المختلقة (400 bad id).
     */
    private val cats = listOf(
        Cat("top500", "أفضل 500 فيلم عالمي", "b~437", "movies"),
        Cat("newest", "وصل حديثاً", "newest", "movies"),
        Cat("mv-ar", "أفلام عربية", "mv-arabic", "mixed"),
        Cat("mv-foreign", "أفلام أجنبية", "mv-foreign", "mixed"),
        Cat("mv-multi", "أفلام مترجمة متعددة اللغات", "mv-multilang", "mixed"),
        Cat("mv-tr", "أفلام تركية", "mv-turkish", "mixed"),
        Cat("mv-asian", "أفلام كورية وآسيوية", "mv-asian", "mixed"),
        Cat("mv-in", "أفلام هندية", "mv-indian", "mixed"),
        Cat("mv-kids", "أفلام أطفال", "mv-kids", "mixed"),
        Cat("cinema", "بالسينما هسه", "mv-cinema", "mixed"),
        Cat("netflix", "NETFLIX", "netflix", "mixed"),
        Cat("disney", "Disney+", "disney", "mixed"),
        Cat("prime", "Prime Video", "amazon", "mixed"),
        Cat("hbo", "HBO Max", "hbo", "mixed"),
        Cat("apple", "Apple TV+", "apple", "mixed"),
        Cat("shahid", "شاهد", "shahid", "mixed"),
        Cat("osn", "OSN+", "osn", "mixed"),
        Cat("paramount", "Paramount+", "paramount", "mixed"),
        Cat("ar-new", "أفلام عربية جديدة", "b~1448", "movies"),
        Cat("kids-mv-sub", "أفلام أطفال مترجمة", "a~147", "movies"),
        Cat("kids-mv-dub", "أفلام أطفال مدبلجة", "a~1233", "movies"),
        Cat("kids-uhd", "أفلام أطفال فائقة الوضوح", "a~863", "movies"),
        Cat("cartoon-old", "كرتون زمان", "b~1428", "movies"),
        Cat("family", "عائلي وأطفال", "b~1427", "movies"),
        Cat("action", "أكشن", "b~1418", "movies"),
        Cat("comedy", "كوميدي", "b~1422", "movies"),
        Cat("horror", "رعب", "b~1417", "movies"),
        Cat("drama", "دراما", "b~1420", "movies"),
        Cat("adventure", "مغامرة وفانتازيا", "b~1455", "movies"),
        Cat("romance", "رومانسي", "b~1419", "movies"),
        Cat("war", "حرب", "b~1421", "movies"),
        Cat("adel", "أفلام عادل إمام", "a~1460", "movies"),
        Cat("helmy", "أفلام أحمد حلمي", "a~1445", "movies"),
        Cat("karim", "أفلام كريم عبد العزيز", "a~1446", "movies"),
        Cat("ezz", "أفلام أحمد عز", "a~1447", "movies"),
        Cat("saka", "أفلام أحمد السقا", "a~1448", "movies"),
        Cat("hanidy", "أفلام محمد هنيدي", "a~1449", "movies"),
        Cat("ramzy", "أفلام هاني رمزي", "a~1464", "movies"),
        Cat("laham", "أفلام دريد لحام", "a~1465", "movies"),
        Cat("standup-ar", "ستاند أب عربي", "a~2345", "movies"),
        Cat("standup-nf", "ستاند أب NETFLIX", "a~2177", "movies"),
        Cat("plays-eg", "مسرحيات مصرية", "a~1478", "movies"),
        Cat("plays-gulf", "مسرحيات خليجية", "a~1479", "movies"),
        Cat("plays-ar", "مسرحيات عربية", "a~158", "movies"),
        Cat("plays-ma", "مسرحيات مغربية", "a~1480", "movies"),
        Cat("sr-ar", "مسلسلات عربية", "sr-arabic", "mixed"),
        Cat("sr-now-ar", "مسلسلات عربية تعرض الآن", "1536", "series"),
        Cat("sr-foreign", "مسلسلات أجنبية", "sr-foreign", "mixed"),
        Cat("sr-now-en", "مسلسلات أجنبية تعرض الآن", "1537", "series"),
        Cat("sr-multi", "مسلسلات مترجمة متعددة اللغات", "sr-multilang", "mixed"),
        Cat("sr-tr", "مسلسلات تركية", "sr-turkish", "mixed"),
        Cat("sr-tr-sub", "مسلسلات تركية مترجمة", "1547", "series"),
        Cat("sr-tr-dub", "مسلسلات تركية مدبلجة", "b~1304", "series"),
        Cat("sr-asian", "مسلسلات كورية وآسيوية", "sr-asian", "mixed"),
        Cat("sr-kor", "مسلسلات آسيوية وكورية تعرض الآن", "1548", "series"),
        Cat("sr-in", "مسلسلات هندية", "sr-indian", "mixed"),
        Cat("sr-kids", "أطفال وكرتون", "sr-kids", "mixed"),
        Cat("sr-docs", "وثائقية", "sr-docs", "mixed"),
        Cat("anm-mv", "أفلام أنمي", "b~428", "movies"),
        Cat("sr-anime", "مسلسلات أنمي", "1552", "series"),
        Cat("ramadan26", "رمضان 2026", "sr-ramadan", "mixed"),
        Cat("ramadan25", "رمضان 2025", "dw-ram25", "mixed"),
        Cat("ramadan24", "رمضان 2024", "dw-ram24", "mixed")
    )

    override val browseTabs = buildList {
        add(BrowseTab("top500", "أفضل 500 فيلم"))
        add(BrowseTab("movies", "أفلام"))
        add(BrowseTab("series", "مسلسلات"))
        add(BrowseTab("anime", "أنمي"))
        add(BrowseTab("kids", "أطفال"))
        add(BrowseTab("platforms", "منصات"))
        add(BrowseTab("stars", "نجوم"))
        add(BrowseTab("genres", "تصنيفات"))
        add(BrowseTab("plays", "مسرحيات وستاند أب"))
        add(BrowseTab("ramadan", "رمضان"))
    }

    /** خريطة التبويبات إلى معرفات الأقسام */
    private val tabCats = mapOf(
        "top500" to listOf("top500"),
        "movies" to listOf("newest", "mv-ar", "mv-foreign", "mv-multi", "mv-tr",
            "mv-asian", "mv-in", "cinema", "ar-new"),
        "series" to listOf("sr-ar", "sr-now-ar", "sr-foreign", "sr-now-en",
            "sr-multi", "sr-tr", "sr-tr-sub", "sr-tr-dub", "sr-asian", "sr-kor",
            "sr-in"),
        "anime" to listOf("sr-anime", "anm-mv"),
        "kids" to listOf("mv-kids", "kids-mv-sub", "kids-mv-dub", "kids-uhd",
            "cartoon-old", "family", "sr-kids"),
        "platforms" to listOf("netflix", "disney", "prime", "hbo", "apple",
            "shahid", "osn", "paramount"),
        "stars" to listOf("adel", "helmy", "karim", "ezz", "saka", "hanidy",
            "ramzy", "laham"),
        "genres" to listOf("action", "comedy", "horror", "drama", "adventure",
            "romance", "war"),
        "plays" to listOf("plays-eg", "plays-gulf", "plays-ar", "plays-ma",
            "standup-ar", "standup-nf"),
        "ramadan" to listOf("ramadan26", "ramadan25", "ramadan24")
    )

    /** هوية متصفح أندرويد (الموقع يقبلها بلا كوكيز) */
    private const val mobileUa = ("Mozilla/5.0 (Linux; Android 12; M2007J20CG) "
        + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")

    private fun api(path: String) = "$SITE$path"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** سلسلة نصية آمنة: "" و"null" = غائب */
    private fun str(o: JSONObject, key: String): String? =
        o.optString(key).takeIf { it.isNotBlank() && it != "null" }

    // ─── تنظيف العنوان: دالة clean() نفسها التي في صفحة الموقع (مقيسة نصاً) ───

    private val tagRegex = Regex("""\[[^\]]*\]""")
    private val leadRegex = Regex("""^\s*[A-Z0-9][A-Z0-9-]{1,10}\s*[-|:]\s+""")
    private val tailNumRegex = Regex("""\s+-\s*\d{1,3}\s*$""")
    private val tailYearRegex = Regex("""\s*-\s*(?:19|20)\d\d\s*$""")
    private val tailParenRegex = Regex("""\s*\((?:[A-Z]{2,3}|(?:19|20)\d\d)\)\s*$""")
    private val yearOnlyRegex = Regex("""\s*\(?\b(19|20)\d\d\)?\s*$""")
    private val rankRegex = Regex("""^\s*(\d{1,3})\s*-\s+""")
    private val arabicRegex = Regex("""[\u0600-\u06FF]""")

    private fun siteClean(raw: String): String {
        var s = tailNumRegex.replace(tagRegex.replace(raw, ""), "")
        s = leadRegex.replace(s, "")
        s = tailNumRegex.replace(s, "")
        repeat(3) {
            s = tailParenRegex.replace(s, "")
            s = tailYearRegex.replace(s, "")
        }
        return s.trim()
    }

    /** penKey: العنوان المنظّف بلا سنة — مفتاح واجهة القصة العربية بالموقع */
    private fun penKey(raw: String): String? =
        yearOnlyRegex.replace(siteClean(raw), "").replace(Regex("\\s+"), " ").trim()
            .takeIf { it.isNotEmpty() }

    private fun isMp4(ext: String) = ext.equals("mp4", true) || ext.equals("m4v", true)

    // ─── الشبكة ───

    /**
     * جلب نصي. null = فشل شبكة. الإلغاء (مغادرة المستخدم) يُمرَّر كما هو
     * ولا يُبتلع — كان runCatching يبتلعه في V95 فيظهر «0 عنصراً».
     */
    private suspend fun fetchText(
        url: String,
        timeoutSec: Int = 40,
        cap: Long? = null,
        extra: Map<String, String> = emptyMap()
    ): Pair<Boolean, String>? = withContext(Dispatchers.IO) {
        try {
            val r = Http.fetch(
                url,
                extraHeaders = mapOf("User-Agent" to mobileUa) + extra,
                timeoutSec = timeoutSec,
                bodyCapBytes = cap
            )
            r.isOk to r.body
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** JSON من API الموقع مع إعادة محاولة واحدة بعد عطل عابر */
    private suspend fun fetchJson(url: String, timeoutSec: Int = 40): JSONObject? {
        repeat(2) { attempt ->
            val r = fetchText(url, timeoutSec, extra = mapOf("Accept" to "application/json"))
                ?: return@repeat
            if (r.first) {
                return runCatching { JSONObject(r.second) }.getOrNull()
            }
            // 400 (معرّف خاطئ) لا فائدة من إعادته
            if (r.second.contains("bad id")) return null
            if (attempt == 0) delay(900)
        }
        return null
    }

    // ─── التحميل المسبق لتحويل MKV ───

    private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val warmRunning = AtomicInteger(0)

    /**
     * ★★★ V1.0.97 — إطلاق التحويل الخادمي عبر prewarm (لا الاستقصاء):
     * قياس 2026-11-24 (probe4): POST /api/prewarm لفيلم غير محوَّل قط
     * أخرج أول مقطع بعد ~50 ث بلا أي استقصاء، بينما الاستقصاء السابق
     * (6 طلبات master معلّقة حتى 20 ث) يحرق الخيط والوقت على خط
     * تحويل مشغول أصلاً. نرسل معرّف العمل (كما يفعل مشغّل الموقع)
     * ونتيّح لواجهة تفاصيل الحلقات إرسال {series} أيضاً.
     */
    private fun prewarm(masterUrl: String, seriesId: String? = null) {
        if (warmRunning.get() >= 3) return
        val m = hlsKeyRegex.find(masterUrl) ?: return
        val kind = m.groupValues[1]
        val oid = m.groupValues[2]
        val ext = m.groupValues[3]
        warmRunning.incrementAndGet()
        warmScope.launch {
            try {
                val body = org.json.JSONObject()
                    .put("next", org.json.JSONArray()
                        .put(org.json.JSONObject()
                            .put("id", oid)
                            .put("ext", ext)
                            .put("kind", kind)
                            .apply { seriesId?.let { put("series", it) } }))
                    .toString()
                runCatching {
                    Http.post(api("/api/prewarm"), body, referer = "$SITE/")
                }
            } finally {
                warmRunning.decrementAndGet()
            }
        }
    }

    // ─── البطاقات والتصفح ───

    /** بطاقة من عنصر /api/cat أو /api/search أو /api/anime */
    private fun cardOf(o: JSONObject, top500: Boolean = false): CatalogItem? {
        val oid = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        val rawName = str(o, "name") ?: str(o, "title") ?: return null
        val isSeries = o.optString("kind") == "series" || o.optString("_kind") == "series"
        val poster = (str(o, "poster") ?: str(o, "icon"))?.takeIf { it.startsWith("http") }
        val year = str(o, "year")?.takeIf { it != "0" }
        val q = str(o, "q")
        val rating = o.optDouble("rating", 0.0)
        val ext = str(o, "ext") ?: "mp4"
        val rank = if (top500) rankRegex.find(rawName)?.groupValues?.get(1) else null
        val note = listOfNotNull(
            rank?.let { "الترتيب $it من 500" },
            year, q,
            if (rating > 0) "★ %.1f".format(rating) else null
        ).joinToString(" · ")
        return CatalogItem(
            siteId = id,
            title = siteClean(rawName).ifBlank { rawName.trim() },
            url = "dawwirli://${if (isSeries) "s" else "m"}/$oid/$ext",
            posterUrl = poster,
            type = if (isSeries) ItemType.SERIES else ItemType.MOVIE,
            note = note.ifBlank { null }
        )
    }

    /** صفوف «عالم الأنمي» — نفس بيانات صفحة الموقع (9 أقسام) */
    private suspend fun animeRows(out: LinkedHashMap<String, CatalogItem>) {
        val rows = fetchJson(api("/api/anime"))?.optJSONArray("rows") ?: return
        for (i in 0 until rows.length()) {
            val items = rows.optJSONObject(i)?.optJSONArray("items") ?: continue
            for (k in 0 until items.length()) {
                val o = items.optJSONObject(k) ?: continue
                if (!o.optString("poster").startsWith("http")) continue
                val c = cardOf(o) ?: continue
                out[c.url] = c
            }
        }
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page > 20) return emptyList()
        val ids = tabCats[tabId] ?: return emptyList()
        val out = LinkedHashMap<String, CatalogItem>()
        if (page == 1) {
            if (tabId == "anime") animeRows(out)
            for (cid in ids) {
                val cat = cats.firstOrNull { it.id == cid } ?: continue
                val j = fetchJson(api("/api/cat?id=${cat.catId}&kind=${cat.kind}&page=1"))
                    ?: continue
                val items = j.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    val c = cardOf(items.optJSONObject(i) ?: continue, cat.id == "top500")
                        ?: continue
                    out[c.url] = c
                }
            }
            if (out.isNotEmpty()) return out.values.toList()
        }
        // الصفحات التالية: نصفّح القسم الأول من التبويب (الأغنى)
        val first = cats.firstOrNull { it.id == ids.first() } ?: return emptyList()
        val j = fetchJson(api("/api/cat?id=${first.catId}&kind=${first.kind}&page=$page"))
            ?: return emptyList()
        val items = j.optJSONArray("items") ?: return emptyList()
        for (i in 0 until items.length()) {
            val c = cardOf(items.optJSONObject(i) ?: continue, first.id == "top500") ?: continue
            out[c.url] = c
        }
        if (out.isEmpty()) {
            if (page > 1) return emptyList()
            throw IllegalStateException(
                "تعذر جلب بيانات دورلي — تحقق من الاتصال ثم أعد المحاولة"
            )
        }
        return out.values.toList()
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val off = (page - 1).coerceAtLeast(0) * 80
        val j = fetchJson(api("/api/search?q=${enc(q)}" + if (off > 0) "&off=$off" else ""))
            ?: return emptyList()
        val items = j.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<CatalogItem>()
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            if (!o.optString("icon").startsWith("http")) continue
            cardOf(o)?.let { out.add(it) }
        }
        return out
    }

    // ─── المصادر والتشغيل ───

    private data class EpKey(val kind: String, val id: String, val ext: String)

    private fun partsOf(url: String): EpKey? {
        val m = Regex("dawwirli://([ms])/([^/]+)/([^/?]+)").find(url) ?: return null
        return EpKey(
            kind = if (m.groupValues[1] == "s") "series" else "movie",
            id = m.groupValues[2],
            ext = m.groupValues[3]
        )
    }

    private fun hlsMaster(kind: String, oid: String, ext: String) =
        api("/hlsvod/${kind}_${oid}_${ext.lowercase()}/master.m3u8")

    private val hlsKeyRegex = Regex("""/hlsvod/(movie|series)_([^_]+)_([^/]+)/master\.m3u8""")

    /**
     * مصدر واحد لكل عمل:
     *  mp4/m4v → /vod (MP4 تدريجي مقيس 206).
     *  غيره (mkv…) → /hlsvod …/master.m3u8 ويحلّه resolve() بسلسلة الموقع.
     */
    private fun sourcesFor(kind: String, oid: String, ext: String, what: String): List<VideoSource> {
        if (!ID_OK.matches(oid)) return emptyList()
        val e = ext.lowercase()
        val mp4 = isMp4(e)
        val src = if (mp4) api("/vod?kind=$kind&id=$oid&ext=$e") else hlsMaster(kind, oid, e)
        return listOf(
            VideoSource(
                id = "$id:${kind}_$oid",
                label = if (mp4) "دورلي · $what" else "دورلي · $what · أول تشغيل قد ينتظر ثوانٍ",
                quality = if (mp4) "مباشر" else "خادم دورلي",
                url = src,
                kind = if (mp4) SourceKind.DIRECT else SourceKind.HLS,
                note = SITE
            )
        )
    }

    /** القصة العربية من واجهة الموقع نفسه (مقيس: تردّ خلال ~1 ث أو '' إن لم يجد) */
    private suspend fun siteArabicPlot(rawTitle: String, kind: String, year: String): String? {
        val t = penKey(rawTitle) ?: return null
        val j = fetchJson(
            api("/api/ar/plot?title=${enc(t)}&kind=${if (kind == "series") "series" else "movie"}" +
                "&year=${enc(year)}"),
            12
        ) ?: return null
        return str(j, "plot")?.takeIf { arabicRegex.containsMatchIn(it) }
    }

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // ─── حلقة: dawwirli://e/{معرّف الحلقة}/{الامتداد} (V96 — كان لا يُفهم) ───
        val ep = Regex("dawwirli://e/([^/]+)/([^/?]+)").find(item.url)
        if (ep != null) {
            val eid = ep.groupValues[1]
            val eext = ep.groupValues[2]
            if (!ID_OK.matches(eid)) {
                return DetailInfo(item = item, sources = emptyList(), sourcesNote = "معرّف حلقة غير صالح")
            }
            if (!isMp4(eext)) prewarm(hlsMaster("series", eid, eext), seriesId = eid)
            return DetailInfo(
                item = item, plot = null, posterUrl = item.posterUrl, isSeries = false,
                episodes = emptyList(),
                sources = sourcesFor("series", eid, eext, "الحلقة"), sourcesNote = null
            )
        }

        val key = partsOf(item.url)
            ?: return DetailInfo(item = item, sources = emptyList(), sourcesNote = "رابط غير مفهوم")
        if (!ID_OK.matches(key.id)) {
            return DetailInfo(item = item, sources = emptyList(), sourcesNote = "معرّف غير صالح")
        }

        // ─── مسلسل: المواسم والحلقات من series_info (قياس) ───
        if (key.kind == "series") {
            val j = fetchJson(api("/api/series_info?series_id=${key.id}"))
                ?: return DetailInfo(
                    item = item, sources = emptyList(),
                    sourcesNote = "تعذر جلب حلقات هذا المسلسل — تحقق من الاتصال ثم أعد المحاولة"
                )
            val info = j.optJSONObject("info") ?: JSONObject()
            val eps = j.optJSONObject("episodes") ?: JSONObject()
            val episodes = ArrayList<EpisodeRef>()
            var firstMkv: Pair<String, String>? = null
            val seasonKeys = eps.keys().asSequence().toList()
                .filter { it != "0" }
                .sortedBy { it.toIntOrNull() ?: 0 }
            for (sk in seasonKeys) {
                val arr = eps.optJSONArray(sk) ?: continue
                val seasonNum = sk.toIntOrNull()
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    val num = e.optInt("episode_num", i + 1)
                    val epId = str(e, "id") ?: continue
                    if (num <= 0 || !ID_OK.matches(epId)) continue
                    val ext = str(e, "container_extension") ?: "mkv"
                    if (firstMkv == null && !isMp4(ext)) firstMkv = epId to ext
                    episodes.add(
                        EpisodeRef(
                            number = num,
                            label = "حلقة $num",
                            url = "dawwirli://e/$epId/$ext",
                            season = seasonNum
                        )
                    )
                }
            }
            // نُجهّز أول حلقة MKV منذ فتح صفحة المسلسل (كما يفعل prewarm بالموقع)
            firstMkv?.let { (eid, eext) -> prewarm(hlsMaster("series", eid, eext), seriesId = key.id) }
            var plot = str(info, "plot") ?: str(info, "description")
            val year = (str(info, "releaseDate") ?: str(info, "release_date") ?: "").take(4)
            if (plot == null || !arabicRegex.containsMatchIn(plot)) {
                siteArabicPlot(str(info, "name") ?: item.title, "series", year)?.let { plot = it }
            }
            return DetailInfo(
                item = item,
                plot = plot,
                posterUrl = item.posterUrl ?: str(info, "cover")?.takeIf { it.startsWith("http") },
                isSeries = true,
                episodes = episodes,
                sources = emptyList(),
                sourcesNote = null
            )
        }

        // ─── فيلم ───
        var ext = key.ext
        var plot: String? = null
        var poster: String? = item.posterUrl
        var title = item.title
        var year = ""
        val j = fetchJson(api("/api/info?id=${key.id}"))
        if (j != null) {
            val info = j.optJSONObject("info") ?: JSONObject()
            val md = j.optJSONObject("movie_data") ?: JSONObject()
            ext = str(md, "container_extension") ?: ext
            plot = str(info, "plot") ?: str(info, "description")
            if (poster == null) {
                poster = (str(info, "movie_image") ?: str(info, "cover_big"))
                    ?.takeIf { it.startsWith("http") }
            }
            year = (str(info, "releasedate") ?: str(info, "releaseDate") ?: "").take(4)
            title = str(info, "name") ?: str(md, "name") ?: title
        }
        if (plot == null || !arabicRegex.containsMatchIn(plot)) {
            siteArabicPlot(title, "movie", year)?.let { plot = it }
        }
        if (!isMp4(ext)) prewarm(hlsMaster("movie", key.id, ext))
        return DetailInfo(
            item = item, plot = plot, posterUrl = poster, isSeries = false,
            episodes = emptyList(),
            sources = sourcesFor("movie", key.id, ext, "الفيلم"), sourcesNote = null
        )
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val now = { System.currentTimeMillis() }
            val m = hlsKeyRegex.find(source.url)
            if (m == null) {
                // mp4 تدريجي — مقيس 206 بلا توثيق
                return@withContext ResolvedLink(
                    url = source.url, headers = mapOf("Referer" to "$SITE/"),
                    mediaKind = MediaKind.MP4, ttlSeconds = TTL,
                    resolvedAtEpochMs = now(), canSeek = true
                )
            }
            val kind = m.groupValues[1]
            val oid = m.groupValues[2]
            val ext = m.groupValues[3]
            // ① بديل جاهز: نسخة mp4 من مكتبة أخرى (مسار player.js نفسه — يبدأ فوراً)
            val alt = fetchJson(api("/api/altsource?kind=$kind&id=$oid&ext=$ext"), 12)
                ?.optJSONObject("alt")
            val altId = alt?.let { str(it, "id") }
            val altExt = alt?.let { str(it, "ext") } ?: ""
            if (altId != null && ID_OK.matches(altId) && isMp4(altExt)) {
                return@withContext ResolvedLink(
                    url = api("/vod?kind=$kind&id=$altId&ext=${altExt.lowercase()}"),
                    headers = mapOf("Referer" to "$SITE/"),
                    mediaKind = MediaKind.MP4, ttlSeconds = TTL,
                    resolvedAtEpochMs = now(), canSeek = true
                )
            }
            // ②★ V1.0.97 — كاش الملف الكامل أولاً (مسار مشغّل الموقع نفسه):
            //   /vodx?…&probe=1 مع Range 0-0 يردّ 206/200 فقط عندما تكون
            //   نسخة faststart الكاملة جاهزة على القرص (قياس: Shawshank
            //   1.54GB فهرسُه في أول الملف = تنقّل فوري بلا حافة تحويل)،
            //   و503 not_ready خلاف ذلك — لا يُطلق تحويلاً ولا يحرق وقتاً.
            //   bodyCap=1 بايت يجعل الجلب رمزياً (الرد 206 بجسم بايت واحد).
            val q = "kind=$kind&id=$oid&ext=$ext"
            val probe = fetchText(
                api("/vodx?$q&probe=1"), 10, 1L,
                extra = mapOf("Range" to "bytes=0-0")
            )
            if (probe != null && probe.first) {
                return@withContext ResolvedLink(
                    url = api("/vodx?$q"), headers = mapOf("Referer" to "$SITE/"),
                    mediaKind = MediaKind.MP4, ttlSeconds = TTL,
                    resolvedAtEpochMs = now(), canSeek = true
                )
            }
            // ③ قائمة HLS النامية: يكفي وصول master بلا #EXTM3U أو قائمةٌ
            //    بلا مقاطع بعد — نُسلّمها فوراً كـ«قائمة نامية» (علامة
            //    grow=1) والمشغّل يبدأ من الصفر وينتظر وصول المقاطع بنفسه
            //    (قياس V96: master حي بلا #EXTM3U قبل جهوز المقاطع، وmaster
            //    جاهز بـ648 مقطعاً فوراً). الطلب المعلّق الأول (قد يعلّق
            //    حتى 90ث على خط مشغول — قياس probe3) يُقتطع بمهلة 20ث.
            val t0 = System.currentTimeMillis()
            var hangGuard = 0
            while (true) {
                val r = fetchText(source.url, 15, 64_000L)
                if (r != null && r.first) {
                    val body = r.second.trimStart()
                    if (body.startsWith("#EXTM3U")) {
                        return@withContext ResolvedLink(
                            url = source.url, headers = mapOf("Referer" to "$SITE/"),
                            mediaKind = MediaKind.HLS, ttlSeconds = TTL,
                            resolvedAtEpochMs = now(), canSeek = true
                        )
                    }
                    // master حي لكنه قائمة فارغة (لا وسائط ولا مقاطع):
                    // التحويل انطلق — التشغيل النامي ينتظر المقاطع بنفسه
                    if (body.contains("EVENT") || body.contains("TARGETDURATION")) {
                        return@withContext ResolvedLink(
                            url = source.url + "?grow=1",
                            headers = mapOf("Referer" to "$SITE/"),
                            mediaKind = MediaKind.HLS, ttlSeconds = TTL,
                            resolvedAtEpochMs = now(), canSeek = false
                        )
                    }
                } else if (r == null) {
                    hangGuard++
                }
                if (System.currentTimeMillis() - t0 > WAIT_MS) {
                    throw IllegalStateException(
                        "خادم دورلي مشغول بتحويلات أخرى — أعد المحاولة بعد دقيقة (أو اختر عملاً محوَّلاً)"
                    )
                }
                if (hangGuard >= 3) {
                    throw IllegalStateException(
                        "خادم دورلي لا يستجيب الآن — أعد المحاولة بعد قليل"
                    )
                }
                delay(2000)
            }
            @Suppress("UNREACHABLE_CODE")
            ResolvedLink(
                url = source.url, headers = emptyMap(), mediaKind = MediaKind.HLS,
                ttlSeconds = TTL, resolvedAtEpochMs = now(), canSeek = true
            )
        }
}
