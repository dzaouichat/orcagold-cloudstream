package com.orcagold.core.data

/**
 * ★ v1.1.1 — منظّف أسماء الأعمال (طلب المستخدم حرفياً):
 *
 *  «اريد تصفية الاسم يكتب فقط اسم المسلسل باللغة الانجليزية او العربية
 *   حسب المتوفر مثلا the blacklist S01 E02 وهكذا»
 *  «نفس الشيء عندما يفتح الفلم او المسلسل او الانمي في المشغل اريد ان
 *   يظهر الاسم فقط لا اريد الكلمات مثل فلم او مسلسل او انمي او حلقة»
 *
 *  - cleanTitle: يقشعر الاسم من كلمات النوع (فيلم/مسلسل/أنمي/حلقة/مترجم…)
 *    ومن سياقات المواسم والحلقات ومن الفراغات والفواصل — وعند وجود
 *    اسمين عربي وإنجليزي معاً يقدّم الإنجليزي (الاسم الأصلي الأوضح)،
 *    وإلا يبقي العربي النظيف.
 *  - playerTitle: عنوان المشغل — الاسم فقط للأفلام، و«Name S01 E02»
 *    للحلقات.
 */
object TitleCleaner {

    /** تحويل الأرقام العربية-الهندية ٠-٩ */
    fun normalizeDigits(s: String): String = buildString {
        for (c in s) append(
            when (c) {
                '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                else -> c
            }
        )
    }

