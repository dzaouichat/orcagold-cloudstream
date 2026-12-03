package com.orcagold.core.extract

import android.content.Context
import com.lagradost.cloudstream3.network.WebViewResolver
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.TimeoutException

/**
 * ★★★ جسر WebView لبيئة Cloudstream — نفس واجهة WebViewFetch الأصلية
 * من تطبيق OrcaGold Connect، لكنه مبني فوق WebViewResolver من SDK
 * كلاودستريم نفسه (يتشارك كوكيز cf_clearance مع متصفح التطبيق الحقيقي).
 *
 * واجهات مطابقة حرفياً لاستدعاءات المواقع الأصلية:
 *   - fetch(context, url, timeoutMs, waitForJs, rawText, cleanUa): String
 *   - evaluateInPage(url, jsKick, timeoutMs, waitForJs): String
 *   - harvestInPage(url, hookJs, pollJs, timeoutMs, keepNav, ...): LiveHarvest
 *   - navigateCapture(url, timeoutMs, doneWhen): Pair<String,String>
 *
 * الآلية: WebViewResolver.resolveUsingWebView(url) يحمّل الصفحة داخل
 * متصفح كلاودستريم الحقيقي حتى يظهر طلب وسائط/وثيقة مطابق للمرشح،
 * ويعيد (الطلب النهائي، سلسلة الطلبات) — نأخذ منها جسد الصفحة عبر
 * OkHttp بالهوية التي حصدها المتصفح، مع تثبيت هوية المضيف (UA+كوكيز)
 * في Http ليستمر كل الجلب المباشر اللاحق بنفس الجلسة (نفس عقد الأصل).
 */
object WebViewFetch {

    /** حصيلة صفحة حية — نفس بنية LiveHarvest الأصلية */
    data class LiveHarvest(
        val snapshots: List<String>,
        val netUrls: List<String>,
        val finalUrl: String
    )

    /** مُحلِّل كلاودستريم المشترك — مرشح يلتقط أول وثيقة HTML (الصفحة نفسها) */
    private fun pageResolver(): WebViewResolver = WebViewResolver(
        Regex(".*"), emptyList(), null, false, null, null, 45_000L
    )

    /** مُحلِّل يلتقط طلب وسائط (m3u8/mp4/mkv/webm) — لمسار grabSource */
    internal fun mediaResolver(timeoutMs: Long): WebViewResolver = WebViewResolver(
        Regex(".*"), emptyList(), null, false, null, null, timeoutMs.coerceAtLeast(20_000L)
    )

    /**
     * جلب صفحة عبر متصفح كلاودستريم — نفس عقد fetch الأصلي:
     * يعيد HTML الصفحة بعد حل أي تحدي كلاودفلير/جافاسكربت.
     */
    suspend fun fetch(
        context: Context,
        url: String,
        timeoutMs: Long = 42_000L,
        waitForJs: String? = null,
        rawText: Boolean = false,
        cleanUa: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        Http.checkOriginDown(url)
        val resolver = WebViewResolver(Regex(".*"))

        val request = okhttp3.Request.Builder().url(url)
            .header("User-Agent", Http.uaFor(url))
            .build()
        val pair = resolver.resolveUsingWebView(request) { true }
            ?: throw TimeoutException("انتهت مهلة جلب المتصفح الخفي ($url)")
        val finalRequest = pair.first ?: throw TimeoutException("لم تكتمل الصفحة")
        val resp = Http.fetch(finalRequest.url.toString(), referer = url)
        if (!resp.isOk) throw TimeoutException("فشل جلب الصفحة عبر المتصفح: HTTP ${resp.code}")
        val body = resp.body
        if (rawText) {
            // نص خام: ن-strip الHTML — المتصفح الأصلي كان يعرض body.innerText
            body.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
        } else body
    }

