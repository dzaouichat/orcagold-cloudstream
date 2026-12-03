package com.orcagold.core.data.sites.shahiid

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
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ v68 — المصدر 34: شاهد أنمي shahiid-anime.net (طلب المستخدم:
 * «ضف هذا المصدر الجديد https://shahiid-anime.net»).
 *
 * موقع ووردبريس (قالب shahiidanime-v8.4) لأنمي المترجم والمدبلج +
 * أفلام الأنمي + مسلسلات أجنبية — بلا حماية تُذكر (كل القياسات 200
 * مباشرة — 2026-11-05).
 *
 * البنية الحية المُقاسة بالكامل:
 *  - البطاقات: div.one-poster > div.wrap-poster > a[href] بداخلها
 *    img.wp-post-image[src] (i0.wp.com — بوستر 200x283) +
 *    span.poster-type (TV/ONA/MOVIE) + span.rated-poster (التقييم) +
 *    h2 > a (العنوان).
 *  - الأقسام (صفحات أرشيف قياسية بترقيم /page/N/):
 *      /episodes/     أحدث الحلقات المترجمة (بطاقات حلقات)
 *      /series/       أحدث الأنميات (بطاقات أنمي)
 *      /anime/        أفلام الأنمي (بطاقات أفلام)
 *      /seriesDubbed/ أحدث الحلقات المدبلجة
 *      /serieses/     حلقات المسلسلات الأجنبية
 *  - البحث: /?s={q} — نفس بطاقات one-poster (نتائج مستوى أنمي/فيلم).
 *  - الأنمي = صفحة /series/{slug}/ (أرشيف «مواسم الأنمي»): إن كان
 *    متعدد المواسم تُسرد بطاقات مواسم (روابط /seasons/{slug}/)، وقد
 *    تُحوَّل تلقائياً إلى /seasons/?serie={id} — كلاهما يحمل روابط
 *    /seasons/{slug}/ فنتبعها.
 *  - الموسم = صفحة /seasons/{slug}/ بعنوان «حلقات الموسم»: كل حلقة
 *    سطر nav.navbar > p > a[href*=/episodes/] بعنوان «… الحلقة N …».
 *  - صفحة الحلقة/الفيلم تحمل السيرفرات كأزرار a.buttosn بخصائص:
 *      data-serv="_server_movie_{id}" · data-post="{id}" ·
 *      data-frameserver='{code أو iframe مشفر HTML}' · data-is_film
 *    في صفحات الأفلام (is_film='yes') يحمل data-frameserver وسم iframe
 *    كاملاً بترميز HTML (&lt;iframe src=…) — يُفك مباشرة.
 *    في صفحات الحلقات يحمل رمز السيرفر فقط فيُجلب الـiframe عبر AJAX:
 *      POST /wp-admin/admin-ajax.php
 *      action=codecanal_ajax_request&post={id}&frameserver={code}&serv={serv}
 *      → HTML: <iframe src="//host/e|iframe/{code}">
 *
 * حل المضيفين (قياس حي 2026-11-05):
 *  1) share4max.com/iframe/{code} و megamax.me/iframe/{code} (وleech.
 *     megamax.me) — بروتوكول Inertia partial نفس السيرفر 7/لودي نت
 *     حرفياً: صفحة iframe تحمل "version" ثم نداء بـ X-Inertia-Partial-
 *     Data=streams → مرايا الجودات (voe/lulustream/doodstream/
 *     streamtape/mp4upload…) — كلها مدعومة أصلاً في الموزّع الموحد.
 *     ⚠ مسار /e/{code} على share4max لا يرد streams (قياس: status
 *     غائب) فيُعاد كتابته إلى /iframe/{code} على نفس الأصل — أما
 *     leech.megamax.me/iframe/{code} فيعمل (قياس مؤكد).
 *  2) dood.to/dood.wf/e/{code} → DOOD (بروتوكول pass_md5).
 *  3) ok.ru/videoembed/{id} → WebView (عائلة ok.ru مدعومة).
 *  4) videa.hu/player?v={code} → WebView (قد يفشل فيتجاوزه المشغل).
 *  5) بقية المرايا عبر EmbedResolver مباشرة.
 */
