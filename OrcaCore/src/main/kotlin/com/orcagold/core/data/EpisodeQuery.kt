package com.orcagold.core.data

/**
 * ★ v1.1.4 — استعلام البحث الموجّه لحلقة بعينها (طلب المستخدم حرفياً):
 *
 *  «اريد عندما اكتب اسم المسلسل هكذا the blacklist S02 E04
 *   يجلب الحلقة المعينة من كل المواقع»
 *
 * يفك الصيغ التالية من نص البحث الخام:
 *   S02E04 / S02 E04 / s2-e4 / 2x04 / 2 x 4
 *   season 2 episode 4 / ep 4 / E04
 *   الموسم 2 الحلقة 4 / موسم2 حلقة4
 *   الموسم الثاني الحلقة الرابعة (ترتيب عربي)
 *   الحلقة 4 وحدها (موسم افتراضي 1 عند الحاجة)
 *
 * والناتج: الاسم النظيف للعمل (بلا رموز المواسم والحلقات) + الموسم + الحلقة،
 * فيُبحث في المواقع بالاسم النظيف فقط (رموز S02E04 تُفسد بحث المواقع)
 * ثم تُحدَّد الحلقة داخل نتائج كل موقع.
 */
data class EpisodeQuery(
    /** اسم العمل النظيف — ما يُرسل فعلاً لمحركات بحث المواقع */
    val cleanTitle: String,
    /** الموسم المطلوب أو null إن لم يُذكر (يُعامل غالباً كموسم أول) */
    val season: Int?,
    /** رقم الحلقة المطلوبة أو null إن لم تُذكر */
    val episode: Int?,
    /** نص البحث الخام كما كتبه المستخدم */
    val raw: String
) {
    /** هل الطلب موجّه لحلقة بعينها؟ */
    val hasTarget: Boolean get() = episode != null

    /** تسمية موحدة للموسم/الحلقة: «S02 E04» */
    fun label(): String = buildString {
        if (season != null) append("S%02d".format(season))
        if (episode != null) {
            if (isNotEmpty()) append(" ")
            append("E%02d".format(episode))
        }
    }
}

object EpisodeQueryParser {

    /** الترتيب العربي (مذكر ومؤنث) — للأرقام داخل «الموسم الثاني الحلقة الرابعة» */
    private val ARABIC_ORDINALS = linkedMapOf(
        "الاول" to 1, "الأول" to 1, "الاولى" to 1, "الأولى" to 1,
        "الثاني" to 2, "الثانية" to 2,
        "الثالث" to 3, "الثالثة" to 3,
        "الرابع" to 4, "الرابعة" to 4,
        "الخامس" to 5, "الخامسة" to 5,
        "السادس" to 6, "السادسة" to 6,
        "السابع" to 7, "السابعة" to 7,
        "الثامن" to 8, "الثامنة" to 8,
        "التاسع" to 9, "التاسعة" to 9,
        "العاشر" to 10, "العاشرة" to 10
    )

    /** ★ v28 — إبادة التهنيج: أنماط «الموسم الثاني الحلقة الرابعة»
     *  مُترجمة مسبقاً مرة واحدة (كانت 15 ترجمة Regex جديدة في كل
     *  استدعاء parse — وparse يُستدعى مع كل بحث وكل استعلام حي) */
    private val ORDINAL_FULL_RXS: List<Pair<Int, Regex>> = ARABIC_ORDINALS.entries
        .map { (word, n) ->
            n to Regex(
                """(?:الموسم|موسم|الجزء|جزء)\s+$word\D{0,8}?(?:الحلقة|حلقة)\s*(ال\S{2,12})"""
            )
        }

    /** S02E04 / S02 E04 / S2-E4 (سماحة المسافة والشرطة) */
    private val SXX_EXX = Regex(
        """(?<![A-Za-z0-9])S\s?(\d{1,2})\s?[-–]?\s?(?:E|EP)\s?(\d{1,3})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )

    /** 2x04 / 2 x 4 — موسم × حلقة */
    private val NX_M = Regex("""(?<![A-Za-z0-9])(\d{1,2})\s?[x×]\s*(\d{1,3})(?![A-Za-z0-9])""")

    /** season 2 episode 4 / season 2 ep 4 */
    private val SEASON_EP_EN = Regex(
        """(?<![A-Za-z0-9])season\s*(\d{1,2})\s*[,.:\-–]?\s*(?:episode|ep)\s*(\d{1,3})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )

    /** الموسم 2 الحلقة 4 (بفواصل/شرطات بينهما) */
    private val SEASON_EP_AR = Regex(
        """(?:الموسم|موسم|الجزء|جزء)\s*[:.#-]?\s*(\d{1,2})\s*\D{0,8}?(?:الحلقة|حلقة)\s*[:.#-]?\s*(\d{1,3})"""
    )

    /** الحلقة الرابعة / الحلقة 4 — الرقم بالكلمات */
    private val EP_ORDINAL_AR = Regex("""(?:الحلقة|حلقة)\s*[:.#-]?\s*(ال\S{2,12})""")

