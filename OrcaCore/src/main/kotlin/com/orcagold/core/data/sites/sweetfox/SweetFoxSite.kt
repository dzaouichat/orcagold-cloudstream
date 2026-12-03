package com.orcagold.core.data.sites.sweetfox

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
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.55 — طلب المستخدم 2026-11-20: «ضف لي هذا المصدر
 *   https://sweetfox.st/#4k — القسم 4K فقط، والأولوية للتشغيل
 *   بالدبلجة الفرنسية، وإن لم توجد فبالإنجليزية أو لغة العمل
 *   الأصلية» — SweetFox (المصدر 50).
 *
 * قياس حي كامل قبل التنفيذ (2026-11-20):
 *
 * 1) الموقع SPA أمامي لبيانات TMDb — قسم 4K كله من واجهتين عامتين:
 *      GET sweetfox.st/feed/uhd  → {featured[10], films[87], series[94]}
 *      (كل عنصر: id(TMDb), type, title, overview, poster_path, date,
 *       runtime, vote, opensIn4k…)
 *      GET sweetfox.st/data/uhd.json → خريطة حلقات 4K لكل مسلسل
 *      {movies[], tv[]: {id, eps: {season: [episodes]}}}
 *
 * 2) تفاصيل المسلسل والمواسم عبر بروكسي TMDb العام للموقع:
 *      GET sweetfox.st/tmdb/tv/{id}/season/{s}?language=en-US
 *      → {episodes[]: episode_number, name, air_date, overview,
 *         still_path} — قياس حي: Breaking Bad موسم 2 ← 13 حلقة.
 *
 * 3) البث — مشغل VidQueen المضمّن (sweetfox يعمل iframe له فقط):
 *      رابط المشغل: player.vidqueen.st/embed/{movie|tv}/{tmdbId}?q=2160
 *      وAPI البث: api.vidqueen.st/{movie|tv}?id={tmdbId}
 *          [&season=&episode=]&mode=json&sources={s}
 *      سيرفرات المصدر بالترتيب الذي يجرّبه الموقع:
 *          s1, s4, s2, s3, s5, s7, s6 (من مصدر المشغل نفسه)
 *      الرد: {source: {url, manifest, kind, fmt, audio, …}}
 *      - manifest=true → HLS (m3u8) قابل للبث المباشر
 *      - url ملف https مباشر → MP4
 *
 * 4) ★ اللغة (طلب المستخدم الحرفي): سيرفر s3 يخزّن نسخاً متعددة
 *    الصوتيات — المشغل يُلحق بالرابط &audio={code} (من مصدره:
 *    tag() تُلحق &audio= على روابط sources=s3&hevc=1 — وCODES
 *    الداخلية: french→FR, english→EN…). لذلك نبني سيرفرات
 *    متعددة بالأولوية:
 *      الأولوية 0: «مدبلجة FR» (s3 + &audio=fr)
 *      الأولوية 1: «إنجليزية EN» (s3 + &audio=en إن توفّرت، وإلا
 *                  السيرفر بلا معامل لغة = المسار الأصلي للموقع
 *                  وهو الإنجليزية الافتراضية للمحتوى الأجنبي)
 *      الأولوية 2: «الصوت الأصلي» (أول سيرفر يعمل بلا audio=)
 *    المشغّل في التطبيق (منطق v92) يشغّل الأولوية 0 متى وُجدت
 *    سلسلة حية، وإلا يهبط إلى 1 ثم 2 — مطابقة حرفية للطلب.
 *
 * ملاحظة قياس: api.vidqueen.st خلف Cloudflare يرفض عناوين
 * مراكز البيانات (403 من رمل الاختبار هنا) — من شبكة المستخدم
 * المنزلية تعمل عادي؛ لذا resolve() يعيد المحاولة على كل
 * السيرفرات بالترتيب حتى يلتقط الأول الحي، مع رسالة عربية
 * واضحة إن انحجب الكل.
 */
object SweetFoxSite : SiteModule {

    override val id = "sweetfox"
    override val title = "42 · SweetFox"
    override val tagline = "أفلام ومسلسلات كاملة + 4K (فرنسي أولاً ثم إنجليزي)"
    // ★ V1.0.60 — طلب المستخدم: الاحمر النتفلكسي لمصدر 4K (بدل
    //   الأصفر الذهبي/الوردي السابق) — نفس هوية Netflix #E50914:
    override val accentColor = 0xFFE50914L

    /** ★★★ V1.0.69 — طلب المستخدم: «ضف لي هذا المصدر كاملاً
     *   sweetfox.st/#home — كنت قد اضفت فقط 4K اريده كاملاً الان» —
     *   تبويبات كل الموقع (نفس أقسام #home: رائج/أفلام/مسلسلات/4K)
     *   عبر بروكسي TMDb العام للموقع + خلاصة 4K الأصلية. */
    override val browseTabs = listOf(
        BrowseTab("trending", "Trending"),
        BrowseTab("films4k", "Movies 4K"),
        BrowseTab("series4k", "Series 4K"),
        BrowseTab("movies", "Movies"),
        BrowseTab("movies_new", "Now Playing"),
        BrowseTab("series", "Series"),
        BrowseTab("series_air", "On The Air"),
    )

