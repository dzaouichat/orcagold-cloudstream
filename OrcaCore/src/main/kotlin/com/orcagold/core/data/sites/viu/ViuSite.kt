package com.orcagold.core.data.sites.viu

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.SubtitleTrack
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ★★★ V1.0.131 — طلب المستخدم 2026-12-01: «ضف لي هذا المصدر
 *   https://www.viu.com/ott/dz» — Viu الجزائر (بوابة OTT المجانية):
 *   دراما تركية وعالمية وأفلام بترجمة عربية.
 *
 *  قياس حي كامل 2026-12-01 من بوابة فيو الرسمية — الموقع Next.js
 *  يستند كلياً إلى بوابة API واحدة تخدم تطبيقه الويب والجوال معاً:
 *
 *  · البوابة:   https://api-gateway-global.viu.com/api (قياس الحزم:
 *    baseURL = gateway + "/api" — كل نداءات التصفح والبحث والتفاصيل)
 *  · التوكن:    POST /auth/token بحمل {platform:"browser",
 *    platformFlagLabel:"web", countryCode:"dz", language:"ar", uuid}
 *    يرد {status:1, token} — مطلوب لتحية playback/distribute وحده
 *    (Bearer)؛ التصفح والبحث والتفاصيل تعمل بلا توكن إطلاقاً
 *  · الرئيسية:  GET /mobile?r=/home/index → data.grid[] — شبكات
 *    تحريرية (شبكات «مسلسلات تركية» وأمثالها) كل شبكة تحمل
 *    product[] بمعرفات product_id/series_id وبوسترات عمودية
 *  · البحث:     GET /mobile?r=/search/video&keyword=… → series[] +
 *    movie[] (بلا وسيط بحث — البوابة تخدم الجوال مباشرة)
 *  · التفاصيل:  GET /mobile?r=/vod/detail&product_id=… →
 *    current_product (يحمل ccs_product_id مفتاح التشغيل + subtitle[]
 *    ترجمات جاهزة أصلية SRT!) + series (قصة ووصف ومعلومات)
 *    والحلقات: /mobile?r=/vod/product-list&series_id=…&os_flag_id=1
 *  · التشغيل:   GET /playback/distribute?ccs_product_id=… (Bearer) →
 *    data.stream بلا DRM (is_drm=n): أربع شبكات CDN
 *    (cloudfront/byteplus/tencent/cdnetworks) كل واحدة بجودات
 *    s240p→s1080p ملفات m3u8 حية (تشفير AES-128 قياسي داخل
 *    القائمة — مشغّلنا يفكه أصلاناً بلا أي إضافات)
 *  · اللغة:     ترجمات SRT تُحوَّل محلياً إلى VTT (مشغّلنا يعلن mime
 *    الترجمة VTT وحده — قياس ملف ترجمة فيو رأسه SRT بفواصل ميلي
 *    ثانية بفواصل)، وتُكتب ملفاً محلياً كمسار جانبي.
 *
 *  ★★★ V1.0.132 — سجل جهاز المستخدم 2026-12-01 (46 خطأ، علتان):
 *    الرئيسية/التفاصيل/الحلقات تعمل ممتازاً على بوابة DZ (448 عملاً
 *    من 33 شبكة بعناوين عربية) — لكن البحث والتوزيع ردا 500. إعادة
 *    الإنتاج من شبكة القياس حسمتها: نقطتا /search/video و
 *    /playback/distribute لا تقبلان رمز اللغة النصي «ar» مطلقاً
 *    (distribute → «Missing parameters» وsearch → «400 Bad Request»)
 *    بينما أي رقم يعمل — والرقم يختلف بين المناطق (علم 9 على بوابة
 *    هونغ كونغ ردّ شبكات فارغة) — فالتطبيق يتعلم الرقم الرقمي
 *    للعربية من رد أي نداء /mobile (server.area.language[]) ويستعمله
 *    في كل النداءات، وقبل أول بحث/تشغيل يتعلمه من الرئيسية.
 *
 *  ★★★ V1.0.133 — طلب المستخدم 2026-12-01 بعد سجل جهاز نظيف
 *    تماماً (0 أخطاء! التشغيل 1080p شغال والعلم 6 متعلم من أول
 *    نداء): «بعض الأعمال تحتاج جلب الترجمة العربية — أريدها
 *    تلقائية». قياس السجل حسم الصورة: الأعمال الأصلية (حب مافي
 *    مثله) تجلب ترجمتها العربية تلقائياً وتُفعَّل في المشغل من
 *    أول لحظة (جاهزة: 1)، والأعمال «المدبلجة» (ظل القاتل، بنات
 *    الشمس) صوتها عربي أصلاً والبوابة لا تعلن لها subtitle[]
 *    إطلاقاً (تفاصيل حلقاتها 17KB مقابل 19KB لذوات الترجمات —
 *    الفرق هو الترجمات نفسها، وقياس رد التوزيع: لا مفاتيح
 *    ترجمة فيه البتة). الإصلاح: توسيع الجلب ليأخذ كل ترجمة
 *    تعلنها البوابة بأي اسم (كشف اللغة من الاسم أو كود الرابط
 *    /ar_ …) لا العربية والفرنسية وحدهما — والمشغل يفعّل
 *    العربية تلقائياً متى وُجدت — وعند غياب أي ترجمة معلنة
 *    يُسجَّل السبب صريحاً: «لا ترجمة معلنة» (مدبلج).
 *
 *  ★★★ V1.0.134 — سجل الجهاز s56jbf8 (2026-12-01 بعد ساعة من
 *    رفع 133): انفجر التشغيل بعد توسيع الترجمات! أربع محاولات
 *    متطابقة الحرف: خطأ 2005 ERROR_CODE_IO_FILE_NOT_FOUND
 *    (ENOENT فتح ملف محلي) عند الموضع 0ms — بينما الشبكة كلها
 *    سليمة (التوزيع 200 والترجمات 200 ×6 والسلسلة صالحة 1080p).
 *    المسارات المحلية الوحيدة في خط التشغيل كله هي ملفات ترجمة
 *    VTT التي تكتبها الدفعة — فالجاني واحد لا غير. السبب الجذري
 *    في كود 133 نفسه: writeSub كان «ينظف» subs-viu-* قبل كل
 *    كتابة — ففي دفعة ست ترجمات حذف ملف كل ترجمةٍ جديدة
 *    سابقاتها ولم يبق على القرص إلا الأخيرة (الإندونيسية!)
 *    والمشغّل يمسك مسارات ستة ملفات يفضل أولها (العربية — أول
 *    من كُتب فأول من حُذف) فينفجر ENOENT عند أول إطار. وإعادة
 *    المحاولة أعادت السباق نفسه (دفعة جديدة تحذف سابقاتها
 *    مجدداً) — فأربع محاولات، أربع انفجارات متطابقة. الإصلاح:
 *    التنظيف مرة واحدة قبل كتابة الدفعة (ومن عمر دقيقة فأكثر
 *    فقط — فلا يُمسّ ملف دفعة جارية ولو توازى حلّ حلقتين) واسم
 *    فريد لكل ملف (زمن + نانو) — فلا يمسك المشغّل بعد اليوم
 *    مسار ملفٍ حذفته كتابةٌ لاحقة.
 *
 *  ★★★ V1.0.135 — سجل الجهاز s7ncgen (2026-12-03): إصلاح 134
 *    مؤكد الشفاء (الحلقة 2 بست ترجمات تعمل من أول لحظة ونبضات
 *    «التشغيل يعمل» ولا ENOENT في السجل كله) — لكن آخر الحلقات
 *    (7 و8 من «حب مافي مثله» و8 من «حارستي») ترفضها البوابة:
 *    توزيع 83 بايت برمز 200003 «Access violated»، والرسالة
 *    القديمة ترسل المستخدم «جرّب سيرفراً آخر» بلا جدوى — لا
 *    سيرفر آخر أصلاً. القياس الحي فك الشيفرة: من الصندوق (خارج
 *    المنطقة المرخّصة) ترد كل الحلقات — حتى العاملة عند
 *    المستخدم — برمز 200100 «Copyright violated»؛ فالرمزان
 *    بوابتان مختلفتان: 200100 = قفل جغرافي (حقوق المنطقة)،
 *    200003 = قفل اشتراك (صلاحية المشاهد). والدليل القاطع في
 *    قائمة الحلقات نفسها: حقل free_time لكل حلقة — كل حلقة
 *    اشتغلت قيمته 21600 (متاحة) وكل حلقة رُفضت قيمته 2145913261
 *    (ختم 2037-12-31 = «لن تُفتح مجاناً») — والحساب مطابق
 *    حرفياً في المسلسلين: حب مافي مثله 1-6 متاحة و7-8 مقفلة،
 *    حارستي 1-6 متاحة و7-12 مقفلة. الإصلاح: (1) شارة «مميزة»
 *    على الحلقات المقفلة في القائمة (free_time ≥ 2×10⁹) فيعرف
 *    المستخدم قبل الضغط (2) رسالة سبب صريحة عند الرفض: 200003
 *    «حلقة مدفوعة للمشتركين المميزين» و200100 «غير مرخّص
 *    لمنطقتنا» (3) لا إعادة محاولة بتوكن جديد لأكواد الصلاحيات
 *    — ليست مشكلة توكن (السجل أثبت أن توكناً جديداً يُرَدّ بنفس
 *    الكود) بل حقوق لا تحلها إعادة الطلب.
 */
