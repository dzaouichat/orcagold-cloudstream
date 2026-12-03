package com.orcagold.core.data

/**
 * ★ v1.1.5 — ترتيب وتصفية نتائج البحث حسب مطابقة الاسم (طلب المستخدم:
 * «عندما يكون المشاهد يريد فلما أو أنمي أو مسلسلاً ويكتبه كاملاً
 * اجلبه هو بالضبط ولا تجلب أشباهه»):
 *
 *  • كل نتيجة تُقيَّم بنسبة مطابقة اسم الاستعلام مع اسمها (100 = نفس
 *    الاسم حرفياً بعد التنظيف، 90 = أحدهما يحتوي الآخر، ثم نسبة كلمات
 *    الاستعلام الموجودة في الاسم — بلا حساسية حالة/رموز/أرقام هندية).
 *  • النتائج تُرتَّب تنازلياً: المطابق تماماً أولاً ثم الأقرب فالأقرب.
 *  • الأشباه البعيدة (نسبة أقل من 55%) تُحذف كلياً — الموقع الذي لا
 *    يملك العمل بالاسم الذي كتبه المشاهد يختفي بصمت بلا نتائج زائفة.
 *
 * ★ v22 — تطبيع عربي في المواءمة: همزات الألف (أ/إ/آ→ا) وة→ه وى→ي
 *   ؤ→و ئ→ي + حذف التشكيل والتطويل — «الرحيبة» = «الرحيبه» = «الرّحِيبة»
 *   الآن مطابقة تامة بعد أن كانت فاشلة. يخدم الترتيب وعتبة الحذف
 *   وتحديد الحلقة معاً (كلها تمر من هنا).
 */
object SearchRanking {

    private val STOPWORDS = setOf(
        "the", "a", "an", "of", "and", "or", "to", "in", "on",
        "في", "من", "عن", "على", "مع", "و"
    )

    /** ★ v22 — التشكيل والتطويل العربي: يُحذف قبل المواءمة (مواقع
     *  كثيرة تضع تشكيلاً في عناوينها فيفشل التطابق النصي) */
    private val AR_MARKS = Regex("""[\u064B-\u065F\u0670\u0640]""")

    // ★ v28 — إبادة التهنيج: هذان النمطان كانا يُترجمان من الصفر في
    // كل normForMatch — و normForMatch تُستدعى مرتين لكل نتيجة بحث
    // (575 نتيجة كاراتين = 1150 ترجمة زائدة لكل موقع كبير). الآن
    // مُترجمان مرة واحدة عند تحميل الصنف.
    private val SYMBOLS_RX = Regex("""[^\p{L}\p{Nd}\s]""")
    private val WS_RX = Regex("""\s+""")

    /** ★ v22 — تطبيع الحروف العربية إلى جذورها للمقارنة */
    private fun normalizeArabic(s: String): String = buildString {
        for (c in s) append(
            when (c) {
                'أ', 'إ', 'آ' -> 'ا'
                'ة' -> 'ه'
                'ى' -> 'ي'
                'ؤ' -> 'و'
                'ئ' -> 'ي'
                else -> c
            }
        )
    }

    /** تطبيع للمقارنة: أرقام لاتينية + ★ تطبيع عربي + lowercase + رموز إلى مسافات — ★ v28 بلا أي ترجمة Regex داخل الاستدعاء */
    private fun normForMatch(s: String): String = AR_MARKS.replace(
        normalizeArabic(TitleCleaner.normalizeDigits(s)), ""
    )
        .lowercase()
        .replace(SYMBOLS_RX, " ")
        .replace(WS_RX, " ")
        .trim()

    /** نسبة تطابق 0..100 بين اسم الاستعلام واسم مرشح */
    fun matchScore(queryTitle: String, candidate: String): Int {
        val q = normForMatch(TitleCleaner.cleanTitle(queryTitle).ifBlank { queryTitle })
        val c = normForMatch(TitleCleaner.cleanTitle(candidate).ifBlank { candidate })
        if (q.isEmpty() || c.isEmpty()) return 0
        if (c == q) return 100
        if (c.contains(q) || q.contains(c)) return 90
        val toks = q.split(" ").filter { it.length >= 2 && it.lowercase() !in STOPWORDS }
        if (toks.isEmpty()) return if (c.contains(q)) 80 else 0
        val hits = toks.count { c.contains(it) }
        return hits * 100 / toks.size
    }

    /** عتبة الاحتفاظ بالنتيجة — دونها تُعد شبيهاً بعيداً فتُحذف */
    private const val KEEP_THRESHOLD = 55

    /**
     * ★ الترتيب الصارم (البحث الشامل): ترتيب تطابقي + حذف الأشباه البعيدة
     * كلياً — الموقع الذي لا يملك الاسم المكتوب بالضبط يختفي بصمت.
     */
    fun rankCatalogStrict(queryTitle: String, results: List<CatalogItem>): List<CatalogItem> {
        if (results.isEmpty()) return results
        return results
            .map { it to matchScore(queryTitle, it.title) }
            .filter { it.second >= KEEP_THRESHOLD }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /**
     * ★ الترتيب اللين (بحث الموقع الواحد): ترتيب تطابقي فقط بلا حذف —
     * يراعي استعلامات النوع (أفلام أكشن…) التي لا تطابق أسماء أعمال.
     */
    fun <T> rank(queryTitle: String, results: List<T>, titleOf: (T) -> String): List<T> {
        if (results.isEmpty()) return results
        return results
            .map { it to matchScore(queryTitle, titleOf(it)) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /** نسخة بطاقات الكتالوغ من الترتيب اللين */
    fun rankCatalogSoft(queryTitle: String, results: List<CatalogItem>): List<CatalogItem> =
        rank(queryTitle, results) { it.title }
}
