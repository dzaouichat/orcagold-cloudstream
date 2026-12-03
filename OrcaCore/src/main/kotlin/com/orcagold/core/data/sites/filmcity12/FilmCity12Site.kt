package com.orcagold.core.data.sites.filmcity12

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
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.53 — طلب المستخدم 2026-11-20: «ضف هذا المصدر
 *   https://new.filmcity12.com/» — مدينة الأفلام (المصدر 49):
 *   أفلام ومسلسلات أجنبية بترجمة عربية — SPA بـAPI JSON مخصص.
 *   قياس حي كامل قبل التنفيذ (2026-11-20):
 *
 *   1) الكتالوج: POST /api/ بـJSON:
 *      {queryType:"latest|tv|movie|popular|premium", page, limit:24}
 *      → Searchresults[] (كل عنصر: mov_num, mov_id, mov_Title,
 *       mov_Title_ar, mov_des_ar, mov_img(TMDb), mov_Year, mov_type,
 *       mov_imdb, premium_only, mov_url(رابط ياندكس!), mov_pre_url)
 *
 *   2) البحث: نفس POST بـ{queryType:"search", name:"…"} — والبحث
 *      الرقمي {queryType:"movieNumber", movNO:N} مباشر.
 *
 *   3) البث: mov_url = disk.yandex.com/i/{id} — يُحل عبر API
 *      ياندكس العام:
 *      GET cloud-api.yandex.net/v1/disk/public/resources/download
 *          ?public_key={mov_url}
 *      → {href:"https://downloader.disk.yandex.ru/…"} → 302 →
 *      mds.storage.yandex.net (MP4 قابل للبث — قياس حي:
 *      Range 0-2047 → 206 Partial Content، ISO MP4 v2، 1.2GB).
 */
object FilmCity12Site : SiteModule {

    override val id = "filmcity12"
    override val title = "32 · مدينة الأفلام"
    override val tagline = "أفلام ومسلسلات أجنبية مترجمة (MP4 مباشر)"
    override val accentColor = 0xFF0FB9EEL

    override val browseTabs = listOf(
        BrowseTab("latest", "الجديد"),
        BrowseTab("movie", "أفلام"),
        BrowseTab("tv", "مسلسلات"),
        BrowseTab("popular", "الأكثر مشاهدة"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "new.filmcity12.com" })

    /** واجهة ياندكس العامة لفك روابط disk.yandex.com → MP4 مباشر */
    private const val YANDEX_API =
        "https://cloud-api.yandex.net/v1/disk/public/resources/download"

