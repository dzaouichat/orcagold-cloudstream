package com.orcagold.core.extract

/**
 * فاكّك Dean Edwards packer — عائلة p,a,c,k,e,d
 *
 * تستخدمه مضيفات: VideoTube / StreamWish / EarnVids / LuluStream /
 * UpDown (UpStream) / Mixdrop / Uqload / Filelions …
 *
 * البنية:
 *   eval(function(p,a,c,k,e,d){…}('payload',radix,count,'tok1|tok2|…'.split('|'),0,{}))
 *
 * الخوارزمية (بديل تام عن eval):
 *   e(c) اسم التوكن عند الفهرس c بنظام radix (0-9 a-z A-Z …)
 *   ثم استبدال \b{e(c)}\b بقيمة k[c] تنازلياً من c-1 إلى 0
 *
 * يدعم الطبقات المتسلسلة (pack داخل pack) حتى 8 طبقات.
 */
object PackerUnpacker {

    private const val MARKER = "eval(function(p,a,c,k,e,d"

    fun isPacked(page: String): Boolean = page.contains(MARKER)

    /** يفك كل طبقات الحزم ويعيد الشيفرة المفكوكة */
    fun unpackAll(page: String): String? {
        var out = page
        var layers = 0
        while (layers < 8) {
            val next = unpackOnce(out) ?: return out.takeIf { layers > 0 }
            out = next
            layers++
        }
        return out
    }

    /**
     * ★ v2.3.6 — يفك «كل» كتل الحزم في الصفحة ويعيد:
     * الصفحة الخام + مخرجات كل كتلة متسلسلة.
     *
     * الخطأ الجذري القديم: unpackAll يفك «أول» كتلة فقط ويستبدل الصفحة
     * بمخرجها — والصفحات كثيراً ما تحمل عدة كتل (حزمة إعلان + حزمة
     * مشغل كما في vidmoly!) فكانت حزمة المشغل تضيع كلياً بعد فك حزمة
     * الإعلان التي لا تحوي أي رابط وسائط ← «فشل فك حزمة المشغل».
     */
    fun unpackAllBlocks(page: String): String? {
        if (!isPacked(page)) return null
        val parts = mutableListOf(page)
        var searchFrom = 0
        var guard = 0
        while (guard++ < 24) {
            val start = page.indexOf(MARKER, searchFrom)
            if (start < 0) break
            // فك سلسلة طبقات هذه الكتلة (قد تحمل حزمة داخلية)
            var out: String? = null
            var cur = page.substring(start)
            var layers = 0
            while (layers < 8) {
                val next = unpackOnce(cur) ?: break
                out = next
                cur = next
                layers++
            }
            out?.let { if (it.isNotBlank()) parts.add(it) }
            // تجاوز نهاية استدعاء هذه الكتلة تقريبياً
            val callEnd = page.indexOf("))", start)
            searchFrom = if (callEnd >= 0) callEnd + 2 else start + MARKER.length
            if (searchFrom >= page.length) break
        }
        return if (parts.size > 1) parts.joinToString("\n;\n") else null
    }

