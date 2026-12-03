package com.orcagold.core.data.sites.vidiplay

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
 * ★★★ V1.0.94 — المصدر 55 (طلب المستخدم 2026-11-24: «ضف لي هذا المصدر
 * https://vidi-play1.pages.dev/home»): فيدي بلاي — مشاهدة وتحميل أفلام
 * ومسلسلات عربية وأجنبية وتركية وهندية وآسيوية والأنمي والكرتون.
 *
 * ▶ قياس حي كامل 2026-11-24 (فك index-Be-DVuDf.js 375KB):
 *  - الموقع SPA (React) بغلاف 8.6KB وبياناته كلها JSON ساكنة على
 *    12 مضيف pages.dev مستقلة (مقيسة 200 مباشرة بلا حماية):
 *      أفلام: arabic-movies-{1,2} (movies2) · foreign-movies{,-1..4}
 *      (data + movies2) · turkish/indian/asian/cartoon/classic (movies2)
 *      · marvel/dc (data) — عربية 565 مقيسة بالجزء الأول.
 *      مسلسلات: فهارس {name}-index.json + أجزاء {name}-{k}.json
 *      (foreign 4195 مقيساً · أجزاء 4 تصل 20.3MB).
 *  - بطاقات الأفلام: id/title/poster/year/vote_average/genres/story_ar
 *    + watch/download servers لكل فيلم (7+ سيرفرات مقيسة:
 *    1vid/Vk/Vidspeed/Uqload.is/Vidhideplus/Filemoon.sx/Hlswish).
 *  - الحلقات: watchServers + downloadServers كاملة من JSON مباشرة
 *    (قياس: مكانك في القلب 151 حلقة × 5 سيرفرات).
 *  - ★ التشغيل: نفس عائلة السيرفرات المقيسة في سيما العرب (المشترك
 *    v78-v94) — مستخرج jwplayer-pack السريع (1vid/Uqload/Vidspeed/
 *    Vidhideplus/Vidmoly/Hlswish) + مسارات EmbedResolver للبقية.
 *  - Supabase (zjhzwdujijnyyvejittu) للمفضلة/الحساب فقط — بيانات
 *    pages.dev تكفي للفهرسة والتشغيل بلا مصادقة.
 *
 * الترقيم: 55 — تسلسل متصل بلا فجوة (بعد 54 انمي دار).
 */
object VidiPlaySite : SiteModule {

    override val id = "vidiplay"
    override val title = "56 · فيدي بلاي"
    override val tagline = "أفلام ومسلسلات عربية وأجنبية وتركية وهندية وآسيوية وأنمي وكرتون"
    override val accentColor = 0xFF6D28D9L

    private const val D1 = "https://vidi-play-data.pages.dev"
    private const val D2 = "https://vidi-play-data-movies2.pages.dev"
    private const val SITE = "https://vidi-play1.pages.dev"
    private const val MUSIC = "https://vidi-music-data.pages.dev"
    private const val BOOKS = "https://vidi-play-data-books.pages.dev"
    private fun host(n: Int) = "https://vidi-play-data-$n.pages.dev"

    /** تعريف قسم: مسار الفهرس + مسارات الأجزاء (للمسلسلات) */
    private data class CatDef(
        val id: String,
        val label: String,
        val isSeries: Boolean,
        val movieFiles: List<String> = emptyList(),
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
        add(BrowseTab("anime", "أنمي"))
        add(BrowseTab("cartoon", "كرتون"))
    }

    private val mobileUa by lazy { Http.androidChromeUa() }

    /** فهرس قسم — مخبأ بالذاكرة 10 دقائق */
    @Volatile
    private var cachedTab: String? = null
    @Volatile
    private var cachedList: List<CatalogItem>? = null
    @Volatile
    private var cachedAt: Long = 0L

    /** سقف أجزاء المسلسلات الضخمة (أضخم جزء مقيس 20.3MB — V79) */
    private const val PART_BODY_CAP = 24L * 1024L * 1024L

    /**
     * جلب JSON مع مسارات بديلة وسقف جسم مخصص (أجزاء المسلسلات
     * 6-20MB — القياس نفسه المعتمد منذ V79).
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
                    val t = org.json.JSONTokener(r.body).nextValue()
                    when (t) {
                        is JSONArray -> return@withContext t
                        is JSONObject -> return@withContext JSONArray().put(t)
                    }
                }
            }
            null
        }

    private fun catOf(tabId: String): List<CatDef> = cats.filter { c ->
        when (tabId) {
            "movies" -> !c.isSeries
            "series" -> c.isSeries && c.id !in listOf("series-anime")
            "anime" -> c.id == "series-anime"
            "cartoon" -> c.id == "movies-cartoon"
            "music", "books" -> false // لها جلب خاص أدناه
            "all" -> true
            else -> c.id == tabId
        }
    }

    private fun alts(host: String, name: String): List<String> =
        listOf("$host/data/$name.json", "$host/$name.json")

    private suspend fun loadCat(cat: CatDef): JSONArray? {
        if (cat.isSeries) {
            val h = cat.seriesHost!!
            val n = cat.seriesName!!
            var idx = fetchJson(listOf("$h/data/$n-index.json", "$h/$n-index.json"), 8L * 1024 * 1024)
            if (idx != null) return idx
            // fallback: نبني من الأجزاء بلا حلقات (كما يفعل index JS نفسه)
            val out = JSONArray()
            for (k in 1..cat.seriesParts) {
                val a = fetchJson(alts(h, "$n-$k"), PART_BODY_CAP) ?: continue
                for (i in 0 until a.length()) {
                    val s = a.optJSONObject(i) ?: continue
                    val clean = JSONObject()
                    for (key in listOf("id", "seriesTitle", "cleanTitle", "season",
                        "category", "categoryLabel", "poster", "story", "totalEpisodes", "part")) {
                        if (s.has(key)) clean.put(key, s.get(key))
                    }
                    out.put(clean)
                }
            }
            return if (out.length() > 0) out else null
        }
        val out = JSONArray()
        for (f in cat.movieFiles) {
            val a = fetchJson(listOf(f), 8L * 1024 * 1024) ?: continue
            for (i in 0 until a.length()) out.put(a.get(i))
        }
        return if (out.length() > 0) out else null
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (tabId == "music") return musicList(page)
        if (tabId == "books") return booksList(page)
        if (page > 1) return emptyList()
        // «الكل» = عينة تمثيلية (الأقسام الـ17 معاً ثقيلة)
        val targets = if (tabId == "all")
            listOf(cats[0], cats[9], cats[14]) else catOf(tabId)
        if (targets.isEmpty()) return emptyList()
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
            "تعذر جلب بيانات فيدي بلاي — تحقق من الاتصال ثم أعد المحاولة"
        )
        val list = out.values.toList()
        cachedTab = tabId
        cachedList = list
        cachedAt = System.currentTimeMillis()
        return list
    }

    /** بطاقة مسلسل: url اصطناعي يحمل القسم والجزء والمعرف */
    private fun seriesCard(o: JSONObject, cat: CatDef): CatalogItem? {
        val sid = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        val clean = o.optString("cleanTitle").ifBlank { o.optString("seriesTitle") }
        if (clean.isEmpty()) return null
        val season = o.optString("season", "")
        val title = if (season.isNotBlank()) "$clean - $season" else clean
        val total = o.optInt("totalEpisodes", 0)
        return CatalogItem(
            siteId = id,
            title = title,
            url = "vidiplay://s/${cat.id}/${o.optInt("part", 1)}/$sid",
            posterUrl = o.optString("poster").takeIf { it.startsWith("http") },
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
            url = "vidiplay://m/${cat.id}/${o.optString("id")}",
            posterUrl = poster,
            type = ItemType.MOVIE,
            note = note.ifBlank { null }
        )
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val fromCatalog = runCatching { list("all", 1) }.getOrDefault(emptyList())
        // الأغاني والكتب (بيانات خفيفة — نجلبها مع البحث دائماً)
        val songs = runCatching { musicList(1) }.getOrDefault(emptyList())
        val books = runCatching { booksList(1) }.getOrDefault(emptyList())
        return (fromCatalog + songs + books).filter { item ->
            terms.all { t -> item.title.contains(t, ignoreCase = true) }
        }.sortedByDescending { it.title.length }.take(120)
    }


    // ═══════════ V95: الأغاني (vidi-music-data · 7 أجزاء · مقيس) ═══════════
    //  البنية: [{id,n(الألبوم),i(غلاف),a:[{id,t,c,y,s:[{id,t,d,u(mp3)}],r,g}]}]
    //  الأغنية: s مصفوفة — u رابط mp3 مباشر (قياس 206 audio/mpeg من serv2.albumaty.com)

    private fun parseSongs(albums: JSONArray?): List<CatalogItem> {
        val out = ArrayList<CatalogItem>()
        if (albums == null) return out
        for (i in 0 until albums.length()) {
            val alb = albums.optJSONObject(i) ?: continue
            val albumName = alb.optString("n").trim()
            val cover = alb.optString("i").takeIf { it.startsWith("http") }
            val songs = alb.optJSONArray("a") ?: continue
            for (k in 0 until songs.length()) {
                val so = songs.optJSONObject(k) ?: continue
                val list = so.optJSONArray("s") ?: continue
                for (m in 0 until list.length()) {
                    val sg = list.optJSONObject(m) ?: continue
                    val u = sg.optString("u").takeIf { it.startsWith("http") } ?: continue
                    val t = sg.optString("t").ifBlank { so.optString("t") }
                    if (t.isBlank()) continue
                    out.add(
                        CatalogItem(
                            siteId = id,
                            title = t,
                            url = u,
                            posterUrl = cover,
                            type = ItemType.MOVIE,
                            note = albumName.ifBlank { "أغنية" }
                        )
                    )
                }
            }
        }
        return out
    }

    private suspend fun musicList(page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val out = ArrayList<CatalogItem>()
        for (k in 1..7) { // ts=7 مقيس في MusicPage chunk
            val arr = fetchJson(listOf("$MUSIC/music-$k.json"), 8L * 1024 * 1024) ?: continue
            out.addAll(parseSongs(arr))
        }
        if (out.isEmpty()) throw IllegalStateException(
            "تعذر جلب الأغاني — تحقق من الاتصال ثم أعد المحاولة"
        )
        return out
    }

    // ═══════════ V95: الكتب (vidi-play-data-books · 4 أجزاء · مقيس) ═══════════
    //  البنية: [{id,t(العنوان),a(المؤلف),p(غلاف),P(غلاف كبير),u(PDF مباشر),c(تصنيفات),s(ملخص),y(تاريخ)}]
    //  قياس: book-shadow.com PDF 206 application/pdf مباشرة.

    private fun parseBooks(books: JSONArray?): List<CatalogItem> {
        val out = ArrayList<CatalogItem>()
        if (books == null) return out
        for (i in 0 until books.length()) {
            val b = books.optJSONObject(i) ?: continue
            val t = b.optString("t").trim()
            val u = b.optString("u").takeIf { it.startsWith("http") } ?: continue
            if (t.isEmpty()) continue
            val author = b.optString("a").takeIf { it.isNotBlank() }
            out.add(
                CatalogItem(
                    siteId = id,
                    title = t,
                    url = u,
                    posterUrl = (b.optString("p").ifBlank { b.optString("P") })
                        .takeIf { it.startsWith("http") },
                    type = ItemType.MOVIE,
                    note = author
                )
            )
        }
        return out
    }

    private suspend fun booksList(page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val out = ArrayList<CatalogItem>()
        for (k in 1..4) { // Be=4 مقيس في useBookFavorites chunk
            val arr = fetchJson(listOf("$BOOKS/books-$k.json"), 8L * 1024 * 1024) ?: continue
            out.addAll(parseBooks(arr))
        }
        if (out.isEmpty()) throw IllegalStateException(
            "تعذر جلب الكتب — تحقق من الاتصال ثم أعد المحاولة"
        )
        return out
    }

    // ─── التفاصيل ───

    /** تفكيك url الاصطناعي (مسلسل: s/{cat}/{part}/{id}، فيلم: m/{cat}/{id}) */
    private fun partsOf(url: String): Triple<String, String, String>? {
        val mS = Regex("vidiplay://s/([a-z\\-]+)/(\\d+)/([^/]+)").find(url)
        if (mS != null) return Triple("s", mS.groupValues[1], mS.groupValues[3])
        val mM = Regex("vidiplay://m/([a-z\\-]+)/([^/]+)").find(url)
        if (mM != null) return Triple("m", mM.groupValues[1], mM.groupValues[2])
        return null
    }

    override suspend fun detail(item: CatalogItem): DetailInfo {

        // ★★★ V1.0.96 — أغنية أو كتاب برابط مباشر (V95 كانت تقول «رابط غير مفهوم»)
        if (item.url.startsWith("http")) {
            if (Regex("""\.pdf(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(item.url)) {
                return DetailInfo(
                    item = item, plot = null, posterUrl = item.posterUrl, isSeries = false,
                    episodes = emptyList(),
                    sources = listOf(
                        VideoSource(
                            id = "$id:book", label = "فيدي بلاي · كتاب PDF", quality = "كتاب",
                            url = item.url, kind = SourceKind.DIRECT, note = item.note
                        )
                    ),
                    sourcesNote = "يُفتح الكتاب بقارئ PDF المدمج في التطبيق: زر التشغيل يفتح الكتاب، وتنقّل بين الصفحات بالزرّين أسفل الشاشة"
                )
            }
            if (Regex("""\.(mp3|m4a|aac|ogg|opus|flac|wav)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(item.url)) {
                return DetailInfo(
                    item = item, plot = null, posterUrl = item.posterUrl, isSeries = false,
                    episodes = emptyList(),
                    sources = listOf(
                        VideoSource(
                            id = "$id:song", label = "فيدي بلاي · صوت مباشر", quality = "أغنية",
                            url = item.url, kind = SourceKind.DIRECT, note = item.note
                        )
                    ),
                    sourcesNote = "أغنية بصوت مباشر من قسم الأغاني في فيدي بلاي"
                )
            }
        }
        // الحلقة المحددة أولاً (سيرفراتها الكاملة من JSON — قياس)
        val epMatch = Regex("vidiplay://e/([a-z\\-]+)/(\\d+)/([^/]+)/(\\d+)").find(item.url)
        if (epMatch != null) {
            return episodeDetail(
                item, epMatch.groupValues[1], epMatch.groupValues[3],
                epMatch.groupValues[4].toInt(), epMatch.groupValues[2].toInt()
            )
        }
        val (kind, catId, objId) = partsOf(item.url)
            ?: return DetailInfo(item = item, sources = emptyList(), sourcesNote = "رابط غير مفهوم")
        val cat = cats.firstOrNull { it.id == catId }
            ?: return DetailInfo(item = item, sources = emptyList(), sourcesNote = "قسم غير معروف")

        if (kind == "m") {
            // ─── فيلم: السيرفرات من ملف القسم (+الأجنبية الخاصة) ───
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
            // الأفلام الأجنبية: روابطها قد تكون بملف foreign-movies.json
            // المشترك (قياس app.js) — مطابقة بـ id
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
            val sources = ArrayList<VideoSource>()
            (w + d).forEachIndexed { i, srv ->
                sources.add(
                    VideoSource(
                        id = "$id:sv$i",
                        label = srv.first,
                        quality = "سيرفر ${i + 1}",
                        url = srv.second,
                        kind = SourceKind.WEBVIEW,
                        note = "$SITE/home"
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
        // الجزء من url الاصطناعي يُجلب وحده بسقف 24MB (القياس V79)
        val h = cat.seriesHost!!
        val n = cat.seriesName!!
        val partOfUrl = Regex("vidiplay://s/[a-z\\-]+/(\\d+)/").find(item.url)
            ?.groupValues?.get(1)?.toIntOrNull() ?: 1
        var series: JSONObject? = null
        val order = (listOf(partOfUrl) + (1..cat.seriesParts).filter { it != partOfUrl })
            .filter { it in 1..cat.seriesParts }
        for (k in order) {
            val a = fetchJson(alts(h, "$n-$k"), PART_BODY_CAP) ?: continue
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (o.optString("id") == objId) { series = o; break }
            }
            if (series != null) break
        }
        val s = series ?: return DetailInfo(
            item = item, sources = emptyList(),
            sourcesNote = "تعذر جلب حلقات هذا المسلسل — تحقق من الاتصال ثم أعد المحاولة"
        )
        val eps = s.optJSONArray("episodes") ?: JSONArray()
        val episodes = ArrayList<EpisodeRef>()
        val seasonNum = Regex("الموسم\\s*(\\d+)").find(item.title)?.groupValues?.get(1)?.toIntOrNull()
        for (i in 0 until eps.length()) {
            val e = eps.optJSONObject(i) ?: continue
            val num = e.optInt("episodeNumber", i + 1)
            episodes.add(
                EpisodeRef(
                    number = num,
                    label = e.optString("title").ifBlank { "حلقة $num" },
                    url = "vidiplay://e/$catId/$partOfUrl/$objId/$i",
                    season = seasonNum
                )
            )
        }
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
                note = "$SITE/home"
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

    /** روابط سيرفرات الحلقة (watch أولاً ثم download) من JSON مباشرة */
    private suspend fun episodeServers(
        catId: String, seriesId: String, epIdx: Int, part: Int
    ): List<Pair<String, String>> {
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

        // ★ V1.0.96 — ملف صوتي مباشر: لا يحتاج تحليلاً ولا تحقّق سلسلة
        if (Regex("""\.(mp3|m4a|aac|ogg|opus|flac|wav)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(source.url)) {
            return@withContext ResolvedLink(
                url = source.url, headers = emptyMap(), mediaKind = MediaKind.OTHER,
                ttlSeconds = 86400L, resolvedAtEpochMs = System.currentTimeMillis(), canSeek = true
            )
        }
            val url = source.url
            // (أ) m3u8/mp4 مباشر أصلاً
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
            // (ب) مستخرج jwplayer-pack السريع (قياس عائلة البيانات نفسها)
            quickResolve(url)?.let { return@withContext it }
            // (ج) WebView الموزّع الموحد (Filemoon/Voe/Mixdrop/Vk/Dood…)
            EmbedResolver.resolve(source, source.note ?: "$SITE/home")
        }

    /**
     * ★ مستخرج HTTP مباشر بلا WebView (مقيس على عائلة البيانات نفسها):
     *  ① 1vid/Uqload/Vidspeed: packer قياسي — PackerUnpacker يفكها
     *    فنجد sources:[{file:"https://…master.m3u8?t=…"}].
     *  ② Vidhideplus: كائن links{hls2 m3u8, hls3 master.txt}.
     *  ③ Vidmoly: رابط m3u8 نصاً بالصفحة (file:).
     *  فحص حي probeMediaChain قبل التسليم.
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
        val candidates = LinkedHashSet<String>()
        Regex(""""hls2"\s*:\s*"(https?://[^"]+)"""").findAll(page).forEach { candidates.add(it.groupValues[1]) }
        Regex(""""hls3"\s*:\s*"(https?://[^"]+)"""").findAll(page).forEach { candidates.add(it.groupValues[1]) }
        Regex("""file\s*[:=]\s*["']?(https?://[^"'\s,}]+\.m3u8[^"'\s,}]*)""").findAll(page)
            .forEach { candidates.add(it.groupValues[1]) }
        Regex("""file\s*[:=]\s*["']?(https?://[^"'\s,}]+\.mp4[^"'\s,}]*)""").findAll(page)
            .forEach { candidates.add(it.groupValues[1]) }
        if (candidates.isEmpty()) return null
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