    /** الحلقة 4 وحدها / ep 4 */
    private val EP_ONLY_AR = Regex("""(?:الحلقة|حلقة)\s*[:.#-]?\s*(\d{1,4})""")
    private val EP_ONLY_EN = Regex(
        """(?<![A-Za-z0-9])(?:EP|E)\s?(\d{1,4})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )

    /** الموسم 2 وحده (لتنظيف الاسم فقط) */
    private val SEASON_ONLY_AR = Regex("""(?:الموسم|موسم|الجزء|جزء)\s*[:.#-]?\s*(\d{1,2})""")
    private val SEASON_ONLY_EN = Regex(
        """(?<![A-Za-z0-9])(?:SEASON|S)\s?(\d{1,2})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )

    /**
     * يفك نص البحث الخام إلى استعلام موجّه. إن لم يوجد أي مؤشر حلقة
     * يُعاد الاسم النظيف مع episode=null (بحث عادي كما كان).
     */
    fun parse(raw: String): EpisodeQuery {
        var t = TitleCleaner.normalizeDigits(raw.trim())
        var season: Int? = null
        var episode: Int? = null
        // ★ v23 — هل اقتُلع أي مؤشر موسم/حلقة من الاستعلام؟ إن لم
        // يُقتلع شيء فالاستعلام يُرسل للمواقع «كما كتبه المستخدم حرفياً» —
        // نفس النص الذي يرسله تبويب الموقع نفسه (طلب: «يجلب ما يجلبه
        // كل موقع») — التنظيف فقط حين وُجدت رموز تفسد محركات المواقع
        var stripped = false

        /**
         * يقتلع المطابقة من النص ويخزن قيمتها — كل قيمة (موسم/حلقة)
         * مزوّدة برقم مجموعتها في النمط ومحوّلها الرقمي؛ null للمجموعة
         * يعني «غير موجودة في هذا النمط» (مثل الحلقة وحدها بلا موسم).
         * إن أعاد المحوّل null لنصٍّ غير رقمي فالمطابقة كلها تُهمل
         * (درع الأسماء الرقمية مثل SE7EN)
         */
        fun cut(
            m: MatchResult,
            s: Pair<Int, (String) -> Int?>?,
            e: Pair<Int, (String) -> Int?>?
        ) {
            val sv = s?.let { it.second(m.groupValues.getOrElse(it.first) { "" }) }
            val ev = e?.let { it.second(m.groupValues.getOrElse(it.first) { "" }) }
            if (s != null && sv == null) return
            if (e != null && ev == null) return
            if (sv != null) season = sv
            if (ev != null) episode = ev
            stripped = true
            t = (t.substring(0, m.range.first) + " " + t.substring(m.range.last + 1))
        }

        /** قيمة رقمية من مجموعة — null إن لم تكن رقماً صالحاً */
        fun toInt(s: String): Int? = s.toIntOrNull()?.coerceIn(1, 9999)

        // ① الصيغ الصريحة موسم+حلقة — بالترتيب من الأدق للأوسع
        SXX_EXX.find(t)?.let { cut(it, 1 to ::toInt, 2 to ::toInt) }
        if (episode == null) NX_M.find(t)?.let { cut(it, 1 to ::toInt, 2 to ::toInt) }
        if (episode == null) SEASON_EP_EN.find(t)?.let { cut(it, 1 to ::toInt, 2 to ::toInt) }
        if (episode == null) SEASON_EP_AR.find(t)?.let { cut(it, 1 to ::toInt, 2 to ::toInt) }
        // ② ترتيب عربي كامل: «الموسم الثاني الحلقة الرابعة»
        // ★ v28 — إبادة التهنيج: هذه الحلقة كانت تترجم 15 تعبيراً
        // جديداً في كل استدعاء parse (واحداً لكل كلمة ترتيبية) — الآن
        // كلها مُترجمة مسبقاً مرة واحدة عند تحميل الصنف
        if (episode == null) {
            for ((n, rx) in ORDINAL_FULL_RXS) {
                val m = rx.find(t) ?: continue
                val epWord = m.groupValues[1]
                val epNum = ARABIC_ORDINALS[epWord.trim()]
                if (epNum != null) {
                    season = n
                    episode = epNum
                    stripped = true
                    t = (t.substring(0, m.range.first) + " " + t.substring(m.range.last + 1))
                    break
                }
            }
        }
        // ③ حلقة فقط (الموسم يبقى null → يُعامل كموسم أول عند الحاجة)
        if (episode == null) EP_ONLY_AR.find(t)?.let { cut(it, null, 1 to ::toInt) }
        if (episode == null) EP_ONLY_EN.find(t)?.let { cut(it, null, 1 to ::toInt) }
        if (episode == null) {
            val m = EP_ORDINAL_AR.find(t)
            val epWord = m?.groupValues?.get(1)?.trim()
            if (m != null && epWord != null && ARABIC_ORDINALS.containsKey(epWord)) {
                episode = ARABIC_ORDINALS[epWord]
                stripped = true
                t = (t.substring(0, m.range.first) + " " + t.substring(m.range.last + 1))
            }
        }
        // ④ موسم وحده (تنظيف الاسم فقط — لا يستهدف حلقة)
        SEASON_ONLY_AR.find(t)?.let { cut(it, 1 to ::toInt, null) }
        if (season == null && episode == null) {
            SEASON_ONLY_EN.find(t)?.let {
                // S02 وحدها تُقتلع أيضاً: البحث بالاسم النظيف أوسع دائماً
                cut(it, 1 to ::toInt, null)
            }
        }

        // الاسم النظيف — وإن فرغ بعد الاقتلاع نعود للخام
        // ★ v23 — بلا أي مؤشر مقتلع: الاستعلام الخام نفسه هو الاسم
        //   النظيف — تطابق حرفي مع ما يرسله تبويب الموقع للمحرك نفسه
        val clean = if (!stripped) {
            raw.trim()
        } else {
            TitleCleaner.cleanTitle(t).ifBlank {
                TitleCleaner.cleanTitle(raw).ifBlank { raw.trim() }
            }
        }
        return EpisodeQuery(
            cleanTitle = clean,
            season = season,
            episode = episode,
            raw = raw.trim()
        )
    }
}