    // ═══════════════════════════════════════════════════════════
    // الكتالوج — POST /api/ JSON
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val body = JSONObject()
                .put("queryType", tabId)
                .put("page", page)
                .put("limit", 24)
                .toString()
            val r = runCatching {
                Http.post("${base()}/api/", body, referer = "${base()}/")
            }.getOrNull() ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            val arr = runCatching {
                JSONObject(r.body).optJSONArray("Searchresults")
            }.getOrNull() ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>(arr.length())
            for (i in 0 until arr.length()) {
                itemOf(arr.optJSONObject(i) ?: continue)?.let { out += it }
                if (out.size >= 24) break
            }
            out
        }

    /** JSON عنصر → CatalogItem (الرقم mov_num هو مفتاح العمل) */
    private fun itemOf(o: JSONObject): CatalogItem? {
        val num = o.optInt("mov_num", 0)
        if (num <= 0) return null
        // العنوان العربي إن وُجد وإلا الأجنبي — ★ v54: قيمة JSON null في
        // optString تُرد نص "null" حرفياً على أندرويد → ننظّفها صراحة:
        val titleAr = cleanJsonString(o.optString("mov_Title_ar"))
        val title = titleAr.ifBlank { cleanJsonString(o.optString("mov_Title")) }
        if (title.isBlank()) return null
        val img = o.optString("mov_img").trim()
        val back = o.optString("mov_imgBack").trim()
        val poster = when {
            img.startsWith("http") -> img
            img.startsWith("/") -> "https://image.tmdb.org/t/p/w600_and_h900_bestv2$img"
            back.startsWith("http") -> back
            back.startsWith("/") -> "https://image.tmdb.org/t/p/w600_and_h900_bestv2$back"
            else -> null
        }
        val isTv = o.optString("mov_type") == "tv"
        return CatalogItem(
            siteId = id,
            title = title,
            // نمرر الرقم كمسار داخلي + نحتفظ بالرابط والجودة في note:
            url = "${base()}/#movie/$num",
            posterUrl = poster,
            type = if (isTv) ItemType.SERIES else ItemType.MOVIE,
            // البيانات الخام للتفاصيل (رابط ياندكس) تُعاد جلبها في detail:
            note = listOfNotNull(
                cleanJsonString(o.optString("mov_Year")).takeIf { it.isNotBlank() },
                cleanJsonString(o.optString("mov_imdb")).takeIf { it.isNotBlank() && it != "N/A" },
                if (o.optInt("premium_only", 0) == 1) "Premium" else null
            ).joinToString(" · ").ifBlank { null }
        )
    }

    /**
     * ★ v54 — تنظيف قيمة نصية من JSON: القيم المفقودة ترد من optString
     * على أندرويد النص "null" حرفياً (رصد حي: تفاصيل The Beast عرضت
     * العنوان «null») — نُسقطها نهائًا.
     */
    private fun cleanJsonString(v: String): String {
        val t = v.trim()
        return if (t == "null" || t == "NULL") "" else t
    }

    // ═══════════════════════════════════════════════════════════
    // البحث — POST {queryType:"search", name}
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 1) return@withContext emptyList()
            // البحث الرقمي مباشر، النصي عبر search:
            val body = if (q.all { it.isDigit() }) {
                JSONObject().put("queryType", "movieNumber")
                    .put("movNO", q.toIntOrNull() ?: 0)
                    .put("page", 1).put("limit", 24).toString()
            } else {
                JSONObject().put("queryType", "search")
                    .put("name", q)
                    .put("page", 1).put("limit", 24).toString()
            }
            val r = runCatching {
                Http.post("${base()}/api/", body, referer = "${base()}/")
            }.getOrNull() ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            val arr = runCatching {
                JSONObject(r.body).optJSONArray("Searchresults")
            }.getOrNull() ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>()
            for (i in 0 until arr.length()) {
                itemOf(arr.optJSONObject(i) ?: continue)?.let { out += it }
                if (out.size >= 24) break
            }
            out
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — movieNumber ← رابط ياندكس (ملف أو مجلد حلقات)
    // ★ v54: مسلسل ياندكس «/d/» مجلد (رصد حي: Silo → ZIP أرشيف كامل
    // ففشل المشغل 3003) — نفحص نوع المورد العام: ملف ← سيرفر واحد،
    // مجلد ← حلقة لكل ملف E*.mp4 فيه (رابط كل حلقة يحمل path=/E01.mp4).
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // ★ v54 — رابط حلقة داخلي #movie/{num}/ep/{n} يوجَّه
            // إلى تفاصيل الحلقة (ملف واحد من مجلد ياندكس):
            if (item.url.contains("/ep/")) {
                val num = item.url.substringAfter("#movie/").substringBefore('/').toIntOrNull()
                val epNum = item.url.substringAfter("/ep/").substringBefore('/').toIntOrNull()
                if (num != null && epNum != null) {
                    return@withContext detailEpisode(item, num, epNum)
                }
            }
            // رقم العمل من الرابط الداخلي #movie/{num}[/ep/{n}]:
            val num = item.url.substringAfter("#movie/").substringBefore('/').toIntOrNull()
                ?: throw IllegalStateException("رابط عمل مدينة الأفلام تالف — أعد المحاولة")
            val body = JSONObject().put("queryType", "movieNumber")
                .put("movNO", num)
                .put("page", 1).put("limit", 1).toString()
            val r = Http.post("${base()}/api/", body, referer = "${base()}/")
            if (!r.isOk) {
                throw IllegalStateException("تعذر جلب تفاصيل العمل من مدينة الأفلام")
            }
            val arr = runCatching {
                JSONObject(r.body).optJSONArray("Searchresults")
            }.getOrNull()
                ?: throw IllegalStateException("لم يرد الموقع بتفاصيل هذا العمل")
            val o = arr.optJSONObject(0)
                ?: throw IllegalStateException("العمل لم يعد متاحاً في مدينة الأفلام")

            val yandexUrl = o.optString("mov_url").trim()
            if (!yandexUrl.startsWith("http")) {
                throw IllegalStateException(
                    "لا يوجد ملف مشاهدة لهذا العمل حالياً — جرّب عملاً آخر"
                )
            }
            val desAr = cleanJsonString(o.optString("mov_des_ar"))
            val desEn = cleanJsonString(o.optString("mov_des"))
            val img = o.optString("mov_img").trim()
            val back = o.optString("mov_imgBack").trim()
            val poster = when {
                img.startsWith("http") -> img
                img.startsWith("/") -> "https://image.tmdb.org/t/p/w600_and_h900_bestv2$img"
                back.startsWith("http") -> back
                back.startsWith("/") -> "https://image.tmdb.org/t/p/w600_and_h900_bestv2$back"
                else -> item.posterUrl
            }
            val isTv = o.optString("mov_type") == "tv"
            val premium = o.optInt("premium_only", 0) == 1
            val labelSuffix = if (premium) " (Premium)" else ""

            // 1) هل رابط ياندكس ملفاً أم مجلداً؟ — فحص المورد العام:
            val isFolder = isYandexFolder(yandexUrl)
            if (!isFolder) {
                // ملف واحد (فيلم/حلقة مفردة) — سيرفر MP4 واحد كما كان:
                val sources = listOf(
                    VideoSource(
                        id = "filmcity12-$num",
                        label = "مدينة الأفلام · MP4$labelSuffix",
                        quality = "HD",
                        url = yandexUrl,
                        kind = SourceKind.DIRECT,
                        priority = 0
                    )
                )
                return@withContext DetailInfo(
                    item = item.copy(type = if (isTv) ItemType.SERIES else ItemType.MOVIE),
                    plot = desAr.ifBlank { desEn }.ifBlank { null },
                    posterUrl = poster,
                    episodes = emptyList(),
                    sources = sources,
                    isSeries = false
                )
            }

            // 2) مجلد ياندكس → حلقة لكل ملف mp4 فيه — رابط الحلقة
            //    داخلي: #movie/{num}/ep/{N} (يُفكّ في detail عند النقر):
            val files = yandexFolderFiles(yandexUrl)
            if (files.isEmpty()) {
                throw IllegalStateException(
                    "مجلد ياندكس لهذا العمل فارغ — جرّب عملاً آخر"
                )
            }
            val episodes = ArrayList<EpisodeRef>()
            files.forEachIndexed { idx, (name, size) ->
                // رقم الحلقة من اسم الملف E01/E02… أو الترتيب:
                val epNum = Regex("""[Ee](\d{1,3})""").find(name)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: (idx + 1)
                episodes += EpisodeRef(
                    number = epNum,
                    label = "الحلقة $epNum",
                    url = "${base()}/#movie/$num/ep/$epNum"
                )
            }
            episodes.sortBy { it.number }
            Diag.i(Diag.Cat.PARSE, id,
                "مجلد ياندكس ← ${episodes.size} حلقة (${files.joinToString { f -> f.first }})")
            DetailInfo(
                item = item.copy(type = ItemType.SERIES),
                plot = desAr.ifBlank { desEn }.ifBlank { null },
                posterUrl = poster,
                episodes = episodes,
                sources = emptyList(), // الحلقات تُحل من روابطها
                isSeries = true
            )
        }

    /**
     * ★ v54 — حلقة بعينها من مجلد ياندكس: الرابط الداخلي
     * #movie/{num}/ep/{n} → السيرفر يحمل public_key + path=/E{n}.mp4
     * (رابط الحلقة يُبنى من ترميز الاسم الفعلي E01.mp4).
     */
    private suspend fun detailEpisode(item: CatalogItem, num: Int, epNum: Int): DetailInfo =
        withContext(Dispatchers.IO) {
            // جلب بيانات العمل مرة أخرى (مجلد ياندكس):
            val body = JSONObject().put("queryType", "movieNumber")
                .put("movNO", num)
                .put("page", 1).put("limit", 1).toString()
            val r = Http.post("${base()}/api/", body, referer = "${base()}/")
            if (!r.isOk) {
                throw IllegalStateException("تعذر جلب تفاصيل الحلقة من مدينة الأفلام")
            }
            val o = runCatching {
                JSONObject(r.body).optJSONArray("Searchresults")?.optJSONObject(0)
            }.getOrNull()
                ?: throw IllegalStateException("العمل لم يعد متاحاً في مدينة الأفلام")
            val yandexUrl = o.optString("mov_url").trim()
            if (!yandexUrl.startsWith("http")) {
                throw IllegalStateException("لا يوجد ملف لهذه الحلقة — جرّب عملاً آخر")
            }
            val files = yandexFolderFiles(yandexUrl)
            // الملف المطابق لرقم الحلقة (بترتيب المجلد — ثابت عبر الطلبات):
            val target = files.firstOrNull {
                Regex("""[Ee](\d{1,3})""").find(it.first)
                    ?.groupValues?.get(1)?.toIntOrNull() == epNum
            } ?: files.getOrNull(epNum - 1)
            ?: throw IllegalStateException(
                "الحلقة $epNum غير موجودة في مجلد ياندكس — جرّب حلقة أخرى"
            )
            val fileName = target.first
            val sources = listOf(
                VideoSource(
                    id = "filmcity12-$num-ep$epNum",
                    label = "مدينة الأفلام · الحلقة $epNum · MP4",
                    quality = "HD",
                    // السيرفر يحمل {public_key}|{path} — يُفك في resolve:
                    url = yandexUrl + "||/" + fileName,
                    kind = SourceKind.DIRECT,
                    priority = 0
                )
            )
            DetailInfo(
                item = item.copy(type = ItemType.EPISODE),
                plot = null,
                posterUrl = item.posterUrl,
                episodes = emptyList(),
                sources = sources,
                isSeries = false
            )
        }

    /** هل رابط ياندكس العام مجلد (/d/)؟ — فحص حي للنوع عبر المورد العام */
    private suspend fun isYandexFolder(publicUrl: String): Boolean {
        // المسار /d/ = مجلد و/i/ = ملف — احترازاً نتحقق من نوع المورد:
        val meta = yandexResource(publicUrl)
        return meta?.optString("type") == "dir" || publicUrl.contains("/d/")
    }

    /** بيانات المورد العام (type/name) — null عند الفشل */
    private suspend fun yandexResource(publicUrl: String): JSONObject? {
        val api = "https://cloud-api.yandex.net/v1/disk/public/resources?public_key=" +
            java.net.URLEncoder.encode(publicUrl, "UTF-8") + "&limit=100"
        val r = runCatching { Http.fetchWithRetry(api) }.getOrNull() ?: return null
        if (!r.isOk) return null
        return runCatching { JSONObject(r.body) }.getOrNull()
    }

    /** ملفات مجلد ياندكس العام: [(اسم, حجم)] — mp4 فقط مرتبة بالاسم */
    private suspend fun yandexFolderFiles(publicUrl: String): List<Pair<String, Long>> {
        val meta = yandexResource(publicUrl) ?: return emptyList()
        val items = meta.optJSONObject("_embedded")?.optJSONArray("items")
            ?: return emptyList()
        val out = ArrayList<Pair<String, Long>>(items.length())
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            if (it.optString("type") != "file") continue
            val name = it.optString("name").trim()
            val mime = it.optString("mime_type").trim()
            if (name.isBlank()) continue
            if (mime.isNotBlank() && !mime.startsWith("video")) continue
            out += name to it.optLong("size", 0L)
        }
        out.sortBy { it.first }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // الحل — API ياندكس العام → href → MP4 قابل للبث (206)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // ★ v54 — السيرفر قد يحمل {publicUrl} أو {publicUrl}||/{fileName}
            // (حلقة من مجلد ياندكس):
            val parts = source.url.split("||/")
            val publicUrl = parts.getOrNull(0)?.trim() ?: ""
            val filePath = parts.getOrNull(1)?.trim()
            if (!publicUrl.startsWith("http")) {
                throw IllegalStateException("رابط مدينة الأفلام تالف — جرّب عملاً آخر")
            }
            // 1) API ياندكس العام (مع مسار الملف إن وُجد):
            val api = "$YANDEX_API?public_key=" +
                java.net.URLEncoder.encode(publicUrl, "UTF-8") +
                (filePath?.let { "&path=" + java.net.URLEncoder.encode("/$it", "UTF-8") } ?: "")
            val r = runCatching { Http.fetchWithRetry(api) }.getOrNull()
                ?: throw IllegalStateException(
                    "تعذر الاتصال بخادم ياندكس — تحقق من الشبكة وأعد المحاولة"
                )
            val href = if (r.isOk) {
                runCatching {
                    JSONObject(r.body).optString("href").trim()
                }.getOrNull()?.takeIf { it.startsWith("http") }
            } else null
            if (href == null) {
                throw IllegalStateException(
                    "لم يعد هذا الملف متاحاً على ياندكس — جرّب عملاً آخر"
                )
            }
            // ★ v54 — فحص احترازي: رد المورد العام مجلد (بلا path) يعني
            // أن API download أعاد أرشيف ZIP — لا يشغّله المشغل (3003):
            if (filePath == null && isYandexFolder(publicUrl)) {
                throw IllegalStateException(
                    "هذا العمل مجلد حلقات — اختر حلقة بعينها من قائمة الحلقات"
                )
            }
            val link = ResolvedLink(
                url = href,
                headers = mapOf(
                    "User-Agent" to Http.userAgent,
                    // ياندكس يرفض غالباً بلا رانج عند البدء من الصفر:
                    "Range" to "bytes=0-"
                ),
                mediaKind = MediaKind.MP4,
                // href موقع مؤقت (~ساعات) لكنه كافٍ للجلسة:
                ttlSeconds = 3600L,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
            Diag.i(Diag.Cat.VIDEO, id, "حُلّ ياندكس ← MP4", href.take(100))
            link
        }
}
