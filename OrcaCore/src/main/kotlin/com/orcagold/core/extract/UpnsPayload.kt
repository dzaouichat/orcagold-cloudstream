package com.orcagold.core.extract

import org.json.JSONArray
import org.json.JSONObject

/**
 * ★ v31 — مسح عميق لحمولات عائلة upns (tuktuk/lodynet/risto/rpm):
 *
 * القياس الحي 2026-10-20 (لوغ جهاز Xiaomi + شبكة القياس معاً): نفس نداء
 * api/v1/video يرد حمولات مختلفة جذرياً بحسب بلد الزائر — شبكة القياس
 * ترى source/cf/cfNative كاملة (5601 حرفاً) بينما جهاز المستخدم الجزائري
 * يرى 4065 حرفاً بلا أي حقل من الحقول المعروفة إطلاقاً. فحين تفشل كل
 * أسماء الحقول المعروفة نمسح شجرة JSON كاملة بحثاً عن أي رابط وسائط
 * تحت أي اسم حقل كان — البث أولاً (m3u8/cf-master) ثم mp4 — بدل
 * الاستسلام بـ«لا روابط» على مقطع قد يكون رابطه حاضراً باسم جديد.
 *
 * آمان المسح: يقبل السلاسل التي تبدأ بـhttp حصراً (عناوين مثل
 * «…[source].mp4» لا تبدأ بhttp فتُستبعد تلقائياً) ويتجاهل stun:/wss:
 * (ICE/التتبع P2P ليسوس وسائط تشغيل).
 */
object UpnsPayload {

    /** أول رابط وسائط في الشجرة كلها — m3u8 أولاً ثم cf-master ثم mp4 */
    fun deepMediaLink(obj: JSONObject): String? {
        val found = ArrayList<String>()
        walk(obj, found)
        return found.firstOrNull { it.contains(".m3u8") }
            ?: found.firstOrNull { it.contains("cf-master") || it.contains("/master.") }
            ?: found.firstOrNull { it.contains(".mp4") }
            ?: found.firstOrNull()
    }

    private fun walk(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                val keys = node.keys()
                while (keys.hasNext()) walk(node.opt(keys.next()), out)
            }
            is JSONArray -> {
                for (i in 0 until node.length()) walk(node.opt(i), out)
            }
            is String -> {
                val s = node.trim()
                if (s.startsWith("http") && looksLikeMedia(s)) out += s
            }
        }
    }

    private fun looksLikeMedia(s: String): Boolean =
        s.contains(".m3u8") || s.contains("cf-master") || s.contains("/master.") ||
            s.contains(".mp4") || s.contains("/playlist") || s.contains("/hls")
}