object ViuSite : SiteModule {

    override val id = "viu"
    override val title = "66 · فيو"
    override val tagline = "Viu الجزائر — دراما وأفلام بترجمة عربية (بوابة فيو الرسمية)"
    override val accentColor = 0xFFFFD200L
    override val category = SiteCategory.GENERAL

    private const val API = "https://api-gateway-global.viu.com/api"
    private const val PORTAL = "https://www.viu.com/ott/dz/ar/"
    private const val AREA = "dz"
    private const val LANG = "ar"

    /** معرف جهاز لهذه الجلسة (لتوكن التشغيل — قياس: يقبل uuid حرّاً) */
    private val deviceUuid: String = "oc" + java.lang.Long.toString(
        System.nanoTime(), 36
    ).padStart(14, 'x').take(14)

    /** الرئيسية شبكات تحريرية واحدة (التحديث بمصفوفة الشبكات نفسها) */
    override val browseTabs = listOf(BrowseTab("home", "الرئيسية"))

    // ═══════════════════════════════════════════════════════════
    // ★ V1.0.132 — العلم الرقمي للعربية: البحث والتوزيع يرفضان
    // النصي «ar» (500) — والرقم يختلف بين المناطق فلا يصح تثبيته.
    // يُتعلم من رد أي نداء /mobile: server.area.language[] تحمل
    // لكل لغة markها وlabelها وعلمها الرقمي (بوابة DZ: العربية).
    // ═══════════════════════════════════════════════════════════
    @Volatile private var numericLang: String? = null

