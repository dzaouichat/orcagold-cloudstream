package com.orcagold.core.extract
import com.orcagold.core.shim.Base64Shim

import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.net.Http
import org.json.JSONObject
import java.net.URI

/**
 * ★ v1.0.0 — فاكّك عائلة Byse مباشرة بلا WebView إطلاقاً.
 *
 * قياس حي 2026-10-15 (byseqekaho.com من توب سينما + bysezejataos.com
 * من ماي سيد — كلاهما أثبت التشغيل 206 بعد الفك):
 *
 *   1) صفحة /e/{code} قشرة SPA (1.6KB — «Byse Frontend») لا تحمل
 *      أي رابط؛ الحزمة videoPagesBundle تكشف البروتوكول الحقيقي.
 *   2) GET {origin}/api/videos/{code}/ → JSON فيه playback:
 *      { algorithm: "AES-256-GCM", iv, payload, key_parts[30], version }
 *   3) اختيار المفتاح: جدول الإصدارات — version "n" → الجزءان
 *      [n-1] و [31-n-1] من key_parts (قياس: version 9 → الجزآن
 *      9 و22). أي إصدار خارج الجدول أو خارج الحدود → كل الأجزاء.
 *   4) كل جزء base64url → فك ثم دمج البايتات = مفتاح AES-256.
 *   5) فك payload (base64url) بـ AES-256-GCM بالIV ذاته → JSON:
 *      { sources:[{label, mime_type, url}] } — رابط hls2 موقّع
 *      (صلاحية ~3 ساعات) يعمل بأي مرجع (قياس: عارٍ وبمرجع كلاهما 206).
 *
 * الدومينات تتقلب (byseqekaho/bysezejataos/…) فالتوقيع «byse» في
 * المضيف كافٍ — والفك يعمل على أي نطاق للعائلة لأن البروتوكول
 * واحد (قياس الدومينين معاً).
 */
object ByseResolver {

    /** جدول اختيار أجزاء المفتاح: الإصدار n → [n, 31-n] (مطابق Qa في حزمتهم) */
    private fun keyIndicesFor(version: String, partsCount: Int): IntArray? {
        val n = version.trim().toIntOrNull() ?: return null
        if (n !in 1..20) return null
        val second = 31 - n
        if (n < 1 || n > partsCount || second < 1 || second > partsCount) return null
        return intArrayOf(n, second)
    }

    /** base64url → بايتات (مع تعويض الحشو)
     *  ★ v26 — android.util.Base64 بدل java.util.Base64: الأخير
     *  يتطلب API 26+ فكان يفشل دائماً على أندرويد 7 (جهاز أيكون)
     *  ويرمي NoClassDefFoundError — هذا متوفر منذ API 1 */
    private fun b64urlBytes(s: String): ByteArray = runCatching {
        val t = s.replace('-', '+').replace('_', '/')
        val padded = t + "=".repeat((4 - t.length % 4) % 4)
        Base64Shim.decode(padded)
    }.getOrDefault(ByteArray(0))