    /** فك طبقة واحدة — null إن لم توجد حزمة */
    fun unpackOnce(packed: String): String? {
        val start = packed.indexOf(MARKER)
        if (start < 0) return null
        val callIdx = packed.indexOf("}(", start)
        if (callIdx < 0) return null

        var i = callIdx + 2
        fun skipWs() {
            while (i < packed.length && packed[i].isWhitespace()) i++
        }

        // 1) سلسلة الحمولة (payload)
        skipWs()
        if (i >= packed.length) return null
        val pq = packed[i]
        if (pq != '\'' && pq != '"') return null
        i++
        val payload = readJsString(packed, pq, i) ?: return null
        i = payload.endIndex

        // 2) الأساس (radix)
        skipWs()
        if (i >= packed.length || packed[i] != ',') return null
        i++
        val radix = readNumber(packed, i)
        if (radix.value !in 2..95) return null
        i = radix.endIndex

        // 3) عدد التوكنات
        skipWs()
        if (i >= packed.length || packed[i] != ',') return null
        i++
        val count = readNumber(packed, i)
        if (count.value <= 0 || count.value > 5000) return null
        i = count.endIndex

        // 4) سلسلة التوكنات … .split('|')
        skipWs()
        if (i >= packed.length || packed[i] != ',') return null
        i++
        skipWs()
        if (i >= packed.length) return null
        val tq = packed[i]
        if (tq != '\'' && tq != '"') return null
        i++
        val tokens = readJsString(packed, tq, i) ?: return null
        i = tokens.endIndex

        val k = tokens.text.split("|")
        var p = unescapeJs(payload.text)

        // الاستبدال التنازلي (هو ترتيب العبوة الأصلية)
        for (c in count.value - 1 downTo 0) {
            val replacement = k.getOrNull(c)?.takeIf { it.isNotEmpty() } ?: continue
            val name = tokenName(c, radix.value) ?: continue
            val re = Regex("\\b${Regex.escape(name)}\\b")
            p = re.replace(p) { java.util.regex.Matcher.quoteReplacement(replacement) }
        }

        // عبوة \( \) الخارجية
        if (p.startsWith("\\(") && p.endsWith("\\)")) {
            p = p.substring(2, p.length - 2)
        }
        return p
    }

    // ---------- أدوات ----------

    private class StrOut(val text: String, val endIndex: Int)

    /** يقرأ سلسلة JS مقتبسة مع دعم الهروبات الخلفية */
    private fun readJsString(src: String, quote: Char, from: Int): StrOut? {
        val sb = StringBuilder()
        var i = from
        while (i < src.length) {
            val ch = src[i]
            if (ch == '\\' && i + 1 < src.length) {
                sb.append(ch).append(src[i + 1])
                i += 2
                continue
            }
            if (ch == quote) return StrOut(sb.toString(), i + 1)
            sb.append(ch)
            i++
        }
        return null
    }

    private class NumOut(val value: Int, val endIndex: Int)

    private fun readNumber(src: String, from: Int): NumOut {
        var i = from
        while (i < src.length && src[i].isWhitespace()) i++
        val sb = StringBuilder()
        while (i < src.length && (src[i].isDigit() || src[i] == '-')) {
            sb.append(src[i]); i++
        }
        val v = sb.toString().toIntOrNull() ?: 0
        return NumOut(v, i)
    }

    /** اسم توكن الفهرس c بنظام الأساس (مطابق لدالة e في العبوة) */
    private fun tokenName(c: Int, radix: Int): String? {
        if (c < 0) return null
        if (c < radix) return encodeChar(c) ?: return null
        val high = tokenName(c / radix, radix) ?: return null
        val low = encodeChar(c % radix) ?: return null
        return high + low
    }

    private fun encodeChar(v: Int): String? = when {
        v > 35 -> {
            val ch = (v + 29).toChar()
            if (ch.isLetterOrDigit()) ch.toString() else null
        }
        else -> Integer.toString(v, 36)
    }

    /** فك هروبات سلاسل JS: \' \" \\ \n \r \t \xNN \uNNNN */
    fun unescapeJs(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch != '\\' || i + 1 >= raw.length) {
                sb.append(ch); i++; continue
            }
            when (val nxt = raw[i + 1]) {
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                '0' -> { sb.append(' '); i += 2 }
                '\'', '"', '\\', '/' -> { sb.append(nxt); i += 2 }
                'x' -> {
                    val hex = raw.substringOrNull(i + 2, i + 4)
                    val code = hex?.toIntOrNull(16)
                    if (code != null) {
                        sb.append(code.toChar()); i += 4
                    } else { sb.append(ch); i++ }
                }
                'u' -> {
                    val hex = raw.substringOrNull(i + 2, i + 6)
                    val code = hex?.toIntOrNull(16)
                    if (code != null) {
                        sb.append(code.toChar()); i += 6
                    } else { sb.append(ch); i++ }
                }
                else -> { sb.append(nxt); i += 2 }
            }
        }
        return sb.toString()
    }

    private fun String.substringOrNull(start: Int, end: Int): String? =
        if (start in 0..length && end in start..length) substring(start, end) else null
}
