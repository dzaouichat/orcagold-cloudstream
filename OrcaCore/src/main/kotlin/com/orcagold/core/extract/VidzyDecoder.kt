package com.orcagold.core.extract
import com.orcagold.core.shim.Base64Shim

import java.net.URI

/**
 * فاكّك Vidzy (vidzy.org / .cc / .live / fsvid.lol) — XOR مرتبط بالمضيف!
 *
 *  ⚡ v2.3.1 — بروتوكول مكتشف وعكس حياً (أكتوبر 2026):
 *   الصفحة تستخرج المصدر داخل videojs sources بهذا الكود:
 *
 *     var H = 0; for (j in hostname) H = (H + charCode(j)) & 255;
 *     var BC = offsetWidth لوسم div بعرض 1in;   // = 96 في كل المتصفحات الحقيقية
 *     var b = atob(s); var a = reverse(b);
 *     key[i] = (0x3D + i*89 + H + BC) & 255
 *     r = a XOR key → رابط HLS مباشر
 *
 *  ★ v1.0.6 — قياس حي 2026-10-09 (سجل جهاز v1.0.5): فشل «تعذر فك تشفير
 *   vidzy» على fsvid.lol — السبب الجذري: الثابت BC لم يعد ثابتاً!
 *   الصفحة الآن تولّده عشوائياً مع كل تحميل:
 *     - الأب: width:calc(1in + Npx)  (N عشوائي يتغير كل تحميل)
 *     - الابن: width:50%  →  BC = floor((96 + N) / 2)
 *     - والفحص الصريح في الصفحة: if(BC!==M)return""
 *   قياسان حيّان لنفس الصفحة: مرة BC=99 ومرة BC=89 — أي قائمة ثابتة
 *   ([96,0,112,128] القديمة) لا يمكن أن تنجح.
 *   الحل: نشتق BC من الصفحة نفسها من موضعين مستقلين:
 *     1) if(BC!==M)  → BC = M مباشرة
 *     2) calc(1in + Npx) → BC = (96+N)/2
 *   وأضفنا نمط blob الجديد: var E="..." (كانت قديماً })("...") فقط)
 *   مع الاحتفاظ بالأنماط القديمة كلها احتياطاً.
 *
 *  ★ v1.0.8 — إصلاح جذري مُثبَت بالقياس (أكتوبر 2026): بايتات XOR
 *  كانت تُوسَّع بإشارة الإشارة (Byte.toInt() يمدّد البتة 7 إلى البتات
 *  8-31 كلها) فيخرج الحرف U+FFxx بدل U+00xx لكل بايت مشفّر ≥ 0x80 —
 *  فسد 88/174 حرفاً من الرابط المفكوك ورفض startsWith("http") كل
 *  محاولة فك منذ v1.0.5 رغم صحة منطق BC الديناميكي نفسه!
 *  القياس الحي (بايثون تحاكي دلالات Kotlin حرفياً) على صفحة
 *  vidzy.cc نفسها التي فشلت على جهاز المستخدم:
 *    - القديم: أول حرف U+FF68 بدل 'h' → decode=null → «تعذر فك التشفير»
 *    - الجديد (and 0xFF): رابط HLS كامل ✓ 200 على السلسلة كلها
 *  وفُتحيل fsvid.lol كاملاً من المختبر بعد الإصلاح: فك الحزمة →
 *  BC=74 (من if(BC!==74) وcalc(1in+52px) معاً) → master.m3u8 200 →
 *  القائمة الفرعية 200 → القطعة 206 — السلسلة كاملة بلا فحص بصمة.
 *  هذا يفسر أيضاً لماذا كان المصدر 4 «يعمل» أحياناً: كان يمرّ فقط عبر
 *  uqload (السيرفر 3) بينما سيرفرا فيدزي 1-2 يعجزان عن الفك دائماً.
 *
 *  عند فشل الفك تعيد الصفحة رابطاً خادعاً «troll/master.m3u8» — نرشّحه.
 *
 *  ★ v53 — القالب الجديد (قياس حي 2026-10-28 من لوغ بناء 52): فيدزي
 *  ألغت تشفير XOR كلياً! المصدر الآن مكشوف نصاً داخل إعداد videojs:
 *      player = videojs('vjsplayer', {…sources: [{src: "https://…
 *      /hls2/…/,id_n,.urlset/master.m3u8?t=…", type: "application/x-mpegURL"}]…
 *  على vidzy.cc مباشرة، وخلف حزمة packer على fsvid.lol (السيرفر
 *  premium) — والوسم الزائف troll/master.m3u8 ما زال حاضراً كسمة
 *  var _fsvHls=… فيُرشّح كالسابق.
 *  القياس الحي على فيلم Nightborn (newsid=15132411):
 *    - vidzy.cc: 403 من بصمة TLS غير متصفح (سلوك قديم معروف — يتخطى)
 *    - fsvid.lol (premium): 200 على m3u8 الرئيس (177 بايت) بقناة
 *      عادية + مسارات ترجمة lang/cat + lang/fre ✓
 *  المسار الجديد يُجرَّب أولاً (أرخص وأدق) ثم XOR القديم احتياطاً
 *  لصفحات لم تُحدَّث بعد.
 *
 *  ⚠️ ملاحظة مشغّلات: CDN فيدزي (v6.vidzy.cc…) يرفض بصمات TLS غير
 *  المتصفحات (OkHttp يحصل 403 بينما Chromium يحصل 200 — قياس حي)
 *  لذلك يفحص EmbedResolver الرابط بعد الفك ويحوّل تلقائياً لمشغل
 *  WebView الداخلي عند الرفض.
 */