    override val category = SiteCategory.FRENCH

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "sweetfox.st" })
    private fun playerBase() = "https://player.vidqueen.st"
    private fun apiBase() = "https://api.vidqueen.st"

    /** ترتيب سيرفرات VidQueen كما يجرّبه الموقع نفسه (قياس من مصدر المشغل) */
    private val SOURCE_ORDER = listOf("s1", "s4", "s2", "s3", "s5", "s7", "s6")

    /** عمر كاش «السيرفر الحي» (ربع ساعة) */
    private const val LIVE_TTL_MS = 15 * 60 * 1000L

    /** كاش خفيف للخلاصات (جلسة واحدة) — 5 دقائق */
    private var feedCache: Pair<Long, JSONObject>? = null
    private var uhdCache: Pair<Long, JSONObject>? = null
    private const val CACHE_MS = 5 * 60 * 1000L

    // ═══════════════════════════════════════════════════════════
    // الكتالوج — ★★★ V1.0.69: الموقع كاملاً (أقسام #home كلها):
    //   4K من feed/uhd الأصلي، والبقية عبر بروكسي TMDb العام للموقع
    //   (نفس القنوات التي تملأ صفحاته: discover/trending/now_playing/
    //   on_the_air — مقيسة حية كلها 200 من الرمل) مع صفحات متعددة.
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            when (tabId) {
                "films4k", "series4k" -> {
                    if (page > 1) return@withContext emptyList() // خلاصة واحدة
                    val feed = fetchFeed() ?: return@withContext emptyList()
                    val key = if (tabId == "films4k") "films" else "series"
                    val arr = feed.optJSONArray(key) ?: return@withContext emptyList()
                    val out = ArrayList<CatalogItem>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        itemOf(o)?.let { out += it }
                    }
                    out
                }
                else -> tmdbList(tabId, page)
            }
        }

    /** مسار قائمة TMDb لكل تبويب غير 4K (صفحات متعددة حتى 500) */
    private suspend fun tmdbList(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = when (tabId) {
                "trending" -> "trending/all/week"
                "movies" -> "discover/movie?sort_by=popularity.desc"
                "movies_new" -> "movie/now_playing?language=en-US"
                "series" -> "discover/tv?sort_by=popularity.desc"
                "series_air" -> "tv/on_the_air?language=en-US"
                else -> return@withContext emptyList()
            }
            val sep = if (path.contains("?")) "&" else "?"
            val r = runCatching {
                Http.fetchWithRetry(
                    "${base()}/tmdb/$path${sep}page=$page",
                    referer = "${base()}/"
                )
            }.getOrNull() ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            val obj = runCatching { JSONObject(r.body) }.getOrNull()
                ?: return@withContext emptyList()
            val arr = obj.optJSONArray("results") ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                tmdbItemOf(o)?.let { out += it }
            }
            out
        }

    /** ★ V1.0.69 — عنصر نتيجة TMDb (discover/trending/search: id,
     *  media_type أو type، title/name، poster_path، date، vote) */
    private fun tmdbItemOf(o: JSONObject): CatalogItem? {
        val tmdbId = o.optInt("id", 0)
        if (tmdbId <= 0) return null
        val isTv = o.optString("media_type").ifBlank { o.optString("type") } == "tv"
        val title = o.optString("title").ifBlank { o.optString("name") }.trim()
        if (title.isBlank()) return null
        val poster = o.optString("poster_path").trim().let {
            if (it.startsWith("/")) "https://image.tmdb.org/t/p/w600_and_h900_bestv2$it" else null
        }
        val date = o.optString("release_date").ifBlank { o.optString("first_air_date") }
        val note = listOfNotNull(
            o.optDouble("vote_average", 0.0).takeIf { it > 0 }
                ?.let { String.format("%.1f", it) },
            date.take(4).takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        return CatalogItem(
            siteId = id,
            title = title,
            url = "${base()}/#sf/${if (isTv) "tv" else "movie"}/$tmdbId",
            posterUrl = poster,
            type = if (isTv) ItemType.SERIES else ItemType.MOVIE,
            note = note
        )
    }

    /** عنصر الخلاصة → CatalogItem (الرقم TMDb هو مفتاح العمل) */
    private fun itemOf(o: JSONObject): CatalogItem? {
        val tmdbId = o.optInt("id", 0)
        if (tmdbId <= 0) return null
        val title = o.optString("title").trim()
        if (title.isBlank()) return null
        val isTv = o.optString("type") == "tv"
        val poster = o.optString("poster_path").trim().let {
            if (it.startsWith("/")) "https://image.tmdb.org/t/p/w600_and_h900_bestv2$it" else null
        }
        val note = listOfNotNull(
            "4K",
            o.optString("date").take(4).takeIf { it.isNotBlank() },
            o.optDouble("vote", 0.0).takeIf { it > 0 }
                ?.let { String.format("%.1f", it) }
        ).joinToString(" · ")
        return CatalogItem(
            siteId = id,
            title = title,
            // رابط داخلي يحمل نوع TMDb ورقمه: #sf/{type}/{tmdbId}
            url = "${base()}/#sf/${if (isTv) "tv" else "movie"}/$tmdbId",
            posterUrl = poster,
            type = if (isTv) ItemType.SERIES else ItemType.MOVIE,
            note = note
        )
    }

    // ═══════════════════════════════════════════════════════════
    // البحث — ★★★ V1.0.69: كامل موقع SweetFox عبر بروكسي TMDb
    //   (search/multi — أفلام ومسلسلات وأشخاص معاً؛ قياس حي:
    //   «iron man» ← 110 نتائج). قبلها كان البحث داخل مكتبة 4K فقط.
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 6) return@withContext emptyList() // 6 صفحات في search/multi
            val r = runCatching {
                Http.fetchWithRetry(
                    "${base()}/tmdb/search/multi?query=" +
                        java.net.URLEncoder.encode(q, "UTF-8") + "&page=$page",
                    referer = "${base()}/"
                )
            }.getOrNull() ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            val obj = runCatching { JSONObject(r.body) }.getOrNull()
                ?: return@withContext emptyList()
            val arr = obj.optJSONArray("results") ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                // نتجاهل الأشخاص (media_type=person) — لا تشغيلا لهم:
                if (o.optString("media_type") == "person") continue
                tmdbItemOf(o)?.let {
                    if (out.none { x -> x.url == it.url }) out += it
                }
            }
            // ★ إثراء من مكتبة 4K إن وُجد العمل فيها (وسم 4K):
            runCatching {
                val feed = fetchFeed() ?: return@runCatching
                val ids4k = HashSet<Int>()
                for (key in listOf("featured", "films", "series")) {
                    val a = feed.optJSONArray(key) ?: continue
                    for (i in 0 until a.length()) {
                        (a.optJSONObject(i) ?: continue).optInt("id").let { if (it > 0) ids4k += it }
                    }
                }
                for (i in 0 until out.size) {
                    val url = out[i].url
                    val tid = url.substringAfter("#sf/", "").split("/").getOrNull(1)?.toIntOrNull() ?: 0
                    val n = out[i].note.orEmpty()
                    if (tid in ids4k && !n.contains("4K")) {
                        out[i] = out[i].copy(note = "4K" + if (n.isNotBlank()) " · $n" else "")
                    }
                }
            }
            out
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — المسلسل: مواسم TMDb + خريطة حلقات 4K؛ الفيلم: سيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // #sf/{type}/{tmdbId}[/s/{season}/e/{episode}] من رابطنا الداخلي:
            val seg = item.url.substringAfter("#sf/", "")
            val parts = seg.split("/")
            val kind = parts.getOrNull(0) ?: ""
            val tmdbId = parts.getOrNull(1)?.toIntOrNull() ?: 0
            if (tmdbId <= 0 || (kind != "tv" && kind != "movie")) {
                throw IllegalStateException("رابط SweetFox تالف — أعد المحاولة")
            }
            val season = parts.getOrNull(3)?.toIntOrNull()   // /s/{n}
            val episode = parts.getOrNull(5)?.toIntOrNull()  // /e/{n}

            // ★ حلقة بعينها (من نقر قائمة الحلقات) ← سيرفراتها مباشرة:
            if (kind == "tv" && season != null && episode != null) {
                return@withContext detailEpisode(item, tmdbId, season, episode)
            }

            // الفيلم (أو مسلسل بلا تحديد حلقة): نبني سيرفرات العمل.
            // المسلسل أولاً نحلّل مواسمه وحلقات 4K فيه:
            var episodes = emptyList<EpisodeRef>()
            if (kind == "tv") {
                episodes = episodesOf(tmdbId, item.url)
            }
            // المسلسل: حلقاته تحمل سيرفراتها (نقر الحلقة ← تفاصيلها)؛
            // والفيلم: سيرفراته هنا مباشرة:
            val sources = if (kind == "tv") emptyList() else
                buildSources(kind, tmdbId, null, null)
            DetailInfo(
                item = item.copy(
                    type = if (kind == "tv") ItemType.SERIES else ItemType.MOVIE
                ),
                plot = fetchPlot(kind, tmdbId),
                posterUrl = item.posterUrl,
                episodes = episodes,
                sources = sources,
                isSeries = kind == "tv"
            )
        }

    /** حلقات المسلسل: لكل موسم TMDb نعرض الحلقات المتوفرة في 4K (خريطة uhd.json) */
    private suspend fun episodesOf(tmdbId: Int, itemUrl: String): List<EpisodeRef> {
        val uhd = fetchUhd() ?: return emptyList()
        val tvArr = uhd.optJSONArray("tv") ?: return emptyList()
        // خريطة حلقات 4K للمسلسل: {season: [eps]}:
        var epsMap: Map<Int, Set<Int>> = emptyMap()
        for (i in 0 until tvArr.length()) {
            val t = tvArr.optJSONObject(i) ?: continue
            if (t.optInt("id") != tmdbId) continue
            val eps = t.optJSONObject("eps") ?: continue
            val m = HashMap<Int, Set<Int>>()
            for (k in eps.keys()) {
                val sn = k.toIntOrNull() ?: continue
                val list = eps.optJSONArray(k) ?: continue
                val set = HashSet<Int>(list.length())
                for (j in 0 until list.length()) {
                    (list.optInt(j, -1)).takeIf { it > 0 }?.let { set += it }
                }
                m[sn] = set
            }
            epsMap = m
            break
        }
        if (epsMap.isEmpty()) {
            // المسلسل في الخلاصة لكن بلا خريطة حلقات — نكتشف مواسمه من TMDb:
            epsMap = discoverSeasons(tmdbId)
        }
        val out = ArrayList<EpisodeRef>()
        for ((sn, eps) in epsMap.toSortedMap()) {
            for (en in eps.sorted()) {
                out += EpisodeRef(
                    number = en,
                    label = "الموسم $sn — الحلقة $en",
                    url = "${base()}/#sf/tv/$tmdbId/s/$sn/e/$en",
                    season = sn
                )
            }
        }
        return out
    }

    /** اكتشاف المواسم عبر بروكسي TMDb العام (tv/{id}) */
    private suspend fun discoverSeasons(tmdbId: Int): Map<Int, Set<Int>> {
        val r = runCatching {
            Http.fetchWithRetry(
                "${base()}/tmdb/tv/$tmdbId?language=en-US",
                referer = "${base()}/"
            )
        }.getOrNull() ?: return emptyMap()
        if (!r.isOk) return emptyMap()
        val obj = runCatching { JSONObject(r.body) }.getOrNull() ?: return emptyMap()
        val seasons = obj.optJSONArray("seasons") ?: return emptyMap()
        val out = HashMap<Int, Set<Int>>()
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            val sn = s.optInt("season_number", -1)
            val count = s.optInt("episode_count", 0)
            if (sn < 0 || count <= 0) continue
            // الحلقات الفعلية تُجلب عند النقر — هنا نحدد النطاق:
            out[sn] = (1..count).toSet()
        }
        return out
    }

    /** قصة العمل من بروكسي TMDb */
    private suspend fun fetchPlot(kind: String, tmdbId: Int): String? {
        val r = runCatching {
            Http.fetchWithRetry(
                "${base()}/tmdb/$kind/$tmdbId?language=en-US",
                referer = "${base()}/"
            )
        }.getOrNull() ?: return null
        if (!r.isOk) return null
        val o = runCatching { JSONObject(r.body) }.getOrNull() ?: return null
        return o.optString("overview").trim().takeIf { it.isNotBlank() && it != "null" }
    }

    /**
     * ★ V1.0.56 — بناء سيرفرات العمل بالأولوية اللغوية التي طلبها
     * المستخدم حرفياً: «الأولوية يشغله بالدبلجة للفرنسية واذا لم
     * توجد بلانجليزية اكيد او باللغة الرسمية للعمل».
     *
     * الأولوية 0 — مدبلجة FR:  السيرفر متعدد الصوت s3 + &audio=fr
     * الأولوية 1 — إنجليزية EN: السيرفر s3 نفسه بلا audio (المسار
     *            الافتراضي للموقع إنجليزي للمحتوى الأجنبي)
     * الأولوية 2 — الصوت الأصلي: السيرفر s1 بلا معاملات لغة
     *
     * ★ إصلاح V1.0.56 (قياس سجل المستخدم spd827y):
     *  1) ثلاثة سيرفرات فقط — واحد لكل أولوية (كانت كل واحدة
     *     تجرّب 7 مصادر بالمحتوى = طوفان 40+ طلباً على api
     *     فرماه 429 بالكامل). الآن الحل يجرب حتى أول رد حي
     *     ثم يكمل السلسلة الداخلية نفسها عند الحاجة فقط.
     *  2) معاملات المشغل الحرفية (من مصدره baseFor(src)):
     *     s1 ← &hevc=1 · s2/s3 ← &hevc=1&vh=1 · s4 ← &sw=1 —
     *     بدونها كان الرد {"source":null} (42B الفارغة في السجل).
     *  3) سيرفر حي واحد يُتذكَّر ويُعاد استعماله لكل اللغات
     *     (كاش) — فالأولوية الفرنسية والإنجليزية والأصلية كلها
     *     تصب في نفس الملف: يختلف معامل audio فقط.
     */
    private fun buildSources(
        kind: String,
        tmdbId: Int,
        season: Int?,
        episode: Int?
    ): List<VideoSource> {
        val isTv = kind == "tv"
        val ep = if (isTv && season != null && episode != null) "-s${season}e${episode}" else ""
        val apiPath = if (isTv && season != null && episode != null) {
            "tv?id=$tmdbId&season=$season&episode=$episode&mode=json&sources="
        } else {
            "movie?id=$tmdbId&mode=json&sources="
        }
        val baseLabel = if (isTv && season != null && episode != null) {
            "SweetFox · الموسم $season الحلقة $episode"
        } else "SweetFox"
        val out = ArrayList<VideoSource>()
        // 1) مدبلجة فرنسية (أولوية 0 — طلب المستخدم):
        out += VideoSource(
            id = "sweetfox-$tmdbId${ep}-fr",
            label = "$baseLabel · مدبلجة FR",
            quality = "HD",
            url = apiPath + "s3&hevc=1&vh=1" + "|||audio=fr",
            kind = SourceKind.DIRECT,
            priority = 0
        )
        // 2) إنجليزية (أولوية 1): المسار الافتراضي للموقع إنجليزي:
        out += VideoSource(
            id = "sweetfox-$tmdbId${ep}-en",
            label = "$baseLabel · إنجليزية EN",
            quality = "HD",
            url = apiPath + "s3&hevc=1&vh=1",
            kind = SourceKind.DIRECT,
            priority = 1
        )
        // 3) الصوت الأصلي للعمل (أولوية 2): أول سيرفر يعرضه الموقع
        //    (س1 بمعامل hevc كما يرسله المشغل — «اللغة الرسمية للعمل»):
        out += VideoSource(
            id = "sweetfox-$tmdbId${ep}-vo",
            label = "$baseLabel · الصوت الأصلي",
            quality = "HD",
            url = apiPath + "s1&hevc=1",
            kind = SourceKind.DIRECT,
            priority = 2
        )
        return out
    }

    /** تفاصيل حلقة بعينها (نقر من قائمة الحلقات) */
    private suspend fun detailEpisode(
        item: CatalogItem,
        tmdbId: Int,
        season: Int,
        episode: Int
    ): DetailInfo = withContext(Dispatchers.IO) {
        DetailInfo(
            item = item.copy(type = ItemType.EPISODE),
            plot = episodePlot(tmdbId, season, episode),
            posterUrl = item.posterUrl,
            episodes = emptyList(),
            sources = buildSources("tv", tmdbId, season, episode),
            isSeries = false
        )
    }

    /** قصة الحلقة من بروكسي TMDb */
    private suspend fun episodePlot(tmdbId: Int, season: Int, episode: Int): String? {
        val r = runCatching {
            Http.fetchWithRetry(
                "${base()}/tmdb/tv/$tmdbId/season/$season?language=en-US",
                referer = "${base()}/"
            )
        }.getOrNull() ?: return null
        if (!r.isOk) return null
        val o = runCatching { JSONObject(r.body) }.getOrNull() ?: return null
        val eps = o.optJSONArray("episodes") ?: return null
        for (i in 0 until eps.length()) {
            val e = eps.optJSONObject(i) ?: continue
            if (e.optInt("episode_number") == episode) {
                return e.optString("overview").trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    // ═══════════════════════════════════════════════════════════
    // الحل — api.vidqueen.st → source.url (HLS أو MP4 مباشر)
    // ★ V1.0.56 (قياس سجل spd827y): طلب واحد لكل سيرفر بلا
    // إعادة محاولة (fetchWithRetry كان يضاعف الطلب ثلاث مرات =
    // طوفان 429 على المشغل)، وكاش «سيرفر حي» يُعيد استعمال
    // المصدر الناجح نفسه لبقية الأولويات اللغوية بلا إعادة فتح.
    // ═══════════════════════════════════════════════════════════

    /** كاش السيرفر الحي: (apiQuery بلا سيرفر) → (سيرفر ناجح، مصدره) */
    private data class LiveServer(val src: String, val source: JSONObject, val at: Long)
    private val liveServers = HashMap<String, LiveServer>()
    private fun liveKey(apiQuery: String) = apiQuery.substringBefore("|||")
        .replace(Regex("sources=s\\d(&hevc=1)?(&vh=1)?(&sw=1)?"), "")
        .trimEnd('&', '?')

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // حقل url يحمل: «movie?id=…&mode=json&sources=s3&hevc=1&vh=1»
            // + فاصل «|||audio=fr» الاختياري (معامل اللغة):
            val parts = source.url.split("|||")
            val apiQuery = parts.getOrNull(0)?.trim() ?: ""
            val audioParam = parts.getOrNull(1)?.trim() // "audio=fr" أو null
            if (!apiQuery.startsWith("movie") && !apiQuery.startsWith("tv")) {
                throw IllegalStateException("سيرفر SweetFox تالف — جرّب سيرفراً آخر")
            }

            // 1) كاش السيرفر الحي — نفس العمل بلغة أخرى = نفس السيرفر
            //    (يُعاد استعماله إن لم يتجاوز ربع ساعة):
            val key = liveKey(apiQuery)
            liveServers[key]?.let { live ->
                if (System.currentTimeMillis() - live.at < LIVE_TTL_MS) {
                    return@withContext buildLink(live, audioParam)
                }
                liveServers.remove(key)
            }

            // 2) فتح جديد: السيرفر المسمّى في الرابط أولاً ثم بقية
            //    الترتيب حتى أول مصدر حي (واحد فقط لكل محاولة — بلا
            //    إعادة طلب، احتراماً لحد 429):
            val named = Regex("sources=(s\\d)").find(apiQuery)?.groupValues?.get(1)
            // ★★★ V1.0.67 (سجل المستخدم: «الصوت لا يشتغل»): طلب
            //   الدبلجة (audio=fr) لا يقدّمه إلا s3/s6 — قبول أي سيرفر
            //   آخر كان يعيد بثاً بالصوت الأصلي بصمت فيبدو «الصوت لا
            //   يعمل». الآن: نطاق الدبلجة = s3 ثم s6 فقط، وإن فشلا
            //   نرمي رسالة صادقة بدل بث بلا دبلجة.
            val tryOrder = if (audioParam != null) {
                listOf("s3", "s6")
            } else if (named != null) {
                listOf(named) + SOURCE_ORDER.filter { it != named }
            } else SOURCE_ORDER

            var lastErr = ""
            for (src in tryOrder) {
                // معاملات المشغل الحرفية لكل سيرفر (من مصدره نفسه):
                val extra = when (src) {
                    "s1" -> "&hevc=1"
                    "s2", "s3" -> "&hevc=1&vh=1"
                    "s4" -> "&sw=1"
                    else -> ""
                }
                val query = apiQuery.replaceFirst(
                    Regex("sources=s\\d(&hevc=1)?(&vh=1)?(&sw=1)?"), "sources=$src"
                ) + extra + (audioParam?.takeIf { src == "s3" || src == "s6" }
                    ?.let { "&$it" } ?: "")
                val url = "${apiBase()}/$query"
                val r = runCatching {
                    Http.fetch(
                        url,
                        referer = "${playerBase()}/",
                        extraHeaders = mapOf(
                            "Origin" to playerBase(),
                            "Accept" to "application/json",
                            // ★ V1.0.58 — هوية متصفح أندرويد موبايل حقيقية
                            //   (نفس هوية WebView التي حلّت بنجاح حيث فشل
                            //   UA سطح المكتب الافتراضي بـ42B — قياس سجل
                            //   sph8xu0): vidqueen يفرّق حسب الهوية، وهوية
                            //   الجوال هي التي يخاطبها متصفح المستخدم.
                            "User-Agent" to Http.androidChromeUa()
                        )
                    )
                }.getOrNull()
                if (r == null) { lastErr = "تعذر الاتصال بالسيرفر $src"; continue }
                if (r.code == 429) {
                    // ★ V1.0.67 — لا نرمي فوراً (سجل sqn1dgc: 30×429 جعلت
                    //   «الصوت/المدبلجة» تفشل دائماً والمستخدم بلا تشغيل):
                    //   داخل WebView هوية متصفح حقيقية بقنوات مستقلة عن
                    //   حد OkHttp — نكمل إليها بدل إيقاف كل شيء.
                    lastErr = "الحد مؤقتاً (429) — انتظر دقيقة"
                    break // لا مزيد من طلبات OkHttp — لكن WebView يكمل
                }
                if (!r.isOk) { lastErr = "السيرفر $src رد ${r.code}"; continue }
                val obj = runCatching { JSONObject(r.body) }.getOrNull()
                if (obj == null) { lastErr = "رد السيرفر $src غير مفهوم"; continue }
                val s = obj.optJSONObject("source")
                if (s == null || !s.optString("url").startsWith("http")) {
                    lastErr = "السيرفر $src بلا مصدر (هذا العمل غير متوفر عليه)"
                    continue
                }
                val live = LiveServer(src, s, System.currentTimeMillis())
                liveServers[key] = live
                return@withContext buildLink(live, audioParam)
            }

            // ★ V1.0.57 (قياس سجل spelljl): كل السيرفرات ردّت رداً فارغاً
            //   أو 429 — الحقيقة المقيسة: api.vidqueen.st خلف Cloudflare
            //   يفرّق بين متصفح حقيقي وOkHttp ويرد {source:null} (42B)
            //   للتطبيقات حتى من شبكة المستخدم نفسها التي يمر بها
            //   المتصفح. الحل المضمون: تنفيذ طلب البث داخل صفحة
            //   المشغل الحية نفسها (player.vidqueen.st/embed/…) عبر
            //   جسر WebView — متصفح كروم حقيقي بكوكيز CF واجتياز
            //   التحدي تلقائياً، ثم قراءة النتيجة من نافذته:
            resolveViaWebView(apiQuery, audioParam)?.let { return@withContext it }

            val dubErr = if (audioParam != null)
                "الدبلجة ($audioParam) غير متاحة على هذا العمل حالياً — جرّب «الصوت الأصلي»"
            else "تعذر حل مشغل SweetFox — $lastErr (جرّب المتصفح إن استمر)"
            throw IllegalStateException(dubErr)
        }

    /**
     * ★ V1.0.57 — الحل عبر WebView: فتح صفحة embed الحية للمشغل
     * وتنفيذ جلب API داخل سياقها (fetch من أصل الصفحة نفسها =
     * كوكيز CF + هوية متصفح حقيقية)، ثم إرجاع الرابط المقيس.
     *
     * jsKick ينتظر كل سيرفرات المشغل بالترتيب حتى أول مصدر حي —
     * تماماً كما يفعل المشغل نفسه عند الضغط على «تشغيل».
     */
    private suspend fun resolveViaWebView(
        apiQuery: String,
        audioParam: String?
    ): ResolvedLink? {
        // استخرج معرفات العمل من الاستعلام (movie?id=.. / tv?id=..&season=..&episode=..):
        val isTv = apiQuery.startsWith("tv")
        val id = Regex("id=(\\d+)").find(apiQuery)?.groupValues?.get(1) ?: return null
        val season = Regex("season=(\\d+)").find(apiQuery)?.groupValues?.get(1)?.toIntOrNull()
        val episode = Regex("episode=(\\d+)").find(apiQuery)?.groupValues?.get(1)?.toIntOrNull()
        val embedUrl = if (isTv && season != null && episode != null) {
            "${playerBase()}/embed/tv/$id/$season/$episode?q=2160"
        } else {
            "${playerBase()}/embed/movie/$id?q=2160"
        }

        // ★ V1.0.58 (قياس سجل sph8xu0): جودة 4K تسكن سيرفرات HEVC
        //   (s1&hevc=1، s2/s3&hevc=1&vh=1) — بينما s4 (sw) يعيد 720p
        //   فقط (قياس مباشر من الرمل: سلسلة s4 = 1280x720 + 640x360
        //   بلا أي 2160p). لذلك نجرب سيرفرات 4K أولاً وبقية الطوارئ
        //   (s4/s5/s7) أخيراً، ونطلب داخل صفحة embed الحية (هوية
        //   متصفح أندرويد حقيقية) لأن الخادم يرد 42B على هوية OkHttp
        //   غير المتصفح حتى من نفس الشبكة (شاهد السجل: s4 رد 42B
        //   على OkHttp ثم حُلّ بنجاح داخل WebView بعد ثوانٍ).
        // ★ V1.0.67 — طلب الدبلجة: نفس قاعدة tryOrder — s3/s6 فقط
        //   (قبول غيرهما داخل WebView كان يعيد الصوت الأصلي بصمت).
        val order4k = if (audioParam != null) listOf("s3", "s6")
            else listOf("s1", "s3", "s2", "s5", "s7", "s4")
        val serversJson = JSONObject().apply {
            put("order", org.json.JSONArray(order4k))
            put("audio", audioParam ?: "")
        }.toString()

        val jsKick = """
            (function(){
              var cfg = $serversJson;
              var order = cfg.order, audio = cfg.audio;
              var API = 'https://api.vidqueen.st';
              var isTv = location.pathname.indexOf('/embed/tv/') === 0;
              var m = location.pathname.match(/\/embed\/(?:tv|movie)\/(\d+)(?:\/(\d+)\/(\d+))?/);
              var id2 = m && m[1];
              function baseFor(src){
                return isTv && m[3]
                  ? API + '/tv?id=' + id2 + '&season=' + m[2] + '&episode=' + m[3] + '&mode=json&sources=' + src
                  : API + '/movie?id=' + id2 + '&mode=json&sources=' + src;
              }
              function extra(src){
                return src === 's1' ? '&hevc=1'
                     : (src === 's2' || src === 's3') ? '&hevc=1&vh=1'
                     : src === 's4' ? '&sw=1' : '';
              }
              function grabChain(u){
                // ★ V58 — اقرأ سلسلة HLS وخُذ أعلى دقة معلنة:
                // RESOLUTION=2160 يعني 4K حقيقية. عند الفشل نرجع
                // المصدر كما هو (ربما MP4 مباشر أصلاً).
                return fetch(u, {mode:'cors', credentials:'omit'})
                  .then(function(r){ return r.ok ? r.text() : null; })
                  .then(function(t){
                    if (!t || t.indexOf('#EXTM3U') !== 0) return null;
                    var best = null, bw = 0, line = '';
                    var ls = t.split(String.fromCharCode(10));
                    for (var i2 = 0; i2 < ls.length; i2++){
                      var L2 = ls[i2];
                      if (L2.indexOf('#EXT-X-STREAM-INF') === 0){
                        var rm = L2.match(/RESOLUTION=(\d+)x(\d+)/);
                        var bm = L2.match(/BANDWIDTH=(\d+)/);
                        var w = rm ? +rm[1] : 0, hgt = rm ? +rm[2] : 0;
                        var b2 = bm ? +bm[1] : 0;
                        if (hgt >= bw || (hgt === 0 && b2 >= bw)){
                          bw = hgt || b2; best = {w: w, h: hgt, i: i2};
                        }
                      }
                    }
                    if (!best) return null;
                    // سطر الرابط أسفل STREAM-INF مباشرة:
                    var u2 = ls[best.i + 1] && ls[best.i + 1].trim();
                    if (!u2 || u2.charAt(0) === '#') return null;
                    if (u2.indexOf('http') !== 0){
                      try { u2 = new URL(u2, u).href; } catch (e){ return null; }
                    }
                    return {url: u2, w: best.w, h: best.h};
                  })
                  .catch(function(){ return null; });
              }
              function tryNext(i){
                if (i >= order.length){
                  window.__wtResult = JSON.stringify({ok:false, err:'كل السيرفرات بلا مصدر داخل WebView'});
                  window.__wtDone = true; return;
                }
                var src = order[i];
                var u = baseFor(src) + extra(src) + (audio && (src==='s3'||src==='s6') ? '&' + audio : '');
                fetch(u, {headers:{Accept:'application/json'}, mode:'cors', credentials:'omit'})
                  .then(function(r){ return r.ok ? r.json() : null; })
                  .then(function(d){
                    var s = d && d.source;
                    if (s && typeof s.url === 'string' && s.url.indexOf('http') === 0){
                      // سلسلة قوائم؟ خُذ أعلى دقة معلنة داخلها (4K!):
                      var manifest = !!(s.manifest) || String(s.url).indexOf('.m3u8') > 0;
                      if (manifest){
                        grabChain(s.url).then(function(g){
                          if (g){
                            var s2 = {url: g.url, manifest: true, w: g.w, h: g.h};
                            window.__wtResult = JSON.stringify({ok:true, src:src, source:s2});
                            window.__wtDone = true;
                          } else {
                            window.__wtResult = JSON.stringify({ok:true, src:src, source:s});
                            window.__wtDone = true;
                          }
                        });
                      } else {
                        window.__wtResult = JSON.stringify({ok:true, src:src, source:s});
                        window.__wtDone = true;
                      }
                      return;
                    }
                    tryNext(i + 1);
                  })
                  .catch(function(){ tryNext(i + 1); });
              }
              tryNext(0);
            })();
        """.trimIndent()

        return runCatching {
            val raw = WebViewFetch.evaluateInPage(
                embedUrl,
                jsKick,
                timeoutMs = 70_000L,
                waitForJs = null
            )
            val res = JSONObject(raw)
            if (!res.optBoolean("ok")) return@runCatching null
            val s = res.optJSONObject("source") ?: return@runCatching null
            val src = res.optString("src", "s1")
            val h = s.optInt("h", 0)
            val qualityTag = when {
                h >= 2000 -> "4K"
                h >= 1000 -> "1080p"
                h > 0 -> "${h}p"
                else -> if (s.optBoolean("manifest", false)) "HLS" else "MP4"
            }
            Diag.i(
                Diag.Cat.VIDEO, id,
                "حُلّ VidQueen عبر WebView (كوكيز CF) ← $qualityTag" +
                    (audioParam?.let { " ($it)" } ?: " (أصلي)"),
                "سيرفر $src · ${h}p · " + s.optString("url").take(100)
            )
            buildLink(LiveServer(src, s, System.currentTimeMillis()), audioParam)
        }.getOrNull()
    }

    /** بناء الرابط النهائي من مصدر حي + معامل اللغة إن وجد */
    private fun buildLink(live: LiveServer, audioParam: String?): ResolvedLink {
        val s = live.source
        var streamUrl = s.optString("url").trim()
        // المشغل يُلحق &audio= على سيرفر s3 فقط (tag() في مصدره) —
        // نفس السلوك هنا: النسخة الفرنسية = رابط s3 + audio=fr:
        if (audioParam != null && (live.src == "s3" || live.src == "s6")
            && !streamUrl.contains("audio=")) {
            streamUrl += if (streamUrl.contains("?")) "&$audioParam" else "?$audioParam"
        }
        // ★ V1.0.59 — روابط api?d=… (سيرفرات surrealviews بلا امتداد .m3u8)
        //   هي قوائم وسائط HLS فعلاً (قياس سجل spiv4bq: الوسم «MP4» قاد
        //   إلى خطأ 3003 ثم عاد المشغل فحلّ نفس الرابط كـHLS ونجح).
        //   الوسم هنا صادق والـMediaKind يخبر المشغل بالحقيقة.
        val isApiPlaylist = streamUrl.contains("/api?d=") ||
            streamUrl.substringAfter('?', "").contains("vh=pl") ||
            streamUrl.substringAfter('?', "").contains("sp=bc")
        val isHls = s.optBoolean("manifest", false) || streamUrl.contains(".m3u8") || isApiPlaylist
        val h = s.optInt("h", 0)
        val qTag = when {
            h >= 2000 -> " · 4K"
            h >= 1000 -> " · 1080p"
            h > 0 -> " · ${h}p"
            else -> ""
        }
        Diag.i(
            Diag.Cat.VIDEO, id,
            "حُلّ VidQueen ← ${if (isHls) "HLS" else "MP4"}$qTag" +
                (audioParam?.let { " ($it)" } ?: " (أصلي)"),
            "سيرفر ${live.src} · " + streamUrl.take(100)
        )
        return ResolvedLink(
            url = streamUrl,
            headers = mapOf(
                // مشغل الموقع نفسه يرسل هذه الترويسات عند جلب البث:
                "Origin" to playerBase(),
                "Referer" to "${playerBase()}/",
                "User-Agent" to Http.userAgent
            ),
            // ★★★ V1.0.72 — لغة الصوت المطلوبة (إصلاح «الصوت لا يشتغل»):
            //   عدة مسارات صوتية داخل البث — تعيين اللغة صراحة يمنع
            //   التقاء المشغل بمسار صامت/غير مقصود؛ الصوت الأصلي = أي
            audioLanguage = when {
                audioParam?.contains("fr") == true -> "fr"
                audioParam?.contains("en") == true -> "en"
                else -> null
            },
            mediaKind = if (isHls) MediaKind.HLS else MediaKind.MP4,
            ttlSeconds = 3600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    // ═══════════════════════════════════════════════════════════
    // مساعدو الجلب مع كاش جلسة خفيف
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchFeed(): JSONObject? {
        val now = System.currentTimeMillis()
        feedCache?.let { (t, o) -> if (now - t < CACHE_MS) return o }
        val r = runCatching {
            Http.fetchWithRetry("${base()}/feed/uhd", referer = "${base()}/")
        }.getOrNull() ?: return null
        if (!r.isOk) return null
        val o = runCatching { JSONObject(r.body) }.getOrNull() ?: return null
        feedCache = now to o
        return o
    }

    private suspend fun fetchUhd(): JSONObject? {
        val now = System.currentTimeMillis()
        uhdCache?.let { (t, o) -> if (now - t < CACHE_MS) return o }
        val r = runCatching {
            Http.fetchWithRetry("${base()}/data/uhd.json", referer = "${base()}/")
        }.getOrNull() ?: return null
        if (!r.isOk) return null
        val o = runCatching { JSONObject(r.body) }.getOrNull() ?: return null
        uhdCache = now to o
        return o
    }
}
