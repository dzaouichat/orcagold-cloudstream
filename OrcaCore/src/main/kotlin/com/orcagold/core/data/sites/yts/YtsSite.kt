package com.orcagold.core.data.sites.yts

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
import com.orcagold.core.data.SubtitleTrack
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * ★★★ V1.0.114 — طلب المستخدم 2026-11-27: «ضف لي هذاين المصدرين
 *   https://en.yts.lu/ و https://donkey.to/» — YTS (60): فهرس أفلام
 *   ومسلسلات 720p/1080p/2160p بمغناطيس BitTorrent + بث داخلي
 *   LightServ و31+ سيرفر تضمين من واجهة الموقع نفسها.
 *
 *  قياس حي كامل 2026-11-27 (كل مسار 200):
 *  · القوائم:   /movies /series /trending/movies /complete-packs
 *    /movies?quality=2160p /movies?order_by=rating /movies?order_by=downloads
 *    /movies?show=today /movies?show=theaters /movies?quality=3D
 *    /movies?genre=Bollywood /latest /series?page=N — بطاقات
 *    <div class="card group" data-kind="movies|series"> مع <a class="block"
 *    href="…/movies/{slug}" title="{name} (year) · Movie"> وimg
 *    image.tmdb.org/t/p/w342 — البوستر موجود دائماً.
 *  · البحث:     /search?q={q} (نفس البطاقات، مقياس: inception → بطاقتان
 *    بدقة 1080p/2160p). لا ترقيم صفحات في البحث (301 عند page=2)
 *    — كل النتائج في الصفحة الأولى.
 *  · التفاصيل:  صفحة الفيلم تحمل JSON-LD (القصة/الاسم/السنة) و
 *    قسم #torrents بمغناطيسات جودات متعددة (btih/تنبيه) و
 *    srvMixin(JSON.parse('[{n,u,st,ads…}]')) — 31+ سيرفر تضمين
 *    (VidSrc/VidFast/VidLink/VidUp/2Embed/… st=down يُستبعد).
 *  · المسلسلات: صفحة /series/{slug} تحمل JSON أجزاء seasons و eps:
 *    [{e,n,a,f,u}] — الحلقة رابط /episodes/{slug}-season-{s}-episode-{e}
 *    وسيرفراتها من صفحة الحلقة نفسها (srvMixin بقالب {season}/{episode}).
 *
 *  عزلة صارمة: السيرفرات حصراً من srvMixin الخاص بالموقع وكل واحد
 *  يُسلَّم بمرجع yts نفسه — لا خلط بأي مصدر آخر ولا أي مستخرج
 *  خارج EmbedResolver المركزي الموجود أصلاً.
 */
object YtsSite : SiteModule {

    override val id = "yts"
    override val title = "60 · YTS"
    override val tagline = "en.yts.lu — أفلام ومسلسلات 4K/3D بمغناطيس وسيرفرات مشاهدة"
    override val accentColor = 0xFF31E981L

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + rules.domain.ifBlank { "en.yts.lu" }
    private fun home() = base() + "/"

    // ═══════════════════════════════════════════════════════════
    // الأقسام — كما في شريط الموقع نفسه (Movies/Series/Trending/
    // Bollywood/Complete/4K/Popular/Today/In theaters/Top rated/3D)
    // ═══════════════════════════════════════════════════════════

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("trending", "الأكثر رواجاً"),
        BrowseTab("popular", "الأكثر تحميلاً"),
        BrowseTab("top", "الأعلى تقييماً"),
        BrowseTab("today", "أُضيفت اليوم"),
        BrowseTab("theaters", "في السينمات"),
        BrowseTab("latest", "آخر الملفات"),
        BrowseTab("bollywood", "بوليوود"),
        BrowseTab("movies4k", "أفلام 4K"),
        BrowseTab("movies3d", "أفلام 3D"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("complete", "مواسم كاملة"),
    )