    /**
     * يفك تضمين Byse إلى رابطه النهائي القابل للتشغيل.
     * @param embedUrl رابط الصفحة https://byseXXXX.…/e/{code}
     */
    suspend fun resolve(embedUrl: String, referer: String?): ResolvedLink {
        val origin = runCatching {
            URI(embedUrl).let { it.scheme + "://" + it.host }
        }.getOrNull() ?: throw IllegalStateException("رابط Byse تالف — جرّب سيرفراً آخر")

        val code = embedUrl.substringAfter("/e/", "")
            .substringBefore('?').substringBefore('#').trimEnd('/')
            .substringAfterLast('/')
        if (code.isBlank()) throw IllegalStateException("رابط Byse تالف — جرّب سيرفراً آخر")

        val r = runCatching { Http.fetch("$origin/api/videos/$code/", referer = referer) }
            .getOrNull() ?: throw IllegalStateException("تعذر الوصول لسيرفر Byse — جرّب سيرفراً آخر")
        if (!r.isOk || r.body.isBlank()) {
            throw IllegalStateException("سيرفر Byse لا يستجيب — جرّب سيرفراً آخر")
        }

        val obj = runCatching { JSONObject(r.body) }.getOrNull()
            ?: throw IllegalStateException("استجابة Byse غير مفهومة — جرّب سيرفراً آخر")
        if (obj.optString("message").contains("not found", ignoreCase = true)) {
            throw IllegalStateException("هذا المقطع محذوف من Byse — جرّب سيرفراً آخر")
        }

        val pb = obj.optJSONObject("playback")
            ?: throw IllegalStateException("لا بيانات تشغيل في Byse — جرّب سيرفراً آخر")

        // اختيار أجزاء المفتاح حسب الإصدار (احتياط: كل الأجزاء)
        val partsRaw = ArrayList<String>()
        val partsArr = pb.optJSONArray("key_parts")
        if (partsArr != null) for (i in 0 until partsArr.length()) {
            partsRaw.add(partsArr.optString(i, ""))
        }
        val chosen = keyIndicesFor(pb.optString("version", ""), partsRaw.size)
            ?.map { partsRaw[it - 1] }
            ?: partsRaw
        val keyBytes = chosen.filter { it.isNotEmpty() }
            .map { b64urlBytes(it) }
            .fold(ByteArray(0)) { acc, b -> acc + b }
        if (keyBytes.size < 16) {
            throw IllegalStateException("مفتاح Byse تالف — جرّب سيرفراً آخر")
        }

        val iv = b64urlBytes(pb.optString("iv", ""))
        val payload = b64urlBytes(pb.optString("payload", ""))
        val plain = runCatching { decryptAesGcm(keyBytes, iv, payload) }.getOrNull()
            ?: throw IllegalStateException("تعذر فك تشفير Byse — جرّب سيرفراً آخر")

        val srcObj = runCatching { JSONObject(plain) }.getOrNull()
            ?: throw IllegalStateException("محتوى Byse غير مفهوم — جرّب سيرفراً آخر")
        val sources = srcObj.optJSONArray("sources")
            ?: throw IllegalStateException("لا مصادر في Byse — جرّب سيرفراً آخر")

        // أول مصدر (الأفضلية للجودة الأعلى كما ترتبها هي)
        var url: String? = null
        for (i in 0 until sources.length()) {
            val s = sources.optJSONObject(i) ?: continue
            val u = s.optString("url", "").trim()
            if (u.startsWith("http")) { url = u; break }
        }
        if (url == null) throw IllegalStateException("لا روابط مشاهدة في Byse — جرّب سيرفراً آخر")

        // الصلاحية: معامل e= بالثواني (قياس: 10800 = 3 ساعات)
        val ttl = Regex("""[?&]e=(\d{3,6})""").find(url)?.groupValues?.get(1)?.toLongOrNull()
            ?: 3 * 3600L

        return ResolvedLink(
            url = url,
            headers = mapOf("User-Agent" to Http.userAgent),
            mediaKind = if (url.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
            ttlSeconds = ttl.coerceIn(60L, 6 * 3600L),
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** AES-256-GCM: javax يتحقق من وسم النهاية تلقائياً؛ عند فشل التحقق
     *  نجرب بلا الوسم (نمطهم بالضبط — قياس بايثون: payload آخره 16 بايت وسماً) */
    private fun decryptAesGcm(key: ByteArray, iv: ByteArray, payload: ByteArray): String {
        if (iv.isEmpty()) throw IllegalStateException("IV تالف")
        val tryPairs = listOf(payload, payload.copyOf(maxOf(0, payload.size - 16)))
        var lastErr: Exception? = null
        for (data in tryPairs) {
            if (data.isEmpty()) continue
            try {
                val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    javax.crypto.Cipher.DECRYPT_MODE,
                    javax.crypto.spec.SecretKeySpec(key, "AES"),
                    javax.crypto.spec.GCMParameterSpec(128, iv)
                )
                return String(cipher.doFinal(data), Charsets.UTF_8)
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("فك التشفير فشل")
    }
}
