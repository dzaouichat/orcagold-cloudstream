package com.orcagold.core.data.sites.laroza

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * ★ السيرفر 14 — فيديو لاروزا (laaroza.bond) — قياس حي 2026-10-09:
 *
 * البنية المُقاسة (قالب PHP Melody — وسوم pm-*):
 *  - البطاقات: ul#pm-grid li > div.thumbnail > a[href*=video.php?vid={id}]
 *    العنوان من a@title (متطابق مع img@alt)، والمدة span.pm-label-duration.
 *  - البوستر: img@data-echo و img@data-original-thumbnail يحملان
 *    الصورة الحقيقية (uploads/thumbs/{vid}-1.jpg) — أما src فهو
 *    placeholder ثابت (laroza-placeholder-ui-*.webp) يُتجاهل.
 *  - الأقسام: category.php?cat={slug} + &page=N (ترقيم عميق —
 *    قياس صفحة 64+) وnewvideos1.php?&page=N لأحدث الإضافات
 *    (96 بطاقة بالصفحة).
 *  - البحث: search.php?keywords={q} — ★ قياس v1.0.3: مُرقّم فعلاً
 *    (&page=N — قياس 5 صفحات لمسلسل 87+ حلقة) والنتائج تخلط
 *    المسلسلات المشابهة (كل بطاقة تظهر مرتين — تُزال بالتكرار).
 *  - ★ v1.0.3 — المواسم (قياس): الموقع لا يملك صفحات مسلسلات مجمّعة،
 *    بل بطاقات حلقات مسطحة تحمل الموسم في العنوان:
 *      «مسلسل بيوت من ورق 2  الحلقة 13 …»   (رقم الموسم قبل «الحلقة»،
 *                                             الموسم الأول بلا رقم)
 *      «مسلسل Scrubs الموسم الثاني الحلقة 4 … مترجمة»  (كلمة مرتبة
 *                                             للأجنبية: الأول…العاشر)
 *    التجميع الجديد: تبويبات المسلسلات والبحث يعرضان بطاقة واحدة لكل
 *    مسلسل؛ صفحته تعرض صف مواسم (الموسم 1..N) والضغط على أي موسم
 *    يجلب حلقاته عبر بحث الموقع المُرقّم ثم فلترتها بالموسم.
 *  - صفحة video.php تحمل زر التشغيل a.xtgo → play.php?vid={id}
 *    (صفحة المشغل الفعلية) وفيها iframe المضيف:
 *      mp5.okhd.site/embed-{token}.html  (قياس)
 *    وهي صفحة Dean Edwards packer بجوسبولير جاهز — يغطيها
 *    الموزّع الموحد (SourceKind.PACKER) تلقائياً.
 *  - القصة: meta og:description، والبوستر: og:image.
 *  - الحماية: لا شيء تقريباً — بلا توكنات ولا بوابات (قياس
 *    الطلبات المجردة 200 مباشرة).
 */
object LarozaSite : SiteModule {

    override val id = "laroza"
    override val title = "18 · لاروزا"
    override val tagline = "أفلام ومسلسلات مترجمة بجودة عالية"
    override val accentColor = 0xFF2979FF

    override val browseTabs = listOf(
        BrowseTab("latest", "أحدث الإضافات"),
        BrowseTab("foreign_movies", "أفلام أجنبية"),
        BrowseTab("arabic_movies", "أفلام عربية"),
        BrowseTab("indian_movies", "أفلام هندية"),
        BrowseTab("arabic_series", "مسلسلات عربية"),
        BrowseTab("turkish_series", "مسلسلات تركية"),
        BrowseTab("foreign_series", "مسلسلات أجنبية"),
        BrowseTab("ramadan", "مسلسلات رمضان"),
    )

    /** مسارات الأقسام (tabId → مسار نسبي) */
    private val tabPaths = mapOf(
        "latest" to "newvideos1.php",                           // ?&page=N
        "foreign_movies" to "category.php?cat=all_movies_13",   // &page=N
        "arabic_movies" to "category.php?cat=arabic-movies35",
        "indian_movies" to "category.php?cat=indian-movies9",
        "arabic_series" to "category.php?cat=arabic-series46",
        "turkish_series" to "category.php?cat=turkish-3isk-seriess48",
        "foreign_series" to "category.php?cat=english-series10",
        "ramadan" to "category.php?cat=ramadan-2026",
    )

