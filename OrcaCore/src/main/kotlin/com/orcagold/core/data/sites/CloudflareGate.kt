package com.orcagold.core.data.sites

import android.content.Context
import com.orcagold.core.shim.AppContext
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.7 — بوابة كلاودفلير المشتركة لمصادر V1.0.7 الجديدة
 *   (فجر شو · أنمي ركو إيفا · اسيا تي في دراما): نفس درس بلكوم
 *   (المصدر 36) وويت أنمي (35) — مواقع خلف تحدي Cloudflare صارم
 *   ترد 403 «لحظة…» لأي عميل بلا جافاسكربت حقيقي.
 *
 * آلية العبور:
 *   1) تسخين جلسة واحدة عبر المتصفح الخفي (WebView حقيقي بجافاسكربت
 *      كامل) يحل التحدي ويثبّت cf_clearance في مخزن كوكيز النظام،
 *      ويحصد WebViewFetch هوية المضيف (UA + كوكيز) لطبقة Http.
 *   2) بعد التسخين: كل الطلبات تمضي مباشرة عبر OkHttp بسرعة كاملة.
 *   3) الجلسة مشتركة بقفل Mutex لكل موقع على حدة (بوابة مستقلة
 *      لكل نطاق): الصفوف المتوازية تنتظر تسخيناً واحداً فقط.
 *   4) انتهاء صلاحية الجلسة بعد 20 دقيقة — أول طلب بعده يعيد
 *      التسخين مرة واحدة.
 */
object CloudflareGate {

    /** صلاحية الجلسة المُسخّنة: 20 دقيقة (cf_clearance يعيش ~30) */
    private const val SESSION_TTL_MS = 20L * 60 * 1000

    /** ★★★ V1.0.9 — ذاكرة التحدي: نطاق رُئي تحديه خلال هذه المدة
     *  لا يُفحص مباشرة عند انتهاء جلسته بل يُسخّن فوراً — يمنع رشقات
     *  403 المتكررة (قياس سجل المستخدم 11-12 08:07: ستة أقسام متوازية
     *  × ثلاث محاولات لكل منها = 18 خطأ شبكة دفعة واحدة) */
    private const val CHALLENGE_MEMORY_MS = 90L * 60 * 1000

    private data class Session(
        val mutex: Mutex = Mutex(),
        @Volatile var okUntil: Long = 0L,
        /** لحظة آخر تحدٍّ مرئي على هذا النطاق (0 = لم يُرَ قط) */
        @Volatile var lastChallengeAt: Long = 0L
    ) {
        /** ★★★ V1.0.11 — قفل فحص مباشر: أول فاحص بارد فقط يفتح النار —
         *   المتوازيون خلفه يرون ذاكرة التحدي فيتجاوزون للفحص/التسخين
         *   (قياس سجل 11-12 20:31: أربعة طلبات متوازية كلها فحصت
         *   مباشرة = أربع أخطاء 403 دفعة واحدة قبل التسخين) */
        val probeLock: Mutex = Mutex()
    }

    private val sessions = HashMap<String, Session>()

    /** ★★★ V1.0.11 — ذاكرة التحدي تُخزَّن على القرص أيضاً: الإقلاع البارد
     *   يعرف أن النطاق مُتحَدّى حديثاً فيتخطى الفحص المباشر ويُسخّن فوراً
     *   تحت القفل — لا رشقة 403 افتتاحية بعد الآن */
    private fun prefs() = runCatching {
        AppContext.instance.getSharedPreferences("og_cf_gate", Context.MODE_PRIVATE)
    }.getOrNull()

    private fun rememberChallenge(domain: String, at: Long) {
        runCatching { prefs()?.edit()?.putLong(domain, at)?.apply() }
    }

    private fun recalledChallenge(domain: String): Long =
        runCatching { prefs()?.getLong(domain, 0L) ?: 0L }.getOrDefault(0L)

    private fun sessionFor(domain: String): Session = synchronized(sessions) {
        sessions.getOrPut(domain) {
            Session(lastChallengeAt = recalledChallenge(domain))
        }
    }

