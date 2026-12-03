package com.orcagold.core.data.sites.cima4ua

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
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import org.json.JSONObject
import org.jsoup.Jsoup
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.53 — طلب المستخدم 2026-11-20: «ضف هذا المصدر
 *   https://www.cima4ua.top/?m=1» — سيما فور يو (المصدر 48):
 *   أفلام ومسلسلات مترجمة — مدونة Blogger مخصصة.
 *   قياس حي كامل قبل التنفيذ (2026-11-20):
 *
 *   1) الكتالوج: فيد Blogger الرسمي JSON:
 *      /feeds/posts/summary?alt=json&max-results=N&start-index=M
 *      (+ /search/label/{label} نفس البنية) — كل entry يحمل
 *      title/link[alternate]/category+media$thumbnail.
 *
 *   2) صفحة الفيلم: زر «مشاهدة وتحميل الآن» onclick=
 *      openSecureDownload('{token}') حيث token = base64(
 *      reverse("CIMA4U_SECURE_2026_" + صفحة_هاب) ) — فكّه
 *      يعطي رابط صفحة الهاب p/{movie}.html.
 *
 *   3) صفحة الهاب: سيرفرات المشاهدة playSecureServer(event,'s1'..'s6')
 *      رموزها base64 خالص (بلا تشفير AES): s1=vidmoly، s2=mixdrop،
 *      s3=hgcloud، s4=rubyvidhub، s5=playmogo، s6=…
 *      → iframe embed مباشر.
 */
object Cima4uaSite : SiteModule {