object ShahiidAnimeSite : SiteModule {

    override val id = "shahiid"
    override val title = "52 · شاهد أنمي"
    override val tagline = "شاهد أنمي — أنمي مترجم ومدبلج وأفلام"
    override val accentColor = 0xFFFF4081
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("episodes", "أحدث الحلقات"),
        BrowseTab("series", "أحدث الأنميات"),
        BrowseTab("anime", "أفلام الأنمي"),
        BrowseTab("dubbed", "أنمي مدبلج"),
        BrowseTab("fseries", "مسلسلات أجنبية"),
    )

    /** مسار كل تبويب على الموقع */
    private val tabs = mapOf(
        "episodes" to "/episodes/",
        "series" to "/series/",
        "anime" to "/anime/",
        "dubbed" to "/seriesDubbed/",
        "fseries" to "/serieses/",
    )

    /** أقصى مواسم تُفتح لأنمي متعدد المواسم (سقف أداء) */
    private const val MAX_SEASONS = 10

    /** سقف قائمة السيرفرات في صفحة المشاهدة */
    private const val SOURCES_CAP = 14

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "shahiid-anime.net" }).trimEnd('/')

    // =====================================================================
    //  القوائم والبحث
    // =====================================================================

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabs[tabId] ?: return@withContext emptyList()
            val url = base() + path + if (page > 1) "page/$page/" else ""
            val html = runCatching {
                Http.fetch(url, referer = base() + "/").body
            }.getOrDefault("")
            parseCards(html)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList() // بحث ووردبريس بصفحة واحدة
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            runCatching {
                val url = base() + "/?s=" + URLEncoder.encode(q, "UTF-8")
                val html = Http.fetch(url, referer = base() + "/").body
                parseCards(html)
            }.getOrDefault(emptyList())
        }

    /** فك بطاقات div.one-poster من أي صفحة قائمة/بحث */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (card in doc.select("div.one-poster")) {
            val a = card.selectFirst("div.wrap-poster > a") ?: card.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").trim()
            if (href.isBlank() || !href.contains("shahiid")) continue
            val title = clean(card.selectFirst("h2")?.text())
            if (title.isBlank()) continue
            val poster = a.selectFirst("img")?.attr("abs:src")?.takeIf { it.isNotBlank() }
            val typeBadge = clean(card.selectFirst("span.poster-type")?.text())
            val type = when {
                href.contains("/episodes") -> ItemType.EPISODE
                href.contains("/anime/") -> ItemType.MOVIE
                else -> ItemType.SERIES
            }
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster,
                type = type,
                note = typeBadge.ifBlank { null }
            )
        }
        return out.values.toList()
    }

    // =====================================================================
    //  صفحة التفاصيل
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // ★ v73 — قياس 2026-11-07: الموقع غيّر عائلة مسارات المسلسلات
            //   الأجنبية كاملة: /serieses/ + /seasonses/ + /episodeses/ (وتبويب
            //   المدبلج /seriesDubbed/ + /seasonsDubbed/ + /episodesDubbed/) —
            //   الفحص القديم "/series/" لا يطابق "/serieses/" فكان كل مسلسل
            //   أجنبي يسقط في watchDetail (صفحة أرشيف بلا سيرفرات) ← 0 سيرفرات
            when {
                item.url.contains("/series/") || item.url.contains("/serieses/") ||
                    item.url.contains("/seriesDubbed/") -> seriesDetail(item)
                item.url.contains("/seasons/") || item.url.contains("/seasonses/") ||
                    item.url.contains("/seasonsDubbed/") ->
                    seasonDetail(item.url, item, seasonOfTitle(item.title))
                else -> watchDetail(item) // حلقة أو فيلم أنمي — صفحة مشاهدة
            }
        }

    private fun readMeta(html: String, url: String): Triple<String, String?, String?> {
        val doc = Jsoup.parse(html, url)
        val title = clean(doc.selectFirst("meta[property=og:title]")?.attr("content"))
            .ifBlank { clean(doc.selectFirst("h1")?.text()) }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        return Triple(title, poster, plot)
    }

    /**
     * صفحة أنمي /series/{slug}/: روابط مواسم → حلقات كل موسم بترقيمه.
     * موسم واحد → حلقاته مباشرة؛ عدة مواسم → تُفتح حتى MAX_SEASONS
     * وتُدمج حلقاتها بأرقام مواسمها (من عنوان الموسم أو ترتيبه).
     */
    private fun seriesDetail(item: CatalogItem): DetailInfo {
        var html = runCatching {
            Http.fetch(item.url, referer = base() + "/").body
        }.getOrDefault("")
        if (html.isBlank()) return DetailInfo(item = item, isSeries = true)
        // ★ v73 — صفحات /serieses/ الجديدة بوابة توجيه JS:
        //   window.location = "/seasonses/?serie={id}" — نتبعها يدوياً
        //   (OkHttp لا ينفذ جسد السكربت) وإلا بقينا على صفحة فارغة
        val jsRedirect = Regex("""window\.location\s*[=:]\s*["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)
        if (jsRedirect != null && jsRedirect.isNotBlank() && jsRedirect != item.url) {
            val target = if (jsRedirect.startsWith("http")) jsRedirect else base() + jsRedirect
            runCatching {
                Http.fetch(target, referer = base() + "/").body
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { html = it }
        }
        val (metaTitle, poster, plot) = readMeta(html, item.url)

        // روابط المواسم — ★ v73: بلا شرطة مائل أخيرة كي تشمل كل العائلات
        //   (/seasons/ و /seasonses/ و /seasonsDubbed/ — لا استعلامات ?serie)
        val seasonLinks = LinkedHashSet<String>()
        val doc = Jsoup.parse(html, item.url)
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").trim()
            if (href.contains("/seasons") && !href.contains("?")) {
                val slug = href.trimEnd('/').substringAfterLast('/')
                if (slug.isNotBlank()) seasonLinks.add(href)
            }
        }

        val episodes: List<EpisodeRef> = when {
            seasonLinks.isEmpty() ->
                // لا مواسم ظاهرة — حلقات مباشرة في الصفحة إن وُجدت
                parseEpisodeLinks(html)
            seasonLinks.size == 1 ->
                seasonDetail(seasonLinks.first(), item, 1).episodes
            else -> {
                // ★ ترقيم فريد للمواسم: الرقم من عنوان الموسم («الموسم
                //   الثاني»/«Season 3»)؛ وما لا رقم له (أوفات/أجزاء خاصة)
                //   يُرقَّم بعد أعلى رقم موجود كي لا يندمج مع موسم حقيقي
                val used = mutableSetOf<Int>()
                val numbered = mutableListOf<Pair<Int, String>>() // (رقم، رابط)
                val unnumbered = mutableListOf<String>()
                for (link in seasonLinks.take(MAX_SEASONS)) {
                    val seasonTitle = seasonTitleOf(html, link).orEmpty()
                    val n = seasonOfTitle(seasonTitle)
                    if (n != null && n > 0 && n !in used) {
                        used += n
                        numbered += n to link
                    } else {
                        unnumbered += link
                    }
                }
                var next = (used.maxOrNull() ?: 0)
                val ordered = numbered.sortedBy { it.first }.toMutableList()
                for (link in unnumbered) {
                    next++
                    ordered += next to link
                }
                val all = mutableListOf<EpisodeRef>()
                for ((num, link) in ordered) {
                    val d = seasonDetail(link, item, num)
                    all += d.episodes
                }
                all
            }
        }

        return DetailInfo(
            item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
            plot = plot,
            posterUrl = poster ?: item.posterUrl,
            episodes = episodes,
            sources = emptyList(),
            isSeries = true
        )
    }

    /** عنوان بطاقة الموسم الرابط بالصفحة (إن وُجد) — لاستخراج رقم الموسم */
    private fun seasonTitleOf(html: String, seasonUrl: String): String? {
        val target = seasonUrl.trimEnd('/')
        val doc = Jsoup.parse(html)
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").trim().trimEnd('/')
            if (href == target) {
                val t = clean(a.text())
                if (t.isNotBlank()) return t
            }
        }
        return null
    }

    /** رقم الموسم من عنوان («الموسم الثاني» / «الموسم 2» / "2nd Season") */
    private fun seasonOfTitle(title: String?): Int? {
        val t = clean(title)
        if (t.isBlank()) return null
        Regex("""الموسم\s*(\d+)""").find(t)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        val ordinals = mapOf(
            "الاول" to 1, "الأول" to 1, "الاولى" to 1, "الأولى" to 1,
            "الثاني" to 2, "الثانية" to 2, "الثالث" to 3, "الثالثة" to 3,
            "الرابع" to 4, "الرابعة" to 4, "الخامس" to 5, "الخامسة" to 5,
            "السادس" to 6, "السادسة" to 6, "السابع" to 7, "السابعة" to 7,
            "الثامن" to 8, "الثامنة" to 8, "التاسع" to 9, "التاسعة" to 9,
            "العاشر" to 10, "العاشرة" to 10
        )
        Regex("""الموسم\s+(\w+)""").find(t)?.let { m ->
            ordinals[m.groupValues[1]]?.let { return it }
        }
        Regex("""(\d+)\s*(?:nd|rd|th)?\s*[Ss]eason""").find(t)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }

    /**
     * صفحة موسم /seasons/{slug}/ — «حلقات الموسم»: كل حلقة سطر
     * nav.navbar > p > a[href*=/episodes/] بعنوان «… الحلقة N مترجمة».
     */
    private fun seasonDetail(
        seasonUrl: String,
        item: CatalogItem,
        seasonNumber: Int?
    ): DetailInfo {
        val html = runCatching {
            Http.fetch(seasonUrl, referer = base() + "/").body
        }.getOrDefault("")
        if (html.isBlank()) return DetailInfo(item = item, isSeries = true)
        val (metaTitle, poster, plot) = readMeta(html, seasonUrl)
        val episodes = parseEpisodeLinks(html, seasonNumber)
        return DetailInfo(
            item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
            plot = plot,
            posterUrl = poster ?: item.posterUrl,
            episodes = episodes,
            sources = emptyList(),
            isSeries = true
        )
    }

    /** فك روابط الحلقات من صفحة موسم (أو أي صفحة تسرد حلقات) */
    private fun parseEpisodeLinks(html: String, season: Int? = null): List<EpisodeRef> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val eps = LinkedHashMap<String, String>() // url → عنوان
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").trim()
            // ★ v73 — بلا شرطة مائل أخيرة كي تشمل /episodes/ و /episodeses/
            //   و /episodesDubbed/ دفعة واحدة
            if (!href.contains("/episodes") || href.contains("/feed/")) continue
            val text = clean(a.text())
            if (text.isBlank()) continue
            eps.putIfAbsent(href, text)
        }
        val refs = eps.map { (url, title) ->
            val num = epNumberOf(title, url)
            EpisodeRef(
                number = num,
                label = if (num > 0) "الحلقة $num" else title.take(40).ifBlank { "حلقة" },
                url = url,
                season = season
            )
        }
        return refs.sortedWith(compareBy({ it.number <= 0 }, { it.number }))
    }

    /** رقم الحلقة من العنوان «الحلقة N» أو من سلاگ الرابط "-ep-N" */
    private fun epNumberOf(title: String, url: String): Int {
        normDigits(title).let { t ->
            Regex("""(?:الحلقة|حلقة)\s*(\d+)""").find(t)?.let {
                return it.groupValues[1].toIntOrNull() ?: 0
            }
        }
        val dec = normDigits(
            runCatching { java.net.URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        )
        Regex("""[-_]ep[-_]?(\d+)""").find(dec)?.let {
            return it.groupValues[1].toIntOrNull() ?: 0
        }
        Regex("""(?:الحلقة|حلقة)[-_(\s]*(\d+)""").find(dec)?.let {
            return it.groupValues[1].toIntOrNull() ?: 0
        }
        return 0
    }

    /** توحيد الأرقام العربية-الهندية ٠١٢٣٤٥٦٧٨٩ إلى 0-9 */
    private fun normDigits(s: String): String = buildString(s.length) {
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

    // =====================================================================
    //  صفحة المشاهدة (حلقة أو فيلم أنمي) — السيرفرات
    // =====================================================================

    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا المصدر حالياً — " +
            "جرّب مصدراً آخر من القائمة الرئيسية."

    private fun watchDetail(item: CatalogItem): DetailInfo {
        val html = runCatching {
            Http.fetch(item.url, referer = base() + "/").body
        }.getOrDefault("")
        if (html.isBlank()) return DetailInfo(item = item)
        val (metaTitle, poster, plot) = readMeta(html, item.url)
        val doc = Jsoup.parse(html, item.url)

        // ① زر التشغيل الظاهر — iframe جاهز داخل الصفحة
        val initialIframe = doc.selectFirst("#services-cntn-ajax iframe")
            ?.attr("abs:src")?.takeIf { it.isNotBlank() }

        // ② أزرار السيرفرات a.buttosn — رموزها تُجلب عبر admin-ajax
        val embeds = LinkedHashMap<String, String>() // url → تسمية
        for (btn in doc.select("a.buttosn")) {
            val label = clean(btn.text()).ifBlank { "سيرفر" }
            var embed = serverEmbedOf(btn, item.url)
            if (embed.isBlank()) continue
            embed = normalizeInertiaUrl(embed)
            embeds.putIfAbsent(embed, label)
        }
        // الـiframe الظاهر أولاً إن لم يغطه زر (احتياط)
        if (initialIframe != null) {
            val norm = normalizeInertiaUrl(initialIframe)
            embeds.putIfAbsent(norm, "المشغل الرئيسي")
        }

        // ③ تصنيف وتوسيع: Inertia (share4max/megamax) ← مرايا جودات؛
        //    dood/ok/videa ← سيرفر مفرد
        val mirrors = mutableListOf<VideoSource>()
        val direct = mutableListOf<VideoSource>()
        for ((embed, label) in embeds) {
            val host = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()
            val inertia = if (host.contains("megamax") || host.contains("share4max") ||
                embed.contains("/iframe/")
            ) megamaxMirrors(embed) else emptyList()
            if (inertia.isNotEmpty()) {
                val origin = runCatching {
                    val u = URI(embed)
                    (u.scheme ?: "https") + "://" + u.host + "/"
                }.getOrDefault("https://share4max.com/")
                for (m in inertia) {
                    mirrors += VideoSource(
                        id = "sh-m${m.driver}-${m.quality}",
                        label = "${m.quality} · ${m.driverName}",
                        quality = m.quality,
                        url = m.link,
                        kind = EmbedResolver.kindOf(m.link),
                        note = origin
                    )
                }
            } else if (host.isNotEmpty()) {
                direct += VideoSource(
                    id = "sh-$label",
                    label = label,
                    url = embed,
                    kind = EmbedResolver.kindOf(embed),
                    note = base() + "/"
                )
            }
        }

        val sources = (
            mirrors.sortedBy { m -> hostRank(m.url) } +
                direct.sortedBy { d -> hostRank(d.url) }
            ).distinctBy { it.url }.take(SOURCES_CAP)

        return DetailInfo(
            item = item.copy(title = metaTitle.ifBlank { item.title }, posterUrl = poster ?: item.posterUrl),
            plot = plot,
            posterUrl = poster ?: item.posterUrl,
            episodes = emptyList(),
            sources = sources,
            isSeries = false,
            sourcesNote = if (sources.isEmpty()) NO_SERVERS_NOTE else null
        )
    }

    /**
     * iframe سيرفر واحد من زره:
     *  - صفحات الأفلام (is_film): data-frameserver يحمل وسم iframe
     *    كاملاً بترميز HTML — يُفك مباشرة.
     *  - صفحات الحلقات: يحمل رمزاً فقط → POST admin-ajax.php
     *    (action=codecanal_ajax_request) يرد وسم iframe.
     */
    private fun serverEmbedOf(btn: org.jsoup.nodes.Element, pageUrl: String): String {
        val frameserver = btn.attr("data-frameserver").trim()
        if (frameserver.isBlank()) return ""
        // وسم iframe كامل (مشفر HTML) — صفحات الأفلام
        if (frameserver.contains("iframe")) {
            val frag = Jsoup.parse(frameserver).selectFirst("iframe") ?: return ""
            return frag.attr("abs:src").ifBlank { frag.attr("src") }
        }
        // رمز فقط → AJAX ووردبريس (قياس حي)
        val post = btn.attr("data-post").trim()
        val serv = btn.attr("data-serv").trim()
        val isFilm = btn.attr("data-is_film").trim()
        if (post.isBlank()) return ""
        return runCatching {
            val r = Http.postForm(
                base() + "/wp-admin/admin-ajax.php",
                mapOf(
                    "action" to "codecanal_ajax_request",
                    "post" to post,
                    "_server_code_" to "",
                    "frameserver" to frameserver,
                    "is_film" to isFilm,
                    "serv" to serv
                ),
                referer = pageUrl
            )
            if (!r.isOk) return@runCatching ""
            Jsoup.parse(r.body).selectFirst("iframe")?.attr("abs:src").orEmpty()
        }.getOrDefault("")
    }

    /**
     * توحيد روابط عائلة Inertia: مسار /e/{code} على share4max/megamax
     * لا يرد streams (قياس) فيُعاد كتابته /iframe/{code} على نفس الأصل.
     */
    private fun normalizeInertiaUrl(url: String): String {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        if (host.isEmpty()) return url
        val isInertia = host.contains("megamax") || host.contains("share4max")
        if (!isInertia) return url
        val code = Regex("""/e/([A-Za-z0-9]+)""").find(url)?.groupValues?.get(1)
        if (code != null && !url.contains("/iframe/")) {
            val scheme = runCatching { URI(url).scheme }.getOrNull() ?: "https"
            return "$scheme://$host/iframe/$code"
        }
        return url
    }

    // =====================================================================
    //  Inertia — مرايا الجودات (نفس بروتوكول السيرفر 7/لودي نت/توك توك)
    // =====================================================================

    private data class Mirror(
        val quality: String,
        val driver: String,
        val driverName: String,
        val link: String
    )

    /** اسم عرضي أنيق لكل مضيف */
    private fun driverName(driver: String): String = when (driver.lowercase()) {
        "uqload" -> "Uqload"
        "vidmoly" -> "Vidmoly"
        "streamhg", "streamwish" -> "StreamHG"
        "lulustream", "lulu" -> "Lulu"
        "mixdrop" -> "MixDrop"
        "doodstream", "dood" -> "Dood"
        "vidara" -> "Vidara"
        "earnvids", "vidhide" -> "VidHide"
        "byse" -> "Byse"
        "voe" -> "Voe"
        "streamtape" -> "StreamTape"
        "mp4upload" -> "Mp4Upload"
        else -> driver.replaceFirstChar { it.uppercase() }.take(12)
    }

    /** أولوية المضيفين — الأكثر موثوقية أولاً (قياسات 2026-10) */
    private fun driverPriority(driver: String): Int = when (driver.lowercase()) {
        "vidmoly" -> 0
        "streamhg", "streamwish" -> 1
        "vidhide", "earnvids", "lulustream", "lulu" -> 2
        "vidara" -> 3
        "streamtape" -> 4
        "uqload" -> 5
        "doodstream", "dood" -> 6
        "mixdrop" -> 7
        "mp4upload" -> 8
        "byse" -> 9
        "voe" -> 10
        else -> 11
    }

    /** ترتيب السيرفرات النهائي حسب المضيف */
    private fun hostRank(link: String): Int {
        val host = runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty()
        return when {
            host.contains("vidmoly") -> 0
            host.contains("streamwish") || host.contains("hgcloud") -> 1
            host.contains("lulustream") || host.contains("vidhide") || host.contains("morencius") -> 2
            host.contains("vidara") -> 3
            host.contains("tape") -> 4
            host.contains("dood") || host.contains("dsvplay") || host.contains("playmogo") -> 5
            host.contains("uqload") -> 6
            host.contains("mp4upload") -> 7
            host.contains("ok.ru") -> 8
            host.contains("mixdrop") || host.contains("mxdrop") -> 9
            host.contains("voe") -> 10
            host.contains("videa") -> 11
            else -> 12
        }
    }

    /** iframe Inertia → مرايا الجودات (فشل أي مرحلة = قائمة فارغة) */
    private fun megamaxMirrors(iframeUrl: String): List<Mirror> = runCatching {
        val page = Http.fetch(iframeUrl, referer = base() + "/").body
        if (page.isBlank()) return@runCatching emptyList<Mirror>()
        val version = Regex(""""version"\s*:\s*"([^"]+)"""")
            .find(page)?.groupValues?.get(1)
            ?: return@runCatching emptyList<Mirror>()
        val resp = Http.fetch(
            iframeUrl,
            referer = base() + "/",
            extraHeaders = mapOf(
                "X-Inertia" to "true",
                "X-Inertia-Version" to version,
                "X-Inertia-Partial-Component" to "files/mirror/video",
                "X-Inertia-Partial-Data" to "streams",
                "Accept" to "application/json"
            )
        )
        if (!resp.isOk) return@runCatching emptyList<Mirror>()
        val streams = JSONObject(resp.body)
            .optJSONObject("props")?.optJSONObject("streams")
            ?: return@runCatching emptyList<Mirror>()
        if (streams.optString("status") != "success") {
            return@runCatching emptyList<Mirror>()
        }
        val groups = streams.optJSONArray("data")
            ?: return@runCatching emptyList<Mirror>()
        val out = mutableListOf<Mirror>()
        for (g in 0 until groups.length()) {
            val group = groups.optJSONObject(g) ?: continue
            val quality = group.optString("label").substringBefore(" (").ifBlank { "Auto" }
            val mirrors = group.optJSONArray("mirrors") ?: continue
            val sorted = (0 until mirrors.length())
                .mapNotNull { mirrors.optJSONObject(it) }
                .sortedBy { driverPriority(it.optString("driver")) }
            for (m in sorted) {
                var link = m.optString("link").trim()
                if (link.startsWith("//")) link = "https:$link"
                if (!link.startsWith("http")) continue
                val driver = m.optString("driver").ifBlank { "host" }
                out += Mirror(quality, driver, driverName(driver), link)
            }
        }
        out
    }.getOrElse { emptyList() }

    // =====================================================================
    //  الحل النهائي — الموزّع الموحد (كل المضيفين مدعومون فيه)
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            EmbedResolver.resolve(source, base() + "/")
        }

    private fun clean(s: String?): String =
        (s ?: "").replace("\uFEFF", "").replace(Regex("\\s+"), " ").trim()
}