object VidzyDecoder {

    private val BLOB_RES = listOf(
        // ★ v1.0.6 — النمط الجديد: var E="blob" / var X='blob' (قياس fsvid.lol)
        Regex("""var\s+[A-Za-z_$][\w$]*\s*=\s*["']([A-Za-z0-9+/=]{100,})["']"""),
        // النمط القديم: })("blob")
        Regex("""\}\)\("([A-Za-z0-9+/=]{100,})"\)"""),
        Regex("""source_code\s*=\s*'([A-Za-z0-9+/=]{80,})'""")
    )

    private val ALT_HOSTS = listOf("vidzy.org", "vidzy.cc", "vidzy.live", "fsvid.lol", "vidzy.to")

    /** ★ v1.0.6 — اشتقاق BC من الصفحة (يفضَّل على الثوابت) */
    private val BC_CHECK_RES = listOf(
        // 1) الفحص الصريح: if(BC!==89)return"" — يكشف القيمة المطلوبة مباشرة
        Regex("""if\s*\(\s*BC\s*!==?\s*(\d{1,3})\s*\)"""),
        // 2) عرض الأب المحسوب: calc(1in + 82px) → الأب=178 → الابن (50%) = 89
        Regex("""calc\(\s*1in\s*\+\s*(\d{1,3})px\s*\)""")
    )

    /** الثوابت الاحتياطية القديمة (للصفحات التي لم تُحدَّث بعد) */
    private val BC_FALLBACK = listOf(96, 0, 112, 128)

    /** روابط الخداع التي تُعاد عند فشل الفك داخل الصفحة نفسها */
    private val TROLL_HINT = "troll/"

    /** ★ v53 — أنماط المصدر المكشوف نصاً (قالب فيدزي الجديد):
     *  videojs sources:[{src:"…"}] (النمط المقيس) ثم مفتاح file
     *  (jwplayer) ثم أي رابط وسائط صريح داخل اقتباس */
    private val PLAIN_SRC_RES = listOf(
        Regex(
            """sources\s*:\s*\[\s*\{[^{}]*?\b(?:src|file)\b\s*:\s*["'](https?://[^"']+)["']"""
        ),
        Regex(
            """["']?(?:src|file)["']?\s*[:=]\s*["'](https?://[^"']*\.(?:m3u8|mp4)[^"']*)["']"""
        )
    )

