package com.orcagold.core.net

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.RemoteRules
import com.orcagold.core.diag.Diag
import android.content.Context
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** نتيجة طلب HTTP */
data class FetchResult(
    val code: Int,
    val body: String,
    val finalUrl: String
) {
    val isOk: Boolean get() = code in 200..299
}

/**
 * طبقة الشبكة الموحدة — متصفح متنكر:
 * يوفر UA من القواعد + مشاركة كوكيز الجلسة بين الطلبات
 * (ضرورية لمواقع مثل alooytv التي تربط الجلسة بالكوكيز)
 *
 * ★ v2.3.6: كل قيم الترويسات تُطهَّر — OkHttp يرفض الأحرف غير
 * اللاتينية في قيم الترويسات (IllegalArgumentException: Unexpected
 * char 0x627 للعربية!) فيسقط الطلب بصمت قبل أي سجل شبكة. المتصفحات
 * تُرمّز الأحرف غير اللاتينية في Referer بنسبة مئوية — نفعل مثله.
 */
object Http {

    /** ★ v1.0.4 — رابط مختصر للسجل: الدومين + أول 60 حرفاً من المسار */
    internal fun short(url: String): String {
        val host = runCatching { URI(url).host }.getOrNull() ?: url
        val path = url.substringAfter(host, "").take(60)
        return host + path
    }

    @Volatile
    var userAgent: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        private set

    /** ★ V1.0.58 — هوية كروم موبايل أندرويد (نفس هوية WebView النظامية):
     *  بعض مشغلات البث (vidqueen) ترد رداً فارغاً {source:null} على هوية
     *  سطح المكتب بينما تخدم سلاسل 4K لهوية الجوال الحقيقية. */
    fun androidChromeUa(): String =
        "Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    /** هوية كل دومين كما حلّها WebView — UA مطلق عند حل تحدي Cloudflare */
    private val hostUa = ConcurrentHashMap<String, String>()

    /**
     * يثبّت هوية متصفح حقيقية لدومين معين — يستدعيه WebViewFetch
     * بعد أول جلب ناجح: كوكيز الجلسة (ومنها تصريح cf_clearance)
     * تُحقن في مخزن الجلسة، و UA يُستخدم لكل طلب مباشر لاحق
     * لهذا الدومين — فيمر التحميل المباشر بلا متصفح نهائياً.
     *
     * ★★★ V1.0.11 — الهوية تُحفَظ دائماً على القرص أيضاً (قياس سجل
     *   11-12 20:31: كل إقلاع بارد للمصدر 29 كان يبدأ بلا هوية أصلاً
     *   فيسقط الفحص المباشر 403 أربع مرات متوازية ثم تسخين متصفح خفي
     *   كامل 12-27ث من جديد — بينما هوية الجلسة السابقة كانت لا
     *   تزال صالحة على القرص!). الآن تُستعاد عند الإقلاع فتمر معظم
     *   الإقلاعات الباردة مباشرة بلا 403 ولا تسخين.
     */
    fun setHostIdentity(host: String, ua: String, cookieHeader: String) {
        if (host.isBlank() || ua.isBlank()) return
        runCatching { hostUa[host] = ua }
        installCookies(host, cookieHeader)
        persistHostIdentity(host, ua, cookieHeader)
    }

    /** ★★★ V1.0.11 — حفظ هوية مضيف على القرص (SharedPreferences):
     *   سطر واحد «طابع الزمن \n UA \n سطر الكوكيز» */
    private fun persistHostIdentity(host: String, ua: String, cookieHeader: String) {
        if (cookieHeader.isBlank()) return
        runCatching {
            prefs()?.edit()?.putString("idn:$host",
                "${System.currentTimeMillis()}\n$ua\n$cookieHeader")?.apply()
        }
    }

    /** ★★★ V1.0.11 — استعادة كل الهويات المحفوظة عند الإقلاع (تُستدعى
     *   من configure): التي عمرها أقل من 12 ساعة فقط — cf_clearance
     *   يعيش دقائق إلى ساعة، والأقدم منه ميت لا يضر (أسوأ حالة: فحص
     *   مباشر 403 واحد ثم تسخين كالمعتاد) */
    private fun restoreHostIdentities() {
        val p = prefs() ?: return
        val cutoff = System.currentTimeMillis() - 12L * 60 * 60 * 1000
        var restored = 0
        runCatching {
            p.all.keys.filter { it.startsWith("idn:") }.forEach { key ->
                val host = key.removePrefix("idn:")
                val raw = p.getString(key, null) ?: return@forEach
                val parts = raw.split('\n', limit = 3)
                if (parts.size < 3) return@forEach
                val ts = parts[0].toLongOrNull() ?: return@forEach
                if (ts < cutoff) return@forEach
                if (hostUa.containsKey(host)) return@forEach  // حيّ أصلاً
                runCatching { hostUa[host] = parts[1] }
                installCookies(host, parts[2])
                restored++
            }
        }
        if (restored > 0) {
            Diag.i(Diag.Cat.NET, "all",
                "استعيدت هوية $restored مضيفاً من الجلسة السابقة — " +
                    "الإقلاعات الباردة تمضي مباشرة بلا تسخين حيث تبقى الهوية صالحة")
        }
    }

    /** سياق التخزين — يُهمل بصمت إن لم يكن التطبيق مهيأ بعد */
    private fun prefs(): android.content.SharedPreferences? = runCatching {
        com.orcagold.core.shim.AppContext.instance
            .getSharedPreferences("og_net_identity", Context.MODE_PRIVATE)
    }.getOrNull()

    /**
     * ★ v75 — تثبيت كوكي جلسة لمضيف من خارج طبقة الشبكة (بوابات
     * «إثبات جافاسكربت» مثل درع h_check لفليميكس): الوحدة تحل الدرع
     * بنفسها (القيمة مكشوفة في نص الصفحة) وتثبته هنا فيمر الموقع
     * كله — نفس آلية solveFsschal لكن لوحدات المواقع التي تعرف
     * بنية درعها بنفسها.
     */
    fun setCookie(host: String, cookieHeader: String) {
        if (host.isBlank() || cookieHeader.isBlank()) return
        installCookies(host.trim().lowercase(), cookieHeader)
    }

    /** يحوّل سطر كوكيز متصفح إلى كوكيز OkHttp في مخزن الجلسة (استبدال بالاسم) */
    private fun installCookies(host: String, cookieHeader: String) {
        runCatching {
            val base = "https://$host/".toHttpUrlOrNull() ?: return
            val fresh = cookieHeader.split(';')
                .mapNotNull { part ->
                    val p = part.trim()
                    if (p.isNotEmpty()) Cookie.parse(base, p) else null
                }
            if (fresh.isEmpty()) return
            val existing = cookieStore[host].orEmpty()
                .filterNot { old -> fresh.any { it.name == old.name } }
            cookieStore[host] = existing + fresh
        }
    }

    /** UA الفعّال لرابط — هوية المتصفح المحلية إن سُجلت، وإلا الهوية العامة */
    fun uaFor(url: String): String {
        val host = runCatching { URI(url).host }.getOrNull() ?: return userAgent
        return hostUa[host] ?: userAgent
    }

