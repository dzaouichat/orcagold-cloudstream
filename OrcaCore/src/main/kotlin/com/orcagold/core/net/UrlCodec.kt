package com.orcagold.core.net

/**
 * أدوات ترميز روابط الوسائط — بعض المواقع تُرجع روابط بمسافات
 * وأقواس حرفية (مثل مرايا الأنمي) يرفضها مشغل الشبكة،
 * بينما المتصفح يسامح ويرمّزها تلقائياً.
 */
object UrlCodec {

    /**
     * يرمّز المحرفات غير القانونية في مسار/استعلام الرابط ويُبقي %XX القائمة.
     * تحليل نصي يدوي (لا java.net.URI — لأن URI يرفض المسافات أصلاً قبل الترميز).
     */
    fun normalize(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val schemeSep = trimmed.indexOf("://")
        if (schemeSep <= 0) return trimmed
        val scheme = trimmed.substring(0, schemeSep) // مثل https
        val afterScheme = trimmed.substring(schemeSep + 3)

        // فصل السلطة (المضيف[:المنفذ]) عن المسار
        val pathStart = afterScheme.indexOf('/')
        val authority: String
        var rest: String
        if (pathStart < 0) {
            authority = afterScheme
            rest = ""
        } else {
            authority = afterScheme.substring(0, pathStart)
            rest = afterScheme.substring(pathStart)
        }

        // فصل الجزء (fragment) عن الاستعلام (query)
        val fragIdx = rest.indexOf('#')
        val fragment = if (fragIdx >= 0) rest.substring(fragIdx + 1) else null
        if (fragIdx >= 0) rest = rest.substring(0, fragIdx)

        val queryIdx = rest.indexOf('?')
        val path = if (queryIdx >= 0) rest.substring(0, queryIdx) else rest
        val query = if (queryIdx >= 0) rest.substring(queryIdx + 1) else null

        val encodedPath = encodeKeepEscaped(path, extraSafe = "/:!$&'()*+,;=:@")
        val encodedQuery = query?.let { encodeKeepEscaped(it, extraSafe = "&=+?()$,'/@:") }

        return buildString {
            append(scheme).append("://").append(authority)
            append(encodedPath)
            if (!encodedQuery.isNullOrEmpty()) append('?').append(encodedQuery)
            if (fragment != null) append('#').append(encodeKeepEscaped(fragment, extraSafe = ""))
        }
    }

    /**
     * يرمّز أي محرف غير قانوني في نص المسار مع الحفاظ على متتاليات
     * %XX المشفرة أصلاً (تفادياً للترميز المزدوج).
     */
    private fun encodeKeepEscaped(text: String, extraSafe: String): String {
        val sb = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                // متتالية %XX قائمة — نُبقيها كما هي
                c == '%' && i + 2 < text.length && isHex(text[i + 1]) && isHex(text[i + 2]) -> {
                    sb.append(text, i, i + 3); i += 3
                }
                isAllowed(c, extraSafe) -> {
                    sb.append(c); i++
                }
                else -> {
                    // رمّز البايتات (UTF-8) للحرف الواحد
                    val bytes = c.toString().toByteArray(Charsets.UTF_8)
                    for (b in bytes) {
                        sb.append('%')
                        val v = b.toInt() and 0xFF
                        sb.append(HEX[v ushr 4])
                        sb.append(HEX[v and 0x0F])
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }

    private val HEX = "0123456789ABCDEF".toCharArray()

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun isAllowed(c: Char, extraSafe: String): Boolean {
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9') return true
        if (c in extraSafe) return true
        return c in "-_.~"
    }

    /** فك %XX فقط (دون تحويل + إلى مسافة — سلوك URLDecoder الخاطئ للروابط) */
    fun decodePercentOnly(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        val bytes = ArrayList<Byte>(text.length)
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length && isHex(text[i + 1]) && isHex(text[i + 2])) {
                bytes.clear()
                while (i < text.length && text[i] == '%' &&
                    i + 2 < text.length && isHex(text[i + 1]) && isHex(text[i + 2])
                ) {
                    bytes.add(
                        ((hexVal(text[i + 1]) shl 4) or hexVal(text[i + 2])).toByte()
                    )
                    i += 3
                }
                sb.append(bytes.toByteArray().toString(Charsets.UTF_8))
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun hexVal(c: Char): Int =
        Character.digit(c, 16)
}
