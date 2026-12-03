package com.orcagold.core.data.sites.arabictoons

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * ★★★ v72 — المصدر 35: أرابيك تونز arabic-toons.com (طلب المستخدم:
 * «ضف مصدر https://www.arabic-toons.com/index.php»).
 *
 * أكبر موقع عربي للكرتون والأنمي المدبلج والمترجم — بلا حماية تُذكر
 * (كل القياسات 200 مباشرة — قياس حي 2026-11-06).
 *
 * البنية الحية المُقاسة بالكامل:
 *  - البطاقات (بأي صفحة قائمة): <a href="{slug}-{id}-anime-streaming.html"
 *    title="{العنوان}"> بداخلها img[src] — بوستر images/anime/cat_{id}.jpg.
 *    بطاقات الأفلام: {slug}-{id}-movies-streaming.html وبوستر
 *    images/anime/film_{id}.jpg.
 *  - القوائم:
 *      cartoon.php?next={1..55}   أحدث المسلسلات (21 بطاقة/صفحة — ترقيم
 *                                 مقيس: صفحتا 1 و2 بلا تداخل)
 *      movies.php                 كل أفلام الكرتون (صفحة واحدة)
 *      {0..26}-tri.html           الفهرس الأبجدي (0=ا … 26=ي؛ حرف الألف
 *                                 وحده 289 مسلسلاً في طلب واحد)
 *  - البحث: search_results.php?q={urlencoded} — نتائج مُصيَّرة من الخادم
 *    (قياس: «سبونج» = 16 نتيجة) ببطاقات <a class="result-card"> بداخلها
 *    img.result-image + h3.result-title + span.result-type؛ نتائج الخلفيات
 *    والكتب تُرشَّح برابطها (لا تحمل -streaming.html).
 *  - صفحة المسلسل {slug}-{sid}-anime-streaming.html = صفحة الحلقة الأولى
 *    نفسها: <title> «العنوان - الحلقة N مدبلجة» + شبيكة حلقات
 *    .episodes-grid بروابط {slug}-{sid}-{eid}.html#sets بعناوين
 *    «العنوان N» + «26 حلقة».
 *  - صفحة الحلقة {slug}-{sid}-{eid}.html وصفحة الفيلم {slug}-{id}-
 *    movies-streaming.html: الرابط النهائي مكشوف في نص الصفحة:
 *      const videoSrc = "https://stream.foupix.com:8443/{bucket}/{sid}/
 *      {file}.mp4?tkn=…&tms=…&ua=…&ips=…&v=…"
 *    ★ القيد المقيس: التوكن مربوط بـ User-Agent الطالب (ua=md5(UA)) —
 *    الجلب والتشغيل بنفس الهوية = 206 فيديو مؤكد؛ هوية مختلفة = 403.
 *    الحل: resolve() يعيد جلب صفحة الحلقة (توكن طازج) ويعيد رأس
 *    User-Agent نفسه الذي جلب به Http.fetch — التطابق مضمون بنيوياً
 *    لأن المصدر الوحيد للهوية في الحالتين هو Http.uaFor.
 *    صلاحية التوكن ~6 ساعات (tms−v=21600) → TTL محافظ 4 ساعات.
 */
object ArabicToonsSite : SiteModule {

    override val id = "arabictoons"
    override val title = "46 · كرتون العرب"
    override val tagline = "أرابيك تونز — كرتون وأنمي مدبلج ومترجم"
    override val accentColor = 0xFF26C6DA
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("new", "أحدث المسلسلات"),
        BrowseTab("movies", "أفلام الكرتون"),
        BrowseTab("alpha", "الفهرس الأبجدي"),
    )

    /** آخر صفحة ترقيم أحدث المسلسلات (قياس 2026-11-06) */
    private const val NEW_LAST_PAGE = 55

    /** عدد حروف الفهرس الأبجدي (ا..ي = 0..26) */
    private const val ALPHA_LETTERS = 27

    /** صلاحية توكن الفيديو (المقيس 6 ساعات — نحتفظ بـ4 ساعات) */
    private const val TOKEN_TTL_SECONDS = 4 * 3600L

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "www.arabic-toons.com" }).trimEnd('/')

    // =====================================================================
    //  القوائم والبحث
    // =====================================================================

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val url = when (tabId) {
                "new" -> {
                    if (page < 1 || page > NEW_LAST_PAGE) return@withContext emptyList()
                    base() + "/cartoon.php?next=$page"
                }
                "movies" -> {
                    if (page > 1) return@withContext emptyList() // صفحة واحدة لكل الأفلام
                    base() + "/movies.php"
                }
                "alpha" -> {
                    if (page < 1 || page > ALPHA_LETTERS) return@withContext emptyList()
                    base() + "/${page - 1}-tri.html"
                }
                else -> return@withContext emptyList()
            }
            val html = runCatching {
                Http.fetch(url, referer = base() + "/").body
            }.getOrDefault("")
            parseCards(html)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList() // نتائج الخادم بصفحة واحدة
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            runCatching {
                val url = base() + "/search_results.php?q=" +
                    URLEncoder.encode(q, "UTF-8")
                val html = Http.fetch(url, referer = base() + "/").body
                parseSearchCards(html)
            }.getOrDefault(emptyList())
        }

    /**
     * فك بطاقات المسلسلات والأفلام من صفحات القوائم:
     * <a href="…-anime-streaming.html" title="…"> / …-movies-streaming.html
     * مع صورة img بداخل البطاقة (cat_ / film_).
     */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").trim()
            val isSeriesCard = href.endsWith("-anime-streaming.html")
            val isMovieCard = href.endsWith("-movies-streaming.html")
            if (!isSeriesCard && !isMovieCard) continue
            val title = clean(a.attr("title"))
                .ifBlank { clean(a.selectFirst("img")?.attr("alt")) }
            if (title.isBlank()) continue
            val poster = a.selectFirst("img")?.attr("abs:src")
                ?.takeIf { it.isNotBlank() }
            out.putIfAbsent(
                href,
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = href,
                    posterUrl = poster,
                    type = if (isMovieCard) ItemType.MOVIE else ItemType.SERIES
                )
            )
        }
        return out.values.toList()
    }

    /** فك بطاقات نتائج البحث: <a class="result-card"> + result-title + result-image */
    private fun parseSearchCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (card in doc.select("a.result-card")) {
            val href = card.attr("abs:href").trim()
            // نتائج الخلفيات/الكتب لا تحمل روابط مشاهدة — تُرشَّح هنا
            val isSeriesCard = href.endsWith("-anime-streaming.html")
            val isMovieCard = href.endsWith("-movies-streaming.html")
            if (!isSeriesCard && !isMovieCard) continue
            val title = clean(card.selectFirst(".result-title")?.text())
                .ifBlank { clean(card.selectFirst("img")?.attr("alt")) }
            if (title.isBlank()) continue
            val poster = card.selectFirst("img")?.attr("abs:src")
                ?.takeIf { it.isNotBlank() }
            out.putIfAbsent(
                href,
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = href,
                    posterUrl = poster,
                    type = if (isMovieCard) ItemType.MOVIE else ItemType.SERIES
                )
            )
        }
        return out.values.toList()
    }

    // =====================================================================
    //  صفحة التفاصيل
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val url = item.url.trim()
            val isSeriesLanding = url.endsWith("-anime-streaming.html")
            val html = runCatching {
                Http.fetch(url, referer = base() + "/").body
            }.getOrDefault("")
            if (html.isBlank()) return@withContext DetailInfo(item = item)

            val doc = Jsoup.parse(html, url)
            val metaTitle = clean(doc.selectFirst("meta[property=og:title]")?.attr("content"))
                .ifBlank { clean(doc.selectFirst("h1")?.text()) }
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() } ?: item.posterUrl
            // ★★★ V1.0.99 — القصة الحقيقية من div.series-description
            //   (قياس 2026-11-25: «آليات الإنقاذ» — og:description يحمل
            //   وصف الحلقة «شاهد الحلقة 1 …» بينما القصة الكاملة في
            //   <div class="series-description">«قصة الكرتون / الأنمي
            //   تأهبوا لمشاركة فريق …»)؛ نسقط لـog عند غيابها
            val plot = doc.selectFirst("div.series-description")?.text()?.trim()
                ?.takeIf { it.length > 20 }
                ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
                    ?.takeIf { it.isNotBlank() }

            if (isSeriesLanding) seriesDetail(item, doc, metaTitle, poster, plot)
            else watchDetail(item, html, metaTitle, poster, plot)
        }

    /**
     * صفحة مسلسل {slug}-{sid}-anime-streaming.html: شبيكة حلقات
     * .episodes-grid → حلقات {slug}-{sid}-{eid}.html بعناوين «العنوان N».
     * رقم الموسم من عنوان المسلسل («الموسم 11») إن وُجد.
     */
    private fun seriesDetail(
        item: CatalogItem,
        doc: org.jsoup.nodes.Document,
        metaTitle: String,
        poster: String?,
        plot: String?
    ): DetailInfo {
        val season = Regex("""الموسم\s*(\d+)""")
            .find(metaTitle.ifBlank { item.title })
            ?.groupValues?.get(1)?.toIntOrNull()

        val seen = LinkedHashSet<String>()
        val eps = mutableListOf<EpisodeRef>()
        val grid = doc.selectFirst(".episodes-grid") ?: doc
        var idx = 0
        // (رابط، رقم من عنوان الحلقة إن وُجد) — الترقيم النهائي أدناه
        val collected = mutableListOf<Pair<String, Int?>>()
        for (a in grid.select("a[href]")) {
            val bare = a.attr("abs:href").trim().substringBefore('#')
            // رابط حلقة فقط: {slug}-{sid}-{eid}.html — ليس بطاقة قائمة
            if (!Regex("""-[0-9]+\.html$""").containsMatchIn(bare)) continue
            if (bare.endsWith("-anime-streaming.html")) continue
            if (bare.endsWith("-movies-streaming.html")) continue
            if (!seen.add(bare)) continue
            val label = clean(a.attr("title")).ifBlank { clean(a.text()) }
            collected += bare to Regex("""(\d+)\s*$""")
                .find(cleanDigits(label))?.groupValues?.get(1)?.toIntOrNull()
        }
        // ★ ترقيم مزدوج المنطق (قياس حي): ترتيب الشبيكة هو الترتيب الحقيقي
        //   للحلقات دائماً (كل المسلسلات المقيسة 1..N تصاعدياً)، بينما
        //   عناوين الحلقات بها أخطاء مطبعية أحياناً (سبونج بوب 11: حلقة
        //   بعنوان «الموسم 10 11» بدل 10 → رقم مكرر وفجوة) — نستخدم ترقيم
        //   العناوين فقط إذا كان سليماً كاملاً (1..N بلا تكرار)، وإلا
        //   نرقّم بترتيب الشبيكة نفسه (الأضمن)
        val titleNums = collected.mapNotNull { it.second }
        val sane = titleNums.size == collected.size &&
            titleNums.distinct().size == titleNums.size &&
            titleNums.minOrNull() == 1 &&
            titleNums.maxOrNull() == collected.size
        collected.forEachIndexed { i, (url, titleNum) ->
            val num = if (sane) titleNum ?: (i + 1) else i + 1
            eps += EpisodeRef(
                number = num,
                label = "الحلقة $num",
                url = url,
                season = season
            )
        }
        eps.sortBy { it.number }

        // مسلسل بلا شبيكة حلقات ظاهرة → الصفحة نفسها حلقة وحيدة
        if (eps.isEmpty()) {
            eps += EpisodeRef(number = 1, label = "الحلقة 1", url = item.url, season = season)
        }

        return DetailInfo(
            item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster),
            plot = plot,
            posterUrl = poster,
            episodes = eps,
            sources = emptyList(),
            isSeries = true
        )
    }

    /**
     * صفحة مشاهدة (حلقة أو فيلم): الرابط النهائي مكشوف في
     * const videoSrc = "…" — سيرفر واحد مباشر MP4.
     */
    private fun watchDetail(
        item: CatalogItem,
        html: String,
        metaTitle: String,
        poster: String?,
        plot: String?
    ): DetailInfo {
        val mp4 = extractVideoSrc(html)
        val sources = if (mp4 != null) {
            listOf(
                VideoSource(
                    // ★ note يحمل رابط صفحة الحلقة: resolve() يعيد جلبها
                    //   لتوكن طازج مربوط بنفس هوية الجلب
                    id = "at-mp4",
                    label = "مشاهدة مباشرة",
                    url = mp4,
                    kind = SourceKind.DIRECT,
                    ttlSeconds = TOKEN_TTL_SECONDS,
                    note = item.url
                )
            )
        } else emptyList()

        return DetailInfo(
            item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster),
            plot = plot,
            posterUrl = poster,
            episodes = emptyList(),
            sources = sources,
            isSeries = false,
            sourcesNote = if (sources.isEmpty()) NO_SERVERS_NOTE else null
        )
    }

    /** استخراج رابط MP4 من const videoSrc = "…" في نص الصفحة */
    private fun extractVideoSrc(html: String): String? =
        Regex("""const\s+videoSrc\s*=\s*"([^"]+)"""")
            .find(html)?.groupValues?.get(1)
            ?.takeIf { it.startsWith("http") }

    // =====================================================================
    //  الحل النهائي — توكن طازج بنفس هوية الجلب
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val pageUrl = source.note?.takeIf { it.startsWith("http") } ?: source.url
            val ua = Http.uaFor(pageUrl)
            // إعادة جلب صفحة الحلقة = توكن طازج (المقيس: صلاحية ~6 ساعات)
            var finalUrl = source.url
            if (pageUrl != source.url) {
                runCatching {
                    val html = Http.fetch(pageUrl, referer = base() + "/").body
                    extractVideoSrc(html)?.let { finalUrl = it }
                }
            }
            // ★ v73 — تحصين مقيس: توكن فوبكس مربوط بهوية الطالب (ua=md5)
            //   وقد يُقدم الخادم توكناً بائتاً أو تُدار دورته بين الجلب
            //   والتشغيل — جولة تحقق واحدة بطلب نطاق مغلق: إن لم تمر
            //   نعيد جلب الصفحة (توكن جديد بنفس الهوية) ونجرب مرة أخيرة
            //   قبل تسليم الرابط للمشغل (البداية الذكية ستفحصه أيضاً).
            //   ملاحظة تشخيصية للمستخدم: سيرفر فيديوهات الموقع (فوبكس)
            //   يعمل على منفذ 8443 غير القياسي — بعض الشبكات تحجبه كلياً،
            //   وإن فشل كل عمل فيه فالسبب غالباً الشبكة لا التطبيق.
            if (pageUrl != source.url && !probeQuick(finalUrl, ua)) {
                runCatching {
                    val html = Http.fetch(pageUrl, referer = base() + "/").body
                    extractVideoSrc(html)?.let { fresh ->
                        if (probeQuick(fresh, ua)) finalUrl = fresh
                    }
                }
            }
            ResolvedLink(
                url = finalUrl,
                // ★ القيد المقيس: ua=md5(User-Agent) — نفس هوية الجلب
                //   إلزامية للتشغيل (هوية مختلفة = 403 من CDN فوبكس)
                headers = mapOf(
                    "User-Agent" to ua,
                    "Referer" to base() + "/"
                ),
                mediaKind = MediaKind.MP4,
                ttlSeconds = TOKEN_TTL_SECONDS,
                // ★★★ V1.0.7 — إصلاح حلقة التشغيل اللانهائية (سجل تشخيص
                //   المصدر 39: 40+ إعادة تشغيل/دقيقة): كان طابع الحل غائباً
                //   (0 = عهد 1970) فيقرأ مراقب الصلاحية الرابط «منتهياً
                //   منذ الأزل» ويجدّده بصمت كل ~ثانية → جلب صفحة + فحص
                //   سلسلة + إعادة تشغيل من الصفر بلا توقف — «تشغيل، توقف،
                //   تشغيل، توقف» الذي اشتكى منه المستخدم. الآن: طابع حل
                //   صحيح = صلاحية فعلية ~6 ساعات.
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
        }

    /** فحص خاطف بطلب نطاق مغلق بنفس ترويسات التشغيل تماماً */
    private fun probeQuick(url: String, ua: String): Boolean = runCatching {
        Http.probeMediaChain(
            url,
            mapOf("User-Agent" to ua, "Referer" to base() + "/")
        ).ok
    }.getOrDefault(true)

    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا المصدر حالياً — " +
            "جرّب مصدراً آخر من قائمة المصادر."

    private fun clean(s: String?): String =
        (s ?: "").replace("\uFEFF", "").replace(Regex("\\s+"), " ").trim()

    /** توحيد الأرقام العربية-الهندية ٠١٢٣٤٥٦٧٨٩ إلى 0-9 */
    private fun cleanDigits(s: String): String = buildString(s.length) {
        for (c in s) {
            append(
                when (c) {
                    '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                    '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                    else -> c
                }
            )
        }
    }
}