    /** الأعداد الترتيبية العربية للمواسم */
    private val ARABIC_ORDINALS = mapOf(
        "الاول" to 1, "الأول" to 1, "ال الأولى" to 1,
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

    /** كلمات النوع والجودة الشائعة في عناوين مواقع البث — تُقتلع كلها */
    private val NOISE_WORDS = listOf(
        "فيلم", "فلم", "مسلسل", "برنامج", "انمي", "أنمي", "كرتون",
        "مترجم", "مدبلج", "كامل", "كاملة", "اونلاين", "أونلاين",
        "مشاهدة", "تحميل", "مباشر", "برابط", "مباشرة", "جديدة", "حصري",
        "نسخة", "اصلي", "أصلي", "رسمي", "مميز", "العربية"
    )

    /** ★ v1.1.2 — كلمات الجودة ورموز النسخ (طلب المستخدم: الاسم فقط بلا
     *  أي زيادة — قياس شاشة المشغل كانت تعرض «Animals webdl 1080p»):
     *  تُقتلع ككلمات كاملة فقط — لا تمس أرقاماً مجردة (سنوات مثل 1917
     *  أو أسماء مثل Zone 3 تبقى) بل فقط رمز الجودة بصيغته المعهودة. */
    private val QUALITY_PATTERNS = listOf(
        Regex("""(?<![A-Za-z0-9])(?:web[-_. ]?dl|web[-_. ]?rip|hdrip|brrip|bdrip|bluray|blu[-_. ]?ray|hdtv|hdcam|camrip|hdts|telesync|dvdrip|dvdscr)(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE),
        Regex("""(?<![A-Za-z0-9])(?:uhd|4k|hdr|hevc|x264|x265|avc|aac|dts)(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE),
        Regex("""(?<![\d])\d{3,4}p(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE),
        Regex("""(?<![\p{L}\d])(?:hd|sd|fhd)(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    )

    /** نمط «الموسم N / season N / S01» — حرفا s/e لا يلتقطان إلا أرقاماً وبحدود كلمة (حماية أسماء مثل Zone 3) */
    private val SEASON_WORD = Regex("""(?<![A-Za-z0-9])(?:الموسم|موسم|الجزء|جزء|season|s)\s*[:.#-]?\s*(\d{1,2})""", RegexOption.IGNORE_CASE)
    private val SEASON_WORD_AR = Regex("""(?:الموسم|موسم|الجزء|جزء)\s+(الاول|الأول|الثاني|الثانية|الثالث|الثالثة|الرابع|الرابعة|الخامس|الخامسة|السادس|السادسة|السابع|السابعة|الثامن|الثامنة|التاسع|التاسعة|العاشر|العاشرة)""")
    private val EPISODE_WORD = Regex("""(?<![A-Za-z0-9])(?:الحلقة|حلقة|ep|episode|e)\s*[:.#-]?\s*(\d{1,4})""", RegexOption.IGNORE_CASE)
    private val SxxExx = Regex("""\bS\s?(\d{1,2})\s?(?:E|EP|×|x)\s?(\d{1,3})""", RegexOption.IGNORE_CASE)

    // =================================================================
    // ★★★ v28 — إبادة التهنيج (طلب: «مازال هنالك مشكلة تهنيج اريد
    // تحسينه اكثر»): كان هذا الملف يترجم عشرات تعابير Regex جديدة
    // في كل استدعاء — cleanTitle وحده كان يترجم ~30 تعبيراً (26 كلمة
    // ضجيج + سياقات الموسم/الحلقة + رموز الجودة + تنظيف الفواصل)،
    // و SearchRanking يستدعيها مرتين لكل نتيجة بحث — فكل بحث شامل
    // على موقع كبير (كاراتين 575 نتيجة) كان يعني ~37,000 Pattern
    // .compile على الخيط الرئيسي = ثوانٍ تجميد كاملة. الآن كل نمط
    // يُترجم مرة واحدة عند تحميل الصنف ويُعاد استخدامه بلا أي تكلفة
    // ترجمة — الاستدعاء نفسه صار تمرير نص فقط.
    // =================================================================
    /** ذيل «الموسم/الحلقة N» المقتلع من الاسم — ★ v28 مُترجم مسبقاً */
    private val AR_TAIL_RX = Regex("""(?:الحلقة|حلقة|الموسم|موسم|الجزء|جزء)\s*\d{0,4}""")

    /** كلمات الضجيج — ★ v28: أنماطها مُترجمة مسبقاً (كانت 26 ترجمة لكل استدعاء!) */
    private val NOISE_WORD_RXS: List<Regex> = NOISE_WORDS.map { w ->
        Regex("""(?<![\p{L}])${Regex.escape(w)}(?![\p{L}])""")
    }

    /** اسم لاتيني كامل — ★ v28 مُترجم مسبقاً */
    private val LATIN_NAME_RX = Regex("""[A-Za-z][A-Za-z0-9'’!?:.,&+\- ]{1,}[A-Za-z0-9.!?]""")

    /** تنظيف الفواصل/الفراغات — ★ v28 مُترجمة مسبقاً (4 أنماط لكل استدعاء سابقاً) */
    private val WS_MULTI_RX = Regex("""\s{2,}""")
    private val SEP_RX = Regex("""\s*([|–—•×])\s*""")
    private val TRAIL_DASH_RX = Regex("""\s*-\s*$""")
    private val LEAD_DASH_RX = Regex("""^\s*-\s*""")

    /** موسم ملحق برقم مباشرة (موسم2) — ★ v28 مُترجم مسبقاً */
    private val SEASON_ATTACHED_RX = Regex("""(?:موسم|جزء)\s?(\d{1,2})""")

    /** أنماط الموسم من الرابط — ★ v28 مُترجمة مسبقاً (5 ترجمات لكل استدعاء سابقاً) */
    private val URL_SEASON_WORD_RX = Regex("""season[-_]?(\d{1,2})""", RegexOption.IGNORE_CASE)
    private val URL_SEASON_SXX_RX = Regex("""[-_/]s(\d{1,2})[-_/]""", RegexOption.IGNORE_CASE)
    private val URL_SEASON_SEPS_RX = Regex("""[-_/]s(\d{1,2})-eps\d{1,4}""", RegexOption.IGNORE_CASE)
    private val URL_SEASON_NXM_RX = Regex("""[-_/](\d{1,2})x\d{1,4}(?:/|\?|#|$)""", RegexOption.IGNORE_CASE)

    /** حلقة ملحقة برقم مباشرة — ★ v28 مُترجمة مسبقاً */
    private val EP_ATTACHED_RX = Regex("""حلقة\s?(\d{1,3})""")

    /** أنماط الحلقة من الرابط — ★ v28 مُترجمة مسبقاً (6 ترجمات لكل استدعاء سابقاً) */
    private val URL_EP_AR_RX = Regex("""(?:الحلقة|حلقة)[-__](\d{1,3})""")
    private val URL_EP_EN_RX = Regex("""[-_/]e[p]?[-_]?(\d{1,3})(?:[-_/]|$)""", RegexOption.IGNORE_CASE)
    private val URL_EP_Q_RX = Regex("""[?&]ep=(\d{1,3})""")
    private val URL_EP_H_RX = Regex("""#ep=(\d{1,3})""")
    private val URL_EP_SEPS_RX = Regex("""[-_/]s\d{1,2}-eps(\d{1,4})""", RegexOption.IGNORE_CASE)
    private val URL_EP_NXM_RX = Regex("""[-_/]\d{1,2}x(\d{1,4})(?:/|\?|#|$)""", RegexOption.IGNORE_CASE)

    /** الموسم من العنوان أو الرابط — 1..99 أو null */
    fun seasonOf(title: String, url: String? = null): Int? {
        val t = normalizeDigits(title)
        // S01E02 صريح
        SxxExx.find(t)?.let { return it.groupValues[1].toIntOrNull() }
        // الموسم + رقم
        SEASON_WORD.find(t)?.let { m ->
            return m.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
        }
        // الموسم + ترتيب عربي (الأول/الثاني…)
        SEASON_WORD_AR.find(t)?.let { m ->
            ARABIC_ORDINALS[m.groupValues[1].trim()]?.let { return it }
        }
        // «موسم» ملحقة برقم مباشرة (موسم2) — ★ v28 نمط مُترجم مسبقاً
        SEASON_ATTACHED_RX.find(t)?.let {
            return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
        }
        // من الرابط: /season-N/ أو -season-N أو /staffel-N أو -sN-
        url?.let { u ->
            val un = normalizeDigits(u)
            URL_SEASON_WORD_RX.find(un)?.let {
                return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
            }
            URL_SEASON_SXX_RX.find(un)?.let {
                return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
            }
            // ★ v1.3.0 — أنماط مواقع «بطاقة عمل برابط أحدث حلقة»:
            //   فايف تي في …-4x1 (موسم×حلقة) وماي سيد …-s1-eps1
            URL_SEASON_SEPS_RX.find(un)?.let {
                return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
            }
            URL_SEASON_NXM_RX.find(un)?.let {
                return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99)
            }
        }
        return null
    }

    /**
     * ★ v49 — آخر مؤشر موسم في النص (أو null): عنوان الحلقة الذي
     * يبنيه التطبيق يحمل اللاحقة «— الموسم S — الحلقة E» في آخره،
     * وقد يحمل اسم البطاقة الأصلي مؤشر موسم آخر قبله («مسلسل X —
     * الموسم 11 — الموسم 3 — الحلقة 5») — فالمؤشر الأخير هو المطلوب
     * فعلاً (تدقيق هوية الحلقة في المشغل كان يقرأ الأول فيقبل حلقة
     * من موسم آخر أو يرفض الصحيحة — قياس هوت سيما).
     */
    fun lastSeasonOf(title: String): Int? {
        val t = normalizeDigits(title)
        SxxExx.findAll(t).lastOrNull()
            ?.let { return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99) }
        SEASON_WORD.findAll(t).lastOrNull()
            ?.let { return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99) }
        SEASON_ATTACHED_RX.findAll(t).lastOrNull()
            ?.let { return it.groupValues[1].toIntOrNull()?.coerceIn(1, 99) }
        return null
    }

    /** ★ v49 — آخر مؤشر حلقة في النص (أو null) — نفس مبدأ lastSeasonOf */
    fun lastEpisodeOf(title: String): Int? {
        val t = normalizeDigits(title)
        SxxExx.findAll(t).lastOrNull()?.let { return it.groupValues[2].toIntOrNull() }
        (EPISODE_WORD.findAll(t).lastOrNull() ?: EP_ATTACHED_RX.findAll(t).lastOrNull())
            ?.let { return it.groupValues[1].toIntOrNull()?.coerceIn(1, 9999) }
        return null
    }

    /** رقم الحلقة من العنوان أو الرابط — 1..9999 أو null */
    fun episodeOf(title: String, url: String? = null): Int? {
        val t = normalizeDigits(title)
        SxxExx.find(t)?.let { return it.groupValues[2].toIntOrNull() }
        EPISODE_WORD.find(t)?.let { return it.groupValues[1].toIntOrNull()?.coerceIn(1, 9999) }
        // «حلقة» ملحقة برقم مباشرة — ★ v28 نمط مُترجم مسبقاً
        EP_ATTACHED_RX.find(t)?.let { return it.groupValues[1].toIntOrNull() }
        url?.let { u ->
            val un = normalizeDigits(u)
            // /الحلقة-N أو الحلقة_N (قد تظهر مرمزة %D8%A7%D9%84%D8%AD%D9%84%D9%82%D8%A9-N)
            URL_EP_AR_RX.find(un)?.let { return it.groupValues[1].toIntOrNull() }
            URL_EP_EN_RX.find(un)?.let { return it.groupValues[1].toIntOrNull() }
            URL_EP_Q_RX.find(un)?.let { return it.groupValues[1].toIntOrNull() }
            URL_EP_H_RX.find(un)?.let { return it.groupValues[1].toIntOrNull() }
            // ★ v1.3.0 — أنماط «بطاقة عمل برابط أحدث حلقة»:
            //   فايف تي في …-4x1 (موسم×حلقة) وماي سيد …-s1-eps1
            URL_EP_SEPS_RX.find(un)?.let { return it.groupValues[1].toIntOrNull() }
            URL_EP_NXM_RX.find(un)?.let { return it.groupValues[1].toIntOrNull() }
        }
        return null
    }

    /**
     * الاسم النظيف: بلا كلمات نوع ولا مواسم/حلقات ولا ضجيج فواصل —
     * يقدّم الاسم اللاتيني عند وجوده، وإلا العربي المنقّى.
     */
    fun cleanTitle(raw: String): String {
        var t = normalizeDigits(raw)
        // (1) اقتلاع سياقات الموسم/الحلقة/SxxExx كاملة — ★ v28 كلها
        //     أنماط مُترجمة مسبقاً (كانت تُترجم من الصفر في كل استدعاء)
        t = SxxExx.replace(t, " ")
        t = SEASON_WORD_AR.replace(t, " ")
        t = SEASON_WORD.replace(t, " ")
        t = EPISODE_WORD.replace(t, " ")
        t = AR_TAIL_RX.replace(t, " ")
        // (2) كلمات النوع والجودة — ★ v28 أنماط جاهزة بدل 26 ترجمة لكل استدعاء
        for (rx in NOISE_WORD_RXS) t = rx.replace(t, " ")
        // ★ v1.1.2 — رموز الجودة والنسخ (webdl/1080p/hevc…)
        QUALITY_PATTERNS.forEach { rx -> t = rx.replace(t, " ") }
        // (3) اختيار الاسم: اللاتيني إن وُجد وإلا العربي
        val latin = LATIN_NAME_RX.findAll(t)
            .map { it.value.trim() }
            .maxByOrNull { it.length }
        val chosen = if (latin != null && latin.length >= 2) {
            latin
        } else {
            // عربي: أسقط أي بقايا لاتينية قصيرة (حروف وحدة) ونظّف
            t
        }
        // (4) تنظيف الفواصل الحافّة والمتكررة — ★ v28 مُترجمة مسبقاً
        return chosen
            .replace(WS_MULTI_RX, " ")
            .replace(SEP_RX, " ")
            .replace(TRAIL_DASH_RX, "")
            .replace(LEAD_DASH_RX, "")
            .trim(' ', '-', '|', '،', ',', ':', '·', '\u060C')
            .trim()
    }

    /**
     * عنوان المشغل: الاسم فقط للفيلم، و«Name S01 E02» للحلقة —
     * والموسم غير المعروف يفترض 1.
     */
    fun playerTitle(title: String, type: ItemType, url: String? = null): String {
        val name = cleanTitle(title).ifBlank { title.trim() }
        if (type == ItemType.MOVIE) return name
        val ep = episodeOf(title, url)
        val knownSeason = seasonOf(title, url)
        val season = knownSeason ?: 1
        return when {
            ep != null && knownSeason != null -> "%s S%02d E%02d".format(name, season, ep)
            ep != null -> "%s E%02d".format(name, ep)
            knownSeason != null -> "%s S%02d".format(name, season)
            else -> name
        }
    }

    /** تسمية بطاقة الحلقة: «S01 E05» أنيقة دائماً */
    fun episodeLabel(workTitle: String, epNum: Int, url: String? = null): String {
        val season = seasonOf(workTitle, url) ?: 1
        return "S%02d E%02d".format(season, epNum)
    }
}