    override val id = "cima4ua"
    override val title = "31 · سيما فور يو"
    override val tagline = "أفلام ومسلسلات مترجمة بجودة عالية"
    override val accentColor = 0xFFE23B4EL

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("drama", "دراما"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "www.cima4ua.top" })

    /** تسميات البحث بالتسمية (URL-encoded من الفيد) */
    // ★★★ V1.0.83 — صيانة 2026-11-23: ملصق «أفلام» بالهمزة أعطى 0
    //   عناصر في الفيد الحي بينما «افلام» بلا همزة يعمل (8/8 قياس
    //   مباشر) — تدوينات المدونة تُصنّف بلا همزة.
    private val LABELS = mapOf(
        "movies" to "افلام",
        "series" to "مسلسلات",
        "drama" to "دراما",
    )

    // ═══════════════════════════════════════════════════════════
    // الكتالوج — فيد Blogger JSON (+ بداية index للصفحات)
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val label = LABELS[tabId] ?: return@withContext emptyList()
            val url = "${base()}/feeds/posts/summary/-/" +
                java.net.URLEncoder.encode(label, "UTF-8") +
                "?alt=json&max-results=24" +
                "&start-index=${(page - 1) * 24 + 1}"
            val r = runCatching { Http.fetchWithRetry(url, referer = "${base()}/") }.getOrNull()
                ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            val entries = runCatching {
                JSONObject(r.body).optJSONObject("feed")?.optJSONArray("entry")
            }.getOrNull() ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>(entries.length())
            for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i) ?: continue
                // ★★★ V1.0.67 — فيد Blogger الحي يرسل title ككائن
                //   {"$t": "..."} وليس مصفوفة (سجل المستخدم sqpvrcx
                //   19:04: كل التبويبات «0 عنصراً» رغم تغذية 62KB) —
                //   optJSONArray كانت ترجع null فيُتخطى كل عنصر.
                //   ندعم الشكلين معاً (كائن أولاً ثم مصفوفة).
                val title = entryTitle(e) ?: continue
                out += entryToItem(e, title) ?: continue
                if (out.size >= 24) break
            }
            out
        }

    /** ★ V1.0.67 — عنوان entry بيد Blogger: كائن {"$t"} أو مصفوفة [{...}] */
    private fun entryTitle(e: JSONObject): String? {
        val obj = e.optJSONObject("title")
        if (obj != null) return obj.optString("\$t").trim().takeIf { it.isNotBlank() }
        val arr = e.optJSONArray("title") ?: return null
        return arr.optJSONObject(0)?.optString("\$t")?.trim()?.takeIf { it.isNotBlank() }
            ?: arr.optJSONObject(0)?.optString("t")?.trim()?.takeIf { it.isNotBlank() }
    }

    /** entry → CatalogItem (رابط alternate + مصغّرة) */
    private fun entryToItem(e: JSONObject, title: String): CatalogItem? {
        var link: String? = null
        val links = e.optJSONArray("link") ?: return null
        for (i in 0 until links.length()) {
            val l = links.optJSONObject(i) ?: continue
            if (l.optString("rel") == "alternate") { link = l.optString("href"); break }
        }
        val href = link?.takeIf { it.startsWith("http") } ?: return null
        val thumb = e.optJSONObject("media\$thumbnail")?.optString("url")
            ?.let { if (it.startsWith("http")) it else null }
        val cats = e.optJSONArray("category")
        val isSeries = (0 until (cats?.length() ?: 0)).any {
            cats!!.optJSONObject(it)?.optString("term")?.contains("مسلسل") == true
        }
        return CatalogItem(
            siteId = id,
            title = cleanTitle(title),
            url = href,
            posterUrl = thumb,
            type = if (isSeries) ItemType.SERIES else ItemType.MOVIE
        )
    }

    /** تنظيف عنوان Blogger: «مشاهدة وتحميل فيلم X» ← «X» */
    private fun cleanTitle(t: String): String {
        var s = t.trim()
        s = s.replace(Regex("^(مشاهدة|تحميل|و|متابعة|سيرفر|اتفرج)\\s*على?\\s*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("^(فيلم|مسلسل|انمي|فيلم\\s)\\s+", RegexOption.IGNORE_CASE), "")
        return s.trim().ifBlank { t }
    }

    // ═══════════════════════════════════════════════════════════
    // البحث — فيد البحث ?q=
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 1) return@withContext emptyList()
            val url = "${base()}/feeds/posts/summary" +
                "?alt=json&max-results=24&q=" + java.net.URLEncoder.encode(q, "UTF-8")
            val r = runCatching { Http.fetchWithRetry(url, referer = "${base()}/") }.getOrNull()
                ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            val entries = runCatching {
                JSONObject(r.body).optJSONObject("feed")?.optJSONArray("entry")
            }.getOrNull() ?: return@withContext emptyList()
            val out = ArrayList<CatalogItem>()
            for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i) ?: continue
                val title = entryTitle(e) ?: continue
                entryToItem(e, title)?.let { out += it }
                if (out.size >= 24) break
            }
            out
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — فك توكن الرابط الآمن ← صفحة الهاب ← السيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val r = Http.fetchWithRetry(item.url, referer = "${base()}/")
            if (!r.isOk) {
                throw IllegalStateException("تعذر جلب صفحة العمل من سيما فور يو — أعد المحاولة")
            }
            val html = r.body
            val doc = Jsoup.parse(html, item.url)

            // 1) فك رابط الهاب من التوكن الآمن:
            val hubUrl = secureHubUrl(html)
                ?: throw IllegalStateException(
                    "لم يعد هذا العمل متاحاً في سيما فور يو — جرّب عملاً آخر"
                )

            // 2) صفحة الهاب ← السيرفرات:
            val hubR = runCatching {
                Http.fetchWithRetry(hubUrl, referer = item.url)
            }.getOrNull()
            val sources = ArrayList<VideoSource>()
            var plot: String? = null
            var poster: String? = item.posterUrl
            if (hubR != null && hubR.isOk) {
                val hubDoc = Jsoup.parse(hubR.body, hubUrl)
                // السيرفرات: أزرار playSecureServer + التوكنات في JS خريطة s1..sN:
                val tokens = serverTokensOf(hubR.body)
                val serverNames = ArrayList<Pair<String, String>>() // (slot, label)
                for (b in hubDoc.select("[onclick*='playSecureServer']")) {
                    val slot = Regex("""playSecureServer\(event,\s*['"]s(\d+)['"]""")
                        .find(b.attr("onclick"))?.groupValues?.get(1) ?: continue
                    val label = b.text().trim().ifBlank { "سرفر $slot" }
                    serverNames += slot to label
                }
                var idx = 0
                for ((slot, label) in serverNames) {
                    val token = tokens["s$slot"] ?: continue
                    idx++
                    sources += VideoSource(
                        id = "cima4ua-s$slot-${token.hashCode()}",
                        label = "سيما فور يو · $label",
                        quality = "HD",
                        url = token, // base64 يُفك في resolve
                        kind = SourceKind.WEBVIEW,
                        priority = 0
                    )
                }
                plot = hubDoc.selectFirst("meta[property=og:description]")
                    ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                    ?: doc.selectFirst("meta[property=og:description]")
                        ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
                poster = hubDoc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.trim()?.takeIf { it.startsWith("http") }
                    ?: poster
            }

            if (sources.isEmpty()) {
                throw IllegalStateException(
                    "لا سيرفرات مشاهدة لهذا العمل حالياً في سيما فور يو — جرّب عملاً آخر"
                )
            }

            DetailInfo(
                item = item,
                plot = plot,
                posterUrl = poster,
                episodes = emptyList(),
                sources = sources,
                isSeries = item.type == ItemType.SERIES
            )
        }

    /**
     * فك رابط الهاب الآمن: token = base64(reverse(SALT + hubUrl))
     * (نفس خوارزمية encodeUrl المنشورة في الصفحة).
     */
    private fun secureHubUrl(html: String): String? {
        val m = Regex("""openSecureDownload\((?:&|#)?39;([^&;'\)]+)""")
            .find(html) ?: return null
        var token = m.groupValues[1].trim()
        // إزالة لاحقة المرجع إن التصقت:
        token = token.substringBefore("'").substringBefore("&#")
        val decoded = runCatching {
            String(Base64.getDecoder().decode(token), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val reversed = decoded.reversed()
        val url = reversed.removePrefix("CIMA4U_SECURE_2026_")
        return url.takeIf { it.startsWith("http") }
    }

    /** خريطة توكنات السيرفرات من صفحة الهاب: s1:'b64…' */
    private fun serverTokensOf(hubHtml: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        // نمط: s1:"b64" أو 's1':'b64' أو s1 = "b64"
        for (m in Regex("""['"]?(s\d+)['"]?\s*[:=]\s*["']([A-Za-z0-9+/=_-]{16,300})["']""")
            .findAll(hubHtml)) {
            out.putIfAbsent(m.groupValues[1], m.groupValues[2])
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // الحل — فك base64 → iframe embed خارجي (vidmoly/mixdrop/…)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val token = source.url.trim()
            val url = runCatching {
                String(Base64.getDecoder().decode(token), Charsets.UTF_8).trim()
            }.getOrNull()
                ?: throw IllegalStateException("توكن سيرفر سيما فور يو تالف — جرّب سيرفراً آخر")
            if (!url.startsWith("http")) {
                throw IllegalStateException("سيرفر سيما فور يو غير معروف — جرّب سيرفراً آخر")
            }
            val link = ResolvedLink(
                url = url,
                headers = mapOf(
                    "User-Agent" to Http.userAgent,
                    "Referer" to "${base()}/"
                ),
                mediaKind = MediaKind.OTHER,
                ttlSeconds = 3600L,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
            Diag.i(Diag.Cat.VIDEO, id, "حُلّ «${source.label}» ← embed", url.take(100))
            link
        }
}
