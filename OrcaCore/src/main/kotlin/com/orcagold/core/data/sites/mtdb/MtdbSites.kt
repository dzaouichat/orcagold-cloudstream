package com.orcagold.core.data.sites.mtdb

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.orcagold.core.data.sites.CloudflareGate
import java.net.URLEncoder

/**
 * ★★ v61 — المصدران 32 و33: قالب MTDb — قياس حي 2026-10-31
 *
 * الموقعان (إيجي ديد egydead.ca + إيجي بست egybest.la) يشغّلان نفس
 * التطبيق حرفياً (نفس حزمة main-ffa2cce8.js!) — منصة MTDb الشهيرة
 * بواجهة JSON نظيفة مفتوحة على المسار /api/v1/:
 *
 *  - القوائم:   GET /api/v1/titles?perPage=N&page=N → pagination.data[]
 *    (id, name, type, is_series, poster, year, description…)
 *  - البحث:     GET /api/v1/search/{q} → results[] بنفس الحقول
 *  - التفاصيل:  GET /api/v1/titles/{id} → title + title.videos[] (سيرفرات
 *    الفيلم: name, src=رابط المضيف, type, quality) + seasons.data[]
 *    (id, number, episodes_count) للمسلسلات
 *  - الحلقات:   GET /api/v1/titles/{id}/seasons/{n}/episodes →
 *    pagination.data[] (episode_number, name, poster, primary_video.id)
 *  - الفيديو:   GET /api/v1/videos/{vid} → video.src = رابط المضيف
 *    (قياس: egybestvid.com/embed-*.html — عائلة packer المعروفة)
 *
 * الجلسة: الواجهة تعمل مباشرة غالباً، لكنها ترد 401 أحياناً — بزيارة
 * الرئيسية أولاً تُحفظ كوكيز الجلسة في طبقة Http (التقاط تلقائي) فتعمل
 * كل النداءات اللاحقة — لذلك apiGet() يسخّن الجلسة عند أول رفض ويعيد
 * المحاولة مرة واحدة.
 *
 * البوسترات من image.tmdb.org بأحجام original — تُصغّر تلقائياً في الواجهة.
 */