    /** ★ v1.0.3 — تبويبات المسلسلات تُجمّع في بطاقات مسلسلات (المواسم داخلها) */
    private val groupedTabs = setOf("arabic_series", "turkish_series", "foreign_series", "ramadan")

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    // ★ v64 — هاجر الموقع: laaroza.bond → larooza.motorcycles (قياس 2026-10-31)
    // ★★★ V1.0.2 — صيانة (قياس حي 2026-11-11): هاجر الموقع مرة أخرى —
    //   larooza.motorcycles يوجّه 301 دائماً إلى laroza1.quest والقاعدة
    //   الجديدة مثبتة في rules.json؛ القالب نفسه حرفياً (video.php?vid= +
    //   data-echo — قياس مباشر: 80 رابطاً وبوسترات في بحث breaking)
    private fun base() = "https://" + (rules.domain.ifBlank { "laroza1.quest" })
    private fun home() = base() + "/"

    // ═══════════════════════════════════════════════════════════
    // ★ v1.0.3 — تحليل العنوان: مسلسل / موسم / حلقة
    // ═══════════════════════════════════════════════════════════

    /** عنوان محلول: اسم المسلسل النظيف + الموسم + رقم الحلقة إن وجد */
    private data class ParsedTitle(
        val baseName: String,
        val season: Int,
        val episode: Int?,
        val isSeries: Boolean
    )