    /** من أي رد /mobile: التقط علم العربية الرقمي (أو الافتراضي) */
    private fun learnNumericLang(d: JSONObject) {
        if (numericLang != null) return
        val arr = d.optJSONObject("server")?.optJSONObject("area")
            ?.optJSONArray("language") ?: return
        var def: String? = null
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val flag = l.optString("language_flag_id").takeIf { it.isNotBlank() } ?: continue
            val mark = l.optString("mark")
            val label = l.optString("label")
            if (mark == "ar" || label.contains("عرب") || label.contains("Arabic", true)) {
                numericLang = flag
                return
            }
            if (def == null && l.optString("is_default") == "1") def = flag
        }
        // لا عربية معلنة؟ لغة المنطقة الافتراضية أفضل من النصي الفاشل
        if (def != null) numericLang = def
    }

    /** علم اللغة الحالي: الرقمي المتعلم، وإلا النصي (تعمل به /mobile) */
    private fun langFlag(): String = numericLang ?: LANG

    /** قبل أول بحث/تشغيل: تعلم الرقمي من الرئيسية إن لم يُعرف بعد */
    private suspend fun ensureNumericLang() {
        if (numericLang != null) return
        val d = getJson(mobileUrl("/home/index")) ?: return
        learnNumericLang(d)
    }

    // ═══════════════════════════════════════════════════════════
    // توكن التشغيل (Bearer) — للتوزيع وحده، يُخزَّن ويُجدَّد كل ساعة
    // ═══════════════════════════════════════════════════════════
    @Volatile private var cachedToken: String? = null
    @Volatile private var tokenAt = 0L

    private fun playbackToken(force: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!force && cachedToken != null && now - tokenAt < 50 * 60_000L)
            return cachedToken
        val body = JSONObject(
            mapOf(
                "platform" to "browser",
                "platformFlagLabel" to "web",
                "countryCode" to AREA.uppercase(),
                "language" to LANG,
                "uuid" to deviceUuid
            )
        ).toString()
        val r = runCatching { Http.post("$API/auth/token", body, referer = PORTAL) }
            .getOrNull() ?: return cachedToken
        if (!r.isOk) {
            Diag.e(Diag.Cat.PLAYER, id, "طلب توكن التشغيل فشل",
                "HTTP ${r.code} — يُعاد استعمال التوكن السابق إن وُجد")
            return cachedToken
        }
        val t = runCatching { JSONObject(r.body).optString("token") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: return cachedToken
        cachedToken = t
        tokenAt = now
        return t
    }

    // ═══════════════════════════════════════════════════════════
    // بناء نداءات الجوال الموحدة (GET /mobile?r=…)
    // ═══════════════════════════════════════════════════════════
    private fun mobileUrl(rPath: String, vararg params: Pair<String, String>): String =
        buildString {
            // rPath مسار داخلي ثابت (قياس: توجيه البوابة بلا ترميز — ترميز
            // شرطاته قد يكسر التوجيه) — والبارامترات وحدها تُرمَّز
            append(API).append("/mobile?r=").append(rPath)
            append("&area_id=").append(AREA)
            // ★ V1.0.132 — الرقمي المتعلم (النصي يفشل في البحث!)
            append("&language_flag_id=").append(URLEncoder.encode(langFlag(), "UTF-8"))
            append("&platform_flag_label=web")
            params.forEach { (k, v) ->
                append('&').append(k).append('=')
                append(URLEncoder.encode(v, "UTF-8"))
            }
        }

    private fun getJson(
        url: String,
        bearer: String? = null
    ): JSONObject? {
        val r = runCatching {
            Http.fetch(
                url, PORTAL,
                extraHeaders = bearer?.takeIf { it.isNotBlank() }
                    ?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
            )
        }.getOrNull() ?: return null
        if (!r.isOk) return null
        return runCatching { JSONObject(r.body) }.getOrNull()
    }

    private fun itemOf(
        pid: String,
        title: String,
        poster: String?,
        movie: Boolean,
        note: String?
    ): CatalogItem = CatalogItem(
        siteId = id,
        title = title.ifBlank { "عمل Viu" },
        url = pid,
        posterUrl = poster?.takeIf { it.isNotBlank() },
        type = if (movie) ItemType.MOVIE else ItemType.SERIES,
        note = note?.takeIf { it.isNotBlank() } ?: "Viu"
    )

    // ═══════════════════════════════════════════════════════════
    // الرئيسية — شبكات بوابة فيو التحريرية بشبكاتها الفعلية
    // ═══════════════════════════════════════════════════════════
    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val d = getJson(mobileUrl("/home/index")) ?: run {
                Diag.e(Diag.Cat.NET, id, "شبكات الرئيسية لم تُجلب",
                    "نداء /home/index — البوابة api-gateway-global.viu.com")
                return@withContext emptyList()
            }
            // المنطقة المخدومة فعلياً (تشخيص جغرافيا بوابة فيو) + تعلم علم العربية
            learnNumericLang(d)
            val servedArea = d.optJSONObject("server")?.optJSONObject("area")
                ?.optJSONObject("country")?.optString("code").orEmpty()
            val grids = d.optJSONObject("data")?.optJSONArray("grid") ?: JSONArray()
            val seenSeries = HashSet<String>()
            val out = LinkedHashMap<String, CatalogItem>()
            for (i in 0 until grids.length()) {
                val prods = grids.optJSONObject(i)?.optJSONArray("product") ?: continue
                for (j in 0 until prods.length()) {
                    val p = prods.optJSONObject(j) ?: continue
                    val sid = p.optString("series_id")
                    val pid = p.optString("id")
                    if (sid.isBlank() || pid.isBlank() || !seenSeries.add(sid)) continue
                    val isMovie = p.optString("is_movie") == "1"
                    val cat = p.optString("series_category_name")
                    val total = p.optString("released_product_total")
                        .takeIf { it.isNotBlank() && it != "0" }
                    val note = buildString {
                        append(cat)
                        if (!isMovie && total != null) {
                            if (isNotEmpty()) append(" · ")
                            append("$total حلقة")
                        }
                    }
                    out[pid] = itemOf(
                        pid = pid,
                        title = p.optString("series_name").ifBlank { p.optString("title") },
                        poster = p.optString("cover_portrait_image_url")
                            .ifBlank { p.optString("cover_landscape_image_url") }
                            .ifBlank { p.optString("cover_image_url") },
                        movie = isMovie,
                        note = note
                    )
                }
            }
            Diag.i(Diag.Cat.PARSE, id,
                "الرئيسية ← ${out.size} عملاً من ${grids.length()} شبكة",
                "المنطقة المخدومة: ${servedArea.ifBlank { "—" }} · علم اللغة: ${langFlag()}")
            out.values.toList()
        }

    // ═══════════════════════════════════════════════════════════
    // البحث — r=/search/video (سلاسل وأفلام معاً)
    // ═══════════════════════════════════════════════════════════
    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 1) return@withContext emptyList()
            // ★ V1.0.132 — البحث يرفض العلم النصي (500) — تعلم الرقمي أولاً
            ensureNumericLang()
            val d = getJson(mobileUrl("/search/video", "keyword" to q, "size" to "50"))
                ?: run {
                    Diag.e(Diag.Cat.NET, id, "البحث «$q» لم يُجلب", "نداء /search/video")
                    return@withContext emptyList()
                }
            learnNumericLang(d)
            val data = d.optJSONObject("data")
                ?: run {
                    Diag.e(Diag.Cat.PARSE, id, "البحث «$q» بلا بيانات", null)
                    return@withContext emptyList()
                }
            val out = LinkedHashMap<String, CatalogItem>()
            for ((arrName, isMovie) in listOf("series" to false, "movie" to true)) {
                val arr = data.optJSONArray(arrName) ?: continue
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    val pid = s.optString("product_id")
                    if (pid.isBlank() || out.containsKey(pid)) continue
                    out[pid] = itemOf(
                        pid = pid,
                        title = s.optString("name").ifBlank { s.optString("series_name") },
                        poster = s.optString("cover_portrait_image_url")
                            .ifBlank { s.optString("cover_landscape_image_url") },
                        movie = isMovie,
                        note = s.optString("category_name").ifBlank { null }
                    )
                }
            }
            Diag.i(Diag.Cat.PARSE, id, "البحث «$q» ← ${out.size} نتيجة", null)
            out.values.toList()
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — حلقات المسلسل وبطاقات تشغيلها
    // ═══════════════════════════════════════════════════════════
    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pid = item.url.substringBefore('?').trim()
            val d = getJson(mobileUrl("/vod/detail", "product_id" to pid))
                ?: return@withContext DetailInfo(item)
            learnNumericLang(d)
            val data = d.optJSONObject("data")
            val cur = data?.optJSONObject("current_product")
            val ser = data?.optJSONObject("series")
            if (cur == null) {
                Diag.e(Diag.Cat.PARSE, id, "لا تفاصيل للعمل $pid",
                    "نداء /vod/detail رد بلا current_product")
                return@withContext DetailInfo(item)
            }
            val seriesId = cur.optString("series_id")
                .ifBlank { ser?.optString("series_id").orEmpty() }
            val isMovie = cur.optString("is_movie") == "1" || item.type == ItemType.MOVIE
            val poster = cur.optString("series_cover_portrait_image_url")
                .ifBlank { ser?.optString("cover_portrait_image_url").orEmpty() }
                .ifBlank { cur.optString("cover_portrait_image_url") }
            val plot = ser?.optString("description")?.takeIf { it.isNotBlank() }
                ?: cur.optString("description").takeIf { it.isNotBlank() }
                ?: cur.optString("synopsis").takeIf { it.isNotBlank() }
            val seriesName = cur.optString("series_name").ifBlank { item.title }

            // حلقات المسلسل (الأفلام: مسار البطاقة الواحدة أدناه)
            val epsArr = if (!isMovie && seriesId.isNotBlank()) {
                getJson(mobileUrl(
                    "/vod/product-list",
                    "series_id" to seriesId, "os_flag_id" to "1"
                ))?.optJSONObject("data")?.optJSONArray("product_list") ?: JSONArray()
            } else JSONArray()

            // حلقة واحدة/فيلم: بطاقة تشغيل هذا العمل وحده (نقرة من قائمة الحلقات)
            if (item.type == ItemType.EPISODE || isMovie) {
                val ccs = cur.optString("ccs_product_id")
                if (ccs.isBlank()) {
                    Diag.e(Diag.Cat.PARSE, id, "لا مفتاح تشغيل للعمل $pid", null)
                    return@withContext DetailInfo(item)
                }
                return@withContext DetailInfo(
                    item = item.copy(title = seriesName),
                    plot = plot,
                    posterUrl = poster.ifBlank { null },
                    sources = listOf(
                        epSource(
                            number = cur.optString("number").toIntOrNull() ?: 1,
                            ccs = ccs,
                            pid = pid,
                            movie = isMovie
                        )
                    ),
                    isSeries = false
                )
            }

            // المسلسل: كل حلقة بطاقة تشغيل جاهزة
            val eps = ArrayList<EpisodeRef>()
            val sources = ArrayList<VideoSource>()
            for (i in 0 until epsArr.length()) {
                val e = epsArr.optJSONObject(i) ?: continue
                val n = e.optString("number").toIntOrNull() ?: (i + 1)
                val ccs = e.optString("ccs_product_id")
                val epid = e.optString("product_id")
                if (ccs.isBlank() || epid.isBlank()) continue
                // ★ V1.0.135 — قفل الحلقة من حقل free_time (قياس
                // المسلسلين: 21600 متاحة · 2145913261 = ختم 2037-12-31
                // مقفلة للمشتركين — 200003 عند تشغيلها من الجزائر)
                val locked = e.optLong("free_time", 0L) >= 2_000_000_000L
                eps.add(EpisodeRef(
                    number = n,
                    label = if (locked) "الحلقة $n · مميزة" else "الحلقة $n",
                    url = epid
                ))
                sources.add(epSource(n, ccs, epid, movie = false, locked = locked))
            }
            // احتياط: لا قائمة حلقات رغم أنه مسلسل — الحلقة المدخلة وحدها
            if (sources.isEmpty() && cur.optString("ccs_product_id").isNotBlank()) {
                val n = cur.optString("number").toIntOrNull() ?: 1
                val ccs = cur.optString("ccs_product_id")
                eps.add(EpisodeRef(n, "الحلقة $n", pid))
                sources.add(epSource(n, ccs, pid, movie = false))
            }
            Diag.i(Diag.Cat.PARSE, id,
                "تفاصيل «$seriesName» ← ${sources.size} حلقة",
                "series_id=$seriesId · بوابة DZ · ترجمات الحلقات تُجلب لحظة التشغيل")
            DetailInfo(
                item = item.copy(title = seriesName),
                plot = plot,
                posterUrl = poster.ifBlank { null },
                episodes = eps,
                sources = sources,
                isSeries = true
            )
        }

    /**
     * بطاقة تشغيل حلقة: url = مفتاح التوزيع ccs وnote = معرف الحلقة (للترجمات)
     * ★ V1.0.135 — الحلقة المقفلة (مدفوعة) تُوشَم «مميزة» في القائمة
     */
    private fun epSource(
        number: Int, ccs: String, pid: String,
        movie: Boolean, locked: Boolean = false
    ): VideoSource = VideoSource(
        id = "$id:${if (movie) "mv" else "ep"}$number:$pid",
        label = (if (movie) "المشاهدة" else "الحلقة $number") +
            (if (locked) " · مميزة" else ""),
        // الجودة الفعلية تُعرف عند التوزيع (حتى 1080p) — بلا شارة مسبقة
        quality = null,
        url = ccs,
        kind = SourceKind.HLS,
        note = pid
    )

    // ═══════════════════════════════════════════════════════════
    // الحل والتشغيل — توزيع البث بأعلى جودة عبر أربعة شبكات CDN
    // ═══════════════════════════════════════════════════════════
    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val ccs = source.url
            val pid = source.note.orEmpty()
            // ★ V1.0.132 — التوزيع يرفض العلم النصي (500 «Missing
            // parameters» قياساً) — الرقمي المتعلم من ردود المنطقة
            ensureNumericLang()
            val playUrl = "$API/playback/distribute?ccs_product_id=$ccs" +
                "&area_id=$AREA&language_flag_id=${langFlag()}&platform_flag_label=web"
            var play = playbackToken()?.let { getJson(playUrl, bearer = it) }
            var stream = play?.optJSONObject("data")?.optJSONObject("stream")
            // ★ V1.0.135 — أكواد الصلاحيات (200003 مدفوع · 200100
            // منطقة) لا يعالجها توكن جديد: سجل s7ncgen أثبت أن توكناً
            // جديداً يُرَدّ بنفس الكود — فلا تُحرق نداءان بلا جدوى
            val firstCode = play?.optJSONObject("status")?.optInt("code")
            if (stream == null && firstCode != 200003 && firstCode != 200100) {
                // التوكن انتهى؟ توكن جديد ومرة أخيرة (قياس: التوكن يُصدر سريعاً)
                play = playbackToken(force = true)?.let { getJson(playUrl, bearer = it) } ?: play
                stream = play?.optJSONObject("data")?.optJSONObject("stream")
            }
            if (stream == null) {
                val code = play?.optJSONObject("status")?.optInt("code") ?: -1
                val msg = play?.optJSONObject("status")?.optString("message")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: play?.optJSONObject("error")?.optString("message").orEmpty()
                // ★ V1.0.135 — سبب صريح بدل «جرّب سيرفراً آخر» (لا سيرفر
                // آخر أصلاً — بوابة واحدة لهذه الحلقة): قياس حي فك الشيفرة
                val why = when (code) {
                    200003 -> "هذه الحلقة للمشتركين المميزين على فيو (مدفوعة) — الحلقات الأقدم متاحة مجاناً"
                    200100 -> "هذا العمل غير مرخّص لمنطقتنا الجغرافية على فيو"
                    else -> null
                }
                if (why != null) {
                    Diag.e(Diag.Cat.PLAYER, id, "البوابة رفضت توزيع هذه الحلقة",
                        "كود $code «$msg» · $why · ccs=$ccs")
                    throw IllegalStateException("فيو: $why")
                }
                Diag.e(Diag.Cat.PLAYER, id, "تعذر توزيع بث الحلقة",
                    "ccs=$ccs · رد البوابة: $code «$msg» · علم اللغة: ${langFlag()}")
                throw IllegalStateException("فيو: تعذر جلب البث — جرّب سيرفراً آخر")
            }
            if (stream.optString("is_drm") == "y") {
                Diag.e(Diag.Cat.PLAYER, id, "هذا العمل محمي DRM", "ccs=$ccs")
                throw IllegalStateException("فيو: هذا العمل محمي DRM")
            }
            // أعلى جودة متاحة (1080p→240p) عبر أول شبكة CDN تعرضها
            val url = bestUrl(stream, "url") ?: bestUrl(stream, "url2")
                ?: bestUrl(stream, "url3") ?: bestUrl(stream, "url4")
                ?: throw IllegalStateException("فيو: لا روابط بث في الاستجابة")
            val subs = fetchSubtitles(pid)
            Diag.i(Diag.Cat.PLAYER, id,
                "البث جاهز — ${stream.optString("cdn")} · ${stream.optString("duration")}ث",
                "m3u8 بلا DRM (AES-128 قياسي) · ترجمات جاهزة: ${subs.size} · pid=$pid")
            ResolvedLink(
                url = url,
                mediaKind = MediaKind.HLS,
                subtitles = subs
            )
        }

    private fun bestUrl(stream: JSONObject, key: String): String? {
        val o = stream.optJSONObject(key) ?: return null
        for (q in listOf("s1080p", "s720p", "s480p", "s240p")) {
            o.optString(q).takeIf { it.startsWith("http") }?.let { return it }
        }
        return null
    }

    /**
     * ترجمات الحلقة: تفاصيلها تحمل subtitle[] بملفات SRT أصلية جاهزة —
     * تُحوَّل محلياً إلى VTT وتُكتب ملفاً محلياً.
     * ★ V1.0.133 — تُجلب كل الترجمات التي تعلنها البوابة بأي اسم
     * (كشف اللغة من الاسم أو كود الرابط /ar_ …) لا العربية والفرنسية
     * وحدهما — والمشغل يفعّل العربية تلقائياً عند وجودها.
     * ★ V1.0.134 — تنظيف ملفات الدفعات القديمة مرة واحدة قبل كتابة
     * دفعة هذه الحلقة (ومن عمر دقيقة فأكثر فقط) — لا قبل كل كتابة:
     * الكتابة المتسلسلة مع تنظيفٍ قبلية حذفت في سجل s56jbf8 ملف كل
     * ترجمةٍ سابقاتها فبقي على القرص ملف واحد من ستة والمشغّل يمسك
     * مسارات خمسة ملفات ميتة (2005 ENOENT عند 0ms — أربع مرات).
     */
    private suspend fun fetchSubtitles(pid: String): List<SubtitleTrack> =
        withContext(Dispatchers.IO) {
            if (pid.isBlank()) return@withContext emptyList()
            val d = getJson(mobileUrl("/vod/detail", "product_id" to pid))
                ?: return@withContext emptyList()
            learnNumericLang(d)
            val cur = d.optJSONObject("data")?.optJSONObject("current_product")
            val subs = cur?.optJSONArray("subtitle")
            if (subs == null || subs.length() == 0) {
                Diag.i(Diag.Cat.PLAYER, id, "لا ترجمة معلنة لهذه الحلقة",
                    "البوابة لم ترد subtitle[] — الأعمال المدبلجة صوتها عربي بلا ترجمات على فيو")
                return@withContext emptyList()
            }
            // ★ V1.0.134 — تنظيف القديم (عمره دقيقة فأكثر) مرة قبل الدفعة —
            // لا يُمسّ ملف كتبته هذه الدفعة ولا دفعة جارية توازيها
            cleanOldSubs()
            // كل المعلن: مدخل واحد لكل لغة معروفة (العربية أول المتسلسلة)
            // ثم ما خفي اسم لغته كما سمّته البوابة
            val named = ArrayList<Pair<String, Pair<String, String>>>()
            val others = ArrayList<Pair<String, String>>()
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                val name = s.optString("name").ifBlank { "ترجمة" }
                val src = s.optString("url").takeIf { it.startsWith("http") } ?: continue
                when (val lang = subLangOf(name, src)) {
                    null -> others.add(name to src)
                    else -> if (named.none { it.first == lang }) named.add(lang to (name to src))
                }
            }
            named.sortBy { if (it.first == "ar") 0 else 1 }
            val out = ArrayList<SubtitleTrack>(named.size + others.size)
            for ((lang, meta) in named) {
                val (name, src) = meta
                val uri = downloadSub(src) ?: continue
                out.add(
                    SubtitleTrack(
                        url = uri,
                        label = if (lang == "ar") "العربية (فيو)" else "$name (فيو)",
                        language = lang
                    )
                )
            }
            for ((name, src) in others) {
                val uri = downloadSub(src) ?: continue
                out.add(SubtitleTrack(url = uri, label = "$name (فيو)", language = ""))
            }
            if (out.isEmpty()) {
                // أسماء ما أعلنته البوابة نصاً — يقرأها المستخدم في السجل
                val names = (0 until subs.length()).joinToString("، ") {
                    subs.optJSONObject(it)?.optString("name").orEmpty().ifBlank { "؟" }
                }
                Diag.e(Diag.Cat.PLAYER, id,
                    "أعلنت البوابة ${subs.length()} ترجمة ولم تُجلب أياً منها",
                    "الأسماء: $names")
            }
            out
        }

    /** كشف لغة الترجمة من اسمها أو من كود رابطها (بوابة DZ: ar/fr) */
    private fun subLangOf(name: String, url: String): String? = when {
        name.contains("عرب") || name.contains("arab", true) || url.contains("/ar_") -> "ar"
        name.contains("فرنس") || name.contains("fran", true) || url.contains("/fr_") -> "fr"
        name.contains("إنجليز") || name.contains("انجليز") ||
            name.contains("english", true) || url.contains("/en_") -> "en"
        else -> null
    }

    /** تنزيل ترجمة SRT وتحويلها VTT محلياً — null عند الفشل */
    private suspend fun downloadSub(src: String): String? =
        withContext(Dispatchers.IO) {
            val r = runCatching { Http.fetch(src, PORTAL) }.getOrNull()
                ?: return@withContext null
            if (!r.isOk) return@withContext null
            writeSub(srtToVtt(r.body))
        }

    /** تحويل SRT إلى VTT (رأسه WEBVTT والفواصل العشرية بنقاط) */
    private fun srtToVtt(srt: String): String {
        val body = srt.trimStart('\uFEFF')
            .replace(Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})"""), "$1.$2")
        return "WEBVTT\n\n$body"
    }

    /**
     * ★ V1.0.134 — حذف ملفات ترجمات دفعات عمرها دقيقة فأكثر: الدفعة
     * الجارية لا تُمسّ (كل ملفاتها كُتبت الآن) والدفعة الجارية في حلّ
     * آخر توازٍ (عمر ملفاتها ثوانٍ) لا تُمسّ — والتقادم وحده يُنظَّف.
     */
    private fun cleanOldSubs() {
        val cutoff = System.currentTimeMillis() - 60_000L
        runCatching {
            AppContext.instance.cacheDir.listFiles { f ->
                f.isFile && f.name.startsWith("subs-viu-") && f.lastModified() < cutoff
            }?.forEach { runCatching { it.delete() } }
        }
    }

    /**
     * ملف ترجمة محلي فريد لكل كتابة (زمن + نانو) — بلا أي تنظيف هنا:
     * التنظيف كله مرة واحدة قبل الدفعة (cleanOldSubs) لا قبل كل
     * كتابة، فلا يحذف الملفُ اللاحق سابقه والمشغّل ممسك به.
     */
    private fun writeSub(vtt: String): String? = runCatching {
        val f = java.io.File(
            AppContext.instance.cacheDir,
            "subs-viu-${System.currentTimeMillis()}-" +
                java.lang.Long.toHexString(System.nanoTime()) + ".vtt"
        )
        f.writeText(vtt, Charsets.UTF_8)
        "file://" + f.absolutePath
    }.getOrNull()
}