open class MtdbTemplateSite(
    private val cfg: MtdbConfig
) : SiteModule {

    override val id: String = cfg.id
    override val title: String = cfg.title
    override val tagline: String = cfg.tagline
    override val accentColor: Long = cfg.accentColor

    override val browseTabs = listOf(
        BrowseTab("latest", "أحدث الإضافات"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات")
    )

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + rules.domain.ifBlank { cfg.domain }
    private fun home() = base() + "/"

    /** عنوان عمل في شكل مسار API (نفسه يستعمل url البطاقة) */
    private fun titleApi(id: Long) = base() + "/api/v1/titles/$id"

    /** سيرفر واحد من عنصر videos[] في JSON */
    private fun videoToSource(idx: Int, v: JSONObject): VideoSource? {
        val src = v.optString("src").trim()
        if (!src.startsWith("http")) return null
        val name = v.optString("name").trim().ifBlank { "سيرفر ${idx + 1}" }
        val quality = v.optString("quality").trim().takeIf { it.isNotBlank() }
        return VideoSource(
            id = "$id:v$idx",
            label = name,
            quality = quality,
            url = src,
            kind = EmbedResolver.kindOf(src),
            note = home()
        )
    }

    /** بطاقة من عنصر JSON (قوائم/بحث/حلقات) */
    private fun itemToCard(o: JSONObject): CatalogItem? {
        val tid = o.optLong("id")
        if (tid <= 0) return null
        val rawName = o.optString("name").trim()
        if (rawName.isBlank()) return null
        // نظّف الزوائد النمطية في أسماء MTDb: «HD - مترجم … فيلم»
        var title = rawName
            .replace(Regex("""^HD\s*-\s*"""), "")
            .replace(Regex("""\s*(مترجم|مدبلج)\s*"""), " ")
            .replace(Regex("""\s*فيلم\s*$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val isSeries = o.optBoolean("is_series") || o.optString("type") == "series"
        val poster = o.optString("poster").takeIf { it.startsWith("http") }
        val year = o.optString("year").trim()
        return CatalogItem(
            siteId = id,
            title = title.ifBlank { rawName },
            url = titleApi(tid),
            posterUrl = poster,
            type = if (isSeries) ItemType.SERIES else ItemType.MOVIE,
            note = year.takeIf { it.isNotBlank() }
        )
    }

    // ═══════════════════════════════════════════════════════════
    // طبقة JSON مع تسخين الجلسة
    // ═══════════════════════════════════════════════════════════

    /**
     * GET JSON — ★★★ V1.0.113: عبر بوابة كلاودفلير (المصدر 13 ايجي
     * ديد كندا egydead.ca صار خلف تحدي Cloudflare 403 صارم — قياس
     * 2026-11-27: الرئيسية وAPI كلاهما «Just a moment…» من أي عميل
     * بلا جافاسكربت حقيقي؛ بوابة CloudflareGate تعبر بالمتصفح الخفي
     * من جهاز المستخدم الحقيقي ثم تمضي الطلبات مباشرة بالهوية
     * المحصودة). الجلب أولاً مباشرةً (سريع للنطاقات غير المحمية
     * مثل إيجي بست) والفشل/التحدي يهبط للبوابة.
     */
    private suspend fun apiGet(url: String): JSONObject {
        // (1) مباشر أولاً — كل النطاقات غير المحمية تمر فوراً
        val direct = runCatching {
            withContext(Dispatchers.IO) { Http.fetch(url, home()) }
        }.getOrNull()
        if (direct != null && direct.isOk && direct.body.trimStart().startsWith("{")) {
            return JSONObject(direct.body.trim())
        }
        // (2) 401/تحدي CF — سخّن الجلسة بزيارة الرئيسية ثم أعد مباشرة
        if (direct != null && direct.code == 401) {
            withContext(Dispatchers.IO) { runCatching { Http.fetch(home()) } }
            val r2 = runCatching {
                withContext(Dispatchers.IO) { Http.fetch(url, home()) }
            }.getOrNull()
            if (r2 != null && r2.isOk && r2.body.trimStart().startsWith("{")) {
                return JSONObject(r2.body.trim())
            }
        }
        // (3) ★ البوابة — تسخين بالرئيسية فقط: المتصفح الخفي من جهاز
        //     المستخدم يجتاز التحدي ويحصد الهوية (UA + cf_clearance)
        //     لطبقة Http، ثم يُعاد الجلب المباشر — لا يُجلب الـJSON عبر
        //     البوابة نفسها لأن مكتشف الحجب يستهدف صفحات HTML الضخمة
        //     وقد يُسقط ردود JSON الصحيحة (قياس: قوائم 40 عملاً)
        val domain = java.net.URI(base()).host ?: cfg.domain
        val warmed = runCatching { CloudflareGate.warm(domain, id, home()) }.getOrDefault(false)
        if (warmed) {
            val retry = runCatching {
                withContext(Dispatchers.IO) { Http.fetch(url, home()) }
            }.getOrNull()
            if (retry != null && retry.isOk && retry.body.trimStart().startsWith("{")) {
                return JSONObject(retry.body.trim())
            }
        }
        throw IllegalStateException(
            "تعذر الوصول لواجهة $title خلف حماية Cloudflare " +
                "(HTTP ${direct?.code} — أعد المحاولة بعد لحظات)"
        )
    }

    /** مصفوفة data من رد قائمة/حلقات */
    private fun dataOf(root: JSONObject): JSONArray {
        val pag = root.optJSONObject("pagination")
        val data = pag?.optJSONArray("data") ?: root.optJSONArray("data")
        return data ?: JSONArray()
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        // ★ v73 — قياس 2026-11-07 (طلب المستخدم: «المسلسلات لا تظهر في
        //   الرئيسية»): واجهة MTDb أضافت فلتر النوع الأصلي — المسار الخلاطة
        //   بلا type كان يرد 4/40 مسلسلات فقط (وأحياناً صفراً) فيبدو صف
        //   المسلسلات فارغاً. الآن type=series/type=movie مباشرة والترشيح
        //   المحلي يبقى شبكة أمان
        val typeParam = when (tabId) {
            "movies" -> "&type=movie"
            "series" -> "&type=series"
            else -> ""
        }
        val url = base() + "/api/v1/titles?perPage=40&page=$page" + typeParam
        val root = apiGet(url)
        val data = dataOf(root)
        val out = ArrayList<CatalogItem>(data.length())
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            val card = itemToCard(o) ?: continue
            val matches = when (tabId) {
                "movies" -> card.type == ItemType.MOVIE
                "series" -> card.type == ItemType.SERIES
                else -> true
            }
            if (matches) out.add(card)
        }
        return out
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val url = base() + "/api/v1/search/" + URLEncoder.encode(q, "UTF-8")
        val root = apiGet(url)
        val results = root.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<CatalogItem>(results.length())
        for (i in 0 until results.length()) {
            results.optJSONObject(i)?.let { o ->
                itemToCard(o)?.let { out.add(it) }
            }
        }
        // إسقاط تدريجي كما في سيما ناو (محركات MTDb صارمة أحياناً)
        if (out.isNotEmpty()) return out
        val words = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size > 1) {
            val first = words.first()
            val u2 = base() + "/api/v1/search/" + URLEncoder.encode(first, "UTF-8")
            val r2 = runCatching { apiGet(u2) }.getOrNull() ?: return emptyList()
            val res2 = r2.optJSONArray("results") ?: return emptyList()
            for (i in 0 until res2.length()) {
                res2.optJSONObject(i)?.let { o ->
                    itemToCard(o)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات والحلقات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        // رابط الحلقة: /api/v1/videos/{vid} → سيرفر واحد مباشر
        val vidMatch = Regex("""/api/v1/videos/(\d+)""").find(item.url)
        if (vidMatch != null) {
            return episodeDetail(item, vidMatch.groupValues[1].toLong())
        }
        val tid = Regex("""/api/v1/titles/(\d+)""").find(item.url)?.groupValues?.get(1)
            ?: throw IllegalStateException("رابط $title بلا معرف عمل")
        val root = apiGet(titleApi(tid.toLong()))
        val t = root.optJSONObject("title")
            ?: throw IllegalStateException("ورد JSON بلا عنوان العمل")

        val rawName = t.optString("name").trim()
        val title = rawName
            .replace(Regex("""^HD\s*-\s*"""), "")
            .replace(Regex("""\s*فيلم\s*$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim().ifBlank { item.title }
        val plot = t.optString("description").trim().takeIf { it.length > 10 }
        val poster = t.optString("poster").takeIf { it.startsWith("http") }
            ?: item.posterUrl
        val isSeries = t.optBoolean("is_series") || t.optString("type") == "series"

        // ---------- أفلام: السيرفرات من videos[] مباشرة ----------
        if (!isSeries) {
            val videos = t.optJSONArray("videos") ?: JSONArray()
            val sources = ArrayList<VideoSource>(videos.length())
            for (i in 0 until videos.length()) {
                videos.optJSONObject(i)?.let { v ->
                    videoToSource(sources.size, v)?.let { sources.add(it) }
                }
            }
            if (sources.isEmpty()) {
                throw IllegalStateException("لا سيرفرات لهذا العمل في $title — جرّب عملاً آخر")
            }
            return DetailInfo(
                item = item.copy(title = title, posterUrl = poster),
                plot = plot,
                posterUrl = poster,
                sources = sources,
                isSeries = false
            )
        }

        // ---------- مسلسلات: الحلقات من المواسم ----------
        val seasons = root.optJSONObject("seasons")?.optJSONArray("data")
            ?: JSONArray()
        val episodes = ArrayList<EpisodeRef>()
        for (s in 0 until seasons.length()) {
            val season = seasons.optJSONObject(s) ?: continue
            val sNum = season.optInt("number", s + 1)
            val epsRoot = runCatching {
                apiGet(base() + "/api/v1/titles/$tid/seasons/$sNum/episodes")
            }.getOrNull()
            val eps = epsRoot?.let { dataOf(it) } ?: JSONArray()
            for (e in 0 until eps.length()) {
                val ep = eps.optJSONObject(e) ?: continue
                val pv = ep.optJSONObject("primary_video") ?: continue
                val vId = pv.optLong("id")
                if (vId <= 0) continue
                val eNum = ep.optInt("episode_number", e + 1)
                val eName = ep.optString("name").trim()
                episodes.add(
                    EpisodeRef(
                        number = eNum,
                        label = if (eName.isNotBlank()) eName else "الحلقة $eNum",
                        url = base() + "/api/v1/videos/$vId",
                        season = sNum
                    )
                )
            }
        }
        if (episodes.isEmpty()) {
            throw IllegalStateException("مسلسل بلا حلقات مسجلة في $title")
        }
        return DetailInfo(
            item = item.copy(title = title, posterUrl = poster),
            plot = plot,
            posterUrl = poster,
            episodes = episodes.sortedWith(
                compareBy({ it.season ?: 0 }, { it.number })
            ),
            sources = emptyList(),
            isSeries = true
        )
    }

    /** تفاصيل حلقة: جلب الفيديو الوحيد من /api/v1/videos/{vid} */
    private suspend fun episodeDetail(item: CatalogItem, vid: Long): DetailInfo {
        val root = apiGet(base() + "/api/v1/videos/$vid")
        val v = root.optJSONObject("video")
            ?: throw IllegalStateException("ورد JSON بلا فيديو للحلقة")
        val src = videoToSource(0, v)
            ?: throw IllegalStateException("الفيديو بلا رابط مضيف صالح")
        val name = v.optString("name").trim()
        return DetailInfo(
            item = item.copy(title = name.ifBlank { item.title }),
            plot = null,
            posterUrl = item.posterUrl,
            sources = listOf(src),
            isSeries = true
        )
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}

/** إعداد قالب MTDb */
data class MtdbConfig(
    val id: String,
    val title: String,
    val tagline: String,
    val accentColor: Long,
    val domain: String
)

/**
 * المصدر 32: إيجي ديد — egydead.ca
 * (المصدر التاريخي 17 عاد بطلب المستخدم — قياس API حي 2026-10-31:
 * البحث والقوائم والتفاصيل والفيديو كلها JSON 200)
 */
object EgyDeadSite : MtdbTemplateSite(
    MtdbConfig(
        id = "egydead",
        title = "13 · ايجي ديد كندا",
        tagline = "egydead.ca — منصة MTDb (مستقل تماماً عن ايجي ديد Tv11)",
        accentColor = 0xFFF97316,
        domain = "egydead.ca"
    )
)

/**
 * المصدر 33: إيجي بست — egybest.la
 * (نفس منصة MTDb حرفياً — نفس الحزمة main-ffa2cce8.js؛ الواجهة تحتاج
 * تسخين جلسة بالرئيسية أولاً (قياس: 401 قبلها و200 بعدها) — يتكفل
 * به apiGet تلقائياً)
 */
object EgyBestSite : MtdbTemplateSite(
    MtdbConfig(
        id = "egybest",
        title = "ايجي بست (احتياطي)",
        tagline = "إيجي بست — أفلام ومسلسلات",
        accentColor = 0xFF1E88E5,
        domain = "egybest.la"
    )
)
