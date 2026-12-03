package com.orcagold.core.data.subs

/**
 * ★★★ V1.0.60 — طلب المستخدم 2026-11-21: «اضف زر في المشغل ليتم جلب
 * الترجمة للغة العربية لما يشغل سواء فلم او حلقات مسلسل».
 *
 * قياس حي من الرمل قبل التنفيذ (نفس منهجية كل وحدة في التطبيق):
 *   · الموقع الرسمي SweetFox لا يقدم ترجمات إطلاقاً: watch.js الرسمي
 *     يكتفي باستيراد ملف .vtt يدوي من جهاز المستخدم
 *     (chooseWatchFile(subtitles=true) — input type=file) ومشغل VidQueen
 *     يعرض مسارات نصية مدمجة فقط داخل MSE (لا API عام لها).
 *   · قُيست القنوات المفتوحة بلا مفتاح: subtitlecat.com يعمل من أندرويد
 *     مباشرة (بدون Cloudflare): بحث «?search=العنوان» → صفوف النتائج
 *     (subs/<id>/<slug>.html) → صفحة الترجمة تكشف رابط
 *     «<slug>-ar.srt» عند وجود نسخة عربية → تنزيل SRT → تحويل VTT.
 *   · قياس النموذج: Inception.2010 → /subs/1613/Inception.2010-ar.srt
 *     (166KB نص عربي سليم). الأعمال الجدّة قد لا توجد بعد —
 *     «لا توجد ترجمة بعد» تُعرض صادقة بدل محاولة بلا نهاية.
 *
 * الاستراتيجية: اسم العمل + السنة (إن وُجدت) من CatalogItem، وأفضل
 * نتيجة مطابقة (يفضَّل التي تحوي السنة أو إصدار BluRay/WEB)، ثم
 * سلسلة اللغات المكتشفة تُعاد كلها (العربية أولاً) — المشغل يدمجها
 * كمسارات VTT حية عبر ExoPlayer.
 */
object SubtitleCat {

    private const val BASE = "https://www.subtitlecat.com"

    /** نتيجة البحث: صفحة ترجمة مرشحة + لغاتها المتاحة */
    private data class Candidate(val pagePath: String, val slug: String)

    /**
     * جلب الترجمة العربية لعملٍ ما. يعيد:
     *  · VTT جاهز (نصياً) — عند العثور على نسخة عربية
     *  · null — عند عدم وجود ترجمة عربية لهذا العمل بعد
     * يتطلب عنوان العمل بالإنجليزية (اسم المشغّل الأصلي) لأن قاعدة
     * بيانات subtitlecat أفلامية أجنبية بالأساس.
     */
    fun fetchArabicVtt(query: String, year: Int?): String? {
        val q = query.trim()
        if (q.length < 3) return null
        // ★ V1.0.66 — إصلاح خُلقي خطير (سجل المستخدم sqn1dgc:
        //   «مستحيل الترجمة لا توجد للعديد من هذه الأعمال»): النمط
        //   السابق كان raw string بداخلها \\d — أي البحث عن حرفيّ
        //   «S\d{2}» المستحيل — فلم يُكتشف وسم الحلقة SxxExx أبداً
        //   وبحث المسلسلات سقط على اسم بلا تمييز الحلقة → أغلب
        //   الحلقات «لا توجد» كذباً. الآن: raw string نظيفة \d.
        val epInQuery = Regex("""S\d{2} ?E\d{2}""", RegexOption.IGNORE_CASE).find(q)?.value
        // ★★★ V1.0.118 — سجل المستخدم s0ygmgb: البحث كان «مزرعة دوتون
        //   S01 E09 S01 E09 S01 E09» — عنوان المشغّل يحمل وسم الحلقة
        //   أصلاً («Name S01 E09» من playerTitle) وكان التحنيط يضيف
        //   وسم الحلقة مرة ثالثة بلا شرط → سلسلة تراكم عبر كل استدعاء.
        //   الآن: يُضاف الوسم فقط إذا لم يكن في الاستعلام أصلاً.
        val clean = q.replace(Regex("\\s*[-–—|]\\s*(19|20)\\d{2}.*$"), "")
            .replace(Regex("\\s*\\(?(19|20)\\d{2}\\)?\\s*$"), "")
            .trim() + (if (epInQuery != null && !q.contains(epInQuery, ignoreCase = true))
                " $epInQuery" else "")
        // ★★★ V1.0.129 — قلب ترتيب الصيغ (قياس حي 2026-12-01 بعد سجل
        //   s3wghng: «الترجمة لم تجلب»): الاستعلام المفصّل «Title S01 E03»
        //   يُرد «No result» بينما المجرد «Title» يرد 120 صفاً من النتائج
        //   — فالمجرد أولاً والمفصّل احتياطاً، ودقة الحلقة يضمنها الترتيب
        //   الداخلي بوسم SxxExx من اسم صفحة الترجمة.
        val bare = clean.replace(Regex("""\s*S\d{2} ?E\d{2}\s*$""", RegexOption.IGNORE_CASE), "").trim()
        val variants = ArrayList<String>(2)
        if (bare.length >= 3 && bare != clean) variants.add(bare)
        variants.add(clean)
        val epCompact = epInQuery?.replace(" ", "")
        for (variant in variants) {
            val vtt = tryVariant(variant, year, epCompact)
            if (vtt != null) return vtt
        }
        return null
    }

