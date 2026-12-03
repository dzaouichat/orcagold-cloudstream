package com.orcagold.core.diag

import com.orcagold.core.net.Http
import java.util.concurrent.ConcurrentHashMap

/**
 * ★ نسخة صامتة من محرك السجل التشخيصي Diag الأصلي (OrcaGold Connect).
 *
 * الشبكة (Http) تستدعي Diag.http/httpFail/siteForUrl/registerDomain في
 * كل طلب؛ الأصل يكتب حلقة ذاكرة + ملف قرص لكل مصدر. داخل إضافة
 * Cloudstream نحتفظ فقط بوظيفة يحتاجها منطق الشبكة فعلاً:
 *   - registerDomain/siteForUrl (الإسناد نطاق→مصدر — يغذي raiseIfOriginDown)
 * والبقية (i/w/e/d/http/httpFail/videoProbe/cdnRetry) هياكل صامتة
 * تحفظ التواقيع الأصلية بلا أي عمل — سجل Cloudstream (logcat + أخطاء
 * الواجهة) يغطي التشخيص من جهة المستخدم النهائي.
 */
object Diag {

    enum class Level { D, I, W, E }
    enum class Cat(val label: String) {
        NET("شبكة"), PARSE("تحليل"), VIDEO("فيديو"), PLAYER("مشغل"), SYS("نظام")
    }

    val sessionId: String = "s" + java.lang.Long.toString(System.currentTimeMillis(), 36).takeLast(6)

    private val domainToSite = ConcurrentHashMap<String, String>()

    fun registerDomain(host: String?, siteId: String) {
        val h = host?.trim()?.lowercase()?.removePrefix("www.")?.removeSuffix(".") ?: return
        if (h.isNotBlank()) domainToSite[h] = siteId
    }

    fun siteForUrl(url: String): String? {
        val h = hostOf(url) ?: return null
        return domainToSite[h.removePrefix("www.")]
    }

    fun threadSite(): String? = null

    fun hostDisplay(url: String): String = hostOf(url) ?: url.take(40)

    private fun hostOf(url: String): String? = runCatching {
        java.net.URI(url).host ?: ""
    }.getOrNull()

    // ─────────── صامتة (تحفظ التواقيع الأصلية فقط) ───────────
    fun d(cat: Cat, siteId: String, msg: String, details: String? = null,
          durMs: Long = -1L, trace: String? = null) {}
    fun i(cat: Cat, siteId: String, msg: String, details: String? = null,
          durMs: Long = -1L, trace: String? = null) {}
    fun w(cat: Cat, siteId: String, msg: String, details: String? = null,
          durMs: Long = -1L, trace: String? = null) {}
    fun e(cat: Cat, siteId: String, msg: String, details: String? = null,
          durMs: Long = -1L, trace: String? = null) {}

    fun http(url: String, code: Int, ms: Long, bytes: Int,
             finalUrl: String? = null, method: String = "GET") {}
    fun httpFail(url: String, err: Throwable, ms: Long, method: String = "GET") {}
    fun cdnRetry(url: String, code: Int, attempt: Int, maxAttempts: Int,
                 siteOverride: String? = null) {}
    fun videoProbe(url: String, r: Http.MediaChainResult?, ms: Long) {}

    fun installCrashHook() {}
    fun init(context: android.content.Context) {}
}
