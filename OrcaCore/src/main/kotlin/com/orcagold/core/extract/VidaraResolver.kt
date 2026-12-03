package com.orcagold.core.extract

import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.net.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

/**
 * فاكّك Vidara (vidara.to — زر Filmoon في french-stream):
 * واجهة API JSON بجلسة كوكيز.
 *
 * البروتوكول:
 *   1) GET صفحة التضمين (يثبّت جلسة الكوكيز)
 *   2) POST /api/stream  {"filecode":"…","device":"web","codecs":[]}
 *   3) الاستجابة: {"streaming_url":"…m3u8?token=…"} — توكن مقيّد بـ IP (≈7 ساعات)
 */
object VidaraResolver {

    suspend fun resolve(embedUrl: String, referer: String?): ResolvedLink {
        val filecode = embedUrl.trimEnd('/').substringAfterLast('/')
        val dom = runCatching {
            URI(embedUrl).let { it.scheme + "://" + it.host }
        }.getOrNull() ?: throw IllegalStateException("رابط السيرفر غير صالح")

        // 1) تثبيت الجلسة
        runCatching { Http.fetch(embedUrl, referer = referer) }

        // 2) استدعاء API
        val body = """{"filecode":"$filecode","device":"web","codecs":[]}"""
        val resp = Http.post(
            url = "$dom/api/stream",
            body = body,
            referer = embedUrl,
            origin = dom,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest")
        )

        val streamUrl = runCatching {
            Json.parseToJsonElement(resp.body).jsonObject["streaming_url"]?.jsonPrimitive?.content
        }.getOrNull() ?: throw IllegalStateException(
            "السيرفر لم يعد رابطاً — ${resp.body.take(80)}"
        )

        // الصلاحية من نمط التوكن …-<expires_ms>-<ip>-… أو من expires=
        val ttl = Regex("""-(\d{12,13})-""").find(streamUrl)?.groupValues?.get(1)
            ?.let { (it.toLong() - System.currentTimeMillis()) / 1000L }
            ?.coerceIn(60L, 24 * 3600L)
            ?: 6 * 3600L

        // ★ v2.3.8 — فحص حيوي قبل التسليم: توكن vidara مقيّد بـ IP
        // (سجل v2.3.7: الجهاز يفك بنجاح ثم 404 من CDN — جغرافي). نفحص
        // الآن فوراً: إن كان ميتاً من شبكة الجهاز نرمي خطأ واضحاً فيتجاوز
        // المشغل للسيرفر التالي فوراً بدل دورة ExoPlayer كاملة (~4 ثوان).
        if (!Http.probeAlive(streamUrl, null)) {
            throw IllegalStateException("سيرفر فيدارا لا يخدم شبكتك — جرّب سيرفراً آخر")
        }

        return ResolvedLink(
            url = streamUrl,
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
