package com.orcagold.core.extract

import com.orcagold.core.net.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * فك تشفير API كراتين (carateen.tv):
 *
 * كل استجابات API مشفرة AES-CBC بالبنية:
 *   { "iv": "<hex 32>", "encryptedData": "<hex …>" }
 *
 * المفتاح مستخرج من حزمة الويب المبهمة:
 *   "7annaba3l_loves_crypto_safe_key!" (32 بايت ⇒ AES-256-CBC)
 *
 * المفتاح هنا قابل للتحديث عبر rules.json (carateen.apiKey)
 * إن غيّرته الإدارة لاحقاً بلا إصدار APK جديد.
 */
object CarateenCrypto {

    var apiKey: String = "7annaba3l_loves_crypto_safe_key!"

    /** ★★★ V1.0.5 — فك بمفتاح صريح (كرتوني المصدر 39 — نفس المنصة
     *   والمفتاح المقيس نفسه — بلا تشويك على مفتاح كراتين العام):
     *   كل موقع يدير مفتاحه من rules.json بنفسه. */
    fun decryptResponseWith(body: String, key: String): String {
        return runCatching {
            val obj = Json.parseToJsonElement(extractPayload(body)).jsonObject
            val ivHex = obj["iv"]?.jsonPrimitive?.content ?: return body
            val ctHex = obj["encryptedData"]?.jsonPrimitive?.content ?: return body
            decrypt(ivHex, ctHex, key)
        }.getOrDefault(body)
    }

    /** يفك استجابة مشفرة أو يعيد النص كما هو إن كان JSON صريحاً */
    fun decryptResponse(body: String): String =
        decryptResponseWith(body, apiKey)

    /**
     * يستخرج جسد {iv,encryptedData} من النص — قد يأتي ملفوفاً
     * بغلاف HTML إن مرّ عبر WebView (يُعرض JSON داخل <pre>)،
     * أو مسبوقاً بفراغات/أسطر — نلتقط الكائن نفسه أينما كان (v2.2.3).
     */
    private fun extractPayload(body: String): String {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) return trimmed
        Regex("""\{"iv"\s*:\s*"[a-f0-9]{16,}"[\s\S]*?"encryptedData"\s*:\s*"[a-f0-9]+"[\s\S]*?\}""")
            .find(body)?.value?.let { return it }
        return trimmed
    }

    /** AES-256-CBC decrypt + فك الحشوة PKCS7 */
    fun decrypt(ivHex: String, ctHex: String, key: String = apiKey): String {
        val k = key.toByteArray().copyOf(32)
        val iv = hexToBytes(ivHex)
        val ct = hexToBytes(ctHex)
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(k, "AES"),
            javax.crypto.spec.IvParameterSpec(iv)
        )
        val plain = cipher.doFinal(ct)
        return String(plain, Charsets.UTF_8)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
}