    /** ★★★ V1.0.72 — طلب المستخدم: «كرات ملفات الترجمة تكون مثلاً موجودة
     *  لعمل واحد 5 ملفات أو 10 أريد أن المشاهد هو الذي يختار أي ترجمة
     *  يشاهد بها هذا العمل»: جلب كل النسخ العربية المتاحة لعملٍ ما —
     *  كل صفحة مرشحة تحمل نسختها العربية الخاصة (إصدارات مختلفة:
     *  BluRay/WEB-DL/1080p من فرق ترجمة مختلفة). يعيد قائمة
     *  (اسم معروض، VTT) بترتيب أفضل مطابقة أولاً — حتى 8 نسخ.
     *  فارغة = لا نسخ عربية بعد. */
    fun fetchArabicVttAll(query: String, year: Int?): List<Pair<String, String>> {
        val first = fetchArabicVtt(query, year) ?: return emptyList()
        val out = LinkedHashMap<String, Pair<String, String>>()
        out[first.hashCode().toString()] = "" to first
        // نمط الاستعلام نفسه — نجمع مرشحين إضافيين بكل الصفحات:
        val q = query.trim()
        if (q.length < 3) return listOf("" to first)
        val epInQuery = Regex("""S\d{2} ?E\d{2}""".replace('\\', '\\'), RegexOption.IGNORE_CASE)
        val epTag2 = epInQuery.find(q)?.value
        // ★ V1.0.118 — نفس إصلاح التراكم هنا (fetchArabicVttAll): يُضاف
        //   وسم الحلقة فقط إذا لم يكن في الاستعلام أصلاً
        val clean = q.replace(Regex("""\s*[-–—|]\s*(19|20)\d{2}.*$"""), "")
            .replace(Regex("""\s*\(?(19|20)\d{2}\)?\s*$"""), "")
            .trim() + (if (epTag2 != null && !q.contains(epTag2, ignoreCase = true)) " $epTag2" else "")
        // ★★★ V1.0.129 — المجرد أولاً هنا أيضاً (قياس: المفصّل «No result»
        //   والمجرد 120 صفاً) + وسم الحلقة المضغوط بلا مسافة — أسماء
        //   صفحات الموقع تنقطية بلا مسافات فالمطابقة بمسافة كانت تفشل
        //   دائماً (علة ترتيب صامتة قديمة)
        val bare = clean.replace(Regex("""\s*S\d{2} ?E\d{2}\s*$""", RegexOption.IGNORE_CASE), "").trim()
        val searchQ = if (bare.length >= 3) bare else clean
        val epCompact = epTag2?.replace(" ", "")
        val searchUrl = "$BASE/index.php?search=" +
            java.net.URLEncoder.encode(searchQ, "UTF-8").replace("+", "%20")
        val html = runCatching {
            com.orcagold.core.net.Http.fetchWithRetry(searchUrl).takeIf { it.isOk }?.body
        }.getOrNull() ?: return listOf("" to first)
        val rows = Regex("""<td><a href="(subs/\d+/([^"]+)\.html)">(.*?)</a>""")
            .findAll(html).map { "/" + it.groupValues[1] to it.groupValues[2] }.toList()
        val ranked = rows.sortedByDescending { (_, slug) ->
            var score = 0
            if (epCompact != null && slug.replace(".", "").uppercase().contains(epCompact.uppercase())) score += 2
            if (year != null && slug.contains(year.toString())) score += 1
            score
        }
        for ((pagePath, slug) in ranked.take(10)) {
            if (out.size >= 8) break
            val page = runCatching {
                com.orcagold.core.net.Http.fetchWithRetry(BASE + pagePath).takeIf { it.isOk }?.body
            }.getOrNull() ?: continue
            val ar = Regex("""id="download_ar"[^>]*href="([^"]+)"""").find(page)?.groupValues?.get(1)
                ?: Regex("""href="([^"]*?-ar\.srt[^"]*)"""").find(page)?.groupValues?.get(1)
                ?: continue
            val rawUrl = if (ar.startsWith("http")) ar else BASE + ar
            val srt = runCatching {
                com.orcagold.core.net.Http.fetchWithRetry(encodeUrlLoose(rawUrl))
                    .takeIf { it.isOk }?.body
            }.getOrNull() ?: continue
            if (srt.isBlank() || !srt.contains("-->")) continue
            val vtt = srtToVtt(srt)
            if (out.values.any { it.second == vtt }) continue // تكرار متطابق
            // الاسم المعروض: من سلاغ الصفحة (الإصدار)
            val label = slug.replace(Regex("""\.(?:srt|html)$"""), "")
                .replace('.', ' ').trim().take(60)
            out[pagePath] = (label.ifBlank { "نسخة ${out.size + 1}" }) to vtt
        }
        return out.values.toList()
    }

    /** محاولة واحدة بصيغة استعلام محددة */
    private fun tryVariant(query: String, year: Int?, epCompact: String?): String? {
        val searchUrl = "$BASE/index.php?search=" +
            java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val html = com.orcagold.core.net.Http.fetchWithRetry(searchUrl).takeIf { it.isOk }?.body ?: return null
        val rows = Regex("""<td><a href="(subs/\d+/([^"]+)\.html)">(.*?)</a>""")
            .findAll(html).map { Candidate("/" + it.groupValues[1], it.groupValues[2]) }.toList()
        if (rows.isEmpty()) return null
        // ★ الترتيب (قياس subtitlecat — نتائج الدقة أولاً):
        //   1) نمط الحلقة SxxExx داخل الاسم (للمسلسلات)
        //   2) سنة الإصدار داخل الاسم (للأفلام)
        //   3) ثم أول نتيجة (الأحدث في القاعدة)
        // ★★★ V1.0.129 — الوسم مضغوط بلا مسافة (أسماء الصفحات تنقطية)
        val ranked = rows.sortedByDescending { c ->
            var score = 0
            if (epCompact != null && c.slug.replace(".", "").uppercase().contains(epCompact.uppercase())) score += 2
            if (year != null && c.slug.contains(year.toString())) score += 1
            score
        }
        // ★ V1.0.66 — نطاق أوسع: نفحص حتى 6 مرشحين (كانت 1 تلو
        //   الأولى ضمنياً بالحلقة) — كثير من صفحات العمل بلا نسخة
        //   عربية بينما صفحة إصدار آخر (BluRay/1080p) تحملها.
        for (c in ranked.take(6)) {
            val page = com.orcagold.core.net.Http.fetchWithRetry(BASE + c.pagePath).takeIf { it.isOk }?.body ?: continue
            // رابط التحميل العربي: <slug-less-extension>-ar.srt أو id="download_ar":
            val ar = Regex("""id="download_ar"[^>]*href="([^"]+)"""").find(page)?.groupValues?.get(1)
                ?: Regex("""href="([^"]*?-ar\.srt[^"]*)"""").find(page)?.groupValues?.get(1)
                ?: continue
            // ★★★ V1.0.68 — ترميز المسار قبل الجلب: صفحات subtitlecat
            //   تحمل روابط SRT بمسافات وأقواس غير مرمّزة («Tour De France
            //   Unchained S01e03 ... (ENGLISH)-ar.srt» — سجل sqsgtvb
            //   20:21:35): java.net.URI يرفض المسافات فيسقط Diag كاملاً
            //   بـNPE (كان يقتل جلب الترجمة فلا تظهر لوحة التزامن).
            //   نرمّز المحارف غير القانونية في الموقع فقط (path+query).
            val rawUrl = if (ar.startsWith("http")) ar else BASE + ar
            val srtUrl = encodeUrlLoose(rawUrl)
            val srt = com.orcagold.core.net.Http.fetchWithRetry(srtUrl).takeIf { it.isOk }?.body ?: continue
            if (srt.isBlank() || !srt.contains("-->")) continue
            return srtToVtt(srt)
        }
        return null
    }

    /** ★ V1.0.68 — ترميز المحارف غير القانونية في مسار/استعلام الرابط
     *  (المسافة %20، القوسان %28/%29…) مع إبقاء الشرطة والنقطتين
     *  والأحرف العربية — يمنع انهيار java.net.URI على روابط خام. */
    private fun encodeUrlLoose(raw: String): String {
        val allowed = Regex("""[A-Za-z0-9\-_./:?&=%#]""")
        val sb = StringBuilder(raw.length + 32)
        for (ch in raw) {
            if (allowed.matches(ch.toString())) sb.append(ch)
            else ch.toString().toByteArray(Charsets.UTF_8).forEach { b ->
                sb.append('%').append(String.format("%02X", b))
            }
        }
        return sb.toString()
    }

    /**
     * تحويل SRT إلى VTT يقبله ExoPlayer:
     *   · ترويسة WEBVTT
     *   · أزمنة , → .
     *   · إسقاط أرقام القطع (اختياري في VTT)
     * الأزمنة المائلـة الإضافية 0:00:01,000 → 00:00:01.000 بإكمال الساعات.
     */
    fun srtToVtt(srt: String): String {
        // ★ V1.0.129 — إسقاط إعلانات المزوّد من أول القطع (نفس مرشح
        //   OpenSubtitlesProvider — قياس: قطع «tryray.app» افتتاحية)
        val adFree = srt.replace("\r\n", "\n").replace("\r", "\n")
            .split(Regex("""\s*\n\s*\n"""))
            .filterNot { blk ->
                val b = blk.lowercase()
                "tryray" in b || "opensubtitles" in b || "subtitlecat" in b
            }.joinToString("\n\n")
        val sb = StringBuilder("WEBVTT\n\n")
        val blocks = adFree.split(Regex("""\s*\n\s*\n"""))
        for (b in blocks) {
            val lines = b.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            var i = 0
            if (Regex("""^\d+$""").matches(lines[0])) i = 1 // رقم القطعة
            if (i >= lines.size) continue
            val timing = lines[i]
            if (!timing.contains("-->")) continue
            val fixed = Regex("""(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})""").replace(timing) { m ->
                val h = m.groupValues[1].padStart(2, '0')
                "%s:%s:%s.%s".format(
                    h, m.groupValues[2], m.groupValues[3],
                    m.groupValues[4].padEnd(3, '0')
                )
            }
            sb.append(fixed.replace(",", ".")).append('\n')
            for (t in lines.slice(i + 1 until lines.size)) sb.append(t).append('\n')
            sb.append('\n')
        }
        return sb.toString()
    }
}
