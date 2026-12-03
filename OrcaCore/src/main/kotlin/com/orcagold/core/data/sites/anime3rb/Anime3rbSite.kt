package com.orcagold.core.data.sites.anime3rb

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
import com.orcagold.core.data.sites.CloudflareGate
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * ★★★ V1.0.119/V1.0.120 — طلب المستخدم 2026-11-28: «من هذا المستودع
 *   https://github.com/Abodabodd/re-3arabi ضيف لي هاذين المصدرين
 *   https://witanime.site/ و https://anime3rb.com/».
 *
 * ★★★ V1.0.120 — سجل الجهاز s1mvrdx (V1.0.119، 2026-11-29 10:26):
 *   الرئيسية تُجلب 200 (199KB) لكن «صف الرئيسية ← 0 عنصراً» في كل
 *   الجولات — الجذر: إعراب regex يدوي هش على HTML الخام بينما
 *   المستودع المرجعي (Anim3rb الذي طلب المستخدم نقلُه) يستخدم
 *   محددات Jsoup الصريحة. أُعيدت الكتابة حرفياً بمحددات المستودع:
 *   a.video-card + h3.title-name + p.number (الرئيسية)،
 *   script[data-csrf] + form[wire:snapshot] (البحث Livewire)،
 *   h1 + img[alt*='بوستر'] + p.synopsis + .video-list a > .video-data
 *   (التفاصيل — بعكس الترتيب كما المستودع)،
 *   و playerPattern video.vid3rb.com → var video_sources (الحل).
 *
 * «أنمي ثري أر بي» anime3rb.com — أنمي عربي (Laravel + Livewire).
 * الحماية: كلاودفلير «managed» — أجهزة المستخدمين الحقيقية تعبر
 * غالباً بلا تحدي أصلاً (سجل s1mvrdx أثبت ذلك: GET الرئيسية 200
 * مباشرة بلا تسخين!)، والباقي يعبره المتصفح الخفي عبر CloudflareGate.
 */
object Anime3rbSite : SiteModule {

