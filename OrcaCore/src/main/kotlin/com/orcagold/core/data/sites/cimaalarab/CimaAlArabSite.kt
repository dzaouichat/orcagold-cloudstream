package com.orcagold.core.data.sites.cimaalarab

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
import com.orcagold.core.extract.PackerUnpacker
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * ★★★ V1.0.78 — المصدر 58 (طلب المستخدم 2026-11-22: «ضف هذا المصدر
 * الجديد https://cima-alarab.pages.dev/»): سيما العرب — أفلام
 * ومسلسلات عربية وأجنبية للمشاهدة والتنزيل.
 *
 * ▶ قياس حي كامل 2026-11-22 (كل مسار مقيس برمجياً):
 *  - الموقع قشرة SPA خفيفة (1KB) — كل بياناته JSON ساكنة على
 *    مضيفي pages.dev (نفس بيانات مشروع Vidi Play):
 *      أفلام: 9 أقسام (عربية/أجنبية/تركية/هندية/آسيوية/كرتون/
 *      كلاسيك/مارفل/DC) — مقيسة كلها 200:
 *        عربية 565+564 · أجنبية 2597 · تركية 88 · هندية 831 ·
 *        آسيوية 803 · كرتون 786 · كلاسيك 637 · مارفل 84 · DC 44
 *      مسلسلات: 8 أقسام (عربية 1794 · أجنبية 4195 · تركية 670 ·
 *        هندية 240 · آسيوية 1693 · أنمي 1058 · برامج 117 · مسرحيات 85)
 *    فهرس كل قسم: {host}/data/{name}-index.json (قياس) وكل مسلسل
 *    داخل أجزاء {host}/data/{name}-{k}.json بكل حلقاته وسيرفراتها.
 *  - بطاقات الأفلام: id/title/poster/year/vote_average/genres/
 *    story_ar + watch/download servers لكل فيلم.
 *  - ★★ الحلقات (قياس: مسلسل «اعمل ايه» 45 حلقة كل حلقة فيها
 *    watchServers[1vid/Hlswish/Vidhideplus/Listeamed/Vidspeed/
 *    Uqload/…] + downloadServers كاملة من JSON مباشرة!).
 *  - ★★★ التشغيل المباشر (مقيس بكل سيرفر):
 *      ① صفحات embed لسيرفرات jwplayer المضغوطة packer القياسي
 *        (1vid/Uqload/Vidspeed) — نفك الحزمة (PackerUnpacker) فنجد
 *        sources file m3u8 — قياس كامل: master 200 (جودات) +
 *        media 200 (177 مقطع TS) + مقطع TS 206 ✓.
 *      ② Vidhideplus: كائن links{hls2 m3u8, hls3 master.txt}
 *        داخل الحزمة (نفس عائلة StreamHG).
 *      ③ Vidmoly: رابط m3u8 نصاً بالصفحة (file:).
 *      ④ Filemoon/Voe/Mixdrop/Vk/Hlswish/Listeamed/Dood: مغطاة
 *        بمسارات EmbedResolver الموجودة (WEBVIEW/BYSE/DOOD…).
 *    الأفلام الأجنبية: روابطها بملف منفصل foreign-movies.json
 *    (قياس) — إن فشل جلبه نستخدم روابط القسم نفسها.
 *  - Supabase المخصص انتهت صلاحيته (401 مقيس) — بيانات pages.dev
 *    تكفي كاملة (الإضافات المخصصة قليلة أصلاً).
 *
 * الترقيم: 58 — تسلسل متصل بعد 57 (العربي بلس) كما يطالب
 * المستخدم دائماً («لا تنسى اريد ان يكون الترقيم صحيح»).
 */
object CimaAlArabSite : SiteModule {

    override val id = "cimaalarab"
    override val title = "35 · سيما العرب"
    override val tagline = "أفلام ومسلسلات عربية وأجنبية للمشاهدة والتنزيل"
    override val accentColor = 0xFF0F1B2BL

    private const val D1 = "https://vidi-play-data.pages.dev"
    private const val D2 = "https://vidi-play-data-movies2.pages.dev"
    private fun host(n: Int) = "https://vidi-play-data-$n.pages.dev"

    /** تعريف قسم: مسار الفهرس + مسارات الأجزاء (للمسلسلات) */
    private data class CatDef(
        val id: String,
        val label: String,
        val isSeries: Boolean,
        /** مسارات مرشحة لملف/ملفات القسم (أفلام) */
        val movieFiles: List<String> = emptyList(),
        /** مضيف المسلسلات + اسمه (data/{name}-index.json) */
        val seriesHost: String? = null,
        val seriesName: String? = null,
        val seriesParts: Int = 1
    )

    private val cats = listOf(
        CatDef("movies-ar", "أفلام عربية", false, movieFiles = listOf(
            "$D2/arabic-movies-1.json", "$D2/arabic-movies-2.json"
        )),
        CatDef("movies-en", "أفلام أجنبية", false, movieFiles = listOf(
            "$D1/foreign-movies-1.json", "$D1/foreign-movies-2.json",
            "$D1/foreign-movies-3.json", "$D2/foreign-movies-4.json"
        )),
        CatDef("movies-tr", "أفلام تركية", false, movieFiles = listOf("$D1/turkish-movies.json")),
        CatDef("movies-in", "أفلام هندية", false, movieFiles = listOf("$D2/indian-movies.json")),
        CatDef("movies-as", "أفلام آسيوية", false, movieFiles = listOf("$D2/asian-movies.json")),
        CatDef("movies-cartoon", "أفلام كرتون", false, movieFiles = listOf("$D2/cartoon-movies.json")),
        CatDef("movies-classic", "أفلام كلاسيك", false, movieFiles = listOf("$D2/classic-movies.json")),
        CatDef("movies-marvel", "أفلام مارفل", false, movieFiles = listOf("$D1/marvel-movies.json")),
        CatDef("movies-dc", "أفلام DC", false, movieFiles = listOf("$D1/dc-movies.json")),
        CatDef("series-ar", "مسلسلات عربية", true, seriesHost = host(2), seriesName = "arabic-series", seriesParts = 4),
        CatDef("series-en", "مسلسلات أجنبية", true, seriesHost = host(3), seriesName = "foreign-series", seriesParts = 4),
        CatDef("series-tr", "مسلسلات تركية", true, seriesHost = host(4), seriesName = "turkish-series", seriesParts = 4),
        CatDef("series-in", "مسلسلات هندية", true, seriesHost = host(5), seriesName = "hindi-series", seriesParts = 4),
        CatDef("series-as", "مسلسلات آسيوية", true, seriesHost = host(6), seriesName = "asian-series", seriesParts = 4),
        CatDef("series-anime", "أنمي", true, seriesHost = host(7), seriesName = "anime-series", seriesParts = 4),
        CatDef("series-tv", "برامج تلفزيونية", true, seriesHost = host(9), seriesName = "tv-shows", seriesParts = 3),
        CatDef("series-plays", "مسرحيات", true, seriesHost = host(10), seriesName = "plays", seriesParts = 1)
    )

    override val browseTabs = buildList {
        add(BrowseTab("all", "الكل"))
        add(BrowseTab("movies", "أفلام"))
        add(BrowseTab("series", "مسلسلات"))
    }

    private val mobileUa by lazy { Http.androidChromeUa() }

    /** فهرس قسم — مخبأ بالذاكرة 10 دقائق */
    @Volatile
    private var cachedTab: String? = null
    @Volatile
    private var cachedList: List<CatalogItem>? = null
    @Volatile
    private var cachedAt: Long = 0L

    /**
     * ★★★ V1.0.79 — جلب JSON مع مسارات بديلة + سقف جسم مخصص:
     *  قياس سجل sscix67 (V78): ملفات أجزاء المسلسلات الفعلية 6-20MB
     *  (المسجل 1.8MB = حجم gzip المضغوط) بينما سقف Http.fetch الافتراضي
     *  2MB كان يقصّها صامتاً فيفشل إعراب JSON → «0 حلقة · 0 سيرفر ·
     *  تعذر جلب حلقات هذا المسلسل». الحل: معلمة bodyCapBytes الجديدة
     *  (V79 في Http.fetch) بسقف 24MB لهذه الملفات (أضخم جزء مقيس
     *  20.3MB — foreign-series-1).
     */
    private suspend fun fetchJson(paths: List<String>, bodyCap: Long? = null): JSONArray? =
        withContext(Dispatchers.IO) {
            for (p in paths) {
                val r = runCatching {
                    Http.fetch(p, extraHeaders = mapOf("User-Agent" to mobileUa), timeoutSec = 90,
                        bodyCapBytes = bodyCap)
                }.getOrNull() ?: continue
                if (!r.isOk) continue
                runCatching {
                    val v = JSONTokenerValue(r.body)
                    if (v != null) return@withContext v
                }
            }
            null
        }

    /** سقف أجزاء المسلسلات الضخمة (أضخم جزء مقيس 20.3MB) */
    private const val PART_BODY_CAP = 24L * 1024L * 1024L

    private fun JSONTokenerValue(body: String): JSONArray? = runCatching {
        val t = org.json.JSONTokener(body).nextValue()
        when (t) {
            is JSONArray -> t
            is JSONObject -> JSONArray().put(t)
            else -> null
        }
    }.getOrNull()

    private fun catOf(tabId: String, series: Boolean?): List<CatDef> =
        cats.filter { c ->
            when {
                tabId == "movies" -> !c.isSeries
                tabId == "series" -> c.isSeries
                tabId == "all" -> series == null || c.isSeries == series
                else -> c.id == tabId
            }
        }

    private fun alts(host: String, name: String): List<String> =
        listOf("$host/data/$name.json", "$host/$name.json")

    private suspend fun loadCat(cat: CatDef): JSONArray? {
        if (cat.isSeries) {
            val h = cat.seriesHost!!
            val n = cat.seriesName!!
            // ★ V79 — الفهرس بسقف 8MB (فهرس foreign المضغوط 1.6MB =
            //   ~5-6MB مفكوكاً؛ سقف 2MB كان يقصّه أيضاً)
            var idx = fetchJson(listOf("$h/data/$n-index.json", "$h/$n-index.json"), 8L * 1024 * 1024)
            if (idx != null) return idx
            // fallback: نبني من الأجزاء (قياس سلوك app.js نفسه)
            val parts = JSONArray()
            for (k in 1..cat.seriesParts) {
                val a = fetchJson(alts(h, "$n-$k"), PART_BODY_CAP) ?: continue
                for (i in 0 until a.length()) {
                    val s = a.optJSONObject(i) ?: continue
                    if (idx == null) idx = JSONArray()
                    // بلا حلقات في الفهرس (تُجلب عند التفاصيل)
                    val clean = JSONObject()
                    for (key in listOf("id", "seriesTitle", "cleanTitle", "season",
                        "category", "categoryLabel", "poster", "story", "totalEpisodes", "part")) {
                        if (s.has(key)) clean.put(key, s.get(key))
                    }
                    idx!!.put(clean)
                }
            }
            return idx
        }
        // أفلام: كل الملفات مدمجة (سقف 8MB — الملفات 1.9MB مضغوطة)
        val out = JSONArray()
        for (f in cat.movieFiles) {
            val a = fetchJson(listOf(f), 8L * 1024 * 1024) ?: continue
            for (i in 0 until a.length()) out.put(a.get(i))
        }
        return if (out.length() > 0) out else null
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        // «الكل» = أول قسمين تمثيلياً (فهارس الأقسام 17 كبيرة جداً معاً)
        val targets = if (tabId == "all") listOf(cats[0], cats[9]) else catOf(tabId, null)
        if (targets.isEmpty()) return emptyList()
        // مخبأ لقسم واحد فقط (أخف ذاكرة)
        if (cachedTab == tabId && cachedList != null &&
            System.currentTimeMillis() - cachedAt < 600_000L
        ) return cachedList!!

        val out = LinkedHashMap<String, CatalogItem>()
        for (cat in targets) {
            val arr = loadCat(cat) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val it = when {
                    cat.isSeries -> seriesCard(o, cat) ?: continue
                    else -> movieCard(o, cat) ?: continue
                }
                out[it.url] = it
            }
        }
        if (out.isEmpty()) throw IllegalStateException(
            "تعذر جلب بيانات سيما العرب — تحقق من الاتصال ثم أعد المحاولة"
        )
        val list = out.values.toList()
        cachedTab = tabId
        cachedList = list
        cachedAt = System.currentTimeMillis()
        return list
    }

    /** بطاقة مسلسل: url اصطناعي يحمل القسم والمعرف والجزء */
    private fun seriesCard(o: JSONObject, cat: CatDef): CatalogItem? {
        val sid = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        val clean = o.optString("cleanTitle").ifBlank { o.optString("seriesTitle") }
        if (clean.isEmpty()) return null
        val season = o.optString("season", "")
        val title = if (season.isNotBlank()) "$clean - $season" else clean
        val total = o.optInt("totalEpisodes", 0)
        val poster = o.optString("poster").takeIf { it.startsWith("http") }
        return CatalogItem(
            siteId = id,
            title = title,
            // url اصطناعي: cimaalarab://s/{catId}/{part}/{id}
            url = "cimaalarab://s/${cat.id}/${o.optInt("part", 1)}/$sid",
            posterUrl = poster,
            type = ItemType.SERIES,
            note = if (total > 0) "$total حلقة" else o.optString("categoryLabel").ifBlank { null }
        )
    }

    private fun movieCard(o: JSONObject, cat: CatDef): CatalogItem? {
        val title = o.optString("title").trim()
        if (title.isEmpty()) return null
        val poster = (o.optString("posterTallUrl").ifBlank { o.optString("poster") })
            .takeIf { it.startsWith("http") }
        val year = o.optString("year").ifBlank { o.optString("release_date").take(4) }
        val rate = if (o.optDouble("vote_average", 0.0) > 0)
            "★ ${"%.1f".format(o.optDouble("vote_average"))}" else null
        val note = listOfNotNull(year.takeIf { it.isNotBlank() }, rate).joinToString(" · ")
        return CatalogItem(
            siteId = id,
            title = title,
            url = "cimaalarab://m/${cat.id}/${o.optString("id")}",
            posterUrl = poster,
            type = ItemType.MOVIE,
            note = note.ifBlank { null }
        )
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        // بحث محلي على القسم المخبأ؛ إن لم يوجد مخبأ نجلب «الكل»
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val all = list("all", 1)
        val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        return all.filter { item ->
            terms.all { t -> item.title.contains(t, ignoreCase = true) }
        }.sortedByDescending { it.title.length }.take(80)
    }

    // ─── التفاصيل ───

    /** تفكيك url الاصطناعي (مسلسل: s/{cat}/{part}/{id}، فيلم: m/{cat}/{id}) */
    private fun partsOf(url: String): Triple<String, String, String>? {
        val mS = Regex("cimaalarab://s/([a-z\\-]+)/(\\d+)/([^/]+)").find(url)
        if (mS != null) return Triple("s", mS.groupValues[1], mS.groupValues[3])
        val mM = Regex("cimaalarab://m/([a-z\\-]+)/([^/]+)").find(url)
        if (mM != null) return Triple("m", mM.groupValues[1], mM.groupValues[2])
        return null
    }

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // الحلقة المحددة تُعالج أولاً (سيرفراتها الكاملة — قياس)
        // ★ V79: نمط الحلقة e/{cat}/{part}/{id}/{idx} (واحتياط V78 بلا part)
        val epMatch = Regex("cimaalarab://e/([a-z\\-]+)/(\\d+)/([^/]+)/(\\d+)").find(item.url)
        if (epMatch != null) {
            return episodeDetail(
                item, epMatch.groupValues[1], epMatch.groupValues[3],
                epMatch.groupValues[4].toInt(), epMatch.groupValues[2].toInt()
            )
        }
        val epOld = Regex("cimaalarab://e/([a-z\\-]+)/([^/]+)/(\\d+)").find(item.url)
        if (epOld != null) {
            return episodeDetail(item, epOld.groupValues[1], epOld.groupValues[2],
                epOld.groupValues[3].toInt(), 1)
        }
        val (kind, catId, objId) = partsOf(item.url)
            ?: return DetailInfo(item = item, sources = emptyList(), sourcesNote = "رابط غير مفهوم")
        val cat = cats.firstOrNull { it.id == catId }
            ?: return DetailInfo(item = item, sources = emptyList(), sourcesNote = "قسم غير معروف")

        if (kind == "m") {
            // ─── فيلم: جلب السيرفرات من ملف القسم (+الأجنبية الخاصة) ───
            var w: List<Pair<String, String>> = emptyList()
            var d: List<Pair<String, String>> = emptyList()
            var story: String? = null
            val arr = loadCat(cat)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("id") != objId) continue
                    story = o.optString("story_ar").ifBlank { o.optString("story") }.ifBlank { null }
                    w = serversOf(o, "watch")
                    d = serversOf(o, "download")
                    break
                }
            }
            // ★ الأفلام الأجنبية: روابطها بملف منفصل (قياس app.js):
            // foreign-movies.json على D1/D2 — مطابقة بـ id
            if (cat.id == "movies-en" && w.isEmpty() && d.isEmpty()) {
                val links = fetchJson(listOf(
                    "$D1/foreign-movies.json", "$D1/data/foreign-movies.json",
                    "$D2/foreign-movies.json", "$D2/data/foreign-movies.json"
                ), 8L * 1024 * 1024)
                if (links != null) {
                    for (i in 0 until links.length()) {
                        val o = links.optJSONObject(i) ?: continue
                        if (o.optString("id") != objId) continue
                        w = serversOf(o, "watch")
                        d = serversOf(o, "download")
                        break
                    }
                }
            }
            // ★ سيرفرات الفيلم: مشاهدة أولاً ثم تنزيل (كل سيرفر
            //   حسب مضيفه — مستخرج quickResolve أو مسارات EmbedResolver)
            val sources = ArrayList<VideoSource>()
            (w + d).forEachIndexed { i, srv ->
                sources.add(
                    VideoSource(
                        id = "$id:sv$i",
                        label = srv.first,
                        quality = "سيرفر ${i + 1}",
                        url = srv.second,
                        kind = SourceKind.WEBVIEW,
                        note = "https://cima-alarab.pages.dev/"
                    )
                )
            }
            return DetailInfo(
                item = item,
                plot = story,
                posterUrl = item.posterUrl,
                isSeries = false,
                episodes = emptyList(),
                sources = sources,
                sourcesNote = if (sources.isEmpty())
                    "لا توجد روابط متاحة لهذا الفيلم حالياً" else null
            )
        }

        // ─── مسلسل: أجزاء القسم تحمل الحلقات كاملة (قياس) ───
        // ★★★ V1.0.79 — جذر سجل sscix67: الجزء محفوظ في url الاصطناعي
        //   (من الفهرس) فنجلب الجزء الصحيح الواحد فقط بسقف 24MB
        //   (القياس: أضخم جزء 20.3MB — foreign-series-1) بدل فتح
        //   الأجزاء الأربعة كلها؛ V78 كانت تفتش كل الأجزاء بسقف 2MB
        //   فيقصّ الجسم ويفشل الإعراب → «0 حلقة · 0 سيرفر».
        val h = cat.seriesHost!!
        val n = cat.seriesName!!
        // part من url الاصطناعي (s/{cat}/{part}/{id})
        val partOfUrl = Regex("cimaalarab://s/[a-z\\-]+/(\\d+)/").find(item.url)
            ?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val wantedSeries = objId
        var series: JSONObject? = null
        // الجزء المعلن أولاً ثم بقية الأجزاء احتياطاً (id قد ينتقل بين تحديثات)
        val order = (listOf(partOfUrl) + (1..cat.seriesParts).filter { it != partOfUrl })
            .filter { it in 1..cat.seriesParts }
        for (k in order) {
            val a = fetchJson(alts(h, "$n-$k"), PART_BODY_CAP) ?: continue
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (o.optString("id") == wantedSeries) {
                    series = o
                    break
                }
            }
            if (series != null) break
        }
        val s = series ?: return DetailInfo(
            item = item, sources = emptyList(),
            sourcesNote = "تعذر جلب حلقات هذا المسلسل — تحقق من الاتصال ثم أعد المحاولة"
        )
        val eps = s.optJSONArray("episodes") ?: JSONArray()
        val episodes = ArrayList<EpisodeRef>()
        // ★ الحلقات: لكل حلقة سيرفراتها كاملة من JSON مباشرة (قياس!)
        //   ووسم الموسم من عنوان البطاقة (المواسم بطاقات مستقلة
        //   بالفهرس — قياس: 46 عملاً متعدد المواسم ببطاقة لكل موسم)
        val seasonNum = Regex("الموسم\\s*(\\d+)").find(item.title)?.groupValues?.get(1)?.toIntOrNull()
        // الجزء من رابط البطاقة (من الفهرس) — يحفظ في روابط الحلقات
        // لتفتح الجزء الصحيح مباشرة عند حلها
        for (i in 0 until eps.length()) {
            val e = eps.optJSONObject(i) ?: continue
            val num = e.optInt("episodeNumber", i + 1)
            val epTitle = e.optString("title").ifBlank { "حلقة $num" }
            // url اصطناعي يحمل فهرس الحلقة داخل المسلسل (يُفك عند resolve)
            episodes.add(
                EpisodeRef(
                    number = num,
                    label = epTitle,
                    url = "cimaalarab://e/$catId/$partOfUrl/$objId/$i",
                    season = seasonNum
                )
            )
        }
        // سيرفر عام: مشاهدة عبر صفحة الموقع (WebView بنمط SPA — يحتاج نقرة يدوية)
        return DetailInfo(
            item = item,
            plot = s.optString("story").takeIf { it.isNotBlank() },
            posterUrl = item.posterUrl,
            isSeries = true,
            episodes = episodes,
            sources = emptyList(),
            sourcesNote = null
        )
    }

    /** تفاصيل حلقة: سيرفراتها الكاملة (قياس: watchServers JSON) */
    private suspend fun episodeDetail(
        item: CatalogItem,
        catId: String,
        seriesId: String,
        epIdx: Int,
        part: Int
    ): DetailInfo {
        val eServers = episodeServers(catId, seriesId, epIdx, part)
        val sources = eServers.mapIndexed { i, srv ->
            VideoSource(
                id = "$id:ep$i",
                label = srv.first,
                quality = "سيرفر ${i + 1}",
                url = srv.second,
                kind = SourceKind.WEBVIEW,
                note = "https://cima-alarab.pages.dev/"
            )
        }
        return DetailInfo(
            item = item,
            plot = null,
            posterUrl = item.posterUrl,
            isSeries = false,
            episodes = emptyList(),
            sources = sources,
            sourcesNote = if (sources.isEmpty())
                "لا توجد روابط لهذه الحلقة حالياً — جرّب حلقة أخرى" else null
        )
    }

    /** روابط سيرفرات الحلقة (watch أولاً ثم download) من JSON مباشرة
     *  ★ V79: الجزء المعلن أولاً بسقف 24MB ثم بقية الأجزاء احتياطاً */
    private suspend fun episodeServers(catId: String, seriesId: String, epIdx: Int, part: Int): List<Pair<String, String>> {
        val cat = cats.firstOrNull { it.id == catId } ?: return emptyList()
        val h = cat.seriesHost ?: return emptyList()
        val n = cat.seriesName ?: return emptyList()
        val order = (listOf(part) + (1..cat.seriesParts).filter { it != part })
            .filter { it in 1..cat.seriesParts }
        for (k in order) {
            val a = fetchJson(alts(h, "$n-$k"), PART_BODY_CAP) ?: continue
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (o.optString("id") != seriesId) continue
                val eps = o.optJSONArray("episodes") ?: continue
                val e = eps.optJSONObject(epIdx) ?: continue
                val watch = serversOf(e, "watch")
                val dl = serversOf(e, "download")
                return watch + dl.map { "تنزيل · ${it.first}" to it.second }
            }
        }
        return emptyList()
    }

    /** serversOf: (name, url) من مصفوفة watch/downloadServers */
    private fun serversOf(o: JSONObject, key: String): List<Pair<String, String>> {
        val arr = o.optJSONArray("${key}Servers") ?: o.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val name = s.optString("name").ifBlank { "سيرفر ${i + 1}" }
            val url = s.optString("url")
            if (url.startsWith("http")) out.add(name to url)
        }
        return out
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val url = source.url
            // (أ) m3u8/mp4 مباشر أصلاً (حل ناجح من المستخرج السريع)
            if (Regex("""\.(m3u8|mp4)(\?|$)""").containsMatchIn(url)) {
                return@withContext ResolvedLink(
                    url = url,
                    headers = emptyMap(),
                    mediaKind = if (url.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                    ttlSeconds = 3600L,
                    resolvedAtEpochMs = System.currentTimeMillis(),
                    canSeek = true
                )
            }
            // (ب) ★★★ مستخرج jwplayer-pack السريع (قياس: 1vid/Uqload/
            //     Vidspeed/Vidhideplus/Vidmoly — master+media+TS 206):
            //     جلب صفحة embed، فك الحزمة، التقاط m3u8، فحص حي، تسليم.
            quickResolve(url)?.let { return@withContext it }
            // (ج) WebView الموزّع الموحد (Filemoon/Voe/Mixdrop/Vk/Dood…)
            EmbedResolver.resolve(source, source.note ?: "https://cima-alarab.pages.dev/")
        }

    /**
     * ★★★ مستخرج HTTP مباشر بلا WebView (مقيس):
     *  ① صفحات 1vid/Uqload/Vidspeed (وvidspeed.org): packer قياسي
     *    eval(function(p,a,c,k,e,d)…) — PackerUnpacker يفكها فنجد
     *    sources:[{file:"https://…master.m3u8?t=…"}].
     *  ② Vidhideplus: كائن links{hls2 m3u8, hls3 master.txt} (عائلة
     *    StreamHG) — أفضيلة hls2 ثم hls3.
     *  ③ Vidmoly: رابط m3u8 نصاً (file:) بالصفحة الخام.
     *  فحص حي (probeMediaChain) قبل التسليم: أول سلسلة كاملة تعمل.
     */
    private suspend fun quickResolve(embedUrl: String): ResolvedLink? {
        val host = runCatching { java.net.URI(embedUrl).host?.lowercase() }.getOrNull()
            ?: return null
        val known = listOf("1vid", "uqload", "vidspeed", "vidhideplus", "vidmoly", "hlswish")
        if (known.none { host.contains(it) }) return null
        val r = withContext(Dispatchers.IO) {
            runCatching {
                Http.fetch(embedUrl, extraHeaders = mapOf("User-Agent" to mobileUa), timeoutSec = 25)
            }.getOrNull()
        } ?: return null
        if (!r.isOk || r.body.length < 200) return null
        var page = r.body
        if (PackerUnpacker.isPacked(page)) {
            page = PackerUnpacker.unpackAll(page) ?: page
        }
        // مرشحو m3u8/mp4 بالأفضيلة (hls2 ثم file: ثم أي m3u8)
        val candidates = LinkedHashSet<String>()
        Regex(""""hls2"\s*:\s*"(https?://[^"]+)"""").findAll(page).forEach { candidates.add(it.groupValues[1]) }
        Regex(""""hls3"\s*:\s*"(https?://[^"]+)"""").findAll(page).forEach { candidates.add(it.groupValues[1]) }
        Regex("""file\s*[:=]\s*["']?(https?://[^"'\s,}]+\.m3u8[^"'\s,}]*)""").findAll(page)
            .forEach { candidates.add(it.groupValues[1]) }
        Regex("""file\s*[:=]\s*["']?(https?://[^"'\s,}]+\.mp4[^"'\s,}]*)""").findAll(page)
            .forEach { candidates.add(it.groupValues[1]) }
        if (candidates.isEmpty()) return null
        // فحص السلسلة الكاملة (قياس الفجوة بين الفحص والتشغيل — نفس فلسفة
        // resolveStreamHg): أول رابط يعمل كاملاً (master→قائمة→مقطع) يفوز
        val referer = "https://$host/"
        for (u in candidates) {
            if (Http.probeMediaChain(u, emptyMap()).ok) {
                return ResolvedLink(
                    url = u, headers = emptyMap(),
                    mediaKind = if (u.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                    ttlSeconds = 3600L,
                    resolvedAtEpochMs = System.currentTimeMillis(),
                    canSeek = true
                )
            }
            if (Http.probeMediaChain(u, mapOf("Referer" to referer)).ok) {
                return ResolvedLink(
                    url = u,
                    headers = mapOf("Referer" to referer),
                    mediaKind = if (u.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                    ttlSeconds = 3600L,
                    resolvedAtEpochMs = System.currentTimeMillis(),
                    canSeek = true
                )
            }
        }
        return null
    }
}