    /**
     * ★ v2.3.6 — تطهير قيمة ترويسة:
     * يبقي المحارف القانونية (ASCII + TAB) ويرمّز البقية بنسبة مئوية
     * بترميز UTF-8 (سلوك المتصفحات في Referer) ويحذف محارف التحكم.
     * يقي من انهيار OkHttp الكامل لأي قيمة عربية/يونيكود.
     */
    fun safeHeaderValue(raw: String): String {
        if (raw.all { it.code in 32..126 || it == '\t' }) return raw
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when {
                ch.code == 9 -> sb.append(ch)
                ch.code in 32..126 -> sb.append(ch)
                else -> ch.toString().toByteArray(Charsets.UTF_8).forEach { b ->
                    sb.append('%').append(String.format("%02X", b))
                }
            }
        }
        return sb.toString()
    }

    /** هيدرز عامة من القواعد (UA وغيره) */
    @Volatile
    private var baseHeaders: Map<String, String> = emptyMap()

    @Volatile
    private var timeoutSeconds: Int = 20

    /** مخزن كوكيز في الذاكرة لكل دومين */
    private val cookieStore = ConcurrentHashMap<String, List<Cookie>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            // دمج بالاسم — لا نمسح تصريحات سابقة (cf_clearance…)
            // إن أرسل الخادم لاحقاً كوكيزاً محدثة فقط
            val host = url.host
            val existing = cookieStore[host].orEmpty()
                .filterNot { old -> cookies.any { it.name == old.name } }
            cookieStore[host] = existing + cookies
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookieStore[url.host] ?: emptyList()
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            // ★ v1.1.1 — الثقة الرباعية (نظام + جذور مدمجة + بصمات + احتياطي):
            // مواقع المصدر خلف Cloudflare انتقلت لسلاسل GTS WE1/Let's Encrypt
            // YE1 الحديثة (2025) غير الموجودة في أندرويد 7 — بدل هذه الطبقة
            // كان كل جلب القوائم/البحث يفشل على التلفاز بخطأ trust anchor
            .sslSocketFactory(SslCompat.sslContext().socketFactory, SslCompat.trustManager())
            // ★ v50 — DNS مثبّت الاستعارة: يفحص تثبيتات IP المستعارة
            // أولاً (حجب IP إقليمي — انظر borrowPins) ثم DNS المرن
            .dns(pinnedDns)
            .followRedirects(true)
            .followSslRedirects(true)
            // ★ v12 — مهلة الاتصال 20→12ث (طلب المستخدم: سرعة فائقة):
            // الاتصال الناجح عبر حواف CF يستغرق عادة <1ث — من يفشل خلال 12ث
            // لن ينجح غالباً؛ اكتشاف المضيف الميت صار أسرع 8ث والقراءة كما هي
            .connectTimeout(connectTimeoutSecs().toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong() + 10L, TimeUnit.SECONDS)
            .build()
    }

    /**
     * عميل المشغل + الفحص + الصور — نفس طبقة الثقة الرباعية
     * (v1.1.1: كانت بصمات downet فقط — الآن كل طبقات أندرويد 7)
     */
    val playbackClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // ★ v16 — نفس مخزن كوكيز عميل الجلب: مقاطع التشغيل على
            // المواقع المحمية بـ Cloudflare تحتاج cf_clearance
            // وإلا ظهرت سوداء بلا صور
            .cookieJar(cookieJar)
            .sslSocketFactory(SslCompat.sslContext().socketFactory, SslCompat.trustManager())
            .dns(pinnedDns)
            .followRedirects(true)
            .followSslRedirects(true)
            // ★ v12 — مهلة الاتصال 20→12ث (سرعة اكتشاف المضيف الميت)
            .connectTimeout(connectTimeoutSecs().toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong() + 30L, TimeUnit.SECONDS)
            .build()
    }

    /** ★ v12 — مهلة الاتصال الموحدة (سقف 12ث فوق إعداد القواعد) */
    fun connectTimeoutSecs(): Int = minOf(timeoutSeconds, 12)

    // ------------------------------------------------------------------
    // ★★★ v78 — درع الاتصالات المسمومة لعائلات CDN المتقلبة (Voe!)
    // ------------------------------------------------------------------
    // قياس مختبري مباشر (2026-11-07، سجل مستخدم المصدر 28 — «يعمل في
    // الموقع بـ lecture gratuit ولا يعمل في التطبيق»):
    //  · CDN عائلة Voe (cloudwindow-route خلف openresty) يرفض ~25-30%
    //    من الاتصالات «الجديدة» رفضاً نهائياً: كل طلب عليها يرد 403
    //    مهما كانت الهوية أو المرجع — اختبرنا كل التركيبات (بلا مرجع،
    //    مرجع كامل، مرجع أصل، مرجع إعلاني، هويات مختلفة): جميعها 200
    //    على الاتصال الجيد و403 على المسموم بالتساوي التام.
    //  · الاتصال المسموم يبقى مسموماً للأبد (6×403 متتالية على نفس
    //    الجلسة) — بينما كل اتصال جديد = نرددة مستقلة (~75% نجاح).
    //  · OkHttp يعيد استخدام الاتصال المسموم من مجمّعه فيفشل «كل» شيء
    //    بعده: فحص السلسلة 5×403 ثم المشغل ثم إعادة المحاولة ثم
    //    إعادة الحل — هذا حرفياً سجل مستخدمنا (174 خطأ في جلسة واحدة!).
    //    ولهذا كانت إصلاحات v76/v77 (تأخيرات 1.5/3/5ث + تصحيح المرجع)
    //    عاجزة: المحاولة التالية تركب «نفس» الاتصال المسموم مهما تأخرت.
    //  · المتصفح الحقيقي ينجو بلا وعي: مجموعة اتصالاته + إعادة محاولة
    //    hls.js التلقائية تفتح اتصالاً جديداً عند الفشل.
    // العلاج الموحد هنا: رمز متقلب → إخلاء مجمّع الاتصالات (يغلق
    // الخامل منها فقط — النشِط يبقى) → اتصال جديد → إعادة محاولة.
    // ------------------------------------------------------------------

    /** رموز «الرفض المتقلب»: تُرفض عشوائياً على مستوى الاتصال لا الطلب */
    // ★★★ V1.0.106 — تصحيح V1.0.105: 400 أُضيفت هنا على تشخيص خاطئ.
    //   «18408ms — محجوب في طبقة الرابط» بلا رمز في سجل swjghsz لم تكن
    //   400 عابرة بل مهلة: callTimeout 9ث × محاولتان + 400مللي = 18.4ث
    //   بالضبط (رمز الـHTTP null لأن لا ردّ وصل). الرابطان «المرفوضان»
    //   (newsanka7 وnewsanka9) حيّان 206 من الفحص المباشر. أُزيلت 400 —
    //   ليست رفضاً متقلباً مقيساً على أي عائلة.
    val FLAKY_CDN_RETRY_CODES = setOf(403, 429, 500, 502, 503, 504)

    /** هل هذا الرمز من عائلة الرفض المتقلب؟ */
    fun isFlakyCdnCode(code: Int): Boolean = code in FLAKY_CDN_RETRY_CODES

    // ------------------------------------------------------------------
    // ★★★ v79 — سجل استراحة الCDN: مضيف استنفد كل محاولات المشغل
    // (5 اتصالات جديدة متتالية مرفوضة) = شبه مؤكد داخل صندوق عقوبات
    // حاجب المعدل (قياس سجل المستخدم 78: بعد عاصفة الفحوص رُفض «كل»
    // طلب جديد 403 لمدة ~40 ثانية من عشرات الاتصالات الطازجة — يستحيل
    // مع رفض عشوائي 30%، فلا بد من حجب IP مؤقت). الاستمرار في الطلب
    // خلالها يعيد تشغيل عقوبة جديدة ويطيل الحجب — فالفحوص تجيب فوراً
    // «محجوب مؤقتاً» والتجهيز المسبق يتوقف حتى انقضائها.
    // ------------------------------------------------------------------

    /** ثلث دقيقة استراحة بعد استنفاد درع المشغل كاملاً على مضيف واحد */
    private const val CDN_PENALTY_MS = 30_000L

    private val cdnPenaltyUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** يسجل استراحة لمضيف رابطٍ ما (يستدعيه درع المشغل عند استنفاد محاولاته) */
    fun noteCdnPenalty(url: String) {
        hostOf(url)?.let { h -> cdnPenaltyUntil[h] = System.currentTimeMillis() + CDN_PENALTY_MS }
    }

    /** هل مضيف هذا الرابط في استراحة عقوبة الآن؟ (ومتى تنقضي) */
    fun cdnPenaltyRemainingMs(url: String): Long? {
        val h = hostOf(url) ?: return null
        val until = cdnPenaltyUntil[h] ?: return null
        val remain = until - System.currentTimeMillis()
        return if (remain > 0) remain else { cdnPenaltyUntil.remove(h); null }
    }

    /** هل أي مضيف في استراحة عقوبة الآن؟ (بوابة التجهيز المسبق) */
    fun anyActiveCdnPenalty(): Boolean =
        cdnPenaltyUntil.values.any { it > System.currentTimeMillis() }

    /**
     * إخلاء مجمّع اتصالات التشغيل/الفحص (حجرة واحدة مشتركة بين
     * playbackClient و chainClient و probeClient — newBuilder يشاركها):
     * يغلق الاتصالات الخاملة فقط؛ الاتصال النشِط الجارِ البثّ لا يُمسّ.
     * عميل جلب الصفحات (client) له مجمّع مستقل فلا يتأثر.
     */
    fun evictPlaybackConnections() {
        runCatching { playbackClient.connectionPool.evictAll() }
    }

    /**
     * ★★★ v78 — تنفيذ بمكالمة جديدة عند الرمز المتقلب: كل إعادة محاولة
     * تفتح اتصالاً جديداً فعلاً (مكالمة جديدة + مجمّع مخلَّى) = نرددة
     * مستقلة. سقف المحاولات 3 للفحص (المشغل يلف نفسه بطبقة أوسع —
     * انظر FlakyCdnRetryDataSource).
     */
    private inline fun <T> flakyAwareExecute(
        client: OkHttpClient,
        request: Request,
        maxFlakyRetries: Int = 2,
        block: (okhttp3.Response) -> T
    ): T {
        var attempt = 0
        while (true) {
            client.newCall(request).execute().use { resp ->
                if (!isFlakyCdnCode(resp.code) || attempt >= maxFlakyRetries) {
                    return block(resp)
                }
                attempt++
                Diag.cdnRetry(request.url.toString(), resp.code, attempt, maxFlakyRetries + 1)
            }
            evictPlaybackConnections()
            try {
                Thread.sleep(250L * (1L shl (attempt - 1)))
            } catch (_: InterruptedException) {
            }
        }
    }

    fun configure(rules: RemoteRules) {
        rules.headers["User-Agent"]?.let { userAgent = it }
        baseHeaders = rules.headers
        timeoutSeconds = rules.requestTimeoutSeconds
        // ★★★ V1.0.11 — استعادة هويات الجلسة السابقة (كوكيز cf_clearance
        //   + UA لكل مضيف) قبل أي طلب — يمنع رشقة 403 والتسخين الكامل
        //   عند كل إقلاع بارد (قياس سجل 11-12 20:31 على المصدر 29)
        runCatching { restoreHostIdentities() }
        // ★ v50 — تجميد دومينات المصادر (أساس أهلية الاستعارة) + إسقاط
        // التثبيتات القديمة إن تغيّرت الدومينات (لا معنى لتثبيت دومين لم يعد مسجلاً)
        sourceDomains = rules.sites.values.flatMap { r ->
            listOfNotNull(
                r.domain.trim().removePrefix("www.").lowercase().ifBlank { null },
                r.domain2?.trim()?.removePrefix("www.")?.lowercase()?.ifBlank { null }
            )
        }.toHashSet()
        // ★★★ V1.0.101 — نطاقات كل مصدر وحده (بلا www): لربط «الأصل
        //   المعطّل» بمصدره، فيرفض السجلُ طلبَه فوراً بلا أي انتظار
        siteDomainsById = rules.sites.entries.associate { (id, r) ->
            id to listOfNotNull(r.domain, r.domain2)
                .map { it.trim().removePrefix("www.").lowercase() }
                .filter { it.isNotBlank() }
                .toSet()
        }
        // ★★★ v74 — السجل التشخيصي المتقدم: خريطة نطاق→مصدر لإسناد كل
        //   طلب شبكة لمصدره في سجله الخاص تلقائياً (طلب المستخدم: نظام
        //   لوغ متطور يعمل لكل مصدر على حدة)
        rules.sites.forEach { (id, r) ->
            Diag.registerDomain(r.domain, id)
            Diag.registerDomain(r.domain2, id)
        }
        if (borrowPins.isNotEmpty()) borrowPins.clear()
    }

    /**
     * ★★★ v12 — تسخين هادئ لاتصال مصدر واحد (من OrcaApp بعد 1.2ث):
     * GET خفيف لأصل الموقع بعميل الجلب الرئيسي (يُثبّت الكوكيز الأولية
     * ويفتح قناة TLS+DNS في مجمّع الاتصالات) فتصبح أول زيارة حقيقية
     * للمصدر أسرع بكثير — إذ تُحذف أغلى خطوة (المصافحة) من أولها.
     * الفشل صامت تماماً: التسخين تحسين لا وظيفة.
     */
    fun warmUp(baseUrl: String?) {
        if (baseUrl.isNullOrBlank() || !baseUrl.startsWith("http")) return
        runCatching {
            val req = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/")
                .header("User-Agent", uaFor(baseUrl))
                .header("Accept", "text/html,*/*;q=0.8")
                .build()
            client.newBuilder()
                .callTimeout(8_000L, TimeUnit.MILLISECONDS)
                .readTimeout(6_000L, TimeUnit.MILLISECONDS)
                .build()
                .newCall(req)
                .execute()
                .use { resp ->
                    // نستهلك جسماً صغيراً ونغلق فوراً — القناة تبقى دافئة
                    runCatching { resp.peekBody(2048L).bytes() }
                    // ★ v50 — التسخين يوثّق حياة المضيف أيضاً: هذه أول
                    // جولة تلمس كل عواصم المصادر — نتائجها تغذي مرشحي
                    // استعارة IP من اللحظة الأولى (فشل التسخين لا يسجل)
                    hostOf(baseUrl)?.let { liveHosts[it] = System.currentTimeMillis() }
                }
        }
    }

    // ------------------------------------------------------------------
    //  ★ v1.0.3 — DNS المرن (مقاومة حجب/تسميم DNS لدى مزودي الإنترنت)
    // ------------------------------------------------------------------

    /** عميل تمهيد لطلبات DoH نفسها — بلا DNS مخصص (عناوين IP مثبتة) */
    private val dohBootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .sslSocketFactory(SslCompat.sslContext().socketFactory, SslCompat.trustManager())
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    /** كلاودفلير DoH (1.1.1.1 / 1.0.0.1 بعناوين مثبتة — بلا دجاجة وبيضة) */
    private val cloudflareDoh: Dns by lazy {
        DnsOverHttps.Builder()
            .client(dohBootstrapClient)
            .url("https://1.1.1.1/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)),
                InetAddress.getByAddress(byteArrayOf(1, 0, 0, 1))
            )
            .includeIPv6(false)
            .build()
    }

    /** جوجل DoH (dns.google / 8.8.8.8 — جذر GTS مضمّن في حزمتنا) */
    private val googleDoh: Dns by lazy {
        DnsOverHttps.Builder()
            .client(dohBootstrapClient)
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)),
                InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4))
            )
            .includeIPv6(false)
            .build()
    }

    /**
     * محلّل DNS المقاوم: النظام أولاً (سريع وموثوق عادة)، وعند فشله
     * (UnknownHostException / NXDOMAIN مسروقة) نجرب كلاودفلير ثم جوجل
     * عبر HTTPS — كثير من مواقع البث تُحجب على مستوى DNS فقط لدى
     * بعض الدول/المزودين فتُفكّ هذه الطبقة.
     */
    private val resilientDns: Dns = object : Dns {
        override fun lookup(host: String): List<InetAddress> = try {
            Dns.SYSTEM.lookup(host).also { dnsAnswers[host] = it }
        } catch (sysErr: Exception) {
            val viaCf = runCatching { cloudflareDoh.lookup(host) }.getOrNull()
            if (!viaCf.isNullOrEmpty()) { dnsAnswers[host] = viaCf; viaCf }
            else {
                val viaGoogle = runCatching { googleDoh.lookup(host) }.getOrNull()
                if (!viaGoogle.isNullOrEmpty()) { dnsAnswers[host] = viaGoogle; viaGoogle }
                else throw sysErr
            }
        }
    }

    // ------------------------------------------------------------------
    //  ★★★ v50 — استعارة IP (تحييد حجب نطاقات Cloudflare الإقليمي)
    // ------------------------------------------------------------------
    //
    // المشكلة المقيسة (لوغ v49 الكامل من جهاز المستخدم بالجزائر):
    //   مزودو الإنترنت في بعض الدول يحجبون نطاقات IP محددة لكلاودفلير
    //   (188.114.96.x بالقياس) بينما بقية نطاقات CF تعمل عادي — فتُحرم
    //   الشبكة من مواقع حية تماماً (أكوام akwam.ss وكراتين carateen.tv
    //   كلتاهما حلّت لـ 188.114.96.7 وماتتا بمهلة اتصال، ووي سيما
    //   wecima.cc ماتت DNS كلياً) — بينما الثلاثة أحياء 100% من مختبر
    //   آخر (نطاقات 172.67.x/104.21.x تعمل).
    //
    // الحل المقيس مختبرياً (قياس مباشر بالـSNI): كلاودفلير يوجّه الطلب
    //   بحسب SNI لا بحسب IP — فالاتصال بعنوان IP لموقع CF آخر يعمل
    //   (توب سينما 104.21.36.162) مع SNI الموقع المحجوب يخدمه كاملاً:
    //   akwam.ss ✓ وcarateen.tv ✓ وwecima.cc ✓ — ثلاثتها بنفس IP واحد.
    //
    // الآلية: عند فشل اتصال بمضيف مصدر مسجل (مهلة/رفض/فشل DNS) نجمع
    //   عناوين IP لمصادر شقيقة نجحت فعلاً على هذه الشبكة (تُسجَّل من كل
    //   استجابة ناجحة) ونحاول الاتصال بها مع SNI المضيف الأصلي — أول
    //   نجاح يُثبّت 6 ساعات فتصبح كل الطلبات التالية مباشرة وسريعة.

    /** تثبيتات الاستعارة: مضيف ← (عنوان IP, لحظة انتهاء الصلاحية) */
    private val borrowPins = ConcurrentHashMap<String, Pair<String, Long>>()

    /** صلاحية التثبيت — 6 ساعات */
    private const val BORROW_PIN_MS = 6 * 3600_000L

    /** آخر إجابة DNS لكل مضيف (لتغذية مرشحي الاستعارة) */
    private val dnsAnswers = ConcurrentHashMap<String, List<InetAddress>>()

    /** مضيفو نجحت استجابتهم فعلاً على هذه الشبكة ← لحظة آخر نجاح
     *  (هؤلاء هم المرشحون الطبيعيون للاستعارة: IPs مثبتة الوصول) */
    private val liveHosts = ConcurrentHashMap<String, Long>()

    /** دومينات المصادر المسجلة في القواعد (أهلية الاستعارة) */
    @Volatile
    private var sourceDomains: Set<String> = emptySet()

    /** ★★★ V1.0.101 — معرّف المصدر ← نطاقاته (بلا www) — لمطابقة علامة
     *  «الأصل معطّل» بمصدرها في SiteRegistry (raiseIfOriginDown) */
    @Volatile
    private var siteDomainsById: Map<String, Set<String>> = emptyMap()

    /** DNS مع فحص التثبيت أولاً — المثبّت يتجاوز جواب الشبكة المحجوب
     *  (قراءة بلا إزالة — التثبيت يدوم صلاحيته كاملة) */
    private val pinnedDns: Dns = object : Dns {
        override fun lookup(host: String): List<InetAddress> {
            val pin = borrowPins[host]
            if (pin != null) {
                if (System.currentTimeMillis() < pin.second) {
                    parseIpv4(pin.first)?.let { ip ->
                        runCatching {
                            return listOf(InetAddress.getByAddress(host, ip))
                        }
                    }
                } else {
                    borrowPins.remove(host) // منتهي الصلاحية — اسقطه
                }
            }
            return resilientDns.lookup(host)
        }
    }

    /** تحويل نص IPv4 إلى بايتات — null إن لم يكن عنواناً صالحاً */
    private fun parseIpv4(text: String): ByteArray? = runCatching {
        val parts = text.split('.')
        if (parts.size != 4) return@runCatching null
        ByteArray(4) { i ->
            val v = parts[i].toInt()
            if (v < 0 || v > 255) return@runCatching null
            v.toByte()
        }
    }.getOrNull()

    /** هل العنوان في نطاقات Cloudflare المعروفة؟ (ترتيب المرشحين فقط —
     *  CF يخدم أي SNI على أي IP وكي له؛ غير-CF سيفشل TLS فيُتجاوز) */
    private fun isCloudflareIp(ip: ByteArray): Boolean {
        val a = ip[0].toInt() and 0xFF
        val b = ip[1].toInt() and 0xFF
        return when (a) {
            104 -> b in 16..31 || b in 21..27   // 104.16-31 (تشمل 104.21)
            172 -> b in 64..71                  // 172.64-71
            188 -> b == 114                     // 188.114
            162 -> b == 158                     // 162.158
            108 -> b == 162                     // 108.162
            141 -> b == 101                     // 141.101
            190 -> b == 93                      // 190.93
            198 -> b == 41                      // 198.41
            131 -> b == 0                       // 131.0.72
            else -> false
        }
    }

    /** هل الرابط لمضيف مصدر مسجل؟ (الاستعارة لا تجري إلا لهؤلاء —
     *  مضيفو الوسائط/الإعلانات خارج النطاق فلا نحرق وقتاً عليهم) */
    internal fun isSourceHost(url: String): Boolean {
        if (sourceDomains.isEmpty()) return false
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        val bare = host.removePrefix("www.")
        return sourceDomains.any { host == it || bare == it || bare.endsWith(".$it") }
    }

    /** عنوان المضيف من رابط (بلا www) */
    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull()

    /** مرشحو الاستعارة: IPv4 لمصادر حية مثبتة الوصول — أهلاء CF أولاً */
    private fun borrowCandidates(excludeHost: String): List<String> {
        val now = System.currentTimeMillis()
        val out = LinkedHashMap<String, Int>() // ip ← أولوية (0 أهلاء CF)
        for ((host, ts) in liveHosts) {
            if (now - ts > 45 * 60_000L) continue      // قديم — أعد قياسه
            if (host == excludeHost) continue
            val ips = dnsAnswers[host] ?: continue
            for (addr in ips) {
                if (addr is java.net.Inet4Address) {
                    val ip = addr.hostAddress ?: continue
                    val rank = if (isCloudflareIp(addr.address)) 0 else 1
                    out.putIfAbsent(ip, rank)
                }
            }
        }
        // ترتيب مستقر: CF أولاً (الاستعارة لا تعمل عملياً إلا عبر CF)
        return out.entries.sortedWith(compareBy({ it.value }, { it.key })).map { it.key }
    }

    /**
     * محاولة جلب عبر IP مستعار: يثبّت host←ip مؤقتاً ثم ينفذ الطلب
     * العادي (OkHttp يتصل بالـIP ويرسل SNI/Host/الشهادة باسم المضيف
     * الأصلي — هذا هو جوهر الحيلة) — عند النجاح يُدوّم التثبيت 6 ساعات.
     * يعرض null عند فشل كل المرشحين (المستدعي يكمل مساره الأصلي).
     */
    private fun tryBorrowed(
        url: String,
        referer: String?,
        extraHeaders: Map<String, String>,
        timeoutSec: Int?
    ): FetchResult? {
        val host = hostOf(url) ?: return null
        // مرشحون: المصادر الحية أولاً، وإلا فجميع دومينات المصادر (إقلاع بارد)
        var candidates = borrowCandidates(host)
        if (candidates.isEmpty() && sourceDomains.isNotEmpty()) {
            val cold = sourceDomains.filter { it != host }
                .mapNotNull { d ->
                    runCatching { Dns.SYSTEM.lookup(d) }.getOrNull()
                        ?.filterIsInstance<java.net.Inet4Address>()
                        ?.firstOrNull()?.hostAddress
                }
            candidates = cold.distinct().take(5)
        }
        if (candidates.isEmpty()) return null
        for (ip in candidates.take(4)) {
            borrowPins[host] = ip to (System.currentTimeMillis() + BORROW_PIN_MS)
            val r = runCatching {
                fetchOnce(url, referer, extraHeaders, timeoutSec, connectSec = 6)
            }.getOrNull()
            if (r != null && r.isOk) {
                return r
            }
            borrowPins.remove(host)
        }
        return null
    }

    /** تقرير الاستعارة الحالية (للوغ الشامل) — أسطر مضيف←IP أو فارغ */
    fun borrowReport(): List<String> =
        borrowPins.entries.sortedBy { it.key }.map { (h, p) -> "$h عبر ${p.first}" }

    /** إسقاط تثبيت مضيف معين (إن فشل طلب مثبّت فشلاً اتصالياً) */
    private fun dropPin(url: String) {
        hostOf(url)?.let { h -> borrowPins.remove(h) }
    }

    /**
     * جلب صفحة نصية. referer أساسي لأن بعض المواقع (alooytv)
     * تخدم روابط وهمية بدون مرجع.
     *
     * ★ v1.0.1 — timeoutSec: مهلة قراءة خاصة بالطلب تتجاوز مهلة القواعد
     * العامة (أكوام تُبطئ صفحات المشاهدة عمداً ~60 ثانية فتحتاج 115).
     *
     * ★ v2.0.0 — إعادة محاولة واحدة لفشل «التأسيس» فقط (الاتصال بمضيف
     * Cloudflare يرفض/ي timeouts لحظياً): قياس لوغ الجهاز — carateen.tv
     * و alooytv10.com و vidoba.cyou و shooof.site و akwam فشلت مهلات
     * اتصال 20ث متقطعة في جولة ونجحت في غيرها (حواف CF مزدحمة لحظياً).
     * مهلة الاتصال للإعادة 8ث فقط كي لا يتضاعف انتظار المضيف الميت
     * (أسوأ حالة 20+8=28ث بدل 40ث لو ورثنا المهلة الكاملة).
     */
    /**
     * ★ V1.0.45 — كاشف البوابة الإعلانية الكاملة (قياس سجل smopwea):
     * خادم ماي سيد (ووردبريس + سكربت llvpn) يقدم أحياناً صفحة بنفس
     * الحجم تقريباً (165–171KB) لكنها بلا أي href إطلاقاً — سكربتات
     * إعلانية فقط تحل محل صفحة العمل/القسم. الصفحة الحقيقية لا يمكن
     * أن تكون HTML بلا رابط واحد، والبوابة عابرة بطبيعتها (تختفي عند
     * إعادة الطلب) — لذا نكشفها ونعيد الجلب مباشرة.
     */
    private fun isAdGatePage(body: String): Boolean =
        body.length > 30_000 && !body.contains("href=")

    /** ★ V1.0.45 — جلب مع تجاوز البوابة الإعلانية: حتى 3 محاولات متباعدة */
    fun fetchSkippingAdGate(
        url: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutSec: Int? = null
    ): FetchResult {
        var r = fetch(url, referer, extraHeaders, timeoutSec)
        var tries = 0
        while (r.isOk && isAdGatePage(r.body) && tries < 3) {
            tries++
            Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                "بوابة إعلانية كاملة اعترضت الصفحة — إعادة الجلب (${tries}/3)",
                "الرابط: $url · طول=${r.body.length}")
            runCatching { Thread.sleep(1_500L * tries) }
            val again = runCatching { fetch(url, referer, extraHeaders, timeoutSec) }
            if (again.isSuccess) r = again.getOrThrow() else break
        }
        return r
    }

    fun fetch(
        url: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutSec: Int? = null,
        /** ★★★ V1.0.79 — سقف جسم مخصص: ملفات بيانات سيما العرب
         *  JSON للأجزاء 10-17MB مضغوطة (قياس 2026-11-22: بُعيد gzip
         *  1.8MB = 17MB فعلي) — سقف 2MB الافتراضي كان يقصّها فيفشل
         *  الإعراب فتظهر المسلسلات بلا حلقات. null = السقف الافتراضي. */
        bodyCapBytes: Long? = null
    ): FetchResult {
        // ★ v29 — قاطع دوائر المضيف الميت: طلب لمضيف فشل اتصاله مرتين
        //   متتاليتين قبل قليل يفشل فوراً بلا انتظار (قياس لوغ الطبيب:
        //   megamax.me:8000 علّق فحص حلقة كاملة 76 ثانية — 20+8 ثم 20+8
        //   من جديد — والمنفذ محجوب أصلاً فكل انتظار بعدها حرق وقت خالص)
        checkDeadHost(url)
        val first = runCatching { fetchOnce(url, referer, extraHeaders, timeoutSec, bodyCap = bodyCapBytes) }
        if (first.isSuccess) {
            val r = first.getOrThrow()
            // ★ v65 — بوابة fsschal (فرنش ستريم): الكوكي مكشوف في نص الصفحة
            //   نفسها — نستخرجه ونثبته ونعيد الطلب مرة واحدة فيمر الموقع كله
            if (r.isOk && isFsschalGate(r.body) && solveFsschal(url, r.body)) {
                Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                    "بوابة حماية fsschal حُلَّت (كوكي مستخرج ومثبّت) — إعادة الطلب مرة واحدة",
                    "الرابط: $url")
                val retried = runCatching { fetchOnce(url, referer, extraHeaders, timeoutSec, bodyCap = bodyCapBytes) }
                if (retried.isSuccess) return retried.getOrThrow()
            }
            // ★ v69 — بوابة AES __test (عرب فليكس وكل موقع على استضافة
            //   مجانية بنفس القالب): تُفك AES-CBC محلياً ونثبت الكوكي
            //   ونعيد الطلب مرة واحدة
            if (r.isOk && isAesTestGate(r.body) && solveAesTestGate(url, r.body)) {
                Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                    "بوابة AES __test فُكَّت محلياً (كوكي مثبّت) — إعادة الطلب مرة واحدة",
                    "الرابط: $url")
                val retried = runCatching { fetchOnce(url, referer, extraHeaders, timeoutSec, bodyCap = bodyCapBytes) }
                if (retried.isSuccess) return retried.getOrThrow()
            }
            return r
        }
        val err = first.exceptionOrNull()
        if (err != null && isConnectPhaseFailure(err)) {
            // ★ v50 — تثبيت مستعار معطوب؟ اسقطه قبل الإعادة كي تجرب
            //   الشبكة جوابها الطبيعي أولاً (التثبيت يُعاد بناؤه فور نجاحه)
            if (isSourceHost(url)) dropPin(url)
            runCatching { Thread.sleep(600L) }
            val second = runCatching {
                fetchOnce(url, referer, extraHeaders, timeoutSec, connectSec = 8)
            }
            if (second.isSuccess) return second.getOrThrow()
            val err2 = second.exceptionOrNull()
            if (err2 != null && isConnectPhaseFailure(err2)) {
                // ★ v31 — منفذ غير قياسي ميت؟ جرب المنفذ الافتراضي للمضيف
                //   نفسه قبل تسجيله: قياس حي 2026-10-20 — megamax.me:8000
                //   لا يوصل من أي شبكة إطلاقاً (Cloudflare لا يوكل المنفذ
                //   8000 أصلاً) بينما نفس المسار على 443 يرد 200 فوراً —
                //   سيرفر «Megamx» على لودي نت كان يموت لهذا السبب وحده
                val fallback = defaultPortVariant(url)
                if (fallback != null) {
                    Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                        "منفذ غير قياسي ميت — تجربة المنفذ الافتراضي 443",
                        "الأصل: $url\nالبديل: $fallback")
                    val third = runCatching {
                        fetchOnce(fallback, referer, extraHeaders, timeoutSec, connectSec = 8)
                    }
                    if (third.isSuccess) {
                        return third.getOrThrow()
                    }
                }
                // ★ v50 — استعارة IP قبل إعلان الموت: حجب نطاق CF إقليمي
                //   (188.114.96.x بالقياس) أو DNS ميت — نجرب IPs مصادر
                //   شقيقة نجحت على هذه الشبكة مع SNI هذا المضيف (قياس
                //   مختبري: الثلاثة المحجوبة عادت كلها عبر IP توب سينما)
                if (isSourceHost(url)) {
                    val borrowed = tryBorrowed(url, referer, extraHeaders, timeoutSec)
                    if (borrowed != null) {
                        Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                            "عاد المضيف للحياة عبر IP مستعار من مصدر شقيق",
                            "الرابط: $url")
                        return borrowed
                    }
                }
                // ★ v29 — فشلت محاولتا الاتصال معاً: المنفذ محجوب/المضيف ميت
                //   لشبكتنا — نسجّله في القاطع 10 دقائق (بالمضيف:المنفذ — لا
                //   يمس نطاق المنفذ القياسي 443 للمضيف نفسه)
                markDeadHost(url)
            }
            throw err2 ?: err
        }
        throw err ?: IllegalStateException("فشل الطلب: $url")
    }

    /** ★ v31 — نسخة الرابط بالمنفذ الافتراضي (443/80) — null إن لم يكن
     *  فيه منفذ صريح غير قياسي أصلاً (لا شيء نجرّبه مرة ثانية) */
    private fun defaultPortVariant(url: String): String? = runCatching {
        val u = URI(url)
        val port = u.port
        if (port <= 0 || port == 443 || port == 80) return@runCatching null
        val path = (u.rawPath ?: "").ifBlank { "/" } +
            (u.rawQuery?.let { "?$it" } ?: "") +
            (u.rawFragment?.let { "#$it" } ?: "")
        "${u.scheme}://${u.host}$path"
    }.getOrNull()

    /** ★ v29 — مضيفو تعذّر اتصالهم مزدوجاً: host:port ← لحظة انتهاء التجنب */
    private val deadHosts = ConcurrentHashMap<String, Long>()

    /** مدة تجنّب المضيف الميت — 10 دقائق (يُعاد قياسه آلياً بعدها) */
    private const val DEAD_HOST_MS = 10 * 60_000L

    /** مفتاح القاطع: المضيف + المنفذ (megamax.me:8000 ≠ megamax.me:443) */
    private fun deadKey(url: String): String? = runCatching {
        val u = URI(url)
        val host = u.host ?: return@runCatching null
        val port = if (u.port > 0) u.port else if ("http".equals(u.scheme, true)) 80 else 443
        "$host:$port"
    }.getOrNull()

    /** يرمي فوراً إن كان المضيف مسجلاً ميتاً — ويصفّي التسجيلات المنتهية */
    private fun checkDeadHost(url: String) {
        // ★★★ V1.0.101 — قاطع الأصل المعطّل (كلاودفلير 521/522/523) أولاً
        checkOriginDown(url)
        val k = deadKey(url) ?: return
        val until = deadHosts[k] ?: return
        if (System.currentTimeMillis() < until) {
            // ★★★ v74 — قاطع دوائر المضيف الميت يُعلَن في سجل المصدر:
            //   يفسّر فوراً «لماذا لا يجلب هذا المصدر شيئاً» بلا تخمين
            Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                "قاطع دوائر: يُتجنّب $k — فشل اتصاله مرتين متتاليتين قبل قليل",
                "الرابط المتجنب: $url\nالمضيف يُعاد قياسه تلقائياً بعد انتهاء مهلة التجنب")
            throw java.net.ConnectException(
                "قاطع دوائر: ${short(url)} تعذّر الاتصال به مرتين متتاليتين — يُتجنّب حتى انتهاء المهلة"
            )
        }
        deadHosts.remove(k)
    }

    /** تسجيل مضيف ميت + سجل تشخيصي واضح */
    private fun markDeadHost(url: String) {
        deadKey(url)?.let {
            deadHosts[it] = System.currentTimeMillis() + DEAD_HOST_MS
            // ★★★ v74 — إعلان موت المضيف في سجل المصدر (خطأ): كل طلب
            //   لاحق له سيرفض فوراً — هذا السطر يجيب «لماذا؟» مباشرة
            Diag.e(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                "مضيف ميت: $it — فشل اتصال مزدوج، يُتجنّب 10 دقائق",
                "الرابط: $url\nالأسباب الشائعة: المنفذ محجوب على شبكتك، أو حجب إقليمي لنطاق Cloudflare، أو الموقع نفسه متوقف")
        }
    }

    // ═════════════════════════════════════════════════════════════
    // ★★★ V1.0.101 — قاطع «الأصل معطّل» (سجل animedar 2026-11-25:
    //   34 خطأ كلها «522 · 16 بايت» بعد ~19ث لكل طلب). كلاودفلير يرد
    //   521/522/523 حين يتعذّر عليه بلوغ خادم الموقع الأصلي — علة جهة
    //   الموقع لا الشبكة ولا التطبيق، والإعادة لا تنفع. كان كل طلب
    //   ينتظر 20ث ويُعاد ثلاث مرات: الرئيسية (8 صفوف) تُقتل بمهلة
    //   الـ60ث بلا سبب، والقائمة/البحث يعلّقان نحو 3 دقائق. الآن:
    //   ضربتان متتاليتان (خلال دقيقة) من مضيف مصدر واحد = الأصل معطّل
    //   → كل طلب له يفشل فوراً برسالة صريحة، وبعد 40ث يمر فحص واحد كل
    //   10ث يكشف عودته (وأي رد سليم 2xx يلغي التجنّب فوراً)، وبعد 3
    //   دقائق يعود القياس كاملاً. الضربة الواحدة لا تُغلق شيئاً — 52x
    //   عابر على موقع سليم شائع ولا يجوز أن يحجبه.
    // ═════════════════════════════════════════════════════════════

    /** الضربة تُنسى بعد هذه المدة (ضربتان «متتاليتان» = خلال دقيقة) */
    private const val ORIGIN_STRIKE_MS = 60_000L

    /** مدة التجنّب الكاملة — بعدها يُعاد القياس من الصفر */
    private const val ORIGIN_DOWN_MS = 3 * 60_000L

    /** بعد هذه المدة من التجنّب يبدأ الفحص نصف المفتوح */
    private const val ORIGIN_HALFOPEN_MS = 40_000L

    /** فاصل فحوص نصف المفتوح: يمر طلب واحد كل 10ث والباقي يُرفض فوراً */
    private const val ORIGIN_PROBE_GAP_MS = 10_000L

    /** رموز كلاودفلير التي معناها «الخادم الأصلي لا يمكن بلوغه» */
    fun isOriginDownCode(code: Int): Boolean = code == 521 || code == 522 || code == 523

    /** ★★★ V1.0.101 — أصل الموقع معطّل: يُرمى فوراً بدل انتظاع 20ث لكل
     *  محاولة، وتظهر رسالته للمستخدم كما هي */
    class OriginDownException(val host: String, val code: Int) :
        java.io.IOException("الموقع معطّل من مصدره (كلاودفلير $code) — جرّب بعد دقائق")

    /** علامة تجنّب أصل واحد — حقولها متطايرة لأن الفحوص المتوازية تشاركها */
    private class OriginMark(code: Int, now: Long) {
        @Volatile var code = code
        /** لحظة الغلق — الطلبات التي بدأت قبلها ليست فحوصاً */
        @Volatile var createdAt = now
        /** لحظة انتهاء التجنّب كاملاً */
        @Volatile var until = now + ORIGIN_DOWN_MS
        /** قبلها يُرفض كل طلب؛ بعدها يمر فحص واحد كل ORIGIN_PROBE_GAP_MS */
        @Volatile var nextProbeAt = now + ORIGIN_HALFOPEN_MS
        /** لحظة آخر سجل رفض — لا نُغرق السجل برفض كل طلب على حدة */
        @Volatile var lastLogAt = now
    }

    /** مضيف:منفذ ← {عدد الضربات المتتاليتان، لحظة آخر ضربة} */
    private val originStrikes = ConcurrentHashMap<String, Pair<Int, Long>>()

    /** مضيف:منفذ ← تجنّب سارٍ */
    private val originDown = ConcurrentHashMap<String, OriginMark>()

    /**
     * قاطع الأصل المعطّل لأي رابط — ويستدعيه المتصفح الخفي أيضاً قبل
     * حجز المتصفح الوحيد. انتهاء المهلة = قياس جديد بضربة معلّقة واحدة
     * (فيكفي 52x واحد لإعادة التجنّب)؛ نصف مفتوح = يحجز فتحة الفحص
     * ويمر؛ وإلا فرفض فوري بلا أي انتظار.
     */
    internal fun checkOriginDown(url: String) {
        val k = deadKey(url) ?: return
        val mark = originDown[k] ?: return
        val now = System.currentTimeMillis()
        if (now >= mark.until) {
            originDown.remove(k)
            originStrikes[k] = 1 to now
            return
        }
        if (now >= mark.nextProbeAt) {
            mark.nextProbeAt = now + ORIGIN_PROBE_GAP_MS
            return
        }
        if (now - mark.lastLogAt > 5_000L) {
            mark.lastLogAt = now
            Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                "قاطع الأصل المعطّل: يُتجنّب $k — كلاودفلير ${mark.code} مرتين متتاليتان قبل قليل",
                "الرابط المتجنب: ${short(url)}\nالموقع متوقف من جهة صاحبه — طلباته تُرفض فوراً، " +
                    "ويُفحص طلب واحد كل 10ث ليكشف عودته")
        }
        throw OriginDownException(k.substringBeforeLast(':'), mark.code)
    }

    /**
     * ★★★ V1.0.101 — رصد صحة الأصل بعد كل رد لمضيف مصدر (من fetchOnce):
     * 2xx = حي (صفّر العدّ وارفع أي تجنّب)؛ 521/522/523 = ضربة، والثانية
     * المتتالية تُغلق الأصل. فشل فحص نصف المفتوح يعيد الغلق فوراً.
     */
    private fun noteOriginHealth(url: String, code: Int, startedAt: Long) {
        if (!isSourceHost(url)) return
        val k = deadKey(url) ?: return
        val now = System.currentTimeMillis()
        val mark = originDown[k]
        if (code in 200..299) {
            originStrikes.remove(k)
            if (mark != null && now < mark.until && originDown.remove(k) != null) {
                Diag.i(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                    "الأصل عاد للعمل: $k — أُلغي تجنّبه قبل انتهاء مهلته",
                    "الرابط: ${short(url)}")
            }
            return
        }
        if (!isOriginDownCode(code)) return
        if (mark != null && now < mark.until) {
            // ردود طلبات كانت في الطريق قبل لحظة الغلق (الأقسام المتوازية)
            // ليست فحوصاً نصف مفتوحة — تُهمل بلا تجديد ولا سجل
            if (startedAt < mark.createdAt) return
            mark.code = code
            mark.until = now + ORIGIN_DOWN_MS
            mark.nextProbeAt = now + ORIGIN_HALFOPEN_MS
            Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                "الأصل لا يزال معطلاً: $k — فحص كلاودفلير $code فشل، وجُدِّد التجنّب",
                "الرابط: ${short(url)}")
            return
        }
        val prev = originStrikes[k]
        val streak = if (prev != null && now - prev.second < ORIGIN_STRIKE_MS) prev.first + 1 else 1
        originStrikes[k] = streak to now
        if (streak < 2) return
        originDown[k] = OriginMark(code, now)
        Diag.e(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
            "أصل الموقع معطّل: $k — كلاودفلير $code مرتين متتاليتان",
            "الرابط: ${short(url)}\nخادم الموقع الأصلي لا يجيب كلاودفلير — عطل جهة الموقع، " +
                "لا في التطبيق ولا في الشبكة. طلباته تُرفض فوراً برسالة صريحة بدل انتظاع " +
                "20ث لكل محاولة، ويُفحص طلب واحد كل 10ث ليكشف عودته")
    }

    /** ★★★ V1.0.101 — علامة «الأصل معطّل» السارية على مصدر ما الآن
     *  (null = سليم أو غير مقيس). يطابق نطاق المصدر نفسه فقط (بلا www)
     *  لا نطاقاته الفرعية: تعطّل مضيف مساعد (صور/واجهة) لا يحجب المصدر
     *  كله. وفي نصف المفتوح تُعتبر غير سارية (يُترك الفحص يمر). */
    private fun originMarkFor(siteId: String): OriginMark? {
        if (originDown.isEmpty()) return null
        val doms = siteDomainsById[siteId] ?: return null
        val now = System.currentTimeMillis()
        return originDown.entries.firstOrNull { (k, m) ->
            now < m.nextProbeAt && now < m.until &&
                k.substringBeforeLast(':').removePrefix("www.") in doms
        }?.value
    }

    /** رمز كلاودفلير الذي أُغلق بسببه أصل هذا المصدر — null إن كان سليماً */
    fun originDownCodeFor(siteId: String): Int? = originMarkFor(siteId)?.code

    /** يرمي OriginDownException إن كان أصل المصدر معطلاً الآن — نداؤه قبل
     *  جلب القوائم/البحث يوفّر حتى بدء الطلب، وبعد نتيجة فارغة يحوّلها
     *  من «لا توجد نتائج» إلى سبب صريح */
    fun raiseIfOriginDown(siteId: String) {
        originMarkFor(siteId)?.let { m ->
            throw OriginDownException(siteDomainsById[siteId]?.firstOrNull() ?: siteId, m.code)
        }
    }

    /** فشل مرحلة الاتصال (قبل أي استجابة): اتصال مرفوض أو مهلة تأسيس —
     *  لا يشمل مهلة القراءة (الخادم يعالج ببطء — الإعادة تضر أكثر)
     *  ★ v50 — فشل DNS (UnknownHost) صار اتصالياً: وي سيما ماتت DNS
     *  كلياً على شبكة المستخدم والاستعارة تعالجها (لا نحتاج جواب DNS
     *  أصلاً — نثبّت IP جاهزاً من مصدر حي) */
    private fun isConnectPhaseFailure(e: Throwable): Boolean = when (e) {
        is java.net.ConnectException -> true
        is java.net.UnknownHostException -> true
        is java.net.SocketTimeoutException ->
            e.message?.contains("failed to connect", ignoreCase = true) == true ||
                    e.message?.contains("connect timed out", ignoreCase = true) == true
        else -> false
    }

    // ------------------------------------------------------------------
    // ★★★ v38 — سقف جسم الرد (سدّ سكّة انفجار الذاكرة OOM نهائياً)
    // ------------------------------------------------------------------

    /**
     * أقصى ما يُقرأ من أي جسم استجابة (بايت). أكبر صفحة HTML مقيسة
     * في المصادر كلها ~330KB فسقف 2MB هامش هائل. الحادث الحقيقي
     * (لوغ جهاز المستخدم): حل سيرفر تحميل mycima تبع تحويل 302
     * لملف وسائط link.cddn.space فنزّله fetch التلقائي كاملاً داخل
     * كومة 256MB — انفجر OkHttp بـ OutOfMemoryError في خيطه الخلفي
     * ومات التطبيق وسط الفحص قبل حفظ تقريره. الآن مستحيل الحدوث.
     */
    private const val MAX_BODY_BYTES = 2L * 1024L * 1024L

    /** أنواع وسائط صريحة — لا يُقرأ منها إلا رأس تشخيصي صغير */
    private fun isMediaContent(type: String) =
        type.startsWith("video/") || type.startsWith("audio/")

    /**
     * ★ v38 — قراءة جسم الاستجابة بسقف صارم: يوقف القراءة فور بلوغ
     * السقف ثم يُغلق الرد فتُلغى القناة فوراً — لا بايت إضافي يؤخذ
     * من ملف ضخم مهما كان حجمه المعلن، والنص الفعلي (HTML/JSON)
     * يعود كاملاً في الحالات الطبيعية كلها.
     */
    private fun readBodyCapped(url: String, resp: okhttp3.Response, overrideCap: Long? = null): String {
        val body = resp.body ?: return ""
        val type = (resp.header("Content-Type") ?: "").lowercase()
        val cap = overrideCap ?: (if (isMediaContent(type)) 64L * 1024L else MAX_BODY_BYTES)
        val input = body.byteStream()
        val buf = ByteArray(16 * 1024)
        val out = java.io.ByteArrayOutputStream(cap.toInt())
        var total = 0L
        while (total < cap) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), cap - total).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        val declared = body.contentLength()
        if (declared > total) {
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** طلب واحد فعلي — جسم fetch الأصلي */
    private fun fetchOnce(
        url: String,
        referer: String?,
        extraHeaders: Map<String, String>,
        timeoutSec: Int?,
        connectSec: Int? = null,
        bodyCap: Long? = null
    ): FetchResult {
        val t0 = System.currentTimeMillis()
        val builder = Request.Builder().url(url).header("User-Agent", uaFor(url))
        baseHeaders.forEach { (k, v) -> if (k != "User-Agent") builder.header(k, safeHeaderValue(v)) }
        referer?.let { builder.header("Referer", safeHeaderValue(it)) }
        extraHeaders.forEach { (k, v) -> builder.header(k, safeHeaderValue(v)) }
        val readSec = (timeoutSec ?: timeoutSeconds) + 10
        return try {
            client.newBuilder()
                .connectTimeout((connectSec ?: connectTimeoutSecs()).toLong(), TimeUnit.SECONDS)
                .readTimeout(readSec.toLong(), TimeUnit.SECONDS)
                .build()
                .newCall(builder.build())
                .execute()
                .use { resp ->
                    // ★ v50 — وصل الرد بأي رمز = المضيف حي على هذه الشبكة:
                    // سجّله مرشحاً للاستعارة (IPه متاح الوصول مؤكداً)
                    hostOf(url)?.let { liveHosts[it] = System.currentTimeMillis() }
                    // ★ v38 — قراءة بسقف: لا تنزيل وسائط ضخمة عرضياً (OOM)
                    val body = readBodyCapped(url, resp, bodyCap)
                    // ★ v1.0.4 — سطر تشخيصي لكل طلب: الرمز والحجم والمدة
                    // ★★★ v74 — كل طلب GET يُسجَّل في قناة مصدره: الرمز والحجم
                    //   والزمن ووجه التحويل — العمود الفقري للسجل المتقدم
                    Diag.http(url, resp.code, System.currentTimeMillis() - t0,
                        body.length, resp.request.url.toString())
                    // ★★★ V1.0.101 — رصد صحة الأصل: 2xx يُحييه، و52x يتراكم
                    //   حتى يُغلق (فشل الرصد لا يوقف الطلب أبداً)
                    runCatching { noteOriginHealth(url, resp.code, t0) }
                    FetchResult(resp.code, body, resp.request.url.toString())
                }
        } catch (e: Exception) {
            // ★ v1.0.4 — الفشل باسم الصنف الحقيقي (تشخيص من جهاز المستخدم)
            // ★★★ v74 — فشل الاتصال يُسجَّل بصنفه الحقيقي في قناة المصدر
            Diag.httpFail(url, e, System.currentTimeMillis() - t0)
            throw e
        }
    }

    /**
     * طلب POST بجسد نصي — لواجهات JSON/النماذج الخاصة بالمواقع
     * (film_api.php، vidara /api/stream، firestream resolve، carateen …)
     * contentType فارغ → يُرسل بلا Content-Type (كملاحة fetch بلا جسد)
     */
    fun post(
        url: String,
        body: String,
        referer: String? = null,
        origin: String? = null,
        contentType: String = "application/json; charset=utf-8",
        extraHeaders: Map<String, String> = emptyMap()
    ): FetchResult {
        val t0 = System.currentTimeMillis()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", uaFor(url))
        if (contentType.isNotBlank()) builder.header("Content-Type", contentType)
        baseHeaders.forEach { (k, v) -> if (k != "User-Agent") builder.header(k, safeHeaderValue(v)) }
        referer?.let { builder.header("Referer", safeHeaderValue(it)) }
        origin?.let { builder.header("Origin", safeHeaderValue(it)) }
        extraHeaders.forEach { (k, v) -> builder.header(k, safeHeaderValue(v)) }
        builder.post(okhttp3.RequestBody.create(null, body))
        return try {
            client.newCall(builder.build()).execute().use { resp ->
                // ★ v50 — المضيف حي (مرشح استعارة) — وصل رد بأي رمز
                hostOf(url)?.let { liveHosts[it] = System.currentTimeMillis() }
                // ★ v38 — سقف القراءة نفسه في POST
                val text = readBodyCapped(url, resp)
                val result = FetchResult(resp.code, text, resp.request.url.toString())
                // ★★★ v74 — طلبات POST تُسجَّل في قناة مصدرها (رمز/حجم/زمن)
                Diag.http(url, resp.code, System.currentTimeMillis() - t0,
                    text.length, result.finalUrl, "POST")
                // ★ v65 — بوابة fsschal في POST أيضاً (بحث فرنش ستريم AJAX)
                if (result.isOk && isFsschalGate(result.body) && solveFsschal(url, result.body)) {
                    Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                        "بوابة حماية fsschal حُلَّت في POST — إعادة الطلب",
                        "الرابط: $url")
                    val retried = runCatching {
                        client.newCall(builder.build()).execute().use { resp2 ->
                            hostOf(url)?.let { liveHosts[it] = System.currentTimeMillis() }
                            val text2 = readBodyCapped(url, resp2)
                            FetchResult(resp2.code, text2, resp2.request.url.toString())
                        }
                    }.getOrNull()
                    if (retried != null && retried.isOk) return retried
                }
                result
            }
        } catch (e: Exception) {
            // ★ v50 — استعارة IP لمضيفي المصادر (نمط fetch — حجب CF إقليمي)
            if (isConnectPhaseFailure(e) && isSourceHost(url)) {
                hostOf(url)?.let { h ->
                    for (ip in borrowCandidates(h).take(3)) {
                        borrowPins[h] = ip to (System.currentTimeMillis() + BORROW_PIN_MS)
                        val r = runCatching {
                            client.newCall(builder.build()).execute().use { resp ->
                                val text = readBodyCapped(url, resp)
                                FetchResult(resp.code, text, resp.request.url.toString())
                            }
                        }.getOrNull()
                        if (r != null && r.isOk) {
                            Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                                "POST نجح عبر IP مستعار بعد فشل الاتصال المباشر",
                                "الرابط: $url\nالاستثناء الأصلي: ${e.javaClass.simpleName}")
                            return r
                        }
                        borrowPins.remove(h)
                    }
                }
            }
            // ★★★ v74 — فشل POST يُسجَّل بصنفه الحقيقي
            Diag.httpFail(url, e, System.currentTimeMillis() - t0, "POST")
            throw e
        }
    }

    // ═════════════════════════════════════════════════════════════════
    // ★★★ v86 — حصاد كوكيز الاستجابة (بروتوكول بوابة توكِنات ويت أنمي)
    // ═════════════════════════════════════════════════════════════════
    // توثيق امتداد Aniyomi العامِل (ar.witanime، إصلاح salmanbappi):
    // جلسة Laravel التي تُنشأ مع صفحة المشاهدة تُمرَّر يدوياً لطلبات
    // POST‏ /sources و/watch/stream-source — الامتداد يلتقط رؤوس
    // Set-Cookie من كل ردّ ويعيد إرسالها رأسَ Cookie صريحاً. هنا
    // نلتقطها صراحة ونثبّتها فوراً في مخزن الجلسة (دمج بالاسم) فيصلها
    // أي طلب لاحق على المضيف تلقائياً، ونرجعها نصاً للمستدعي أيضاً.

    /**
     * ★★★ v86 — GET يلتقط كوكيز Set-Cookie الخام من الردّ ويثبّتها
     * في المخزن. يعيد (النتيجة، رأس Cookie بصيغة "k=v; k2=v2").
     */
    fun fetchWithSetCookies(
        url: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutSec: Int? = null
    ): Pair<FetchResult, String> {
        val t0 = System.currentTimeMillis()
        val builder = Request.Builder().url(url).header("User-Agent", uaFor(url))
        baseHeaders.forEach { (k, v) -> if (k != "User-Agent") builder.header(k, safeHeaderValue(v)) }
        referer?.let { builder.header("Referer", safeHeaderValue(it)) }
        extraHeaders.forEach { (k, v) -> builder.header(k, safeHeaderValue(v)) }
        val readSec = (timeoutSec ?: timeoutSeconds) + 10
        return try {
            client.newBuilder()
                .connectTimeout(connectTimeoutSecs().toLong(), TimeUnit.SECONDS)
                .readTimeout(readSec.toLong(), TimeUnit.SECONDS)
                .build()
                .newCall(builder.build())
                .execute()
                .use { resp ->
                    hostOf(url)?.let { liveHosts[it] = System.currentTimeMillis() }
                    val body = readBodyCapped(url, resp)
                    Diag.http(url, resp.code, System.currentTimeMillis() - t0,
                        body.length, resp.request.url.toString())
                    val cookieHeader = harvestSetCookies(url, resp)
                    FetchResult(resp.code, body, resp.request.url.toString()) to cookieHeader
                }
        } catch (e: Exception) {
            Diag.httpFail(url, e, System.currentTimeMillis() - t0)
            throw e
        }
    }

    /**
     * ★★★ v86 — POST يلتقط كوكيز Set-Cookie الخام من الردّ ويثبّتها
     * في المخزن (نفس عقد post العادي: contentType فارغ → بلا Content-Type).
     */
    fun postWithSetCookies(
        url: String,
        body: String,
        referer: String? = null,
        origin: String? = null,
        contentType: String = "",
        extraHeaders: Map<String, String> = emptyMap()
    ): Pair<FetchResult, String> {
        val t0 = System.currentTimeMillis()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", uaFor(url))
        if (contentType.isNotBlank()) builder.header("Content-Type", contentType)
        baseHeaders.forEach { (k, v) -> if (k != "User-Agent") builder.header(k, safeHeaderValue(v)) }
        referer?.let { builder.header("Referer", safeHeaderValue(it)) }
        origin?.let { builder.header("Origin", safeHeaderValue(it)) }
        extraHeaders.forEach { (k, v) -> builder.header(k, safeHeaderValue(v)) }
        builder.post(okhttp3.RequestBody.create(null, body))
        return try {
            client.newCall(builder.build()).execute().use { resp ->
                hostOf(url)?.let { liveHosts[it] = System.currentTimeMillis() }
                val text = readBodyCapped(url, resp)
                Diag.http(url, resp.code, System.currentTimeMillis() - t0,
                    text.length, resp.request.url.toString(), "POST")
                val cookieHeader = harvestSetCookies(url, resp)
                FetchResult(resp.code, text, resp.request.url.toString()) to cookieHeader
            }
        } catch (e: Exception) {
            Diag.httpFail(url, e, System.currentTimeMillis() - t0, "POST")
            throw e
        }
    }

    /** يلتقط Set-Cookie خاماً من ردّ ويثبّتها في المخزن — يعيد رأس Cookie جاهزاً */
    private fun harvestSetCookies(url: String, resp: okhttp3.Response): String {
        val raw = resp.headers("Set-Cookie")
        if (raw.isEmpty()) return ""
        val pairs = raw.mapNotNull { it.substringBefore(";").trim().takeIf { s -> s.isNotEmpty() } }
        if (pairs.isEmpty()) return ""
        hostOf(url)?.let { h -> installCookies(h, pairs.joinToString("; ")) }
        return pairs.joinToString("; ")
    }

    /** ★ v86 — قيمة كوكي من المخزن لمضيف رابط (XSRF-TOKEN مثلاً) */
    fun cookieValue(url: String, name: String): String? {
        val host = hostOf(url) ?: return null
        return runCatching { cookieStore[host]?.firstOrNull { it.name == name }?.value }.getOrNull()
    }

    /** طلب POST نموذج (application/x-www-form-urlencoded) — نقطة topcinema AJAX */
    fun postForm(
        url: String,
        form: Map<String, String>,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): FetchResult {
        val t0 = System.currentTimeMillis()
        val formBody = okhttp3.FormBody.Builder().apply {
            form.forEach { (k, v) -> add(k, v) }
        }.build()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", uaFor(url))
        baseHeaders.forEach { (k, v) -> if (k != "User-Agent") builder.header(k, safeHeaderValue(v)) }
        referer?.let { builder.header("Referer", safeHeaderValue(it)) }
        extraHeaders.forEach { (k, v) -> builder.header(k, safeHeaderValue(v)) }
        builder.post(formBody)
        return try {
            client.newCall(builder.build()).execute().use { resp ->
                // ★ v50 — المضيف حي (مرشح استعارة) — وصل رد بأي رمز
                hostOf(url)?.let { liveHosts[it] = System.currentTimeMillis() }
                // ★ v38 — سقف القراءة نفسه في POST-FORM
                val text = readBodyCapped(url, resp)
                // ★★★ v74 — تسجيل POST النموذج في قناة مصدره
                Diag.http(url, resp.code, System.currentTimeMillis() - t0,
                    text.length, resp.request.url.toString(), "POST")
                FetchResult(resp.code, text, resp.request.url.toString())
            }
        } catch (e: Exception) {
            // ★ v50 — استعارة IP لمضيفي المصادر (نمط fetch — حجب CF إقليمي)
            if (isConnectPhaseFailure(e) && isSourceHost(url)) {
                hostOf(url)?.let { h ->
                    for (ip in borrowCandidates(h).take(3)) {
                        borrowPins[h] = ip to (System.currentTimeMillis() + BORROW_PIN_MS)
                        val r = runCatching {
                            client.newCall(builder.build()).execute().use { resp ->
                                val text = readBodyCapped(url, resp)
                                FetchResult(resp.code, text, resp.request.url.toString())
                            }
                        }.getOrNull()
                        if (r != null && r.isOk) {
                            Diag.w(Diag.Cat.NET, Diag.siteForUrl(url) ?: "all",
                                "POST نموذج نجح عبر IP مستعار بعد فشل الاتصال المباشر",
                                "الرابط: $url\nالاستثناء الأصلي: ${e.javaClass.simpleName}")
                            return r
                        }
                        borrowPins.remove(h)
                    }
                }
            }
            // ★★★ v74 — فشل POST النموذج يُسجَّل بصنفه الحقيقي
            Diag.httpFail(url, e, System.currentTimeMillis() - t0, "POST")
            throw e
        }
    }

    /** جلب مع إعادة المحاولة (تدوير IP الخروج لا ينطبق على الجهاز لكن الشبكات تتقطع) */
    fun fetchWithRetry(
        url: String,
        referer: String? = null,
        retries: Int = 2,
        timeoutSec: Int? = null,
        // ★ v75 — ترويسات إضافية ثابتة عبر كل المحاولات (ترويسات
        // ملاحية كاملة كالمتصفح — يتطلبها درع h_check لفليميكس بحثه)
        extraHeaders: Map<String, String> = emptyMap()
    ): FetchResult {
        var last: FetchResult? = null
        repeat(retries + 1) { attempt ->
            try {
                val r = fetch(url, referer, extraHeaders = extraHeaders, timeoutSec = timeoutSec)
                if (r.isOk && !isChallenge(r.body)) return r
                // ★ v1.0.4 — كشف تحدي الحماية يُسجّل صراحة (سبب شائع
                // لتعطّل سيرفر على جهاز دون غيره)
                if (isChallenge(r.body))
                last = r
            } catch (e: Exception) {
                if (attempt == retries) throw e
            }
            Thread.sleep(700L * (attempt + 1))
        }
        return last ?: throw IllegalStateException("فشل الطلب: $url")
    }

    /** عميل فحص سريع — مهلات قصيرة جداً لترتيب المرايا حسب حيويتها
     *  ★ v1.1.0 — رفع خفيف للمهلات: المستخدمون على شبكات دولية والفحص
     *  يجري بالتوازي فلا يضيف أي انتظار تسلسلي
     *  ★ v1.0.6 — رفع إضافي (قياس حي: مرايا phoenix workers.dev ترد 206
     *  في 4.8–5.1ث من مختبر سريع! — المهلات القديمة كانت تعلنها ميتة
     *  وهي حية بطيئة، والفشل السريع الوحيد الحقيقي هو 403/404/رفض اتصال) */
    private val probeClient: OkHttpClient by lazy {
        playbackClient.newBuilder()
            .callTimeout(8_000L, TimeUnit.MILLISECONDS)
            .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
            .readTimeout(7_000L, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()
    }

    /**
     * فحص حيوية رابط وسائط مباشر — طلب Range لبايت واحد:
     * يكفي 206/200/30x للإشارة إلى أن المستضيف يستجيب.
     * أي استثناء أو 4xx/5xx = غير حي.
     */
    /**
     * v2.3.3 — GET بلا اتباع التوجيه — يعيد هدف Location
     *  للرد 3xx أو null (مطلوب لتتبع بوابات التحويل مثل
     *  kokoflix بفرنش ستريم — تكشف المزوّد الحقيقي خلف البوابة)
     * ★★★ v124 — معامل ترويسات إضافية (اختياري — بلا أثر على
     *  المستدعين الحاليين): بوابات ويتا أنمي تفحص client hints
     *  وهوية المتصفح، فتُمرَّر ترويسات re-3arabi كاملة هنا وتتقدم
     *  على ترويسات القاعدة (User-Agent منها يُستبدل كما في fetch).
     */
    fun locationOf(
        url: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? {
        val t0 = System.currentTimeMillis()
        val builder = Request.Builder().url(url).header("User-Agent", uaFor(url))
        baseHeaders.forEach { (k, v) -> if (k != "User-Agent") builder.header(k, safeHeaderValue(v)) }
        extraHeaders.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true)) builder.header("User-Agent", v)
            else builder.header(k, safeHeaderValue(v))
        }
        referer?.let { builder.header("Referer", safeHeaderValue(it)) }
        return runCatching {
            client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
                .newCall(builder.build())
                .execute()
                .use { resp ->
                                        if (resp.code in 300..399) resp.header("Location") else null
                }
        }.getOrNull()
    }

    /**
     * ★ v38 — مطاردة التحويلات يدوياً: بلا اتباع تلقائي وبلا تنزيل
     * جسم إطلاقاً. يفتح الرابط ويلتقط Location لكل رد 30x (حتى 8
     * قفزات) ويعيد الرابط النهائي الذي استقر عليه الرد مع كوده —
     * كل استجابة تُغلق فور قراءة ترويستها فقط.
     * الغرض: بوابات التحميل (mycima secure_stream) التي تحوّل 302
     * مباشرة لملف وسائط ضخم (link.cddn.space) — fetch التلقائي كان
     * يتبع التحويل وينزّل الملف كاملاً فينفجر التطبيق (قياس حي).
     * يعيد null عند فشل المطاردة كلها.
     */
    fun chaseRedirects(url: String, referer: String? = null, maxHops: Int = 8): FetchResult? {
        return runCatching {
            var current = url
            var code = 0
            val noFollow = client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            repeat(maxHops) {
                val b = Request.Builder().url(current).header("User-Agent", uaFor(current))
                baseHeaders.forEach { (k, v) -> if (k != "User-Agent") b.header(k, safeHeaderValue(v)) }
                referer?.let { b.header("Referer", safeHeaderValue(it)) }
                noFollow.newCall(b.build()).execute().use { resp ->
                    code = resp.code
                    val loc = resp.header("Location")
                    if (code in 300..399 && !loc.isNullOrBlank()) {
                        current = runCatching {
                            current.toHttpUrl().resolve(loc)?.toString()
                        }.getOrNull() ?: loc
                    } else {
                        return FetchResult(code, "", resp.request.url.toString())
                    }
                }
            }
            FetchResult(code, "", current)
        }.getOrNull()
    }

    fun probeAlive(url: String, referer: String? = null): Boolean =
        probeAlive(url, referer?.let { mapOf("Referer" to it) } ?: emptyMap())

    /**
     * ★ v1.0.6 — فحص حيوية بترويسات كاملة كما سيطلبها المشغل فعلياً:
     * مواقع كثيرة (upns!) تقبل الرابط بلا مرجع/بترويسات الرابط المُحلّ
     * وترفضه إذا أضفنا مرجع الموقع الأصلي — فالفحص يجب أن يطابق التشغيل.
     */
    fun probeAlive(url: String, headers: Map<String, String>): Boolean = runCatching {
        fun reqBuilder(): Request.Builder {
            val b = Request.Builder().url(url).header("User-Agent", uaFor(url))
            headers.forEach { (k, v) ->
                if (k.equals("User-Agent", ignoreCase = true)) b.header("User-Agent", v)
                else b.header(k, safeHeaderValue(v))
            }
            return b
        }
        val req = reqBuilder()
            .header("Range", "bytes=0-0")
            .head() // HEAD أخف — وبعض المستضيفين لا يدعمونه فنسقط إلى GET
            .build()
        // ★★★ v78 — درع الاتصال المسموم: 403/429/5xx المتقلبة تُعاد
        //   باتصال جديد (قياس Voe: ~30% من الاتصالات الجديدة تُرفض
        //   كاملة مهما كانت الهوية — والمكالمة الجديدة تفتح نرددة جديدة)
        val code = flakyAwareExecute(probeClient, req) { it.code }
        if (code in 200..399) return true
        // بعض المرايا لا تدعم HEAD — نعيد بـ GET جزئي
        val get = reqBuilder()
            .header("Range", "bytes=0-1")
            .build()
        val code2 = flakyAwareExecute(probeClient, get) { it.code }
        code2 in 200..399
    }.getOrDefault(false)

    // ------------------------------------------------------------------
    // ★★★ v12 — تحقق الوسائط الحقيقي (probeIsMedia)
    // ------------------------------------------------------------------

    /**
     * عميل تحقق الوسائط: يتبع التوجيهات (302 من get_video إلى CDN)
     * بمهلات قصيرة — نفس طبقة ثقة المشغل.
     */
    private val mediaProbeClient: OkHttpClient by lazy {
        playbackClient.newBuilder()
            .callTimeout(9_000L, TimeUnit.MILLISECONDS)
            .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
            .readTimeout(7_000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * ★★★ v12 — يفحص أن الرابط يقدم وسائط فعلية (فحص حي على streamtape:
     * get_video يرد HTTP 200 بجسم JSON {"status":403/500} — فحص الرمز
     * وحده كان يقبلها زوراً). يعيد الرابط النهائي بعد التوجيهات عند
     * النجاح، أو null عند أي من: رمز غير 2xx/3xx، نوع محتوى نصي
     * (text/html أو json)، أو جسم يبدأ بـ{"status" أو '<'.
     */
    fun probeIsMedia(url: String, referer: String?): String? = runCatching {
        val b = Request.Builder().url(url)
            .header("User-Agent", uaFor(url))
            .header("Accept", "*/*")
            .header("Range", "bytes=0-1024")
        referer?.let { b.header("Referer", safeHeaderValue(it)) }
        mediaProbeClient.newCall(b.build()).execute().use { resp ->
            if (resp.code !in 200..399) return@runCatching null
            val ct = (resp.header("Content-Type") ?: "")
                .substringBefore(';').trim().lowercase()
            if (ct.startsWith("text/") || ct.contains("json")) return@runCatching null
            val head = runCatching { resp.peekBody(64L).string() }.getOrDefault("")
            // ★ كشف مغلف خطأ JSON (get_video يرد 200 بجسم {"status":403/500}): نبني الفحص من قطع بسيطة بلا اقتباسات مهربة — جسم ثنائي أو قائمة وسائط لا يبدأ بـ{ أبداً، والنص الحرّ قصير (<200 حرف)
            val jsonErr = head.length in 1..200 && head.startsWith("{") && head.contains("status")
            if (jsonErr) return@runCatching null
            if (head.isNotEmpty() && head.trimStart().startsWith("<")) return@runCatching null
            // نجاح: الرابط النهائي (بعد التوجيهات) — جاهز للتشغيل المباشر
            resp.request.url.toString()
        }
    }.getOrNull()

    // ------------------------------------------------------------------
    // ★★★ v44 — فحص معقولية الوسائط (حارس «ليس للعمل» المركزي)
    // ------------------------------------------------------------------

    /** نتيجة فحص المعقولية: ok=true يُشغّل؛ وإلا reason يُعرض ويُتجاوز
     *  المشغل تلقائياً للسيرفر التالي */
    data class MediaSanity(val ok: Boolean, val reason: String? = null)

    /** أقل مدة مقبولة لعمل حقيقي (فيلم/حلقة/أنمي) — إعلانات المقاطع القصيرة
     *  (إباحية كانت أو قماراً) لا تبلغها أبداً (قياس حالة المستخدم: 8 ثوانٍ) */
    private const val MIN_MEDIA_SECONDS = 90

    /** أصغر ملف وسائط منطقي عند تعذّر قراءة المدة — إعلان 8-60 ثانية
     *  لا يتجاوز الميغابايتات القليلة بينما أضعف حلقة حقيقية أكبر منه */
    private const val MIN_MEDIA_BYTES = 4L * 1024 * 1024

    /** قراءة عدد 32-بت غير موقع من بايتات MP4 */
    private fun u32be(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
                ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

    /**
     * مدة MP4 من صندوق moov/mvhd داخل أول نافذة من بايتات الملف
     * (ملفات faststart — الغالبية — تحمل moov في البداية) — أو null.
     * يمشي صناديق المستوى الأعلى بأطوالها الصحيحة فلا يخدعه وجود
     * بايتات «mvhd» عشوائية داخل mdat.
     */
    private fun mp4DurationSeconds(bytes: ByteArray): Double? = runCatching {
        var off = 0
        var moovStart = -1
        var moovLen = 0
        while (off + 8 <= bytes.size) {
            val size = u32be(bytes, off).toInt()
            val type = String(bytes, off + 4, 4, Charsets.ISO_8859_1)
            if (size < 8) break
            if (type == "moov") {
                moovStart = off
                moovLen = minOf(size, bytes.size - off)
                break
            }
            off += size
        }
        if (moovStart < 0) return null
        var p = moovStart + 8
        val end = moovStart + moovLen
        while (p + 8 <= end) {
            val csize = u32be(bytes, p).toInt()
            val ctype = String(bytes, p + 4, 4, Charsets.ISO_8859_1)
            if (ctype == "mvhd") {
                if (p + 8 + 4 > end) return null
                val ver = bytes[p + 8].toInt() and 0xFF
                return when {
                    ver == 1 && p + 8 + 28 < end -> {
                        val ts = u32be(bytes, p + 8 + 20)
                        val durHi = u32be(bytes, p + 8 + 24)
                        val durLo = u32be(bytes, p + 8 + 28)
                        if (ts > 0) ((durHi shl 32) or durLo).toDouble() / ts.toDouble() else null
                    }
                    p + 8 + 20 < end -> {
                        val ts = u32be(bytes, p + 8 + 12)
                        val dur = u32be(bytes, p + 8 + 16)
                        if (ts > 0) dur.toDouble() / ts.toDouble() else null
                    }
                    else -> null
                }
            }
            if (csize < 8) break
            p += csize
        }
        null
    }.getOrNull()

    /**
     * ★★★ V1.0.14 — مدة mvhd داخل نافذة بايتات غير محاذية لبداية ملف
     * (نافذة الذيل): يمسح عن مواضع «mvhd» ويقبل أول تحليل سليم —
     * حقول الأزمنة مقيّدة (timescale ≤ 100000 والمدة ≤ 48 ساعة) فلا
     * تنخدع بايتات عشوائية تحمل التسمية نفسها داخل mdat.
     */
    private fun mvhdDurationInWindow(b: ByteArray): Double? = runCatching {
        val n = b.size
        var i = 0
        while (i + 28 < n) {
            // ابحث عن «mvhd» التالي
            var j = i
            while (j + 4 <= n && !(b[j] == 'm'.code.toByte() && b[j + 1] == 'v'.code.toByte() &&
                        b[j + 2] == 'h'.code.toByte() && b[j + 3] == 'd'.code.toByte())) j++
            if (j + 28 >= n) return null
            val ver = b[j + 4].toInt() and 0xFF
            val dur: Double? = when {
                ver == 1 && j + 36 < n -> {
                    val ts = u32be(b, j + 24)
                    val hi = u32be(b, j + 28)
                    val lo = u32be(b, j + 32)
                    if (ts in 1..100_000L) ((hi shl 32) or lo).toDouble() / ts.toDouble() else null
                }
                j + 24 < n -> {
                    val ts = u32be(b, j + 16)
                    val dur2 = u32be(b, j + 20)
                    if (ts in 1..100_000L) dur2.toDouble() / ts.toDouble() else null
                }
                else -> null
            }
            if (dur != null && dur in 0.5..172_800.0) return dur
            i = j + 4
        }
        null
    }.getOrNull()

    /**
     * ★★★ V1.0.14 — مدة ملف الوسائط بالثواني عبر Range خفيف (لأبواب
     * تسليم الالتقاط في WebView): قراءة moov/mvhd من رأس الملف أولاً
     * (ملفات faststart)، فإن لم يكن فهناك فمن ذيله (ترتيب ffmpeg الافتراضي
     * قبل faststart — ووردبريس لا يعيد الترتيب) — أو null عند تعذّر القراءة.
     * الرفض بالدليل الإيجابي فقط: فشل القراءة لا يعني إعلاناً.
     */
    fun probeMediaDurationSec(url: String, headers: Map<String, String>): Double? = runCatching {
        if (!url.startsWith("http")) return null
        val h = HashMap<String, String>(headers.size + 2)
        headers.forEach { (k, v) -> h[k] = safeHeaderValue(v) }
        if (h.keys.none { it.equals("User-Agent", ignoreCase = true) })
            h["User-Agent"] = uaFor(url)
        if (h.keys.none { it.equals("Accept", ignoreCase = true) })
            h["Accept"] = "*/*"

        fun getBytes(u: String, range: String): Pair<okhttp3.Response, ByteArray>? {
            val b = Request.Builder().url(u)
            h.forEach { (k, v) -> b.header(k, v) }
            b.header("Range", range)
            val resp = chainClient.newCall(b.build()).execute()
            return try {
                if (resp.code !in 200..399) null else resp to resp.peekBody(300_000L).bytes()
            } catch (t: Throwable) {
                runCatching { resp.close() }
                null
            }
        }

        fun totalSizeOf(resp: okhttp3.Response): Long? {
            resp.header("Content-Range")?.let { cr ->
                Regex("""bytes\s+\d+-\d+/(\d+)""").find(cr)?.groupValues?.get(1)
                    ?.toLongOrNull()?.let { return it }
            }
            resp.header("Content-Length")?.toLongOrNull()?.let { return it }
            return null
        }

        val head = getBytes(url, "bytes=0-262143") ?: return null
        val (resp, headBytes) = head
        try {
            // قائمة HLS؟ مدتها من EXTINF إن كانت مكتملة
            val headText = String(headBytes, Charsets.UTF_8)
            if (headText.startsWith("#EXTM3U")) {
                return if (headText.contains("#EXT-X-STREAM-INF")) null
                else hlsPlaylistSeconds(headText)
            }
            // (أ) moov في الرأس (faststart)
            mp4DurationSeconds(headBytes)?.let { return it }
            // (ب) moov في الذيل — نافذة أخيرة 256KB
            val size = totalSizeOf(resp)
            if (size != null && size > 262_144L) {
                val from = (size - 262_144L).coerceAtLeast(0L)
                val tail = getBytes(url, "bytes=$from-${size - 1}")
                if (tail != null) {
                    val (tresp, tbody) = tail
                    try {
                        if (!String(tbody.copyOf(64), Charsets.UTF_8).startsWith("#EXTM3U"))
                            mvhdDurationInWindow(tbody)?.let { return it }
                    } finally { runCatching { tresp.close() } }
                }
            }
            null
        } finally {
            runCatching { resp.close() }
        }
    }.getOrNull()

    /** مجموع مدد قائمة وسائط HLS مكتملة (#EXT-X-ENDLIST) — أو null
     *  للقائمة الحية/غير المكتملة (البث المباشر يُقبل دائماً) */
    private fun hlsPlaylistSeconds(body: String): Double? {
        if (!body.contains("#EXT-X-ENDLIST")) return null
        var total = 0.0
        var any = false
        for (m in Regex("""#EXTINF:([0-9]+(?:\.[0-9]+)?)""").findAll(body)) {
            m.groupValues[1].toDoubleOrNull()?.let { total += it; any = true }
        }
        return if (any) total else null
    }

    /**
     * ★★★ v44 — الحارس المركزي لطلب المستخدم الحرفي: «ممنوع منعاً باتاً
     * أن يظهر فيديو ليس للفلم او حلقة المسلسل او حلقة الانمي».
     *
     * بعد حل أي سيرفر إلى رابط نهائي وقبل عرضه على المشغل نفحصه بطلب
     * Range واحد صغير (≤256KB):
     *  - MP4: تحليل moov/mvhd → المدة < 90 ثانية = مقطع إعلاني يُرفض؛
     *    وإن غاب moov عن النافذة فالملف الكلي أصغر من 4MB = إعلان يُرفض
     *  - HLS: قائمة مكتملة محمّل مددها < 90 ثانية = إعلان يُرفض؛
     *    قائمة master تُتبّع لأول جودة بطلب واحد إضافي؛ البث الحي مقبول
     *  - القاعدة الذهبية: الرفض بالدليل الإيجابي فقط — أي فشل فحص =
     *    قبول (لا يُعاقب المحتوى السليم أبداً)
     * (قياس الحالة التي فجّرت الطلب: فيلم «فار بـ 7 ترواح» في شاهد فور يو
     *  يُشغّل مقطعاً إباحياً مدته 8 ثوانٍ عبر بوابة froozla → bigwarp —
     *  الحارس يرفضه خلال ثانية ويتجاوز المشغل للسيرفر التالي أو لرسالة
     *  صادقة بدل عرضه على المشاهد)
     */
    fun probeMediaSanity(url: String, headers: Map<String, String>): MediaSanity =
        runCatching {
            if (!url.startsWith("http")) return MediaSanity(true)
            val h = HashMap<String, String>(headers.size + 2)
            headers.forEach { (k, v) -> h[k] = safeHeaderValue(v) }
            if (h.keys.none { it.equals("User-Agent", ignoreCase = true) })
                h["User-Agent"] = uaFor(url)
            if (h.keys.none { it.equals("Accept", ignoreCase = true) })
                h["Accept"] = "*/*"

            fun totalSizeOf(resp: okhttp3.Response): Long? {
                resp.header("Content-Range")?.let { cr ->
                    Regex("""bytes\s+\d+-\d+/(\d+)""").find(cr)?.groupValues?.get(1)
                        ?.toLongOrNull()?.let { return it }
                }
                resp.header("Content-Length")?.toLongOrNull()?.let { return it }
                return null
            }

            fun get(u: String, range: String): Pair<okhttp3.Response, ByteArray>? {
                val b = Request.Builder().url(u)
                h.forEach { (k, v) -> b.header(k, v) }
                b.header("Range", range)
                val resp = chainClient.newCall(b.build()).execute()
                return try {
                    if (resp.code !in 200..399) null
                    // ★ بايتات خام — جسم MP4 ثنائي: فكّه كنص يفسده
                    // (UTF-8 البديل يبدّل المتتاليات غير الصالحة) فيتكسر
                    // تحليل صناديق moov — هنا يُقرأ كما هو
                    else resp to resp.peekBody(300_000L).bytes()
                } catch (t: Throwable) {
                    runCatching { resp.close() }
                    null
                }
            }

            fun rejectShortPlaylist(bodyText: String): MediaSanity? {
                val secs = hlsPlaylistSeconds(bodyText) ?: return null
                return if (secs < MIN_MEDIA_SECONDS) MediaSanity(
                    false,
                    "قائمة بث إعلانية قصيرة (${secs.toInt()} ثانية فقط — أقصر من أي حلقة حقيقية)"
                ) else null
            }

            val first = get(url, "bytes=0-262143") ?: return MediaSanity(true)
            val (resp, headBytes) = first
            try {
                // قوائم m3u8 نصية ASCII/UTF-8 — تُفك للنص بأمان هنا فقط
                val headText = String(headBytes, Charsets.UTF_8)
                // (أ) قائمة HLS — المدة من EXTINF
                if (headText.startsWith("#EXTM3U")) {
                    if (headText.contains("#EXT-X-STREAM-INF")) {
                        val line = headText.lineSequence().map { it.trim() }
                            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                        val variant = line?.let { l ->
                            runCatching { URI(url).resolve(l).toString() }.getOrDefault(l)
                        } ?: return MediaSanity(true)
                        val second = get(variant, "bytes=0-131071") ?: return MediaSanity(true)
                        val (vresp, vbodyBytes) = second
                        try {
                            rejectShortPlaylist(String(vbodyBytes, Charsets.UTF_8))
                                ?.let { return it }
                        } finally { runCatching { vresp.close() } }
                        return MediaSanity(true)
                    }
                    rejectShortPlaylist(headText)?.let { return it }
                    return MediaSanity(true)
                }
                // ★★★ V1.0.90 (سجل stw6p85: بث العربي بلس DASH
                //   manifest.mpd سليم 3.3KB رُفض «أصغر من حلقة»):
                //   مانيفست mpd XML نصي صغير دوماً (كيلوبايتات
                //   قليلة) — ليس ملف وسائط. يُقبل فوراً.
                if (headText.trimStart().startsWith("<?xml") ||
                    headText.contains("<MPD")
                ) {
                    return MediaSanity(true)
                }
                // (ب) ملف ثنائي — المدة من moov إن أمكن ثم الحجم
                val size = totalSizeOf(resp)
                // ★★★ V1.0.14 — الرأس ثم الذيل: ملفات ووردبريس كثيراً ما
                //   تحمل moov في الذيل (ffmpeg بلا faststart) — قياس فجر:
                //   إعلان 50ث اجتاز الفحص لأن moovه ليس في أول 256KB
                var dur = mp4DurationSeconds(headBytes)
                if (dur == null && size != null && size > 262_144L) {
                    val from = (size - 262_144L).coerceAtLeast(0L)
                    val tail = get(url, "bytes=$from-${size - 1}")
                    if (tail != null) {
                        val (tresp, tbody) = tail
                        try {
                            if (!String(tbody.copyOf(64), Charsets.UTF_8).startsWith("#EXTM3U"))
                                dur = mvhdDurationInWindow(tbody)
                        } finally { runCatching { tresp.close() } }
                    }
                }
                if (dur != null) {
                    return if (dur < MIN_MEDIA_SECONDS) MediaSanity(
                        false,
                        "مقطع إعلاني قصير (${dur.toInt()} ثانية فقط) وليس العمل المطلوب"
                    ) else MediaSanity(true)
                }
                if (size != null && size in 1 until MIN_MEDIA_BYTES) {
                    return MediaSanity(
                        false,
                        "ملف وسائط حجمه ${size / 1024}KB — أصغر من أي حلقة حقيقية"
                    )
                }
                MediaSanity(true)
            } finally {
                runCatching { resp.close() }
            }
        }.getOrDefault(MediaSanity(true))

    /**
     * ★ v1.0.7 — ترويسات طلب البث «الدنيا» (تصحيح جذري لقياس v1.0.6):
     * قياس حي 2026-10-09 (مصفوفة 5 أشكال طلب × مضيفين) كشف أن عائلة
     * cdnz.quest (anafast.cyou → afast-eco3، وفيدوبا → vroba-store*)
     * تحجب 403 أي طلب يحمل:
     *   • Accept-Language (بأي قيمة! حتى «*»)
     *   • sec-fetch-dest/mode/site (أي قيمة)
     *   • Accept: video/webm,…
     * بينما تقبل الطلب الدنيا (UA ± مرجع ± Range ± ترويسة Accept العامة) —
     * والترويسات الغنية التي أضفناها في v1.0.6 (لمصلحة موقع ميت
     * ظل 403 من كل الشبكات أصلاً!) هي التي كسرت تشغيل cdnz.quest على
     * جهاز المستخدم: الفحص كان دنياً فيمرّ والمشغل غنياً فيُحجب —
     * لهذا «فاز» الفحص وفشل التشغيل.
     * القاعدة الجديدة: الطلب الدنيا فقط، ونضيف ترويسة Accept العامة
     * (نمط XHR المتصفح — مقيس يمر على كل العائلات).
     */
    fun withBrowserPlaybackDefaults(headers: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>(headers)
        if (out.keys.none { it.equals("Accept", ignoreCase = true) }) out["Accept"] = "*/*"
        return out
    }

    // ------------------------------------------------------------------
    // ★ v1.0.7 — فحص سلسلة HLS كاملة (master → قائمة فرعية → قطعة)
    // ------------------------------------------------------------------

    /** نتيجة فحص سلسلة البث */
    data class MediaChainResult(
        val ok: Boolean,
        /** الطبقة الفاشلة: "الرابط" / "القائمة الفرعية" / "القطع" أو null عند النجاح */
        val failedLayer: String?,
        val failedUrl: String?,
        val httpCode: Int?,
        /** هو m3u8 فعلاً؟ (لكشف HLS بلا امتداد مثل upns master.1791…) */
        val isHls: Boolean,
        /** ★ v1.0.0 — كل جودات قائمة master مفحوصة واحداً واحداً (HLS فقط) */
        val qualities: List<MediaQuality> = emptyList(),
        /** ★ v1.0.0 — الصيغة الحقيقية من البايتات السحرية: MP4/MKV/WEBM/TS/FLV (HLS لقوائم m3u8) */
        val format: String? = null,
        /** ★ v1.0.0 — الحجم الكلي للملف المباشر بالبايت (من Content-Range/Length) */
        val contentLength: Long? = null,
        /** ★★★ V1.0.106 — الفشل «مهلة شبكة» لا رفض خادم: لا ردّ HTTP وصل
         *  (httpCode = null) قبل انقضاء مهلة الفحص. مهلة ≠ حجب — الرابط
         *  قد يكون حياً على شبكة بطيئة (ملفات فينكس mkv أول بايت لها
         *  4-5ث حتى من خط سريع) فيُترك الحكم لمن يطلب الفحص */
        val timedOut: Boolean = false,
        /** ★ V1.0.106 — صنف آخر خطأ شبكة في الفحص (للتشخيص فقط) */
        val netError: String? = null
    )

    /** جودة واحدة في قائمة master: التسمية + نتيجة فحصها الكامل */
    data class MediaQuality(
        val label: String,
        val ok: Boolean,
        val httpCode: Int? = null
    )

    /** مهلة كل طبقة من فحص السلسلة
     *  ★★★ V1.0.106 — 9ث ← 14ث، والمهلة لا تُعاد: أول بايت ملفات فينكس
     *   المباشرة (mkv بـ150-390 ميغابايت على workers.dev) يصل خلال
     *   4-5ث حتى من خط سريع، وعلى شبكة المستخدم البطيئة كان يتجاوز 9ث
     *   فتُقتل المحاولة الأولى وتُعاد فتُقتل الثانية: 18.4ث ثم «رفض»
     *   زائف يقتل رابطاً حياً ويطلق التقاطاً جديداً من الصفر (سجل
     *   swjghsz/swlxx4a: Juuou E3 وTsurikichi E3 حُلّا ثم رُفضا هكذا).
     *   الآن: محاولة صبورة واحدة عند المهلة (لا تكرار يضاعفها)، والفشل
     *   يُعلن «مهلة» no-verdict لا «محجوب» */
    private val chainClient: OkHttpClient by lazy {
        playbackClient.newBuilder()
            .callTimeout(14_000L, TimeUnit.MILLISECONDS)
            .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
            .readTimeout(12_000L, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * ★ v1.0.7 — فحص البث «كما سيشغّله المشغل فعلياً» من أ إلى ي:
     *
     * ★★ v1.0.0 — فحص شامل بكل الصيغ والجودات (طلب المستخدم: «اريد ان
     * يفحص كل شيء … بمختلف صيغها mp4 m3u mkv وبمختلف الجودات»):
     *
     *   1) طلب واحد بـ Range يقرأ أول 64KB:
     *      - إن كان #EXTM3U فهو HLS:
     *        · قائمة master (#EXT-X-STREAM-INF): نستخرج «كل» الجودات
     *          (RESOLUTION/BANDWIDTH/NAME) ونفحص كل جودة كاملة بذاتها
     *          (قائمتها الفرعية + أول قطعة بطلب Range حقيقي) — فلا تفلت
     *          جودة معطوبة واحدة، وتُعاد الجودات كلها بالنتيجة
     *        · قائمة وسائط مباشرة: أول قطعة (كما كان)
     *      - غير HLS: كشف الصيغة الحقيقية من البايتات السحرية
     *        (MP4=ftyp / MKV+WEBM=1A45DFA3 / TS=0x47 / FLV) + الحجم
     *        الكلي من Content-Range/Content-Length — فيظهر «MP4 · 1.2GB»
     *   2) أي طبقة تُحجب (403) تُعيَّن بالاسم — فانخداع «الفحص يمر
     *      والتشغيل يفشل» يستحيل الآن.
     *
     * ok = true متى عملت جودة واحدة كاملة على الأقل (تشغيل ممكن)،
     * والجودات المعطوبة تظهر بالتفصيل في qualities.
     */
    fun probeMediaChain(
        url: String,
        headers: Map<String, String>,
        /** ★ V1.0.106 — مهلة الفحص الكلية (الافتراضي 14ث؛ رابط ملتقط من
         *  صفحة الموقع يُفحص فحصاً قصيراً 6ث — المهلة عنده لا رفض) */
        callTimeoutMs: Long = 14_000L
    ): MediaChainResult {
        // ★★★ v79 — صندوق العقوبات: المضيف الذي استنفد للتو درع المشغل
        //   (5 اتصالات جديدة رُفضت كلها) شبه مؤكد محجوب مؤقتاً لدى الCDN —
        //   أي فحص إضافي الآن يطيل حجب IP المستخدم (سجل 78: العاصفة
        //   أبقت الرفض 100% لأربعين ثانية كاملة). نجيب فوراً بنتيجة
        //   صريحة بدل إطعام حاجب المعدل.
        cdnPenaltyRemainingMs(url)?.let { remain ->
            val r = MediaChainResult(
                false,
                "الرابط (استراحة من مضيف مُحجب مؤقتاً — ${remain / 1000}ث)",
                url, 403, false
            )
            Diag.videoProbe(url, r, 0L)
            return r
        }
        // ★★★ v74 — فحص سلسلة البث يُسجّل في قناة المصدر: النتيجة الكاملة
        //   (الطبقة الفاشلة/الجودات/الصيغة/الحجم) — هذا هو الخط الفاصل
        //   بين «الرابط حُلّ» و«الرابط يُشغل فعلاً»
        val t0 = System.currentTimeMillis()
        val r = runCatching { probeMediaChainInner(url, headers, callTimeoutMs) }
            .getOrDefault(MediaChainResult(false, "الرابط", url, null, false,
                timedOut = true, netError = "exception"))
        Diag.videoProbe(url, r, System.currentTimeMillis() - t0)
        return r
    }

    private fun probeMediaChainInner(
        url: String,
        headers: Map<String, String>,
        callTimeoutMs: Long = 14_000L
    ): MediaChainResult = runCatching {
        val h = HashMap<String, String>(headers.size + 2)
        headers.forEach { (k, v) -> h[k] = safeHeaderValue(v) }
        if (h.keys.none { it.equals("User-Agent", ignoreCase = true) })
            h["User-Agent"] = uaFor(url)
        // ★ V1.0.106 — مهلة مخصصة لكل فحص (نفس مجمّع الاتصالات)
        val client = if (callTimeoutMs == 14_000L) chainClient
            else chainClient.newBuilder()
                .callTimeout(callTimeoutMs.coerceAtLeast(2_000L), TimeUnit.MILLISECONDS)
                .build()

        // ★ V1.0.106 — آخر فشل شبكي في هذا الفحص: (هل مهلة؟ · صنفه)
        var lastTimeout = false
        var lastErr: String? = null

        fun get(u: String, range: String?): okhttp3.Response? {
            // ★★★ v12 — إعادة محاولة واحدة لفشل الشبكة العابر (قياس لوغ
            //   الأجهزة: "HTTP —" في الفحص = انقطاع لحظي أعلن السيرفر
            //   معطلاً وهو سليم في المحاولة التالية)
            // ★★★ v78 — درع الاتصال المسموم فوقها: رموز الرفض المتقلب
            //   (403/429/5xx — قياس Voe: ~30% من الاتصالات الجديدة تُرفض
            //   كاملة بغض النظر عن الهوية/المرجع!) تُعاد بمكالمة جديدة
            //   بعد إخلاء المجمّع — لا بركوب نفس الاتصال المسموم الذي
            //   كان يفشل فحص السلسلة 5 مرات متتالية في سجل مستخدمنا
            // ★★★ V1.0.106 — المهلة لا تُعاد: محاولتا 9ث متتاليتان كانتا
            //   تستهلكان 18.4ث ثم تُعلنان رفضاً زائفاً لرابط حي على خط
            //   بطيء. محاولة المهلة الواحدة الصبورة كافية، ومن يطلب الفحص
            //   يعرف أنها مهلة (timedOut) لا حكم. الإعادة تبقى للفشل
            //   السريع فقط (انقطاع/رفض اتصال فوري)
            var netAttempt = 0
            var flakyAttempt = 0
            val b = Request.Builder().url(u)
            h.forEach { (k, v) -> b.header(k, v) }
            range?.let { b.header("Range", it) }
            val req = b.build()
            while (true) {
                try {
                    val resp = client.newCall(req).execute()
                    if (isFlakyCdnCode(resp.code) && flakyAttempt < 2) {
                        flakyAttempt++
                        val code = resp.code
                        resp.close()
                        Diag.cdnRetry(u, code, flakyAttempt, 3)
                        evictPlaybackConnections()
                        try { Thread.sleep(250L * (1L shl (flakyAttempt - 1))) }
                        catch (_: InterruptedException) { }
                        continue
                    }
                    return resp
                } catch (e: Exception) {
                    // ★ V1.0.106 — مهلة (callTimeout/SocketTimeout): توقف فوراً
                    val isTimeout = (e is java.io.InterruptedIOException)
                    val errName = e.javaClass.simpleName
                    if (isTimeout) {
                        lastTimeout = true
                        lastErr = errName
                        return null
                    }
                    netAttempt++
                    if (netAttempt >= 2) {
                        lastTimeout = false
                        lastErr = errName
                        return null
                    }
                    Thread.sleep(400L)
                }
            }
        }

        /** الحجم الكلي: من Content-Range (bytes 0-N/TOTAL) أو Content-Length عند 200 */
        fun totalSize(resp: okhttp3.Response): Long? {
            resp.header("Content-Range")?.let { cr ->
                Regex("""bytes\s+\d+-\d+/(\d+)""").find(cr)?.groupValues?.get(1)
                    ?.toLongOrNull()?.let { return it }
            }
            if (resp.code == 200) {
                resp.header("Content-Length")?.toLongOrNull()?.let { return it }
            }
            return null
        }

        /** الصيغة من البايتات السحرية لأول 16 بايت */
        fun sniffFormat(resp: okhttp3.Response): String? = runCatching {
            val magic = resp.peekBody(16L).bytes()
            when {
                magic.size >= 8 && magic[4] == 'f'.code.toByte() && magic[5] == 't'.code.toByte() &&
                        magic[6] == 'y'.code.toByte() && magic[7] == 'p'.code.toByte() -> "MP4"
                magic.size >= 4 && magic[0] == 0x1A.toByte() && magic[1] == 0x45.toByte() &&
                        magic[2] == 0xDF.toByte() && magic[3] == 0xA3.toByte() -> "MKV/WEBM"
                magic.size >= 4 && magic[0] == 'F'.code.toByte() && magic[1] == 'L'.code.toByte() &&
                        magic[2] == 'V'.code.toByte() -> "FLV"
                magic.size >= 1 && magic[0] == 0x47.toByte() -> "TS"
                else -> null
            }
        }.getOrNull()

        // (1) الطلب الأول — يشخّص HLS من المحتوى لا من الامتداد
        get(url, "bytes=0-65535")?.use { resp ->
            if (resp.code !in 200..399)
                return MediaChainResult(false, "الرابط", url, resp.code, false)
            val size = totalSize(resp)
            val head = resp.peekBody(65_536L).string()
            if (!head.startsWith("#EXTM3U")) {
                val fmt = sniffFormat(resp)
                    ?: resp.header("Content-Type")?.substringBefore(';')?.takeIf { it.isNotBlank() }
                    ?: Regex("""\.(mp4|mkv|webm|ts|flv)([?#]|$)""", RegexOption.IGNORE_CASE)
                        .find(url)?.groupValues?.get(1)?.uppercase()
                // ★ v2.0.0 — صدق الفحص: صفحة HTML بلا بصمة وسائط = ليست
                //   فيديو أصلاً (قياس Streamtape: get_video يعيد صفحة HTML
                //   200 فيعلنه الفحص القديم «قابل للتشغيل ✅» بينما المشغل
                //   سيفشل عليها فعلاً!) — ok=false باسم السبب الصريح
                if (fmt != null && fmt.startsWith("text/", ignoreCase = true)) {
                    return MediaChainResult(
                        false, "الرابط (صفحة HTML بدل الوسائط)", url, resp.code, false
                    )
                }
                // ★★★ V1.0.93 (سجل suk4m7x ×2: سيرفر «بث الحلقة (DASH)»
                //   رُفض «ملف وهمي صغير 3394B ببصمة application/dash+xml»):
                //   مانيفست mpd ملف XML نصي صغير دوماً (قائمة تمثيلات
                //   3-4KB — قياس مباشر على رابط kwikmotion من السجل:
                //   200 · 3412B · <?xml><MPD سليم التمثيلات) — ليس ملف
                //   وسائط أصلاً فحجمه لا يدل على شيء. يُقبل فوراً.
                if (fmt != null && fmt.contains("dash", ignoreCase = true)) {
                    return MediaChainResult(true, null, null, resp.code, false, format = fmt, contentLength = size)
                }
                if (head.trimStart().startsWith("<?xml") || head.contains("<MPD")) {
                    return MediaChainResult(true, null, null, resp.code, false, format = "MPD", contentLength = size)
                }
                // ★ v2.1.0 — معقولية الملف المباشر: فيديو حقيقي لا يكون أصغر
                //   من نصف ميغا (قياس قرمزي سيرفر 6: رابط أُعلن «قابل للتشغيل
                //   MP4 · 652B» — ملف 652 بايت ببصمة MP4 سليمة = بذرة وهمية
                //   سيفشل المشغل عليها فعلاً): نُعلنها غير قابلة للعب بصراحة
                if (size != null && size < 524_288L && fmt != null) {
                    return MediaChainResult(
                        false, "الرابط (ملف وهمي صغير: ${size}B ببصمة $fmt)", url, resp.code, false,
                        format = fmt, contentLength = size
                    )
                }
                return MediaChainResult(true, null, null, resp.code, false, format = fmt, contentLength = size)
            }

            fun firstUri(body: String, base: String): String? {
                body.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .forEach { line ->
                        return runCatching { URI(base).resolve(line).toString() }
                            .getOrNull() ?: line
                    }
                return null
            }

            /**
             * ★ v1.0.0 — تحليل كل جودات قائمة master: كل سطر
             * #EXT-X-STREAM-INF:...(RESOLUTION=WxH,BANDWIDTH=N,NAME="X")
             * يليه سطر الرابط — التسمية من NAME ثم الارتفاع ثم الباندويث
             */
            fun masterQualities(body: String): List<Pair<String, String>> {
                val out = ArrayList<Pair<String, String>>()
                val lines = body.lineSequence().map { it.trim() }.toList()
                var i = 0
                while (i < lines.size) {
                    val line = lines[i]
                    if (line.startsWith("#EXT-X-STREAM-INF")) {
                        val attrs = line.substringAfter(":", "")
                        val name = Regex("""NAME="([^"]+)"""").find(attrs)?.groupValues?.get(1)
                        val height = Regex("""RESOLUTION=(\d+)x(\d+)""").find(attrs)?.groupValues?.get(2)
                        val bw = Regex("""BANDWIDTH=(\d+)""").find(attrs)?.groupValues?.get(1)?.toLongOrNull()
                        val label = when {
                            !name.isNullOrBlank() -> name
                            height != null -> "${height}p"
                            bw != null -> "${bw / 1000}kbps"
                            else -> "جودة ${out.size + 1}"
                        }
                        // الرابط أول سطر غير تعليقي تالٍ
                        var j = i + 1
                        while (j < lines.size && (lines[j].isEmpty() || lines[j].startsWith("#"))) j++
                        if (j < lines.size) out.add(label to lines[j])
                        i = j
                    }
                    i++
                }
                return out
            }

            /**
             * فحص جودة واحدة كاملة: قائمتها الفرعية + أول قطعة.
             * يعيد (ok, httpCode, failedLayer) — null عند فشل الشبكة.
             */
            fun probeVariant(childUrl: String): Triple<Boolean, Int?, String?> {
                get(childUrl, "bytes=0-65535")?.use { c ->
                    if (c.code !in 200..399) return Triple(false, c.code, "القائمة الفرعية")
                    val childBody = c.peekBody(65_536L).string()
                    val seg = firstUri(childBody, childUrl) ?: return Triple(true, c.code, null)
                    get(seg, "bytes=0-1")?.use { s ->
                        if (s.code !in 200..399) return Triple(false, s.code, "القطع")
                        return Triple(true, s.code, null)
                    }
                    return Triple(false, null, "القطع")
                }
                return Triple(false, null, "القائمة الفرعية")
            }

            // ★ v1.0.0 — قائمة وسائط مباشرة (تسرد قطعها بنفسها: #EXTINF بلا
            //   #EXT-X-STREAM-INF — قياس FireStream): أول سطر هو قطعة فعلية
            //   فنفحصه مباشرة، لا أن نعامله قائمة فرعية فنقرأ ثنائيات TS
            //   كنص ونشتق رابطاً عشوائياً يفشل زوراً (كان يُعلن «غير قابل
            //   للتشغيل» والحلقة سليمة 206!)
            val isMasterPlaylist = head.contains("#EXT-X-STREAM-INF")
            if (!isMasterPlaylist) {
                val seg = firstUri(head, url)
                    ?: return MediaChainResult(true, null, null, resp.code, true, format = "HLS")
                get(seg, "bytes=0-1")?.use { s ->
                    if (s.code !in 200..399)
                        return MediaChainResult(false, "القطع", seg, s.code, true, format = "HLS")
                    return MediaChainResult(true, null, null, s.code, true, format = "HLS")
                }
                return MediaChainResult(false, "القطع", seg, null, true, format = "HLS",
                    timedOut = lastTimeout, netError = lastErr)
            }

            // ★★★ v1.0.0 — master: كل جودة تُفحص كاملة بذاتها (طلـب المستخدم:
            //   بمختلف الجودات المتوفرة) — ok إذا عملت واحدة، والتفصيل كامل
            val variants = masterQualities(head)
            if (variants.isEmpty()) {
                // قائمة master بلا سطور قابلة للتحليل — السلوك القديم: أول ابن
                val child = firstUri(head, url)
                    ?: return MediaChainResult(false, "الرابط", url, resp.code, true, format = "HLS")
                val (ok, code, layer) = probeVariant(child)
                return if (ok) MediaChainResult(true, null, null, code, true, format = "HLS")
                else MediaChainResult(false, layer, child, code, true, format = "HLS",
                    timedOut = (code == null && lastTimeout), netError = lastErr)
            }
            val qualities = ArrayList<MediaQuality>(variants.size)
            var anyOk = false
            var worstLayer: String? = null
            var worstCode: Int? = null
            var worstUrl: String? = null
            for ((label, rawUri) in variants.take(10)) {
                val child = runCatching { URI(url).resolve(rawUri).toString() }.getOrNull() ?: rawUri
                val (ok, code, layer) = probeVariant(child)
                qualities.add(MediaQuality(label, ok, code))
                if (ok) anyOk = true
                else if (worstLayer == null) {
                    worstLayer = layer; worstCode = code; worstUrl = child
                }
            }
            if (anyOk) {
                // جودة+ تعمل — قابل للتشغيل (والمعطوب يظهر بالتفصيل)
                return MediaChainResult(true, null, null, resp.code, true, qualities, "HLS", size)
            }
            return MediaChainResult(
                false, worstLayer ?: "القائمة الفرعية", worstUrl,
                worstCode ?: qualities.firstOrNull()?.httpCode,
                true, qualities, "HLS", size,
                timedOut = (worstCode == null && lastTimeout), netError = lastErr
            )
        }
        // ★ V1.0.106 — الطلب الأول لم يُكتمل شبكياً: مهلة أو خطأ اتصال —
        //   يُعلن «مهلة» حصراً حين انقضت المهلة (لا رفض)
        MediaChainResult(false, "الرابط", url, null, false,
            timedOut = lastTimeout, netError = lastErr)
    }.getOrDefault(MediaChainResult(false, "الرابط", url, null, false,
        timedOut = true, netError = "exception"))

    /**
     * ★ v69 — بوابة AES المضادة للبوتات (بوابات الاستضافة المجانية مثل
     * ezyro/Infomaniak — قياس حي 2026-11-05 على عرب فليكس): أول رد هو
     * صفحة ~841 بايت تزرع كوكي `__test` بجافاسكريبت:
     *   var a=toNumbers("{hex32}"),b=toNumbers("{hex32}"),c=toNumbers("{hex32}");
     *   document.cookie="__test="+toHex(slowAES.decrypt(c,2,a,b))+…
     *   location.href="…/?i=1";
     * القيمة = فك AES-CBC لـc بالمفتاح a والـIV b (كتلة واحدة 16 بايت)
     * ثم hex صغير — تُحل محلياً بلا متصفح إطلاقاً ونثبت الكوكي 6 ساعات
     * (max-age=21600 بالقياس) فيمر الموقع كاملاً (قوائم/بحث/تفاصيل).
     */
    internal fun isAesTestGate(body: String): Boolean =
        body.length < 4000 && body.contains("__test=") &&
            (body.contains("slowAES") || body.contains("/aes.js"))

    /** أنماط toNumbers الثلاثة داخل صفحة البوابة (a=مفتاح b=IV c=نص مشفر) */
    private val AES_GATE_HEX = Regex("toNumbers\\(\"([0-9a-fA-F]{32})\"\\)")

    /** يستخرج قيمة __test من صفحة البوابة ويثبتها كوكي للمضيف — true إن نجح */
    private fun solveAesTestGate(url: String, body: String): Boolean {
        val host = hostOf(url) ?: return false
        val hexes = AES_GATE_HEX.findAll(body).map { it.groupValues[1] }.toList()
        if (hexes.size < 3) return false
        return runCatching {
            val key = hexToBytes(hexes[0]) ?: return false
            val iv = hexToBytes(hexes[1]) ?: return false
            val ct = hexToBytes(hexes[2]) ?: return false
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "AES"),
                javax.crypto.spec.IvParameterSpec(iv))
            val plain = cipher.doFinal(ct)
            // سلسلة hex صغيرة كاملة (بطء slowAES لا يضيف حشوة PKCS7 هنا — القياس)
            val sb = StringBuilder(plain.size * 2)
            for (b in plain) sb.append(String.format("%02x", b))
            installCookies(host, "__test=" + sb)
            true
        }.getOrDefault(false)
    }

    /** hex نظيف → بايتات (null عند أي محرف غير قانوني) */
    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val v = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            out[i] = v.toByte()
        }
        return out
    }

    /**
     * كشف صفحات تحدي الحماية (Cloudflare "Just a moment" وأخواتها)
     * التي تعيد 200 لكن بمحتوى غير قابل للتحليل — إعادة المحاولة بعد
     * أن تُثبّت الكوكيز غالباً ما تنجح.
     */
    fun isChallenge(body: String): Boolean {
        if (body.length > 60_000) return false
        return CHALLENGE_MARKERS.any { body.contains(it, ignoreCase = true) } ||
            isFsschalGate(body) || isAesTestGate(body)
    }

    /**
     * ★ v65 — بوابة fsschal الخفيفة (فرنش ستريم، قياس حي 2026-11-01):
     * الموقع صار يرد لكل طلب بلا كوكي صفحة «Verification de votre
     * navigateur...» (~1.9KB) تزرع بجافاسكريبت كوكي fsschal بقيمة
     * مكشوفة حرفياً داخل نص الصفحة ثم تعيد التحميل. الطلب المباشر بلا
     * JS يعلق عليها للأبد — فنحلها محلياً: نستخرج القيمة من النص،
     * نثبتها في مخزن كوكيز الجلسة، ونعيد الطلب مرة واحدة فيمر الموقع
     * كاملاً (قوائم/بحث/صفحات/ep-data) بلا متصفح.
     */
    internal fun isFsschalGate(body: String): Boolean =
        body.length in 200..6000 && body.contains("fsschal=") &&
            (body.contains("Verification", ignoreCase = true) ||
                body.contains("anti-robot", ignoreCase = true))

    private val FSSCHAL_VALUE = Regex("""fsschal=([a-z0-9]{6,32})""")

    /** يستخرج قيمة fsschal من صفحة البوابة ويثبتها كوكي للمضيف — true إن نجح */
    private fun solveFsschal(url: String, body: String): Boolean {
        val host = hostOf(url) ?: return false
        val m = FSSCHAL_VALUE.find(body) ?: return false
        installCookies(host, "fsschal=${m.groupValues[1]}")
        return true
    }

    private val CHALLENGE_MARKERS = listOf(
        "Just a moment",
        "cf-browser-verification",
        "challenge-platform",
        "__cf_chl",
        "Attention Required! | Cloudflare",
        "cf_captcha_kind",
        "Verifying you are human",
        // ★ v2.4.3 — تحدي Cloudflare بالعربية (عنوان الصفحة «لحظة…»
        // مع علامة القطع U+2026 — لا يصادف في محتوى حقيقي)
        "لحظة…</title>",
        // ★ v44 — جدار «نشاط مريب» المخصص لسيما ناو (قياس حي 2026-10-23:
        // الجذر ومسار البحث يردان صفحة حائط بعنوان الموقع وزر «جرب مرة
        // تانية» بينما /home يمر) — وسمها تحدياً كي لا تُحلَّل كمحتوى
        // ويسقط الجالب تلقائياً للمتصفح الخفي الذي يضغط زر الإعادة
        "نشاط مريب",
        "جرب مرة تانية",
        // ★ v59 — صيغة الجدار المحدثة (قياس حي 2026-10-29 لصفحات
        // المشاهدة): «مشهد محذوف! 🎬 … السيرفر شافك بتعمل حركات أكشن
        // مريبة» بحالة 200 — يغطي صفحة المشاهدة كاملة بلا أي سيرفرات،
        // وهذان الوسمان لا يصادفان في محتوى حقيقي مطلقاً
        "مشهد محذوف",
        "أكشن مريبة"
    )
}
