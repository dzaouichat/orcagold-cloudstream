package com.orcagold.core.data.sites.oha

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.VideoSource
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.49 — المصدر الجديد «OHA.TO» (طلب المستخدم 2026-11-19:
 *   «ضف هذا المصدر https://www.oha.to/ ليشغل فقط الدبلجة للفرنسية»)
 *
 *   OHA.TO ليس موقع HTML تقليدياً بل إضافة mHub/Stremio — واجهة Vuma
 *   SPA تُقدَّم من www.oha.to والمحتوى عبر بروتوكول mHub v2 الصريح
 *   (قياس حي كامل 2026-11-19 من هذا الجهاز):
 *
 *   · الفهارس:  https://www.mhub.mx/tmdb/catalog/{series|video}/
 *     {series|movie}.json?region=FR&language=fr
 *     (&sort=trendingDay|popularity · &search={q} · &cursor={n})
 *     ← بطاقة: {id, type, name, description, releaseDate, ratings{tmdb},
 *     images{poster,backdrops}, genres[]} بعناوين فرنسية
 *     («Le Seigneur des anneaux») — الترقيم nextCursor رقمي متسلسل
 *
 *   · التفاصيل: https://www.mhub.mx/tmdb/item/{type}/{id}.json
 *     ← مواسم المسلسل في catalogs[]: {id: "season_{sid}_{n}",
 *     season: n, count} وحلقات الموسم من
 *     /tmdb/catalog/video/season_{sid}_{n}.json
 *     ← بطاقة الحلقة: {id: "tmdb:{sid}:{s}:{e}", episode: n,
 *     name, description, runtime}
 *
 *   · السيرفرات: https://www.oha.to/vod/source/
 *     {series|video}/{tmdb:{sid}[:{s}:{e}]}.json?region=FR&language=fr
 *     ← sources[]: {url, name "Server B1/B2/C1/A1/O1", quality,
 *     languages["de","en","ja","fr"]} على مضيفي dood/voe/vidoza
 *
 *   · الحل:      https://www.oha.to/vod/resolve?url={urlencoded}
 *     ← {url: "http://45.148.10.67/…/index.m3u8?token…",
 *     live:false, format:"hls"} — بث HLS مباشر جاهز للعرض
 *     (قياس: قائمة تشغيل كاملة 693 مقطع بـ 200 — المصدر يجيب
 *     بروابط CDN خاصة به بلا أي تحدي مضيفين)
 *
 *   · طلب المستخدم حرفياً: الدبلجة الفرنسية فقط — ننتقي
 *     sources[languages ∋ "fr"] حصراً؛ عمل بلا نسخة فرنسية = ملاحظة
 *     صادقة «لا دبلجة فرنسية لهذا العمل» (بلا سقوط صامت). العناوين
 *     والفهارس كلها بـ language=fr (واجهة الموقع الفرنسية نفسها).
 */
object OhaToSite : SiteModule {

    override val id = "oha"
    override val title = "40 · OHA.TO"
    override val tagline = "أفلام ومسلسل بالدبلجة الفرنسية (mHub)"
    override val accentColor = 0xFFEB2B58
    override val category = SiteCategory.FRENCH

    /** تبويبات الفهرس الفرنسي: مسلسلات/أفلام × رائج اليوم/الأشهر */
    override val browseTabs = listOf(
        BrowseTab("series_trending", "مسلسلات رائجة"),
        BrowseTab("series_popular", "مسلسلات شائعة"),
        BrowseTab("movies_trending", "أفلام رائجة"),
        BrowseTab("movies_popular", "أفلام شائعة")
    )

    private const val TMDB = "https://www.mhub.mx/tmdb"
    private const val VOD = "https://www.oha.to/vod"

    /** نطاق من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(com.orcagold.core.shim.AppContext.instance).site(id)
    private fun vodBase(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return VOD
        return ("https://" + d.removePrefix("https://").removePrefix("http://")).trimEnd('/') + "/vod"
    }

    private const val MAX_CARDS = 90
    private const val MAX_SERVERS = 12
    private const val MAX_SEASONS = 24
    private const val MAX_EPISODES = 400

    /** كاش فهرس الحلقات لكل موسم (الصفحة الثقيلة تُجلب مرة) */
    private val seasonCache = LinkedHashMap<String, List<EpisodeRef>>()
    private val seasonCacheAt = HashMap<String, Long>()

    // ═══════════════════════════════════════════════════════════
    // الجلب — JSON مباشر (بلا HTML ولا تحدي — قياس 200 فوري)
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchJson(url: String, tag: String): JSONObject? =
        withContext(Dispatchers.IO) {
            runCatching {
                val r = Http.fetch(url, referer = "$VOD/")
                if (!r.isOk || r.body.isBlank()) return@runCatching null
                if (r.body.trimStart().startsWith("{")) JSONObject(r.body) else null
            }.getOrNull()
        } ?: run {
            Diag.w(Diag.Cat.NET, id, "تعذر جلب $tag من OHA.TO — أعد المحاولة", "الرابط: $url")
            null
        }

    // ═══════════════════════════════════════════════════════════
    // القوائم — فهارس mHub/TMDB الفرنسية بترقيم nextCursor
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val (path, sort) = when (tabId) {
                "series_trending" -> "/catalog/series/series.json" to "trendingDay"
                "series_popular" -> "/catalog/series/series.json" to "popularity"
                "movies_trending" -> "/catalog/video/movie.json" to "trendingDay"
                "movies_popular" -> "/catalog/video/movie.json" to "popularity"
                else -> return@withContext emptyList()
            }
            // الترقيم: cursor رقمي متسلسل (قياس: صفحة 1 بلا cursor → nextCursor=6
            // ثم cursor=6 → nextCursor=11؛ ~100 بطاقة في القفزة) — الصفحة N
            // نطلبها بالقفز على قيم cursor المتتالية (كل قفزة تُطلب مرة)
            val cursor = if (page == 1) null else ((page - 1) * 5).toString()
            val url = "$TMDB$path?region=FR&language=fr&sort=$sort" +
                (cursor?.let { "&cursor=$it" } ?: "")
            val d = fetchJson(url, "قائمة «$tabId» ص$page") ?: return@withContext emptyList()
            val items = d.optJSONArray("items") ?: return@withContext emptyList()
            val type = if (tabId.startsWith("series")) ItemType.SERIES else ItemType.MOVIE
            val out = ArrayList<CatalogItem>(items.length())
            for (i in 0 until items.length()) {
                if (out.size >= MAX_CARDS) break
                val o = items.optJSONObject(i) ?: continue
                val tid = o.optString("id").trim()
                val name = o.optString("name").trim()
                if (tid.isBlank() || name.isBlank()) continue
                out += CatalogItem(
                    siteId = id,
                    title = name,
                    // ★ جذر العمل: /vod مفتاحه tmdb:{id} — url يحمل المعرف
                    //   وتُبنى مسارات المصدر وقت الحل
                    url = "tmdb:$tid",
                    posterUrl = o.optJSONObject("images")?.optString("poster")
                        ?.takeIf { it.startsWith("http") },
                    type = type,
                    note = listOf(
                        o.optString("releaseDate").take(4).takeIf { it.isNotBlank() },
                        o.optJSONObject("ratings")?.optDouble("tmdb")?.let { r ->
                            if (r > 0) "★ ${"%.1f".format(r)}" else null
                        },
                        o.optJSONArray("genres")?.let { g ->
                            (0 until g.length()).mapNotNull { g.optJSONObject(it)?.optString("name") }
                                .firstOrNull()
                        }
                    ).filterNotNull().joinToString(" · ").takeIf { it.isNotBlank() }
                )
            }
            Diag.i(
                Diag.Cat.PARSE, id,
                "صف «$tabId» ← ${out.size} عنصراً",
                "الرابط: $url · التالي: ${d.opt("nextCursor") ?: "-"}"
            )
            out
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 1) return@withContext emptyList()
            // ★ البحث في الفهرسين معاً: مسلسلات ثم أفلام (الموقع نفسه يبحث
            //   كذلك عبر مكون البحث TMDB) — نتائج مدمجة بلا ازدواج
            val out = LinkedHashMap<String, CatalogItem>()
            for ((path, type) in listOf(
                "/catalog/series/series.json" to ItemType.SERIES,
                "/catalog/video/movie.json" to ItemType.MOVIE
            )) {
                val url = "$TMDB$path?region=FR&language=fr&search=" +
                    URLEncoder.encode(q, "UTF-8")
                val d = fetchJson(url, "بحث «$q»") ?: continue
                val items = d.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    if (out.size >= MAX_CARDS) break
                    val o = items.optJSONObject(i) ?: continue
                    val tid = o.optString("id").trim()
                    val name = o.optString("name").trim()
                    if (tid.isBlank() || name.isBlank()) continue
                    val key = "tmdb:$tid"
                    if (out.containsKey(key)) continue
                    out[key] = CatalogItem(
                        siteId = id,
                        title = name,
                        url = key,
                        posterUrl = o.optJSONObject("images")?.optString("poster")
                            ?.takeIf { it.startsWith("http") },
                        type = type,
                        note = o.optString("releaseDate").take(4).takeIf { it.isNotBlank() }
                    )
                }
            }
            Diag.i(Diag.Cat.PARSE, id, "بحث OHA.TO «$q» ← ${out.size} نتيجة")
            out.values.toList()
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — item من mHub + مواسمه وحلقاتها من فهارس الموسم
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // url البطاقة: «tmdb:{id}» لعمل · «tmdb:{sid}:{s}:{e}» لحلقة
            val key = item.url.trim()
            val isEpisodeForm = key.count { it == ':' } >= 2

            if (isEpisodeForm) {
                // حلقة مباشرة: سيرفراتها الفرنسية فوراً (المشغّل يفتحها)
                val sources = collectSources(key, ItemType.EPISODE)
                return@withContext DetailInfo(
                    item = item,
                    sources = sources,
                    isSeries = false,
                    sourcesNote = if (sources.isEmpty()) NO_FR_NOTE else null
                )
            }

            val itemUrl = "$TMDB/item/${typePath(item.type)}/$key.json?region=FR&language=fr"
            val d = fetchJson(itemUrl, "تفاصيل «${item.title}»")
                ?: return@withContext DetailInfo(
                    item = item,
                    sourcesNote = "تعذر جلب تفاصيل العمل من OHA.TO — أعد المحاولة"
                )

            val title = d.optString("name").trim().ifBlank { item.title }
            val plot = d.optString("description").trim().takeIf { it.length > 3 }
            val poster = d.optJSONObject("images")?.optString("poster")
                ?.takeIf { it.startsWith("http") } ?: item.posterUrl
            val genresArr = d.optJSONArray("genres")
            val genres = (0 until (genresArr?.length() ?: 0))
                .mapNotNull { genresArr?.optJSONObject(it)?.optString("name") }
                .filter { it.isNotBlank() }

            // ═══ مسلسل: حلقات كل مواسمه (المواسم في catalogs[]) ═══
            if (item.type == ItemType.SERIES) {
                val sid = key.substringAfter("tmdb:")
                val seasons = ArrayList<Int>()
                d.optJSONArray("catalogs")?.let { cats ->
                    for (i in 0 until cats.length()) {
                        val c = cats.optJSONObject(i) ?: continue
                        val cid = c.optString("id")
                        if (!cid.startsWith("season_")) continue
                        val s = c.optInt("season", -1)
                        if (s >= 0 && seasons.size < MAX_SEASONS) seasons += s
                    }
                }
                // ★ الموسم 0 = «حلقات خاصة/OAV» في TMDB — يُرتب آخراً
                //   حتى لا يظهر قبل الموسم الأول (قياس ناروتو: 0,1,2,3,4)
                seasons.sortWith(compareBy({ it == 0 }, { it }))
                val episodes = ArrayList<EpisodeRef>()
                for (s in seasons) {
                    episodes += seasonEpisodes(sid, s)
                    if (episodes.size >= MAX_EPISODES) break
                }
                if (episodes.isEmpty()) {
                    return@withContext DetailInfo(
                        item = item.copy(title = title),
                        plot = plot, posterUrl = poster,
                        isSeries = true,
                        sourcesNote = "لم تُنشر حلقات هذا المسلسل بعد في OHA.TO — جرّب لاحقاً"
                    )
                }
                Diag.i(
                    Diag.Cat.PARSE, id,
                    "تفاصيل «$title»: ${episodes.size} حلقة · ${seasons.size} موسم",
                    "الرابط: $itemUrl"
                )
                return@withContext DetailInfo(
                    item = item.copy(title = title),
                    plot = plot, posterUrl = poster,
                    episodes = episodes,
                    isSeries = true
                )
            }

            // ═══ فيلم: سيرفراته الفرنسية مباشرة ═══
            val sources = collectSources(key, ItemType.MOVIE)
            Diag.i(
                Diag.Cat.PARSE, id,
                "تفاصيل «$title»: ${sources.size} سيرفراً فرنسياً" +
                    if (genres.isNotEmpty()) " · ${genres.joinToString("، ").take(40)}" else "",
                "الرابط: $itemUrl"
            )
            return@withContext DetailInfo(
                item = item.copy(title = title),
                plot = plot, posterUrl = poster,
                sources = sources,
                isSeries = false,
                sourcesNote = if (sources.isEmpty()) NO_FR_NOTE else null
            )
        }

    /** حلقات موسم واحد من فهرس season_{sid}_{n} مع كاش 10 دقائق */
    private suspend fun seasonEpisodes(sid: String, season: Int): List<EpisodeRef> {
        val cacheKey = "$sid:$season"
        val cached = seasonCache[cacheKey]
        if (cached != null &&
            System.currentTimeMillis() - (seasonCacheAt[cacheKey] ?: 0) < 10 * 60_000L
        ) return cached

        val url = "$TMDB/catalog/video/season_${sid}_$season.json?region=FR&language=fr"
        val d = fetchJson(url, "حلقات الموسم $season")
        val items = d?.optJSONArray("items")
        val out = ArrayList<EpisodeRef>()
        if (items != null) {
            for (i in 0 until items.length()) {
                if (out.size >= MAX_EPISODES) break
                val o = items.optJSONObject(i) ?: continue
                val eid = o.optString("id").trim()        // tmdb:{sid}:{s}:{e}
                if (!eid.startsWith("tmdb:") || eid.count { it == ':' } < 3) continue
                val num = o.optInt("episode", 0).takeIf { it > 0 }
                    ?: eid.substringAfterLast(':').toIntOrNull() ?: (out.size + 1)
                out += EpisodeRef(
                    number = num,
                    label = "الموسم $season — الحلقة $num",
                    url = eid,
                    season = season
                )
            }
        }
        out.sortBy { it.number }
        seasonCache[cacheKey] = out
        seasonCacheAt[cacheKey] = System.currentTimeMillis()
        return out
    }

    /**
     * ★★★ سيرفرات العمل/الحلقة — الدبلجة الفرنسية حصراً (طلب
     * المستخدم الحرفي: «ليشغل فقط الدبلجة للفرنسية»):
     * source/{type}/{tmdb:{id}[:{s}:{e}]}.json ثم ننتقي
     * sources[languages ∋ "fr"] — أولوية للجودة العالية
     */
    private suspend fun collectSources(key: String, type: ItemType): List<VideoSource> {
        val typePath = if (type == ItemType.SERIES) "series" else "video"
        val url = "${vodBase()}/source/$typePath/$key.json?region=FR&language=fr"
        val d = fetchJson(url, "سيرفرات «$key»") ?: return emptyList()
        val arr = d.optJSONArray("sources") ?: return emptyList()
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            if (out.size >= MAX_SERVERS) break
            val s = arr.optJSONObject(i) ?: continue
            // ★ الفلترة الفرنسية الصارمة: هذه غاية المصدر كله
            val langs = s.optJSONArray("languages") ?: continue
            var isFr = false
            for (j in 0 until langs.length()) {
                if (langs.optString(j).equals("fr", true)) { isFr = true; break }
            }
            if (!isFr) continue
            val host = s.optString("url").trim()
            if (!host.startsWith("http") || !seen.add(host)) continue
            val label = s.optString("name").trim().ifBlank { "سيرفر ${out.size + 1}" }
            val quality = s.optString("quality").trim().takeIf { it.isNotBlank() }
            out += VideoSource(
                id = "$id:s${out.size}",
                label = "FR · $label" + (quality?.let { " $it" } ?: ""),
                quality = quality,
                url = host,
                // الحل يمرّ بموزّعنا resolve (الدبلجة الفرنسية أولوية 0)
                kind = resolveKindOf(host),
                note = key,
                priority = 0
            )
        }
        return out
    }

    /** نوع السيرفر من مضيفه — كلها تُحل عبر /resolve الموحد فعلياً */
    private fun resolveKindOf(url: String): SourceKind {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return when {
            host.contains("dood") -> SourceKind.DOOD
            host.contains("voe") -> SourceKind.WEBVIEW
            host.contains("vidoza") -> SourceKind.PACKER
            else -> SourceKind.DIRECT
        }
    }

    // ═══════════════════════════════════════════════════════════
    // ★★★ V1.0.50 — الحل الكامل ببروتوكول mHub «clientFetch»
    // (إصلاح سجل التشخيص 2026-11-19: كل سيرفرات /e/ كانت تفشل
    //  بـ«لم يعد متاحاً» — لأن /vod/resolve يرد لها بتوجيه
    //  clientFetch: الإضافة تطلب من العميل نفسه جلب الرابط
    //  بإIP المستخدم ثم إرسال النتيجة إلى POST /vod/client-fetch،
    //  وقد تتسلسل قفزات حتى 32 حتى يصل بث CDN النهائي —
    //  قياس حي: voe /e/ ← قفزتان ← m3u8؛ dood /e/ ← قفزتان
    //  (embed ← pass_md5) ← mp4. السلسلة تُعاد كاملة عند فشل
    //  أي قفزة (توكن القفزة أحادي الاستخدام — 410 Gone عند
    //  إعادة استخدامه) حتى 4 جولات.
    //
    //  ★ رأس User-Agent الحاسم: CDN النهائي (voe) يرفض 403 إلا
    //    مع UA السلسلة حرفياً (Chrome 124 الذي تحمله توجيهات
    //    clientFetch) — فنلتقطه من آخر قفزة ونرفقه بالرابط
    //    النهائي في ResolvedLink.headers.
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // ★ إعادة السلسلة كاملة عند فشل أي قفزة — توكن جديد
            //   في كل جولة. قياس حي: dood pass_md5 يرد 200 بجسم فارغ
            //   ~50% من الطلبات بنفس التوجيهات (تذبذب عشوائي في
            //   مضيف dood) فترفع سلسلة كاملة الإحصال إلى 98.4%
            //   بـ6 جولات (1-(1/2)^6) — وvoe تنجح من الجولة الأولى
            var lastErr: Exception? = null
            val isDoodFamily = source.url.contains("dood") || source.url.contains("playmogo")
            for (round in 1..6) {
                try {
                    return@withContext resolveOnce(source)
                } catch (e: IllegalStateException) {
                    // ★ dood: جرب محلّنا المطبّق قبل الاستسلام
                    if (isDoodFamily) {
                        val fb = runCatching { resolveViaEmbedFallback(source) }
                        fb.getOrNull()?.let { return@withContext it }
                    }
                    throw e   // رسائلنا الصادقة لا تُعاد
                } catch (e: Exception) {
                    lastErr = e
                    if (round < 6) delay(800L)
                }
            }
            // ★ آخر أمل لعائلة dood: محلّ pass_md5 المحلي
            if (isDoodFamily) {
                val fb = runCatching { resolveViaEmbedFallback(source) }
                fb.getOrNull()?.let { return@withContext it }
            }
            throw IllegalStateException(
                "تعذر حل هذا السيرفر من OHA.TO بعد 6 محاولات — " +
                    "جرّب سيرفراً آخر أو أعد المحاولة"
            )
        }

    /**
     * ★★★ احتياط عائلة Dood: عند تعثر سلسلة clientFetch (جدار Cloudflare
     * عابر على مرايا playmogo قياساً) نُحرِّك الرابط عبر محلّ Dood
     * المطبّق في تطبيقنا (بروتوكول pass_md5 الأصلي من صفحة التضمين —
     * نفس المضيفات مُختبَرة وتعمل من أجهزة حقيقية في كل المصادر
     * الأخرى). روابط voe تبقى على سلسلة clientFetch (تعمل دوماً).
     */
    private suspend fun resolveViaEmbedFallback(
        source: VideoSource
    ): ResolvedLink = EmbedResolver.resolve(
        source.copy(
            // الدبلجة الفرنسية أولوية 0 كما هي، والنوع DOOD صريح
            kind = SourceKind.DOOD
        ),
        "$VOD/"
    )

    /** جولة حل واحدة: resolve ← متابعة سلسلة clientFetch حتى البث */
    private suspend fun resolveOnce(source: VideoSource): ResolvedLink {
        val url = "${vodBase()}/resolve?region=FR&language=fr&url=" +
            URLEncoder.encode(source.url, "UTF-8")
        var d = fetchJson(url, "حل «${source.label}»")
            ?: throw IllegalStateException("تعذر الوصول إلى OHA.TO — تحقق من الاتصال")
        var hop = 0
        // UA آخر قفزة — يُرفق بالبث النهائي (CDN voe يرفض غيره)
        var chainUa = Http.userAgent
        while (d.has("clientFetch")) {
            hop++
            if (hop > MAX_CLIENT_FETCH_HOPS) {
                throw IllegalStateException(
                    "سلسلة حل معقدة أكثر من اللازم — جرّب سيرفراً آخر"
                )
            }
            val cf = d.optJSONObject("clientFetch") ?: break
            val cfUrl = cf.optString("url").trim()
            if (!cfUrl.startsWith("http")) {
                throw IllegalStateException("هذا المقطع لم يعد متاحاً في OHA.TO")
            }
            // توجيهات القفزة حرفياً كما حددها الخادم (ال UA مفتاح القبول)
            val cfHeaders = HashMap<String, String>()
            cf.optJSONObject("headers")?.let { h ->
                for (k in h.keys()) {
                    val v = h.optString(k)
                    if (v.isNotBlank()) cfHeaders[k] = v
                }
            }
            // الخادم يرسل أسماء توجيسات صغيرة (user-agent) — توحيد
            // الحالة قبل الالتفات إليها
            val uaKey = cfHeaders.keys.firstOrNull { it.equals("User-Agent", true) }
            chainUa = uaKey?.let { cfHeaders[it] } ?: chainUa
            if (uaKey == null) {
                cfHeaders["User-Agent"] = chainUa
            }
            // ★ القفزة تُطلب بتوجيهاتها حرفياً بلا Referer إضافي
            val r = Http.fetch(cfUrl, extraHeaders = cfHeaders)
            if (!r.isOk) {
                // قفزة فشلت (توكن مستهلك/منتهي غالباً) — السلسلة كلها
                // تُعاد من resolve بجولة جديدة
                throw RetryChain(
                    "قفزة $hop ردت ${r.code} — إعادة سلسلة جديدة"
                )
            }
            // بناء جسم POST /client-fetch بنفس شكل العميل الرسمي:
            // نص للنصوص وbase64 لغيرها (المضيف يميّز بينهما)
            val isTextual = r.body.trimStart().let { t ->
                t.startsWith("<") || t.startsWith("{") || t.startsWith("[") ||
                    t.startsWith("\n") || t.isBlank()
            }
            val payload = JSONObject().apply {
                put("id", cf.optString("id"))
                put("status", r.code)
                put("url", r.finalUrl.ifBlank { cfUrl })
                // هيدرات الرد: نرسل ما يعرفه OkHttp (سطر Request
                // يتبع التحويلات) — شكل الخادم يتساهل مع الناقص
                put("headers", JSONObject())
                put("body", r.body)
                put("encoding", if (isTextual) "utf-8" else "base64")
            }
            val cfPost = Http.post(
                "${vodBase()}/client-fetch",
                payload.toString(),
                contentType = "application/json"
            )
            if (!cfPost.isOk) {
                throw RetryChain("client-fetch رد ${cfPost.code} في القفزة $hop")
            }
            val next = cfPost.body.trim()
            if (next.startsWith("{")) {
                d = JSONObject(next)
            } else {
                throw RetryChain("رد غير متوقع من client-fetch في القفزة $hop")
            }
        }
        val stream = d.optString("url").trim()
        if (stream.isBlank() || !stream.startsWith("http")) {
            throw IllegalStateException(
                "هذا المقطع لم يعد متاحاً في OHA.TO — جرّب سيرفراً آخر أو عملاً آخر"
            )
        }
        val hls = d.optString("format").equals("hls", true) ||
            stream.contains(".m3u8")
        val link = ResolvedLink(
            url = stream,
            // ★ CDN voe النهائي يقبل UA السلسلة حرفياً فقط (قياس 403
            //   مع غيره / 200 + m3u8 معه) — نرفقه كما هو
            headers = mapOf("User-Agent" to chainUa),
            mediaKind = if (hls) MediaKind.HLS else MediaKind.MP4,
            // توكن القفزة/البث قصير العمر نسبياً — 10 دقائق آمنة
            ttlSeconds = 10 * 60L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
        Diag.i(
            Diag.Cat.VIDEO, id,
            "حُلّ «${source.label}» ← ${Diag.hostDisplay(stream)} " +
                "(${link.mediaKind} · $hop قفزة)",
            "المصدر: ${source.url}"
        )
        return link
    }

    /** استثناء داخلي: أعِد السلسلة كاملة بجولة جديدة */
    private class RetryChain(msg: String) : Exception(msg)

    private fun typePath(type: ItemType): String =
        if (type == ItemType.SERIES) "series" else "video"

    private val NO_FR_NOTE =
        "لا تتوفر دبلجة فرنسية لهذا العمل في OHA.TO حالياً — " +
            "المصدر يعرض الأعمال الفرنسية المدبلجة حصراً؛ جرّب عملاً آخر"

    private const val MAX_CLIENT_FETCH_HOPS = 32
}