    /** كلمات الأرقام المرتبة المقيسة في عناوين المواسم والحلقات */
    private val ORDINAL_WORDS = mapOf(
        "الأول" to 1, "الاول" to 1, "الأولى" to 1, "الاولي" to 1, "الأولي" to 1,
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

    /** «الموسم الثاني» / «الموسم 2» — قياس الأجنبية */
    private val seasonWord = Regex("""الموسم\s*:?\s*(\d{1,2}|[\u0621-\u064A]{3,14})?""")

    /** «الحلقة 13» / «الحلقة الثالثة والاخيرة» — رقم أو كلمة مرتبة */
    private val episodeWord = Regex("""(?:الحلقة|حلقة)\s*[:#\-]?\s*(\d{1,4}|[\u0660-\u0669]{1,4}|[\u0621-\u064A]{3,14})?""")

    /**
     * يحلل عنوان بطاقة لاروزا إلى (اسم المسلسل، الموسم، الحلقة).
     * المقيس:
     *   «مسلسل بيوت من ورق 2  الحلقة 13 الثالثة عشر»  → («بيوت من ورق»، 2، 13)
     *   «مسلسل Scrubs الموسم الثاني الحلقة 4 الرابعة مترجمة» → («Scrubs»، 2، 4)
     *   «مسلسل خمسين خمسين الحلقة 10 العاشرة» → («خمسين خمسين»، 1، 10)
     */
    private fun parseTitleInfo(raw: String): ParsedTitle {
        val t = raw.trim()
        val isSeries = t.contains("مسلسل") || episodeWord.containsMatchIn(t) || seasonWord.containsMatchIn(t)
        val sw = seasonWord.find(t)
        val ew = episodeWord.find(t)

        var season = 1
        var cut = t.length
        sw?.let { m ->
            if (m.range.first < cut) cut = m.range.first
            val tok = m.groupValues.getOrNull(1)?.trim().orEmpty()
            season = tok.toIntOrNull()?.coerceIn(1, 30)
                ?: ORDINAL_WORDS[tok]
                ?: 1
        }
        ew?.let { m -> if (m.range.first < cut) cut = m.range.first }

        var base = t.substring(0, cut)
        if (sw == null) {
            // رقم موسم رقمي ملصق بنهاية الاسم مباشرة قبل «الحلقة» (قياس
            // «بيوت من ورق 2») — يُشترط رقم مستقل (بلا شرطة) حتى لا يُقطع
            // اسماً مثل Hawaii Five-0
            Regex("""\s(\d{1,2})\s*[،,\-:]?\s*$""").find(base)?.let { m ->
                val n = m.groupValues[1].toIntOrNull() ?: 1
                if (n in 1..30) {
                    season = n
                    base = base.removeRange(m.range)
                }
            }
        }
        base = base.trim()
            .replace(Regex("""^\s*مسلسل\s*"""), "")
            .trim(' ', ':', '-', '–', '|', '،', ',', '.')
            .replace(Regex("""\s+"""), " ")

        val episode = ew?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?.let { tok -> tok.toIntOrNull() ?: tok.westToInt() ?: ORDINAL_WORDS[tok.trim()] }

        return ParsedTitle(
            baseName = base.ifBlank { t },
            season = season.coerceIn(1, 30),
            episode = episode,
            isSeries = isSeries
        )
    }

    /** تحويل الأرقام العربية-الهندية (٠-٩) إلى غربية ثم parse */
    private fun String.westToInt(): Int? {
        val sb = StringBuilder()
        for (c in this) {
            when (c) {
                in '٠'..'٩' -> sb.append('0' + (c - '٠'))
                in '0'..'9' -> sb.append(c)
            }
        }
        return if (sb.isEmpty()) null else sb.toString().toIntOrNull()
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث (مع تجميع المسلسلات)
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            // latest يستعمل «?&page=» والأقسام «&page=» — كلاهما مقيس
            val url = when {
                page <= 1 -> base() + "/" + path
                path.startsWith("newvideos") -> base() + "/" + path + "?&page=$page"
                else -> base() + "/" + path + "&page=$page"
            }
            val r = Http.fetchWithRetry(url, home())
            val cards = parseCards(r.body, url)
            if (tabId in groupedTabs) groupSeries(cards) else cards
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            // ★ v1.0.3 — قياس: بحث الموقع مُرقّم فعلاً — نعرض الصفحة
            // المطلوبة مجمّعة (المسلسل الواحد بطاقة واحدة بمواسمه)
            val path = (rules.searchPath ?: "/search.php?keywords={q}")
                .replace("{q}", URLEncoder.encode(query.trim(), "UTF-8"))
            val url = if (page > 1) base() + path + "&page=$page" else base() + path
            val r = Http.fetchWithRetry(url, home())
            var cards = parseCards(r.body, url)

            // ★★★ v13 — جولة إنقاذ (قياس حي 2026-10-16): محرك بحث الموقع
            //   يُخرج نتائج «مشابهة» ويُغفل الأصل نفسه لبعض الاستعلامات!
            //   قياس «Crystal Lake»: يعيد أفلام Lake الضبابية بلا مسلسل
            //   Crystal Lake الموجود فعلاً بالموقع، بينما عكس أول كلمتين
            //   («Lake Crystal») يعيده أولاً! (وتحقق: الانعكاس آمن — لا
            //   يغيّر شيئاً في الاستعلامات السليمة). فإن لم يحتوِ أي عنوان
            //   على كل كلمات الاستعلام نعيد المحاولة بالترتيب المعكوس
            //   ونضع نتائجه (الأدق) قبل نتائج الجولة الأولى.
            if (page <= 1) {
                val words = query.trim().split(Regex("\\s+"))
                    .filter { it.length > 1 }
                val strongMatch = cards.any { c ->
                    words.all { w -> c.title.contains(w, ignoreCase = true) }
                }
                if (!strongMatch && words.size >= 2) {
                    val swapped = words.toMutableList().also {
                        val t = it[0]; it[0] = it[1]; it[1] = t
                    }.joinToString(" ")
                    runCatching {
                        val path2 = (rules.searchPath ?: "/search.php?keywords={q}")
                            .replace("{q}", URLEncoder.encode(swapped, "UTF-8"))
                        val r2 = Http.fetchWithRetry(base() + path2, home())
                        val cards2 = parseCards(r2.body, url)
                        if (cards2.isNotEmpty()) {
                            val seen = cards.map { it.url }.toSet()
                            cards = cards2.filter { it.url !in seen } + cards
                        }
                    }
                }
            }
            groupSeries(cards)
        }

    /**
     * ★ v1.0.3 — تجميع بطاقات الحلقات المسطحة في بطاقة مسلسل واحدة
     * لكل اسم (بترتيب أول ظهور) — الأفلام تمر كما هي. عدد المواسم في
     * هذه الصفحة يُذكر في الملاحظة، والعدد الكامل في صفحة المسلسل.
     */
    private fun groupSeries(cards: List<CatalogItem>): List<CatalogItem> {
        val groups = LinkedHashMap<String, MutableList<CatalogItem>>()
        for (c in cards) {
            val pt = parseTitleInfo(c.title)
            if (pt.isSeries) groups.getOrPut(pt.baseName) { mutableListOf() }.add(c)
        }
        if (groups.isEmpty()) return cards
        val out = mutableListOf<CatalogItem>()
        val done = mutableSetOf<String>()
        for (c in cards) {
            val pt = parseTitleInfo(c.title)
            if (!pt.isSeries) {
                out.add(c)
                continue
            }
            if (pt.baseName in done) continue
            done.add(pt.baseName)
            val eps = groups[pt.baseName].orEmpty()
            val seasons = eps.map { parseTitleInfo(it.title).season }.distinct().sorted()
            out.add(
                CatalogItem(
                    siteId = id,
                    title = pt.baseName,
                    url = seriesUrl(pt.baseName),
                    posterUrl = eps.mapNotNull { it.posterUrl }.firstOrNull() ?: c.posterUrl,
                    type = ItemType.SERIES,
                    note = when {
                        seasons.size > 1 -> "${seasons.size} مواسم"
                        seasons.firstOrNull()?.let { it > 1 } == true -> "الموسم ${seasons.first()}"
                        else -> "مسلسل"
                    }
                )
            )
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // صفحة التفاصيل — توجيه: مسلسل/موسم/فيديو
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val seasonNo = Regex("laroza_season=(\\d+)").find(item.url)
                ?.groupValues?.get(1)?.toIntOrNull()
            when {
                item.url.contains("laroza_series=") || seasonNo != null ->
                    seriesDetail(item, seasonNo)
                else -> videoDetail(item)
            }
        }

    /** الروابط الاصطناعية: بحث الموقع يتجاهل المعاملات الإضافية (قياس) */
    private fun seriesUrl(baseName: String): String =
        base() + "/search.php?keywords=" + URLEncoder.encode(baseName.trim(), "UTF-8") +
            "&laroza_series=1"

    private fun seasonUrl(baseName: String, season: Int): String =
        seriesUrl(baseName) + "&laroza_season=$season"

    private fun seriesNameFromUrl(url: String): String {
        val kw = Regex("[?&]keywords=([^&]*)").find(url)?.groupValues?.get(1) ?: ""
        return runCatching { URLDecoder.decode(kw, "UTF-8") }.getOrDefault(kw).trim()
    }

    /**
     * صفحة مسلسل (أو موسم محدد): تجمع كل حلقات المسلسل من بحث الموقع
     * المُرقّم (بكاش 5 دقائق) ثم:
     *  - عدة مواسم → صف مواسم «الموسم 1..N» والضغط على موسم يجلب حلقاته
     *  - موسم واحد → الحلقات مباشرة
     */
    private suspend fun seriesDetail(item: CatalogItem, seasonNo: Int?): DetailInfo =
        withContext(Dispatchers.IO) {
            val baseName = seriesNameFromUrl(item.url).ifBlank {
                parseTitleInfo(item.title).baseName
            }
            val eps = collectSeriesEpisodes(baseName)
            if (eps.isEmpty()) return@withContext DetailInfo(
                item = item, posterUrl = item.posterUrl,
                sourcesNote = "لم تُجلب حلقات هذا المسلسل من الموقع — جرّب البحث باسمه أو سيرفراً آخر"
            )

            // قصة وبوستر من صفحة أول حلقة (og — قياس)
            var plot: String? = null
            var poster: String? = item.posterUrl
            runCatching {
                val r = Http.fetchWithRetry(eps.first().url, home())
                val doc = Jsoup.parse(r.body, eps.first().url)
                plot = doc.selectFirst("meta[property=og:description]")
                    ?.attr("content")?.takeIf { it.isNotBlank() }
                doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.takeIf { it.isNotBlank() }?.let { poster = it }
            }

            val bySeason = eps.groupBy { parseTitleInfo(it.title).season }

            // ★ موسم محدد: حلقاته فقط (طلب المستخدم حرفياً)
            if (seasonNo != null) {
                val list = (bySeason[seasonNo] ?: emptyList())
                    .mapIndexed { idx, c ->
                        val num = parseTitleInfo(c.title).episode ?: (idx + 1)
                        EpisodeRef(num, "الحلقة $num", c.url)
                    }
                    .distinctBy { it.url }
                    .sortedBy { it.number }
                return@withContext DetailInfo(
                    item = item.copy(title = "$baseName — الموسم $seasonNo"),
                    plot = plot,
                    posterUrl = poster,
                    episodes = list,
                    isSeries = true,
                    sourcesNote = if (list.isEmpty())
                        "لا حلقات متوفرة لهذا الموسم حالياً في موقع المصدر" else null
                )
            }

            // موسم واحد فقط (أو تسميات بلا مواسم): الحلقات مباشرة —
            // وإن كان موسماً غير الأول يُذكر في العنوان (قياس Scrubs S2)
            if (bySeason.size <= 1) {
                val onlySeason = bySeason.keys.firstOrNull() ?: 1
                val list = eps.mapIndexed { idx, c ->
                    val num = parseTitleInfo(c.title).episode ?: (idx + 1)
                    EpisodeRef(num, "الحلقة $num", c.url)
                }
                    .distinctBy { it.url }
                    .sortedBy { it.number }
                return@withContext DetailInfo(
                    item = item.copy(
                        title = if (onlySeason > 1) "$baseName — الموسم $onlySeason" else baseName
                    ),
                    plot = plot,
                    posterUrl = poster,
                    episodes = list,
                    isSeries = true
                )
            }

            // عدة مواسم → صف المواسم (واجهة التفاصيل تعرضها تلقائياً)
            val seasons = bySeason.keys.sorted().map { s ->
                EpisodeRef(
                    number = s,
                    label = "الموسم $s",
                    url = seasonUrl(baseName, s)
                )
            }
            DetailInfo(
                item = item.copy(title = baseName),
                plot = plot,
                posterUrl = poster,
                episodes = seasons,
                isSeries = true
            )
        }

    /** كاش حلقات المسلسلات المجمّعة (بحث مرقّم متعدد الصفحات) */
    private class SeriesCacheEntry(val episodes: List<CatalogItem>, val atMs: Long)

    private val seriesCache = ConcurrentHashMap<String, SeriesCacheEntry>()
    private val SERIES_TTL_MS = 5L * 60 * 1000
    private const val MAX_SEARCH_PAGES = 8

    /**
     * يجمع كل حلقات مسلسل من بحث الموقع المُرقّم (صفحة صفحة حتى النفاد
     * أو حد 8 صفحات) مع فلترة الاسم المطابق — نتائج البحث تخلط
     * مسلسلات متشابهة (قياس «ورق» يرجع 4 مسلسلات).
     */
    private suspend fun collectSeriesEpisodes(baseName: String): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val key = baseName.trim()
            seriesCache[key]?.let {
                if (System.currentTimeMillis() - it.atMs < SERIES_TTL_MS)
                    return@withContext it.episodes
            }
            val q = URLEncoder.encode(key, "UTF-8")
            val all = mutableListOf<CatalogItem>()
            val seen = mutableSetOf<String>()
            var page = 1
            while (page <= MAX_SEARCH_PAGES) {
                val url = if (page == 1) "${base()}/search.php?keywords=$q"
                else "${base()}/search.php?keywords=$q&page=$page"
                val r = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull() ?: break
                val cards = parseCards(r.body, url).filter {
                    sameSeriesName(parseTitleInfo(it.title).baseName, key)
                }
                if (cards.isEmpty()) break
                var added = 0
                for (c in cards) if (seen.add(c.url)) {
                    all.add(c)
                    added++
                }
                if (added == 0 || cards.size < 10) break // آخر صفحة غالباً
                page++
            }
            seriesCache[key] = SeriesCacheEntry(all, System.currentTimeMillis())
            all
        }

    /** مقارنة أسماء مسلسلات متسامحة (مسافات متعددة/علامات أطراف) */
    private fun sameSeriesName(a: String, b: String): Boolean {
        fun norm(s: String) = s.replace(Regex("\\s+"), " ").trim().trim(' ', ':', '-', '–', '،')
        return norm(a) == norm(b)
    }

    // ═══════════════════════════════════════════════════════════
    // صفحة الفيديو (فيلم/حلقة) — السلوك الأصلي
    // ═══════════════════════════════════════════════════════════

    private suspend fun videoDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val r = Http.fetchWithRetry(item.url, home())
            val doc = Jsoup.parse(r.body, item.url)

            val plot = doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.takeIf { it.isNotBlank() }
            val poster = doc.selectFirst("meta[property=og:image]")
                ?.attr("content")?.takeIf { it.isNotBlank() } ?: item.posterUrl

            // زر التشغيل (مقيس): a.xtgo → play.php?vid={id} — نسبي في الصفحة
            val playUrl = doc.select("a[href]").asSequence()
                .map { it.absUrl("href") }
                .firstOrNull { it.contains("play.php?vid=") }
                ?: return@withContext DetailInfo(
                    item = item,
                    plot = plot,
                    posterUrl = poster,
                    sourcesNote = "لا توجد أزرار تشغيل في صفحة هذا العمل — جرّب من سيرفر آخر"
                )

            val sources = collectEmbed(playUrl)
            DetailInfo(
                item = item,
                plot = plot,
                posterUrl = poster,
                sources = sources,
                isSeries = false,
                sourcesNote = if (sources.isEmpty())
                    "تعذّر الوصول لمشغّل هذا العمل في موقع المصدر — جرّب سيرفراً آخر" else null
            )
        }