    /** ★ v53 — هل يبدو الرابط وسائط فيدزي حقيقية؟ (m3u8/mp4/hls — لا troll) */
    private fun isRealMedia(u: String): Boolean =
        u.startsWith("http") && !u.contains(TROLL_HINT) &&
            (u.contains(".m3u8") || u.contains(".mp4") || u.contains("/hls"))

    /** يعيد الرابط المفكوك أو null */
    fun decode(embedUrl: String, pageHtml: String): String? {
        // ★ v53 — المسار الجديد أولاً: المصدر مكشوف نصاً في إعداد videojs
        //   (قياس 2026-10-28 على vidzy.cc وfsvid.lol بعد فك الحزمة)
        for (re in PLAIN_SRC_RES) {
            for (m in re.findAll(pageHtml)) {
                val u = m.groupValues[1]
                if (isRealMedia(u)) return u
            }
        }
        // ★ v1.0.6 — نجمع كل الـ blobs المرشحة (قد تحمل الصفحة decoy + حقيقي)
        val blobs = BLOB_RES.flatMap { res ->
            res.findAll(pageHtml).map { it.groupValues[1] }
        }.distinct().toList()
        if (blobs.isEmpty()) return null

        val host = runCatching { URI(embedUrl).host }.getOrNull() ?: return null

        // ★ v1.0.6 — BC مشتق من الصفحة أولاً ثم الثوابت القديمة
        val bcDerived = mutableListOf<Int>()
        for (res in BC_CHECK_RES) {
            for (m in res.findAll(pageHtml)) {
                val n = m.groupValues[1].toIntOrNull() ?: continue
                // النمط 1: القيمة كما هي. النمط 2: الأب = 96+N والابن 50%
                val bc = if (m.value.contains("calc")) (96 + n) / 2 else n
                if (bc in 0..255 && bc !in bcDerived) bcDerived += bc
            }
        }
        val bcCandidates = (bcDerived + BC_FALLBACK).distinct()

        // جرّب المضيف الأصلي أولاً ثم البدائل
        val candidates = listOf(host) + ALT_HOSTS.filter { it != host }
        for (blob in blobs) {
            for (h in candidates) {
                val key = hostSum(h)
                for (bc in bcCandidates) {
                    val decoded = xorDecode(blob, key, bc)
                    if (decoded.startsWith("http") && !decoded.contains(TROLL_HINT)) {
                        return decoded
                    }
                }
            }
        }
        return null
    }

    private fun hostSum(host: String): Int =
        host.toByteArray().map { it.toInt() and 0xFF }.sum() and 0xFF

    private fun xorDecode(blob: String, hostKey: Int, bc: Int): String = runCatching {
        val raw = Base64Shim.decode(blob)
        // الخطوة الحرجة: عكس البايتات قبل XOR (تم التحقق ميدانياً —
        // بدونه ينتج نص عشوائي، وبه ينتج رابط HLS صالح 100%)
        val bytes = raw.reversedArray()
        val sb = StringBuilder(bytes.size)
        for (i in bytes.indices) {
            val k = (0x3D + i * 89 + hostKey + bc) and 0xFF
            // ★ v1.0.8 — and 0xFF قبل XOR: Byte.toInt() يوسّع بإشارة السالب
            // (بايت 0xAB يصير 0xFFFFFFAB) فيفسد الحرف الناتج U+FFxx —
 // القناع يحوّله للبايت الأصلي غير الموقّع فيخرج الحرف الصحيح.
            sb.append(((bytes[i].toInt() and 0xFF) xor k).toChar())
        }
        sb.toString()
    }.getOrDefault("")
}
