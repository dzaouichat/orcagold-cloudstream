package com.orcagold.core.data.sites.hwnaturkya

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.TitleCleaner
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.21 — هنا تركيا — https://hwnaturkya.com حصراً
 *   (طلب المستخدم الحرفي: المصدر كما هو بلا تغيير الموقع ولا خلط
 *   سيرفراته مع موقع آخر) — قياس حي 2026-11-14:
 *
 *   · ووردبريس بقالب 3arbserv: الحلقات /episodes/{slug}.html
 *     والفئات /category/{slug} بترقيم /category/{slug}.html/page{N}
 *     والبحث /search/{q}.html (SearchAction المعلن في ld+json)
 *   · صفحة الحلقة تعرض «سيرفرات التحميل» (a.server: frdl.io و
 *     Filedown…) وزر «سيرفرات المشاهدة» ينقل إلى
 *     /watch_episodes/{slug}.html
 *   · بطاقات الحلقات تُجمّع في بطاقة عمل واحد (درس إيجي ديد لايف)
 */
object HwnaturkyaSite : SiteModule {

    override val id = "hwnaturkya"
    override val title = "هنا تركيا"
    override val tagline = "هنا تركيا — مسلسلات تركية مترجمة ومدبلجة"
    override val accentColor = 0xFFC62828

    override val category = SiteCategory.GENERAL

    override val browseTabs = listOf(
        BrowseTab("eps", "أحدث الحلقات"),
        BrowseTab("sub", "مترجمة"),
        BrowseTab("dub", "مدبلجة"),
        BrowseTab("movies", "أفلام تركية")
    )