    /** ترويسات مستند ملاحية كاملة (متصفح أندرويد عربي حقيقي) */
    fun docHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Upgrade-Insecure-Requests" to "1",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "same-origin",
        "Sec-Fetch-User" to "?1"
    )

    /** فحص صفحات الحجب/التحدي/إعادة التوجيه الميتة
     *  ★ V1.0.45 — والبوابة الإعلانية الكاملة أيضاً (قياس smopwea):
     *  صفحة 200 ضخمة بلا أي href هي interstitial إعلاني حلّ محل الصفحة
     *  المطلوبة — تُعامل كمحجوبة كي ينزل المسار للتسخين ثم المتصفح
     *  الخفي الذي ينفّذ جافاسكربتها ويجتازها للصفحة الحقيقية */
    fun looksBlocked(body: String): Boolean =
        Http.isChallenge(body) ||
            body.contains("Attention Required", ignoreCase = true) ||
            body.contains("Sorry, you have been blocked", ignoreCase = true) ||
            body.contains("error code: 1020", ignoreCase = true) ||
            body.contains("Enable JavaScript and cookies", ignoreCase = true) ||
            (body.length > 30_000 && !body.contains("href="))

    /**
     * تسخين جلسة الموقع: فحص مباشر سريع أولاً (قد تكون الهوية
     * المحصودة من جلسة سابقة كافية)، وإلا عبور المتصفح الخفي
     * للصفحة المعطاة (الرئيسية عادة) — تسخين واحد للجميع.
     */
    suspend fun warm(domain: String, siteId: String, entryUrl: String): Boolean {
        val s = sessionFor(domain)
        if (System.currentTimeMillis() < s.okUntil) return true
        return s.mutex.withLock {
            if (System.currentTimeMillis() < s.okUntil) return@withLock true
            // (1) فحص سريع مباشر — الجلسة قد تكون حية أصلاً
            //   (تُتخطى إذا رُئي تحدٍّ حديثاً — ما عادت للجلسة المنقضية)
            val recentlyChallenged = s.lastChallengeAt > 0 &&
                System.currentTimeMillis() - s.lastChallengeAt < CHALLENGE_MEMORY_MS
            val probe = if (recentlyChallenged) null else runCatching {
                Http.fetch(entryUrl, referer = entryUrl, extraHeaders = docHeaders())
            }.getOrNull()
            if (probe != null && probe.isOk &&
                !looksBlocked(probe.body) && probe.body.length > 20_000
            ) {
                s.okUntil = System.currentTimeMillis() + SESSION_TTL_MS
                return@withLock true
            }
            if (probe != null && !probe.isOk) {
                s.lastChallengeAt = System.currentTimeMillis()
                rememberChallenge(domain, s.lastChallengeAt)
            }
            // (2) عبور المتصفح الخفي — تسخين واحد
            //   ★★★ V1.0.10 — محاولتان بمتصفح طازج لكل محاولة (قياس سجل
            //   11-12 19:15 على إيجي ديد: محاولة 40ث علقت بكامل ميزانيتها
            //   وفشلت، ثم نجحت محاولة لاحقة بعد 10.7ث فقط — المتصفح
            //   العالق في حلقة التحدي لا يتعافى بالانتظار بينما المتصفح
            //   الجديد يعبر خلال ثوان). المهلة الأولى 25ث (تغطي أبطأ
            //   تحدٍ مقاس 26.8ث← يقصع المعلَّق أسرع) والثانية 20ث
            val t0 = System.currentTimeMillis()
            var ok = false
            var warmHtml: String? = null
            for (attempt in 1..3) {
                val html = runCatching {
                    WebViewFetch.fetch(
                        AppContext.instance, entryUrl,
                        timeoutMs = if (attempt == 2) 20_000L else 25_000L
                    )
                }.getOrNull()
                ok = !html.isNullOrBlank() && !looksBlocked(html)
                if (ok) { warmHtml = html; break }
            }
            if (ok) {
                s.okUntil = System.currentTimeMillis() + SESSION_TTL_MS
                Diag.i(Diag.Cat.NET, siteId,
                    "جلسة «$domain» سُخّنت بالمتصفح الخفي — كل الطلبات تمضي مباشرة الآن",
                    "حجم الصفحة: ${warmHtml?.length ?: 0} حرفاً",
                    System.currentTimeMillis() - t0)
            } else {
                Diag.e(Diag.Cat.NET, siteId,
                    "فشل عبور تحدي Cloudflare للموقع «$domain» بالمتصفح الخفي",
                    "الحجم المُعاد: 0 حرفاً · ثلاث محاولات تسخين",
                    System.currentTimeMillis() - t0)
            }
            ok
        }
    }

    /**
     * جلب صفحة خلف الحماية: مباشر أولاً (سريع بجلسة حية)، وإلا
     * تسخين الجلسة ثم مباشر مجدداً، والمتصفح الخفي ملاذاً أخيراً
     * لهذه الصفحة نفسها (ينتظر ظهور المحتوى إن طُلب).
     */
    suspend fun fetchPage(
        domain: String,
        siteId: String,
        entryUrl: String,
        url: String,
        minBody: Int = 8_000,
        waitForJs: String? = null
    ): String = withContext(Dispatchers.IO) {
        val s = sessionFor(domain)
        // ★★★ V1.0.9 — جلسة منقضية ونطاق مُتحَدّى حديثاً؟ لا فحص
        //   مباشراً إطلاقاً (رشقة 403 محفوظة) — تسخين فوري تحت القفل
        val skipDirect = System.currentTimeMillis() > s.okUntil &&
            s.lastChallengeAt > 0 &&
            System.currentTimeMillis() - s.lastChallengeAt < CHALLENGE_MEMORY_MS

        // (1) المباشر بلا إعادة محاولة — فشل CF سريع أصلاً
        //   ★★★ V1.0.11 — تحت قفل الفحص: أول فاحص بارد واحد فقط يجرّب
        //   المباشر — إن اصطدم بالتحدّ وسجّل ذاكرته فالباقون المنتظرون
        //   خلف القفل يتخطونه فوراً إلى التسخين (لا رشقة 403 متوازية)
        if (!skipDirect) {
            val direct = s.probeLock.withLock {
                val skip2 = System.currentTimeMillis() > s.okUntil &&
                    s.lastChallengeAt > 0 &&
                    System.currentTimeMillis() - s.lastChallengeAt < CHALLENGE_MEMORY_MS
                if (skip2) null else runCatching {
                    Http.fetch(url, referer = entryUrl, extraHeaders = docHeaders())
                }.getOrNull()
            }
        // (1) المباشر بلا إعادة محاولة — فشل CF سريع أصلاً
        //   ★★★ V1.0.103 — نجاحه يجدد صلاحية الجلسة أيضاً (وإلا نفد
        //   الTTL كل 20 دقيقة فدفع المستخدم تسخيناً كاملاً بلا داعٍ
        //   والجلسة تعمل أصلاً)
        if (direct != null && direct.isOk &&
            !looksBlocked(direct.body) && direct.body.length > minBody
        ) {
            s.okUntil = System.currentTimeMillis() + SESSION_TTL_MS
            return@withContext direct.body
        }
            if (direct != null && (!direct.isOk || looksBlocked(direct.body))) {
                s.lastChallengeAt = System.currentTimeMillis()
                rememberChallenge(domain, s.lastChallengeAt)
            }
        }

        // (2) تسخين الجلسة (تسخين واحد مهما تعددت الصفوف)
        runCatching { warm(domain, siteId, entryUrl) }

        // (3) مباشر مجدداً بالهوية المحصودة
        val retry = runCatching {
            Http.fetchWithRetry(url, entryUrl, retries = 1, extraHeaders = docHeaders())
        }.getOrNull()
        if (retry != null && retry.isOk &&
            !looksBlocked(retry.body) && retry.body.length > minBody
        ) return@withContext retry.body
        if (retry != null && retry.isOk &&
            !looksBlocked(retry.body) && retry.body.length > minBody
        ) {
            // ★★★ V1.0.103 — طلب مباشر ناجح بعد التسخين = الجلسة حية
            //   فعلاً: جدّد صلاحيتها هنا أيضاً (كانت تُجدَّد داخل warm
            //   فقط، فكل انقضاء للـTTL يعني جولة 403 + تسخين كامل حتى
            //   والجلسة تعمل — سجل المستخدم swe7rfx: ثلاثة تسخينات
            //   10-19ث في جلسة واحدة كلها بلا داعٍ عملياً)
            s.okUntil = System.currentTimeMillis() + SESSION_TTL_MS
            return@withContext retry.body
        }
        if (retry != null && (!retry.isOk || looksBlocked(retry.body))) {
            s.lastChallengeAt = System.currentTimeMillis()
            rememberChallenge(domain, s.lastChallengeAt)
        }

        // (4) المتصفح الخفي لهذه الصفحة نفسها
        val wv = runCatching {
            WebViewFetch.fetch(
                AppContext.instance, url,
                timeoutMs = 42_000L, waitForJs = waitForJs
            )
        }.getOrNull()
        if (!wv.isNullOrBlank() && !looksBlocked(wv)) return@withContext wv

        Diag.w(Diag.Cat.NET, siteId,
            "جلب «$domain» لم يصل لمحتوى مفيد بعد التسخين",
            "الرابط: ${Http.short(url)}\nمباشر: HTTP ${retry?.code} " +
                "${retry?.body?.length ?: 0}ح · خفي: ${wv?.length ?: 0}ح")
        retry?.body?.takeIf { it.isNotBlank() && !looksBlocked(it) } ?: wv.orEmpty()
    }
}