    /** مسار قسمٍ كما في شريط الموقع — بالضبط كما تظهر عناوين شريطه */
    private fun pathOf(tabId: String): String = when (tabId) {
        "movies" -> "/movies"
        "trending" -> "/trending/movies"
        "popular" -> "/movies?order_by=downloads"
        "top" -> "/movies?order_by=rating"
        "today" -> "/movies?show=today"
        "theaters" -> "/movies?show=theaters"
        "latest" -> "/latest"
        "bollywood" -> "/movies?genre=Bollywood"
        "movies4k" -> "/movies?quality=2160p&order_by=rating"
        "movies3d" -> "/movies?quality=3D"
        "series" -> "/series"
        "complete" -> "/complete-packs"
        else -> "/movies"
    }

    // ═══════════════════════════════════════════════════════════
    // التحليل: بطاقات القوائم والبحث من HTML
    // ═══════════════════════════════════════════════════════════

    /**
     * بطاقة عمل من HTML القوائم — النمط المقيس واحد في كل الأقسام
     * والبحث: <a href="…/(movies|series)/{slug}" class="block"
     * title="{name} ({year}) · Movie"> ثم h3 و سنة/نوع و
     * href="…/{url}#watch" — البوستر من img tmdb w342.
     */
    private fun parseCards(html: String, out: ArrayList<CatalogItem>, seen: MutableSet<String>) {
        val cardRe = Regex(
            """<a\s+href="(https?://[^"]*/(?:movies|series)/[^"#]+)"\s+class="block"\s+title="([^"]*)""""
        )
        for (m in cardRe.findAll(html)) {
            val href = m.groupValues[1]
            if (!seen.add(href)) continue
            val titleAttr = m.groupValues[2].trim()
            if (titleAttr.isEmpty()) continue
            // "Name (2026) · Movie" — الاسم الحقيقي قبل القوس
            val name = Regex("""^(.*?)\s*\((\d{4})\)""").find(titleAttr)
            val title = name?.groupValues?.get(1)?.trim() ?: titleAttr
            val year = name?.groupValues?.get(2)
            val isSeries = href.contains("/series/")
            // ★★★ V1.0.116 — سجل جهاز المستخدم 2026-11-28 (جلسة
            //   s019lm4): «البوسترات لا تظهر في الصفحة الرئيسية لyts»
            //   كانت القوائم تُهمل بوسترات HTML رغم أنها موجودة في كل
            //   بطاقة (مقيس حياً في /movies: 33 بوستر tmdb w342):
            //   <img src="https://image.tmdb.org/t/p/w342/{hash}.jpg"
            //   داخل بطاقة <a href="…/movies/{slug}"> نفسها — يُلتقط
            //   أول img tmdb داخل نص البطاقة حتى إغلاق </a>.
            val cardHtml = cardReAt(html, m)
            val poster = Regex(
                """<img[^>]+src="(https://image\.tmdb\.org/t/p/[^"]+)""""
            ).find(cardHtml)?.groupValues?.get(1)
            out.add(
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = href,
                    posterUrl = poster,
                    type = if (isSeries) ItemType.SERIES else ItemType.MOVIE,
                    note = year
                )
            )
        }
    }

    /** نص بطاقة واحدة من فتح <a> حتى </a> — لبطاقات متعددة الأسطر */
    private fun cardReAt(html: String, match: MatchResult): String {
        val start = match.range.first
        val end = html.indexOf("</a>", start)
        return if (end > start) html.substring(start, end + 4) else ""
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        val sep = if (pathOf(tabId).contains('?')) '&' else '?'
        val url = base() + pathOf(tabId) + if (page > 1) "${sep}page=$page" else ""
        val r = withContext(Dispatchers.IO) { Http.fetch(url, home()) }
        if (!r.isOk) throw IllegalStateException("قسم $title لم يرد (HTTP ${r.code})")
        val out = ArrayList<CatalogItem>()
        parseCards(r.body, out, HashSet())
        // ★★★ V1.0.118 — «آخر الملفات» (/latest — سجل s0ygmgb: «0 عنصراً»):
        //   الصفحة ليست بطاقات أعمال بل قائمة ملفات إصدارات — كل سطر
        //   <li> يحمل اسم الإصدار ورابط العمل (chip href→/series|movies/
        //   {slug}). نستخرج الأعمال الفريدة من السطور: الاسم من رابط
        //   العمل نفسه (سلاگ مفهوم) والاسم من عنوان الإصدار قبل وسم
        //   الحلقة SxxExx. قياس حي: 26 سطراً → 20 عملاً فريداً.
        if (out.isEmpty() && pathOf(tabId) == "/latest") {
            parseLatestFiles(r.body, out)
        }
        return out
    }

    /** أعمال من سطور ملفات /latest — العمل من رابط السطر (المُقيس) */
    private fun parseLatestFiles(html: String, out: ArrayList<CatalogItem>) {
        val seen = HashSet<String>()
        // ★★★ V1.0.118 — القياس الحي (/latest): كل سطر <li> يحمل رابط
        //   العمل بأناقة: <a href="…/(movies|series)/{slug}" class=
        //   "font-semibold…">Title (Year)</a> — 26 سطراً → العناوين
        //   والسنوات نظيفة مباشرة من هذا الوسم (رأس الملف في السطر).
        //   نأخذ كل سطر ونستخرج العمل (نستبعد المكرر — بعض الأعمال
        //   عدة ملفات).
        val rowRe = Regex(
            """<a href="(https?://[^"]*?/(?:movies|series)/[^"#?]+)[^"]*"\s+class="font-semibold[^"]*">\s*([^<]+?)\s*</a>"""
        )
        for (m in rowRe.findAll(html)) {
            val workUrl = m.groupValues[1]
            if (!seen.add(workUrl)) continue
            val titleRaw = m.groupValues[2].trim()
                .replace("&#039;", "'").replace("&amp;", "&").replace("&quot;", "\"")
            val yearM = Regex("""\((\d{4})\)$""").find(titleRaw)
            val title = Regex("""\s*\(\d{4}\)$""").replace(titleRaw, "").trim()
            if (title.isEmpty()) continue
            val isSeries = workUrl.contains("/series/")
            out.add(
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = workUrl,
                    posterUrl = null,
                    type = if (isSeries) ItemType.SERIES else ItemType.MOVIE,
                    note = yearM?.groupValues?.get(1)
                )
            )
        }
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        val q = query.trim()
        if (q.isEmpty() || page > 1) return emptyList() // البحث بلا ترقيم (مقيس: page=2 → 301)
        val url = base() + "/search?q=" + URLEncoder.encode(q, "UTF-8")
        val r = withContext(Dispatchers.IO) { Http.fetch(url, home()) }
        if (!r.isOk) throw IllegalStateException("بحث $title لم يرد (HTTP ${r.code})")
        val out = ArrayList<CatalogItem>()
        parseCards(r.body, out, HashSet())
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val r = withContext(Dispatchers.IO) { Http.fetch(item.url, home()) }
        if (!r.isOk) throw IllegalStateException("صفحة العمل لم ترد (HTTP ${r.code})")
        val html = r.body

        // JSON-LD: القصة والاسم والسنة والبوستر
        // ★★★ V1.0.116 — سجل جهاز المستخدم 2026-11-28 (جلسة s019lm4):
        //   كل صفحات تفاصيل الأفلام فشلت بـ PatternSyntaxException في
        //   محرك أندرويد: النمط القديم "\{.*?}" ترك } غير مهرّبة —
        //   جافا ترفض unescaped closing brace (Python يقبلها فيقبل
        //   القياس بينما التطبيق ينهار). الصفحة تحمل 3 كتل ld+json
        //   وكتلة العمل ليست الأولى (Those هي @graph/Organization)
        //   بل كتلة @type":"Movie"/"TVSeries" — تُستهدف بالاسم
        //   ويُقفز فوق القوس المقفل بأمان بقوس مهرّب \}.
        val ldBlockRe = Regex(
            """<script type="application/ld\+json">\s*(\{.*?\})\s*</script>""",
            RegexOption.DOT_MATCHES_ALL
        )
        val jsonLd = ldBlockRe.findAll(html)
            .mapNotNull { blk ->
                Regex(""""@type"\s*:\s*"(Movie|TVSeries|Series)"""")
                    .find(blk.groupValues[1])?.let { blk.groupValues[1] }
            }
            .firstOrNull()
        val plot = jsonLd?.let { ld ->
            Regex(""""description"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(ld)?.groupValues?.get(1)
                ?.replace("\\\"", "\"")?.replace("\\\\", "\\")?.takeIf { it.length > 10 }
        }
        val ldName = jsonLd?.let { ld ->
            Regex(""""name"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(ld)?.groupValues?.get(1)
        }?.replace("\\\"", "\"")
        val poster = jsonLd?.let { ld ->
            Regex(""""image"\s*:\s*"([^"]+)"""").find(ld)?.groupValues?.get(1)
        }

        // ★★★ V1.0.117 — معرّف imdb لترجمة الفيلم المتزامنة: زر «CC
        //   Subtitles» في صفحة YTS نفسه يرشد إلى OpenSubtitles بمفتاح
        //   imdbid-XXXXXXX (قياس حي: opensubtitles.org/en/search/
        //   sublanguageid-all/imdbid-0068646) — نستخلص المعرف من
        //   الصفحة (imdb.com/title/tt…/) ونضعه في وسم كل سيرفر ليجلب
        //   resolve الترجمة العربية المتزامنة عند التشغيل.
        val imdbId = Regex("""imdb\.com/title/(tt\d{7,10})/""").find(html)?.groupValues?.get(1)

        // سيرفرات التضمين من srvMixin — عزلة صارمة: هذه حصراً سيرفرات
        // هذا الموقع كما تقدمها واجهته، والمغناطيس من قسم التحميل.
        // ★★★ V1.0.118 — تحليل JSON حقيقي (بدل regex هش): بنية القائمة
        //   المقيسة [{n,u,h,fh,lang,ads,st,test}] — الروابط نظيفة بعد
        //   الفك متعدد الطبقات، وإن فشل JSON (قالب تغيّر) نسقط إلى
        //   regex القديم نفسه فلا يتعطل شيء.
        val sources = ArrayList<VideoSource>()
        val srvJson = extractSrvMixin(html)
        if (srvJson != null) {
            var rank = 0
            val parsed: List<Pair<String, String>> = try {
                val arr = org.json.JSONArray(srvJson)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val label = o.optString("n").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val link = (if (o.optString("u").isNotBlank()) o.optString("u") else o.optString("t"))
                        .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    label to link
                }
            } catch (e: Exception) {
                // سقوط آمن: regex القديم (قالب غير متوقع)
                val objRe = Regex(""""n":"((?:[^"\\]|\\.)*)","(?:u|t)":"((?:[^"\\]|\\.)*)"""")
                objRe.findAll(srvJson).mapNotNull { m ->
                    m.groupValues[2].takeIf { it.isNotBlank() }?.let { m.groupValues[1] to it }
                }.toList()
            }
            for ((label, rawLink) in parsed) {
                var link = rawLink
                    .replace("\\/", "/")
                    // ★ V1.0.118 — تنظيف احتياطي: أي باك سلاش متبقٍ داخل
                    // المسار (تهريب متعدد الطبقات) يُزال — الروابط النهائية
                    // المقيسة نظيفة تماماً بلا أي باك سلاش
                    .replace("\\", "")
                // قالب قوسي {season}/{episode} (مسلسل)؟ صفحة المسلسل
                // تعرض الحلقة الأولى — نثبتها كي يعمل الرابط مباشرة،
                // وصفحة الحلقة نفسها تجلب سيرفراتها بمعرفاتها الصريحة
                link = link.replace("{season}", "1").replace("{episode}", "1")
                if (link.startsWith("//")) link = "https:$link"
                if (!link.startsWith("http")) continue
                // ★ V1.0.117 — المرجع + imdb للترجمة المتزامنة في وسم واحد
                // ★★★ V1.0.129 — العنوان والسنة في الوسم أيضاً: سقوط احتياطي
                //   لبحث subtitlecat عند تعثر تعثر OpenSubtitles (حدود معدل لكل
                //   IP) — عناوين YTS إنجليزية من الموقع نفسه فالبحث بها صائب
                val noteTag = home() + (imdbId?.let { "|imdb=$it" } ?: "") +
                    "|t=" + item.title.trim().replace("|", " ") +
                    (item.note?.let { "|y=$it" } ?: "")
                sources.add(
                    VideoSource(
                        id = "yts:$rank",
                        label = if (label.isNotBlank()) label else "سيرفر ${rank + 1}",
                        url = link,
                        kind = EmbedResolver.kindOf(link),
                        note = noteTag
                    )
                )
                rank++
            }
        }

        // المسلسل: الحلقات من JSON أجزاء الموقع (seasons + eps)
        val isSeries = item.url.contains("/series/") || item.url.contains("/episodes/")
        if (isSeries) {
            val episodes = ArrayList<EpisodeRef>()
            // كل موسم تظهر أزراره في JSON الأجزاء؛ eps الحالي بصفحة الموسم الأول
            val seasonsJson = Regex(
                """seasons:\s*JSON\.parse\('(\[\[.*?]\])'\)""", RegexOption.DOT_MATCHES_ALL
            ).find(html)?.groupValues?.get(1)?.replace("\\u0022", "\"")
            val epsJson = Regex(
                """eps:\s*JSON\.parse\('(\[\{.*?}])'\)""", RegexOption.DOT_MATCHES_ALL
            ).find(html)?.groupValues?.get(1)?.replace("\\u0022", "\"")
            val currentSeason = seasonsJson?.let {
                Regex("""\[([\d]+),""").find(it)?.groupValues?.get(1)?.toIntOrNull()
            } ?: 1
            // حلقات الموسم المعروض (cs) من eps JSON
            if (epsJson != null) {
                val epRe = Regex(""""e":([\d]+),"n":"((?:[^"\\]|\\.)*)"[^}]*?"u":"([^"]+)"""")
                for (m in epRe.findAll(epsJson)) {
                    val eNum = m.groupValues[1].toIntOrNull() ?: continue
                    val eName = m.groupValues[2].replace("\\u0027", "'")
                    var eUrl = m.groupValues[3].replace("\\/", "/")
                    if (eUrl.startsWith("//")) eUrl = "https:$eUrl"
                    if (!eUrl.startsWith("http")) continue
                    episodes.add(
                        EpisodeRef(
                            number = eNum,
                            label = if (eName.isNotBlank()) "الحلقة $eNum · $eName" else "الحلقة $eNum",
                            url = eUrl,
                            season = currentSeason
                        )
                    )
                }
            }
            if (episodes.isEmpty()) {
                // موسم واحد بلا eps JSON — روابط الحلقات المباشرة في الصفحة
                val epLink = Regex("""href="(https?://[^"]*/episodes/[^"#]+)"""")
                for (m in epLink.findAll(html)) {
                    val eUrl = m.groupValues[1]
                    val nums = Regex("""season-(\d+)-episode-(\d+)$""").find(eUrl)
                    if (nums != null) {
                        episodes.add(
                            EpisodeRef(
                                number = nums.groupValues[2].toInt(),
                                label = "الحلقة ${nums.groupValues[2]}",
                                url = eUrl,
                                season = nums.groupValues[1].toInt()
                            )
                        )
                    }
                }
            }
            return DetailInfo(
                item = item.copy(title = ldName ?: item.title),
                plot = plot,
                posterUrl = poster ?: item.posterUrl,
                episodes = episodes,
                sources = sources,
                isSeries = true
            )
        }

        // فيلم: المغناطيس من قسم #torrents سيرفر تحميل إضافي (btih مقيس)
        // ★★★ V1.0.118 — سجل s0ygmgb: كل ضغطات المستخدم كانت تقع على
        //   «مغناطيس تورنت» (الوحيد الظاهر) فتفشل دائماً. الآن:
        //   سيرفرات التضمين أولاً (تشغيل فوري داخل التطبيق) والمغناطيس
        //   أخيراً كخيار تحميل خارجي — الترتيب الفعلي للمحاولة.
        val magnet = Regex("""href="(magnet:\?xt=urn:btih:[^"]+)"""")
            .find(html)?.groupValues?.get(1)
            ?.replace("&amp;", "&")
        if (magnet != null) {
            sources.add(
                VideoSource(
                    id = "yts:magnet",
                    label = "مغناطيس تورنت (تنزيل خارجي)",
                    quality = Regex("""q[^>]*>(\d+p)""").find(html)?.groupValues?.get(1),
                    url = magnet,
                    kind = SourceKind.WEB,
                    note = "magnet"
                )
            )
        }

        return DetailInfo(
            item = item.copy(title = ldName ?: item.title),
            plot = plot,
            posterUrl = poster ?: item.posterUrl,
            sources = sources,
            isSeries = false
        )
    }

    /** استخراج JSON سيرفرات srvMixin من صفحة العمل/الحلقة */
    private fun extractSrvMixin(html: String): String? {
        // ★★★ V1.0.118 — سجل المستخدم s0ygmgb 2026-11-28 (V1.0.117):
        //   كل صفحات الأفلام تعرض «1 سيرفر» (المغناطيس فقط) وسيرفرات
        //   التضمين الـ41 في الصفحة تسقط كلها! القياس الحي كشف الجذر:
        //   الخادم يهرّب مسارات الروابط بثلاث باك سلاشات \\\/ (طبقتان
        //   من \/ داخل \\) — الاستبدال الأحادي كان يفك طبقة واحدة
        //   فيبقى «https:\\/\\/…» رابطاً تالداً في البث. الإصلاح: فك
        //   متعدد الطبقات حتى الاستقرار + JSON.parse حقيقي (قياس:
        //   الصفحة الحية تُفك كاملة 41 سيرفراً نظيفاً بلا regex).
        val idx = html.indexOf("srvMixin(JSON.parse('")
        if (idx < 0) return null
        val start = idx + "srvMixin(JSON.parse('".length
        val end = html.indexOf("')", start)
        if (end < 0) return null
        var s = html.substring(start, end)
        // فك طبقات \uXXXX حتى الثبات (بعض الصفحات تهرّب مرتين)
        var prev: String? = null
        while (prev != s) {
            prev = s
            s = s.replace("\\u0022", "\"").replace("\\u0027", "'")
                .replace("\\u0026", "&")
        }
        // فك طبقات \\\/ و \/ حتى الثبات — كل استبدال يفك طبقة واحدة
        prev = null
        while (prev != s) {
            prev = s
            s = s.replace("\\\\/", "\\/").replace("\\/", "/")
        }
        // تهريب JSON القياسي المتبقي
        s = s.replace("\\\"", "\"").replace("\\&", "&")
        return s
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — السيرفرات المضمّنة عبر الموزّع المركزي،
    // والمغناطيس يُعلن بصراحة أن التشغيل عبر تطبيق التورنت
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            if (source.note == "magnet" || source.url.startsWith("magnet:")) {
                // مغناطيس BitTorrent — ليس ملف وسائط مباشر: يُعلن للمستخدم
                throw IllegalStateException(
                    "هذا الملف مغناطيس تورنت (${source.label}) — حمّله بتطبيق تورنت خارجي"
                )
            }
            // سيرفر التضمين يُحل بالموزّع المركزي بمرجع yts (عزل صارم)
            val noteTag = source.note ?: home()
            val referer = noteTag.substringBefore("|")
            val link = EmbedResolver.resolve(source, referer)
            // ★★★ V1.0.117 — الترجمة العربية المتزامنة (طلب المستخدم
            //   2026-11-28: «تأكد من أن الترجمة تكون متزامنة في
            //   المصدرين»): صفحة YTS نفسها ترشد لمفتاح imdbid في
            //   OpenSubtitles (زر CC Subtitles المُقاس) — نستعمله هنا:
            //   بحث ara بأفضل نسخة (تقييم ثم إصدارات ييفي المطابقة
            //   لملفات الموقع) → VTT بتوقيته الأصلي دون تعديل.
            //   الفشل الصامت مقصود — البث لا يتعطل بلا ترجمة.
            val imdbId = Regex("""\|imdb=(tt\d+)""").find(noteTag)?.groupValues?.get(1)
            var subs = if (imdbId != null) {
                runCatching {
                    com.orcagold.core.data.subs.OpenSubtitlesProvider.fetchArabicVtt(imdbId)
                }.getOrNull()?.let { vtt ->
                    writeSubtitleFile(vtt)?.let { fileUri ->
                        listOf(
                            SubtitleTrack(
                                url = fileUri,
                                label = "العربية (متزامنة · OpenSubtitles)",
                                language = "ar"
                            )
                        )
                    }
                } ?: emptyList()
            } else emptyList()
            // ★★★ V1.0.129 — سقوط احتياطي مقيس: عند تعثر OpenSubtitles (حدود
            //   معدل لكل IP أو غياب نسخة عربية للمفتاح) نجرب subtitlecat
            //   بالعنوان الإنجليزي والسنة المرفقين في الوسم
            if (subs.isEmpty()) {
                val tTitle = Regex("""\|t=([^|]+)""").find(noteTag)?.groupValues?.get(1)?.trim()
                val tYear = Regex("""\|y=(\d{4})""").find(noteTag)?.groupValues?.get(1)?.toIntOrNull()
                if (!tTitle.isNullOrBlank() && tTitle.length >= 3) {
                    subs = runCatching {
                        com.orcagold.core.data.subs.SubtitleCat.fetchArabicVtt(tTitle, tYear)
                    }.getOrNull()?.let { vtt ->
                        writeSubtitleFile(vtt)?.let { fileUri ->
                            listOf(
                                SubtitleTrack(
                                    url = fileUri,
                                    label = "العربية (متزامنة · SubtitleCat)",
                                    language = "ar"
                                )
                            )
                        }
                    } ?: emptyList()
                }
            }
            if (subs.isNotEmpty()) {
                runCatching {
                    Diag.i(Diag.Cat.PLAYER, id,
                        "الترجمة العربية المتزامنة جُلبت مع البث (${subs.size} مسار)",
                        "المفتاح: $imdbId — نفس مسار زر CC Subtitles في صفحة الموقع")
                }
            }
            if (subs.isEmpty()) link else link.copy(subtitles = subs)
        }

    /** كتابة VTT ترجمة لملف مؤقت (نهج زر جلب الترجمة المُجرَّب) */
    private fun writeSubtitleFile(vtt: String): String? = runCatching {
        val ctx = AppContext.instance
        ctx.cacheDir.listFiles { fn -> fn.name.startsWith("subs-os-") }?.forEach {
            runCatching { it.delete() }
        }
        val f = java.io.File(ctx.cacheDir, "subs-os-${System.currentTimeMillis()}.vtt")
        f.writeText(vtt, Charsets.UTF_8)
        "file://" + f.absolutePath
    }.getOrNull()
}