    private const val BASE = "https://www.hwnaturkya.com"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_CARDS = 60
    private const val MAX_SERVERS = 12

    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host == "hwnaturkya.com" || host.endsWith(".hwnaturkya.com")
    }.getOrDefault(false)

    private suspend fun fetchPage(url: String): String? {
        val r = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        if (r != null && r.isOk && r.body.isNotBlank() && !Http.isChallenge(r.body)) return r.body
        return null
    }

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val cat = when (tabId) {
                "eps" -> null
                "sub" -> "مسلسلات-تركية-مترجمة"
                "dub" -> "مسلسلات-تركية-مدبلجة"
                "movies" -> "افلام-تركية-مترجمة"
                else -> return@withContext emptyList()
            }
            val url = when {
                cat == null && page == 1 -> home()
                cat == null -> home() + "page/$page/"
                else -> base() + "/category/" +
                    URLEncoder.encode(cat, "UTF-8") +
                    (if (page > 1) ".html/page$page" else "")
            }
            val html = fetchPage(url) ?: return@withContext emptyList()
            val cards = parseCards(html).take(MAX_CARDS)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    private fun tabLabel(tabId: String) =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val url = base() + "/search/" + URLEncoder.encode(q, "UTF-8") + ".html"
            val html = fetchPage(url) ?: return@withContext emptyList()
            val cards = parseCards(html)
            Diag.i(Diag.Cat.PARSE, id, "بحث هنا تركيا «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, home())
        val episodeCards = ArrayList<CatalogItem>()
        val groups = LinkedHashMap<String, CatalogItem>()

        fun posterNear(a: org.jsoup.nodes.Element?): String? {
            a ?: return null
            val card = a.closest("article, .post, li, div")
            val img = card?.selectFirst("img") ?: a.selectFirst("img")
            img ?: return null
            return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:src").takeIf {
                    it.startsWith("http") && !it.startsWith("data:") &&
                        !it.endsWith("grey.gif")
                }
        }

        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("/episodes/")) continue
            val title = a.attr("title").trim().ifBlank { a.text().trim() }
                .ifBlank { a.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
            if (title.isBlank() || title.length < 4) continue
            if (episodeCards.any { it.url == href }) continue
            episodeCards += CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = posterNear(a),
                type = ItemType.EPISODE
            )
        }
        // تجميع الحلقات في بطاقة عمل واحدة تفتح أحدث حلقة
        for (c in episodeCards) {
            val work = workNameOf(c.title)
            if (work.isBlank() || groups.containsKey(work)) continue
            groups[work] = CatalogItem(
                siteId = id,
                title = work,
                url = c.url,
                posterUrl = c.posterUrl,
                type = ItemType.SERIES
            )
        }
        return groups.values.toList()
    }

    private fun groupEpisodeCards(cards: List<CatalogItem>) = cards

    private fun workNameOf(title: String): String {
        var t = TitleCleaner.normalizeDigits(title)
        Regex("""\s(?:ال)?(?:موسم|جزء|حلقة|الموسم|الحلقة|حلقه)[\s:._-]""").find(t)?.let { m ->
            t = t.substring(0, m.range.first)
        }
        return TitleCleaner.cleanTitle(t).trim()
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s+(مترجمة?|مدبلجة?)\s*$"""), "")
        .trim()

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#")
            val html = fetchPage(pageUrl)
                ?: return@withContext DetailInfo(item = item, sourcesNote = FETCH_FAIL_NOTE)
            val doc = Jsoup.parse(html, pageUrl)

            val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf { it.length > 1 }
                ?: doc.selectFirst("h1")?.text()?.trim()
                ?: item.title
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") && !it.endsWith("grey.gif") }
                ?: item.posterUrl
            val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.takeIf { it.length > 20 }

            // ★ السيرفرات من صفحة الحلقة (سيرفرات التحميل a.server)
            //   ثم من صفحة سيرفرات المشاهدة /watch_episodes/{slug}.html
            val servers = ArrayList<VideoSource>()
            val seen = LinkedHashSet<String>()
            fun addRaw(raw: String, label: String) {
                var e = raw.trim().substringBefore("#")
                if (e.isBlank()) return
                if (e.startsWith("//")) e = "https:$e"
                if (!e.startsWith("http") || !seen.add(e)) return
                if (isOurHost(e)) return
                if (e.contains("youtube.com") || e.contains("youtu.be")) return
                if (servers.size >= MAX_SERVERS) return
                servers += VideoSource(
                    id = "$id:s${servers.size}",
                    label = label.take(26).ifBlank { "سيرفر ${servers.size + 1}" },
                    url = e,
                    kind = EmbedResolver.kindOf(e),
                    note = pageUrl
                )
            }
            for (a in doc.select("a.server[href], .btn-servView ~ * a.server[href]")) {
                addRaw(a.attr("abs:href"), a.text().trim())
            }
            if (servers.isEmpty()) {
                // صفحة سيرفرات المشاهدة
                val watchHref = doc.selectFirst("a.btn-servView[href]")?.attr("abs:href")
                if (watchHref != null) {
                    val whtml = fetchPage(watchHref.substringBefore("#"))
                    if (whtml != null) {
                        val wdoc = Jsoup.parse(whtml, watchHref)
                        for (a in wdoc.select("a.server[href]")) {
                            addRaw(a.attr("abs:href"), a.text().trim())
                        }
                        for (f in wdoc.select("iframe[src]")) {
                            val src = f.attr("abs:src")
                            if (!isOurHost(src)) addRaw(src, "مشاهدة")
                        }
                    }
                }
            }
            if (servers.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot,
                    posterUrl = poster,
                    sourcesNote = NO_SERVERS_NOTE
                )
            }
            DetailInfo(
                item = item.copy(title = cleanTitle(title)),
                plot = plot,
                posterUrl = poster,
                sources = servers,
                isSeries = false
            )
        }

    private const val FETCH_FAIL_NOTE =
        "تعذر فتح هذا العمل في موقع الأصل — أعد المحاولة"
    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا المصدر حالياً — " +
            "جرّب مصدراً آخر من قائمة المصادر."

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
