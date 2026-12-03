package com.orcagold.core.extract

import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.net.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

/**
 * فاكّك FireStream (firestream.to → firestream.site بعد التحويل):
 *
 * البروتوكول المكتشف:
 *   1) GET /e/{slug} — الصفحة تحمل <div id="token-blob">BLOB</div>
 *      (النقطة مرتبطة بـ IP الطالب — على الجهاز يبقى ثابتاً)
 *   2) POST https://{النطاق الفعلي}/api/videos/{slug}/resolve  {"blob": BLOB}
 *   3) الاستجابة: { signedVideoUrl, signedVideoSdUrl } — HLS موقّع md5+expires (≈90 دقيقة)
 */
object FirestreamResolver {

    private val BLOB_RE = Regex("""id="token-blob"[^>]*>([^<]+)<""")

    suspend fun resolve(
        slug: String,
        preferSd: Boolean = false,
        ttlFallbackSeconds: Long = 90 * 60L
    ): ResolvedLink {
        // نطاق فعلي بعد التحويلات (firestream.to → firestream.site)
        val page = Http.fetchWithRetry("https://firestream.to/e/$slug")
        val dom = runCatching {
            URI(page.finalUrl).let { it.scheme + "://" + it.host }
        }.getOrNull() ?: "https://firestream.site"

        val blob = BLOB_RE.find(page.body)?.groupValues?.get(1)?.trim()
            ?: throw IllegalStateException("تعذّر تشغيل هذا السيرفر")

        val resp = Http.post(
            url = "$dom/api/videos/$slug/resolve",
            body = """{"blob":"$blob"}""",
            referer = "$dom/e/$slug",
            origin = dom
        )

        val obj = runCatching {
            Json.parseToJsonElement(resp.body).jsonObject
        }.getOrNull() ?: throw IllegalStateException(
            "السيرفر رفض الطلب — ${resp.body.take(80)}"
        )

        val hd = obj["signedVideoUrl"]?.jsonPrimitive?.content
        val sd = obj["signedVideoSdUrl"]?.jsonPrimitive?.content
        val url = (if (preferSd) sd ?: hd else hd ?: sd)
            ?: throw IllegalStateException("السيرفر لم يعد روابط")

        val ttl = Regex("""expires=(\d{10})""").find(url)?.groupValues?.get(1)
            ?.let { it.toLong() - System.currentTimeMillis() / 1000L }
            ?.coerceIn(30L, 6 * 3600L)
            ?: ttlFallbackSeconds

        return ResolvedLink(
            url = url,
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to "$dom/"
            ),
            mediaKind = MediaKind.HLS,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }
}