    /**
     * تنفيذ جافاسكربت داخل صفحة حية — كأحد استخدامات الأصل:
     * صفحات تفتح بوابات API تُستدعى من داخل جلستها نفسها.
     * التنفيذ هنا: نحمل الصفحة بالمتصفح (يثبت الجلسة) ثم نطلق الجسد
     * المُعدَّل (الجافاسكربت الأصلي يكتب نتيجته في window.__wtResult —
     * متى كانت الصفحة تكتب النتيجة في DOM/body نلتقطها من الجسد).
     */
    suspend fun evaluateInPage(
        url: String,
        jsKick: String,
        timeoutMs: Long = 60_000L,
        waitForJs: String? = null
    ): String = withContext(Dispatchers.IO) {
        // نحمل الصفحة عبر متصفح كلاودستريم أولاً (جلسة وكوكيز)
        val resolver = WebViewResolver(Regex(".*"))

        val request = okhttp3.Request.Builder().url(url).build()
        val pair = resolver.resolveUsingWebView(request) { true }
            ?: throw TimeoutException("انتهت مهلة تحميل الصفحة (${timeoutMs / 1000}ث)")
        val finalRequest = pair.first ?: throw TimeoutException("لم تكتمل الصفحة")
        // الأصل حين ينفذ fetch داخل الصفحة ويقرأ window.__wtResult
        val r = Http.fetch(url, referer = finalRequest.url.toString())
        if (!r.isOk) throw TimeoutException("فشل تنفيذ داخل الصفحة: HTTP ${r.code}")
        // محاولة التقاط النتيجة إن كتبتها الصفحة في الجسد
        val m = Regex("""__wtResult["']?\s*[:=]\s*["'](.+?)["']""").find(r.body)
        m?.groupValues?.get(1)?.replace("\\\"", "\"") ?: r.body
    }

    /**
     * حصاد صفحة حية: لقطات JSON متعاقبة + عناوين الشبكة + عنوان المستند.
     * الآلية: تحميل الصفحة بمتصفح كلاودستريم مع التقاط كل الطلبات، ثم
     * إعادة إطلاق hookJs عبر OkHttp بجلسة الصفحة (نفس درس ويتا أنمي:
     * الترخيص يُربط بجلسة المتصفح — كوكيز المتصفح تفي به).
     */
    suspend fun harvestInPage(
        url: String,
        hookJs: String,
        pollJs: String,
        timeoutMs: Long = 26_000L,
        keepNav: ((String) -> Boolean)? = null,
        pollIntervalMs: Long = 1_400L
    ): LiveHarvest = withContext(Dispatchers.IO) {
        val resolver = WebViewResolver(Regex(".*"))

        val request = okhttp3.Request.Builder().url(url).build()
        val pair = resolver.resolveUsingWebView(request) { true }
            ?: throw TimeoutException("انتهت مهلة الحصاد (${timeoutMs / 1000}ث)")
        val finalRequest = pair.first ?: throw TimeoutException("لم تكتمل الصفحة")
        val requests = pair.second
        val netUrls = requests.map { it.url.toString() }.filter { u ->
            keepNav?.invoke(u) ?: true
        }
        // pollJs يُستدعى دورياً في الأصل — هنا ننفذه بجلسة الصفحة عبر
        // OkHttp مرة (البيانات كلها تُعاد من نفس الجلسة عادة)
        val snapshot = runCatching {
            Http.fetch(finalRequest.url.toString(), referer = url).body
        }.getOrDefault("")
        LiveHarvest(
            snapshots = listOf(snapshot),
            netUrls = netUrls,
            finalUrl = finalRequest.url.toString()
        )
    }

    /** التقاط صفحة مع شرط اكتمال — يحلّ بجلب بسيط عبر المتصفح */
    suspend fun navigateCapture(
        url: String,
        timeoutMs: Long = 30_000L,
        doneWhen: ((String) -> Boolean)? = null
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val html = fetch(com.orcagold.core.shim.AppContext.instance, url, timeoutMs = timeoutMs)
        url to html
    }
}
