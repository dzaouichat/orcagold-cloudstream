package com.orcagold.core.extract

import android.content.Context
import com.orcagold.core.net.Http
import com.lagradost.cloudstream3.network.WebViewResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * ★★★ التقاط مصدر المشغل لبيئة Cloudstream — نفس واجهة
 * WebViewPlayerSource الأصلية من تطبيق OrcaGold Connect مبنية فوق
 * WebViewResolver من SDK كلاودستريم.
 *
 * العقد الأصلي: تحميل صفحة المشغل في متصفح خفي، انتظار ظهور رابط
 * وسائط حقيقي (m3u8/mp4/mkv) من حركة الشبكة أو عنصر فيديو DOM،
 * مع خيارات (نقر السيرفرات/تجاوز الإعلانات/حماية الصفحة) — وهنا
 * نحقق جوهر العقد بمحرك كلاودستريم نفسه: resolveUsingWebView يحمّل
 * الصفحة ويُرجع أول طلب وسائط حي مع هوية المتصفح التي رأته.
 */
object WebViewPlayerSource {

    /** نتيجة الالتقاط — نفس بنية GrabbedSource الأصلية */
    data class GrabbedSource(
        val url: String,
        val pageUrl: String?,
        val webViewVerified: Boolean = false,
        val pageUa: String? = null
    )

    /** خيارات الالتقاط — نفس حقول GrabOptions الأصلية (تُقرأ للتوافق) */
    data class GrabOptions(
        val minDurationSec: Double = 0.0,
        val parkSameHostMp4: Boolean = false,
        val diagSiteId: String = "webview",
        val clickServers: Boolean = false,
        val resolveEmbeds: Boolean = false,
        val clickStartButton: Boolean = false,
        val firstClickDelayMs: Long = 20_000L,
        val keepClickChainAlive: Boolean = false,
        val pageGuard: Boolean = false,
        val firstServerIdx: Int = 1
    )

    /** فشل التقاط — نفس عقد GrabFailed الأصلي */
    class GrabFailed(
        override val message: String,
        val definitive: Boolean
    ) : IllegalStateException(message)

    /** ذاكرة أعمار المرايا الميتة — نفس الأصل */
    private val deadMirrors = ConcurrentHashMap<String, Long>()

    fun isKnownDeadMirror(u: String): Boolean {
        val host = runCatching { java.net.URI(u).host }.getOrNull() ?: return false
        val until = deadMirrors[host] ?: return false
        return System.currentTimeMillis() < until
    }

    fun noteDeadMirror(u: String) {
        val host = runCatching { java.net.URI(u).host }.getOrNull() ?: return
        deadMirrors[host] = System.currentTimeMillis() + 30L * 60 * 1000
    }

    /** الالتقاط بعنوان فقط (التوافق) */
    suspend fun grab(
        context: Context,
        url: String,
        referer: String? = null,
        timeoutMs: Long = 35_000L,
        options: GrabOptions = GrabOptions()
    ): String = grabSource(context, url, referer, timeoutMs, options).url

    /**
     * الالتقاط الكامل: يحمّل صفحة المشغل في متصفح كلاودستريم حتى يظهر
     * أول طلب وسائط (m3u8/mp4/mkv/webm) ثم يعيده مع هوية المتصفح
     * التي شاهدته (pageUa) — ويستخدم هوية الطلب في ترويسات التشغيل.
     */
    suspend fun grabSource(
        context: Context,
        url: String,
        referer: String? = null,
        timeoutMs: Long = 35_000L,
        options: GrabOptions = GrabOptions()
    ): GrabbedSource = withContext(Dispatchers.IO) {
        Http.checkOriginDown(url)
        val resolver = WebViewResolver(
            Regex(""".*\.(m3u8|mp4|mkv|webm|m3u|mpd)(\?.*)?$"""),
            emptyList(), null, false, null, null, timeoutMs.coerceAtLeast(15_000L)
        )
        val base = runCatching {
            okhttp3.Request.Builder().url(url)
                .header("User-Agent", Http.uaFor(url))
                .apply { referer?.let { header("Referer", it) } }
                .build()
        }.getOrElse { throw GrabFailed("رابط مشغل غير صالح: $url", definitive = true) }

        val grabbed = withTimeoutOrNull(timeoutMs) {
            resolver.resolveUsingWebView(base) { true }
        }

        val pair = grabbed
            ?: throw GrabFailed(
                "انتهت مهلة الالتقاط (${timeoutMs / 1000}ث) — لم يُظهر المشغل أي وسائط",
                definitive = false
            )
        val finalRequest = pair.first
            ?: throw GrabFailed("التقط المشغل رابطاً فارغاً", definitive = true)
        val mediaUrl = finalRequest?.url?.toString() ?: ""
        GrabbedSource(
            url = mediaUrl,
            pageUrl = url,
            webViewVerified = false,
            pageUa = finalRequest?.header("User-Agent")
        )
    }
}