    override val id = "anime3rb"
    override val title = "أنمي ثري أر بي"
    override val tagline = "Anime3rb — أنمي مترجم بجودات متعددة"
    override val accentColor = 0xFF7C4DFF
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("home", "الرئيسية"),
    )

    private const val BASE = "https://anime3rb.com"

    /** هوية جوال حقيقية — نفس هوية تنفيذ المستودع المرجعي */
    private const val UA =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    /** «الحلقة N» تُنزع من العناوين (تنظيف المستودع) */
    private val TITLE_EP_REGEX = Regex("""الحلقة \d+""")
    private val NON_DIGITS = Regex("[^0-9]")

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    /** toAbsoluteUrl المستودع حرفياً */
    private fun toAbsoluteUrl(url: String): String = when {
        url.startsWith("http") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> base() + url
        else -> base() + "/" + url
    }

    /** cleanTitleText المستودع حرفياً */
    private fun cleanTitleText(text: String): String =
        text.replace("\\n", " ").replace("\n", " ")
            .replace(Regex("بترجمة.*"), "")
            .replace(Regex("\\s+"), " ").trim()

    /** جلب صفحة خلف كلاودفلير (سجل s1mvrdx: مباشر 200 دون تسخين) */
    private suspend fun fetchPage(url: String): String =
        CloudflareGate.fetchPage(
            domain = "anime3rb.com",
            siteId = id,
            entryUrl = home(),
            url = url,
            minBody = 6_000
        )

    // ═══════════════════════════════════════════════════════════
    // القوائم — محددات المستودع المرجعي حرفياً (v120)
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList() // الرئيسية بلا ترقيم
            val doc = runCatching { Jsoup.parse(fetchPage(home())) }.getOrNull()
                ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>()
            val seen = HashSet<String>()
            for (el in doc.select("a.video-card")) {
                val item = toSearchResult(el, seen) ?: continue
                out.add(item)
            }
            // احتياط: بطاقات بلا صنف video-card لكن بهيكلها نفسه
            if (out.isEmpty()) {
                for (el in doc.select("a[href*='/anime/'], a[href*='/movie/']")) {
                    if (el.selectFirst("h3.title-name") == null) continue
                    val item = toSearchResult(el, seen) ?: continue
                    out.add(item)
                }
            }
            Diag.i(Diag.Cat.PARSE, id,
                "صف «الرئيسية» ← ${out.size} عنصراً",
                "المحدد: a.video-card (Jsoup — v120)")
            out
        }

    /** toSearchResult المستودع حرفياً (مقارب لواجهة أوركا) */
    private fun toSearchResult(element: Element, seen: MutableSet<String>): CatalogItem? {
        return runCatching {
            val rawTitle = element.select("h3.title-name").text()
            val title = cleanTitleText(rawTitle)
            if (title.isBlank()) return null
            val href = toAbsoluteUrl(element.attr("href"))
            if (!seen.add(href)) return null
            val posterUrl = element.select("img").attr("src").takeIf { it.isNotBlank() }
            val episodeText = cleanTitleText(element.select("p.number").text())
            val episodeNum = episodeText.filter { it.isDigit() }.toIntOrNull()
            val isMovie = href.contains("/movie/") || title.contains("فيلم")
            CatalogItem(
                siteId = id,
                title = title + (episodeNum?.let { " · الحلقة $it" } ?: ""),
                url = href,
                posterUrl = posterUrl?.let { toAbsoluteUrl(it) },
                type = if (isMovie) ItemType.MOVIE else ItemType.SERIES,
                note = episodeNum?.let { "حتى الحلقة $it" }
            )
        }.getOrNull()
    }

    // ═══════════════════════════════════════════════════════════
    // البحث — Livewire بمحددات المستودع حرفياً (v120)
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 1) return@withContext emptyList()
            val mainDoc = runCatching { Jsoup.parse(fetchPage(home())) }.getOrNull()
                ?: return@withContext emptyList()
            // ★ المستودع: script[data-csrf] يحمل الرمز + مسار التحديث
            val scriptTag = mainDoc.selectFirst("script[data-csrf]") ?: return@withContext emptyList()
            val csrfToken = scriptTag.attr("data-csrf")
            val updateUriAttr = scriptTag.attr("data-update-uri")
            val updateUrl = if (updateUriAttr.isNotBlank()) {
                toAbsoluteUrl(updateUriAttr)
            } else base() + "/livewire/update"

            // ★ المستودع: form[wire:id] يحمل wire:snapshot (كيانات HTML
            //   مهرّبة — يفكها unescapeEntities)
            val form = mainDoc.selectFirst("form[wire:id]") ?: return@withContext emptyList()
            val snapshotRaw = form.attr("wire:snapshot")
            val snapshotStr = org.jsoup.parser.Parser.unescapeEntities(snapshotRaw, true)

            // ★ المستودع حرفياً: جسد {_token, components:[{snapshot,
            //   updates:{query}, calls:[]}]}
            val payload = JSONObject().apply {
                put("_token", csrfToken)
                put("components", JSONArray().put(JSONObject().apply {
                    put("snapshot", snapshotStr)
                    put("updates", JSONObject().put("query", q))
                    put("calls", JSONArray())
                }))
            }.toString()

            val r = Http.post(
                updateUrl, payload,
                referer = home(),
                origin = base(),
                extraHeaders = mapOf(
                    "User-Agent" to UA,
                    "Accept" to "*/*",
                    "X-Livewire" to "1",
                    "Sec-Fetch-Site" to "same-origin",
                    "Sec-Fetch-Mode" to "cors",
                    "Sec-Fetch-Dest" to "empty"
                )
            )
            if (!r.isOk) {
                Diag.w(Diag.Cat.NET, id,
                    "بحث Livewire رُدّ ${r.code}",
                    "الرابط: ${Http.short(updateUrl)}")
                return@withContext emptyList()
            }
            val effectsHtml = runCatching {
                val root = JSONObject(r.body)
                val comps = root.optJSONArray("components") ?: return@runCatching null
                (0 until comps.length()).mapNotNull { i ->
                    comps.optJSONObject(i)?.optJSONObject("effects")?.optString("html")
                        ?.takeIf { it.isNotBlank() }
                }.firstOrNull()
            }.getOrNull() ?: return@withContext emptyList()

            // ★ المستودع: a.simple-title-card + h4 + img + .badge
            val soup = Jsoup.parse(effectsHtml)
            val out = ArrayList<CatalogItem>()
            val seen = HashSet<String>()
            for (item in soup.select("a.simple-title-card")) {
                val rawTitle = item.selectFirst("h4")?.text()?.trim() ?: continue
                val title = cleanTitleText(rawTitle)
                if (title.isBlank()) continue
                val link = toAbsoluteUrl(item.attr("href"))
                if (!seen.add(link)) continue
                val image = item.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }
                val ratingTag = item.selectFirst(".badge")?.text()?.trim() ?: ""
                val isMovie = ratingTag.contains("Movie") || ratingTag.contains("Film") ||
                    title.contains("فيلم") || link.contains("/movie/")
                out.add(
                    CatalogItem(
                        siteId = id,
                        title = title,
                        url = link,
                        posterUrl = image?.let { toAbsoluteUrl(it) },
                        type = if (isMovie) ItemType.MOVIE else ItemType.SERIES,
                        note = ratingTag.takeIf { it.isNotBlank() && it != "N/A" }
                    )
                )
            }
            out
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — محددات المستودع حرفياً (v120)
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val doc = runCatching { Jsoup.parse(fetchPage(item.url)) }.getOrNull()
                ?: return@withContext DetailInfo(item = item)

            // ★ المستودع: h1 مع نزع «الحلقة N»
            val title = TITLE_EP_REGEX.replace(
                doc.selectFirst("h1")?.text() ?: "", ""
            ).trim().ifBlank { item.title }
            val poster = doc.selectFirst("img[alt*='بوستر']")?.attr("src")?.takeIf { it.isNotBlank() }
            val desc = doc.selectFirst("p.synopsis")?.text()
                ?: doc.selectFirst("meta[name='description']")?.attr("content")

            // ★ المستودع حرفياً: .video-list a معكوسة، و.video-data
            //   طفلها الأول رقم الحلقة والثاني اسمها
            val episodes = doc.select(".video-list a").reversed().mapNotNull { element ->
                val href = toAbsoluteUrl(element.attr("href"))
                val videoData = element.selectFirst(".video-data")
                val epText = videoData?.child(0)?.text() ?: ""
                val epName = videoData?.child(1)?.text() ?: ""
                val epNum = epText.replace(NON_DIGITS, "").toIntOrNull()
                EpisodeRef(
                    number = epNum ?: 0,
                    label = epName.ifBlank { epText }.ifBlank { "الحلقة ${epNum ?: ""}" },
                    url = href,
                    season = 1
                )
            }.distinctBy { it.url }

            val isMovie = item.url.contains("/movie/") ||
                (episodes.isEmpty() && item.title.contains("فيلم"))

            // ★★★ v121 — سجل الجهاز s1rbvid: صفحة الحلقة /episode/{slug}/{n}
            //   تُفتح 200 (117KB) لكن «0 سيرفر» ولم يُستدعَ resolve قط —
            //   detail كان يعيد sources فارغة دائماً فلا يجد التطبيق ما
            //   يحله! صفحة الحلقة نفسها هي عنصر التشغيل: مصدر واحد
            //   WEB يشير إليها وresolve (vid3rb player) يحلها.
            val isEpisodePage = item.url.contains("/episode/")
            val sources = if (isEpisodePage || episodes.isEmpty()) {
                listOf(
                    VideoSource(
                        id = "anime3rb:ep",
                        label = "Anime3rb",
                        url = item.url,
                        kind = SourceKind.WEB,
                        note = home()
                    )
                )
            } else emptyList()

            DetailInfo(
                item = item.copy(title = title),
                plot = desc,
                posterUrl = poster?.let { toAbsoluteUrl(it) } ?: item.posterUrl,
                episodes = episodes,
                sources = sources,
                isSeries = !isMovie && episodes.isNotEmpty() && !isEpisodePage
            )
        }

    // ═══════════════════════════════════════════════════════════
    // الحل — playerPattern + video_sources المستودع حرفياً (v120)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val pageUrl = source.url
            Diag.i(Diag.Cat.VIDEO, id,
                "بدء حل vid3rb من صفحة الحلقة (v121)",
                "الرابط: ${Http.short(pageUrl)}")
            var html = fetchPage(pageUrl)
            // ★ المستودع حرفياً: playerPattern للمشغل داخل خام الحلقة
            //   (المسار مهرّب أحياناً بشرطات مائلة معكوسة)
            val playerPattern =
                Regex("""https:(?:\\/|/){2}video\.vid3rb\.com(?:\\/|/)player(?:\\/|/)[^"']+""")
            var match = playerPattern.find(html)
            // ★ v121 — احتياط: بعض ردود الجلب قد تكون خامة مضغوطة أو
            //   جزئية؛ جلب ثانٍ مباشر برؤوس الموقع قبل الاستسلام
            if (match == null) {
                runCatching {
                    val retry = Http.fetch(pageUrl, referer = home(), extraHeaders = mapOf("User-Agent" to UA))
                    if (retry.isOk && retry.body.length > 20_000) {
                        html = retry.body
                        match = playerPattern.find(html)
                    }
                }
            }
            if (match == null) {
                val playerHint = Regex(
                    """https?://[^"'\s]+player[^"'\s]*"""
                ).find(html)?.value ?: "بلا"
                Diag.w(Diag.Cat.PARSE, id,
                    "خام الحلقة بلا مشغل vid3rb — بصمة تشخيصية v121",
                    "الحجم: ${html.length} · مدفوع؟ ${html.contains("premium")} · مشغل: $playerHint")
                throw IllegalStateException(
                    "صفحة الحلقة لا تعلن مشغل vid3rb — قد تكون الحلقة مدفوعة أو الصفحة غير مكتملة"
                )
            }
            val playerUrl = match!!.value
                .replace("\\", "").replace("&amp;", "&").replace("\\u0026", "&")

            // ★ المستودع: رؤوس جلب صفحة المشغل (iframe عبر الموقع)
            val playerResponse = Http.fetch(
                playerUrl,
                referer = home(),
                extraHeaders = mapOf(
                    "User-Agent" to UA,
                    "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
                    "Sec-Fetch-Dest" to "iframe",
                    "Sec-Fetch-Site" to "cross-site"
                )
            )
            if (!playerResponse.isOk) {
                throw IllegalStateException("مشغل vid3rb لم يرد (HTTP ${playerResponse.code})")
            }

            // ★ المستودع حرفياً: var video_sources = [{src,label,premium}]
            val jsonPattern =
                Regex("""var\s+video_sources\s*=\s*(\[.*?]);""", RegexOption.DOT_MATCHES_ALL)

            var best: Pair<Int, String>? = null // (جودة، رابط)
            for (m in jsonPattern.findAll(playerResponse.body)) {
                val list = runCatching { JSONArray(m.groupValues[1]) }.getOrNull() ?: continue
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    if (o.optBoolean("premium", false)) continue
                    val src = o.optString("src")
                        .replace("\\", "").replace("&amp;", "&").replace("\\u0026", "&")
                    if (!src.startsWith("http")) continue
                    val label = o.optString("label")
                    val quality = label.replace(NON_DIGITS, "").toIntOrNull() ?: 0
                    if (best == null || quality > best!!.first) best = quality to src
                }
            }
            val bestSrc = best?.second
                ?: throw IllegalStateException("كل جودات هذه الحلقة premium (مدفوعة) في Anime3rb")

            Diag.i(Diag.Cat.VIDEO, id,
                "حُلّ vid3rb ← ملف جاهز (${best!!.first}p أو أعلى جودة متاحة)",
                "الجودة القصوى غير المدفوعة: ${best!!.first}p",
                0)
            ResolvedLink(
                url = bestSrc,
                headers = mapOf(
                    "User-Agent" to UA,
                    "Referer" to "https://video.vid3rb.com/"
                ),
                mediaKind = if (bestSrc.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                ttlSeconds = 600
            )
        }
}