    /**
     * بطاقات القسم/البحث (مقيس): كل a[href*=video.php?vid=] — العنوان
     * من @title (وإلا img@alt)، والبوستر من data-echo ثم
     * data-original-thumbnail ثم src غير الـplaceholder.
     */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (!href.contains("video.php?vid=")) continue
            if (out.containsKey(href)) continue
            val title = a.attr("title").ifBlank {
                a.selectFirst("img")?.attr("alt") ?: ""
            }.trim()
            if (title.isBlank()) continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = posterNear(a),
                type = typeOfTitle(title),
                note = episodeNumOf(title)?.let { "الحلقة $it" }
            )
        }
        return out.values.toList()
    }

    /** بوستر البطاقة: data-echo (الحقيقي) ثم data-original-thumbnail */
    private fun posterNear(a: Element): String? {
        var el: Element? = a
        var depth = 0
        while (el != null && depth < 4) {
            val img = el.selectFirst("img")
            if (img != null) {
                for (attr in listOf("abs:data-echo", "abs:data-original-thumbnail", "abs:src")) {
                    val src = img.attr(attr)
                    if (src.isNotBlank() && !src.startsWith("data:") &&
                        !src.contains("placeholder") && src.startsWith("http")
                    ) return src
                }
            }
            el = el.parent()
            depth++
        }
        return null
    }

    /** المسلسلات بطاقات مسطحة: العنوان يكشف النوع (قياس) */
    private fun typeOfTitle(title: String): ItemType =
        if (episodeWord.containsMatchIn(title) || title.contains("مسلسل"))
            ItemType.EPISODE else ItemType.MOVIE

    /** رقم الحلقة من العنوان: رقم أو كلمة مرتبة (قياس «الثالثة والاخيرة») */
    private fun episodeNumOf(title: String): Int? {
        val m = episodeWord.find(title) ?: return null
        val tok = m.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        return tok.toIntOrNull() ?: tok.westToInt() ?: ORDINAL_WORDS[tok.trim()]
    }

    /**
     * يجلب صفحة play.php ويستخرج iframe مضيف التضمين (مقيس:
     * mp5.okhd.site/embed-*.html — عائلة packer بجوسبولير).
     * الرابط المطلق عبر absUrl (السمة نسبية في الصفحة).
     */
    private fun collectEmbed(playUrl: String): List<VideoSource> {
        val r = runCatching { Http.fetchWithRetry(playUrl, home()) }.getOrNull()
            ?: return emptyList()
        if (!r.isOk) return emptyList()
        // الدومين الفعّال (لا ينتج عنه فراغ يعطّل الفلتر)
        val dom = rules.domain.ifBlank { "larooza.motorcycles" }
        val doc = Jsoup.parse(r.body, playUrl)
        val embed = doc.select("iframe[src]").asSequence()
            .map { it.attr("abs:src").trim() }
            .firstOrNull {
                it.startsWith("http") && !it.contains(dom) &&
                    !it.contains("cloudflareinsights") &&
                    hostOf(it) != hostOf(playUrl)
            } ?: return emptyList()
        val host = hostOf(embed) ?: embed
        return listOf(
            VideoSource(
                id = "$id-0",
                label = "سيرفر 1 — $host",
                quality = null,
                url = embed,
                kind = EmbedResolver.kindOf(embed),
                note = playUrl // صفحة play.php هي المرجع الطبيعي للمضيف
            )
        )
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.removePrefix("www.") }.getOrNull()

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
