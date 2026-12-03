package com.orcagold.core.data.sites.alooytv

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
import com.orcagold.core.net.Http
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * وحدة علووي TV — ★ v1.0.7 أعيد قياسها بالكامل (قياس حي 2026-10-09):
 *
 *  الموقع غيّر مشغّله كلياً: لم تعد صفحات المشاهدة تحمل وسوم <source>
 *  مباشرة، بل iframe بوابة داخلية:
 *
 *    <iframe src="/m3u8/?src=https://embed.kleeji254589.space/e/{filecode}
 *             #{host}/{المسار-الحقيقي}.mp4">
 *
 *  ومشغل kleeji (عائلة «files/mirror») يعمل بـ API موثّق بالقياس:
 *
 *    POST {origin}/api/stream
 *      body: {"filecode":"{code}","device":"Chrome",
 *             "codecs":["avc1.64001f","mp4a.40.2"]}
 *    → {"streaming_url":"https://s5-25t.s1q2105.com/hls/{hash}/
 *       master.m3u8?token={md5}-{expiry}-{ip}-{sig}", …}
 *
 *  والسلسلة كلها (master → قائمة فرعية → قطع) تعمل بلا مرجع إطلاقاً
 *  (قياس: 200/200/206 بلا مرجع ولو مع ترويسات دنيا) — والتوكن مربوط
 *  بعنوان IP الطالب، فالحل يجب أن يجري من جهاز المشاهدة نفسه (وهو
 *  ما يفعله التطبيق أصلاً). كذلك تحمل صفحة المشغّل مرآة:
 *    var MIRROR = 'https://giosuabgoi.com' — نستخدمها عند تعذّر الأصل.
 *
 *  حمايات قديمة بقيت في الحسبان:
 *   1) مصدر وهمي ضد السرقة: بدون ?key= تخدم وسوم <source> وهمية
 *      (المضيف vidN.0 ليس دوميناً) — الفلتر يبقى احتياطاً.
 *   2) مفتاح لكل حلقة: شبكة أزرار Ep#N كل زر يحمل
 *      /watch/{slug}.html?key={token} الخاص به.
 *   3) بوابة Referer على CDN القديم (لو رجع يوماً).
 */
object AlooySite : SiteModule {

    override val id = "alooytv"
    override val title = "8 · ألوي"
    override val tagline = "مسلسلات عربية وتركية"
    override val accentColor = 0xFFE5484D

    override val browseTabs = listOf(
        BrowseTab("home", "الرئيسية"),
    )

    /** النمط الوهمي المكتشف: https://vid3.0 / vid5.0 / vid10.0 */
    private val dummySource = Regex("^https?://vid\\d+\\.0/?$", RegexOption.IGNORE_CASE)

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
        // ★★★ V1.0.83 — صيانة المصادر: alooytv10.com يحوّل لalooytv16.com
    //   (قياس حي 2026-11-23) — نُحدّث الاحتياطي للمرآة الحية مباشرة
    private fun base() = "https://" + (rules.domain.ifBlank { "alooytv16.com" })

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList() // الرئيسية صفحة واحدة (البطاقات الأحدث)
        val url = base() + "/"
        val r = Http.fetchWithRetry(url)
        return parseCards(r.body, url)
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        fun urlOf(q: String): String {
            val path = (rules.searchPath ?: "/search?q={q}")
                .replace("{q}", URLEncoder.encode(q, "UTF-8"))
            return base() + path + if (page > 1) "&page=$page" else ""
        }

        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val url = urlOf(q)
        val r = Http.fetchWithRetry(url, base() + "/")
        val first = parseCards(r.body, url)
        if (first.isNotEmpty() || page > 1) return first

        // ★ v41 — محرك الموقع مطابقة جزئية حرفية (قياس حي: «قسمة و
        //   نصيب» جزء من العنوان تجد العمل بينما «قسمة نصيب العروس»
        //   بإسقاط الواو صفر) — تقليص تدريجي بكلمات أقل يفيد المستخدم
        val words = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val ladder = ArrayList<String>(2)
        if (words.size > 2) ladder.add(words.take(2).joinToString(" "))
        if (words.size > 1) ladder.add(words.first())
        for (attempt in ladder) {
            val u = urlOf(attempt)
            val rr = runCatching {
                Http.fetchWithRetry(u, base() + "/")
            }.getOrNull() ?: continue
            val cards = parseCards(rr.body, u)
            if (cards.isNotEmpty()) return cards
        }
        return first
    }

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val r = Http.fetchWithRetry(item.url, base() + "/")
        val doc = Jsoup.parse(r.body, item.url)

        // شبكة الحلقات — كل زر يحمل مفتاحه الخاص
        val episodes = extractEpisodes(doc)

        // ★ v1.0.7 — مشغل kleeji الجديد: iframe البوابة /m3u8/?src={embed}
        val sources = extractKleejiSources(doc, item.url) + legacySources(doc)

        if (sources.isEmpty() && episodes.isEmpty()) {
            throw IllegalStateException(
                "الصفحة لا تحتوي مشغلاً ولا شبكة حلقات — جرّب فتح الحلقة من قائمة المسلسل"
            )
        }

        return DetailInfo(
            item = item,
            plot = plotOf(doc),
            posterUrl = posterOf(doc) ?: item.posterUrl,
            episodes = episodes,
            sources = sources,
            isSeries = episodes.isNotEmpty()
        )
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // ★ v1.0.7 — مصادر الموقع نوعان فقط من بعد إعادة القياس:
            // HLS = مشغل kleeji (رابط embed يُحل عبر API)،DIRECT = مصدر
            // مباشر قديم (احتياط — بوابة مرجع CDN القديمة).
            if (source.kind == SourceKind.HLS) resolveKleeji(source.url)
            else ResolvedLink(
                url = source.url,
                // بوابة CDN القديم: بدون هذا الهيدر يُقدَّم فيديو الخداع
                headers = mapOf("Referer" to (rules.referer ?: base() + "/")),
                mediaKind = MediaKind.MP4,
                ttlSeconds = null,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
        }

    // ---------- مشغل kleeji (v1.0.7) ----------

    /**
     * يحل مشغل kleeji إلى رابط m3u8 نهائي عبر POST /api/stream —
     * والتوكن مربوط بعنوان IP الطالب فالعملية تجري من جهاز المستخدم.
     * عند فشل الأصل نجرب المرآة المستخرجة من صفحة المشغل نفسها.
     */
    private fun resolveKleeji(embedUrl: String): ResolvedLink {
        val origin = runCatching {
            val u = URI(embedUrl)
            "${u.scheme}://${u.host}"
        }.getOrNull() ?: throw IllegalStateException("رابط مشغل علووي تالف — جرّب سيرفراً آخر")
        val filecode = embedUrl.substringAfter("/e/")
            .substringBefore('?').substringBefore('#').trim('/')
            .substringAfterLast('/')
        if (filecode.isBlank()) throw IllegalStateException("رابط مشغل علووي تالف — جرّب سيرفراً آخر")

        val first = runCatching { kleejiStream(origin, filecode) }.getOrNull()
        if (first != null) return first

        // مرآة المشغل — تُستخرج من صفحته عند تعذّر الأصل
        val mirror = runCatching {
            val page = Http.fetch("$origin/e/$filecode", referer = base() + "/").body
            Regex("""MIRROR\s*=\s*['"](https?://[^'"]+)['"]""").find(page)?.groupValues?.get(1)
        }.getOrNull()
        if (mirror != null && mirror != origin) {
            val second = runCatching { kleejiStream(mirror, filecode) }.getOrNull()
            if (second != null) {
                return second
            }
        }
        throw IllegalStateException("تعذر جلب رابط المشاهدة من مشغل علووي — جرّب سيرفراً آخر")
    }

    /** نداء API مشغل kleeji — يعيد الرابط النهائي أو null */
    private fun kleejiStream(origin: String, filecode: String): ResolvedLink? {
        val body = JSONObject()
            .put("filecode", filecode)
            .put("device", "Chrome")
            .put("codecs", JSONArray(listOf("avc1.64001f", "mp4a.40.2")))
            .toString()
        val r = Http.post(
            "$origin/api/stream", body,
            referer = "$origin/e/$filecode",
            origin = origin,
            contentType = "application/json; charset=utf-8"
        )
        if (!r.isOk) return null
        val obj = runCatching { JSONObject(r.body) }.getOrNull() ?: return null
        val stream = obj.optString("streaming_url").trim()
        if (!stream.startsWith("http")) return null
        // التوكن بصيغة {md5}-{expiry-epoch}-{ip}-{sig} — نستخرج الصلاحية
        val ttl = Regex("-(\\d{10,13})-").find(stream)?.groupValues?.get(1)?.toLongOrNull()
            ?.let { exp ->
                if (exp > 1_000_000_000_000L) (exp - System.currentTimeMillis()).coerceIn(60L, 14400L)
                else (exp - System.currentTimeMillis() / 1000).coerceIn(60L, 14400L)
            } ?: 3600L
        return ResolvedLink(
            url = stream,
            headers = emptyMap(), // بلا مرجع نهائياً — قياس: السلسلة كلها تعمل دونه
            mediaKind = MediaKind.HLS,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    // ---------- أدوات التحليل ----------

    /**
     * ★ v1.0.7 — استخراج مشغل kleeji من iframe البوابة:
     * /m3u8/?src={رابط embed}#{تلميح المسار الحقيقي}
     */
    private fun extractKleejiSources(doc: Document, pageUrl: String): List<VideoSource> {
        val out = LinkedHashMap<String, VideoSource>()
        for (ifr in doc.select("iframe[src*=\"/m3u8/\"]")) {
            val src = ifr.absUrl("src").ifBlank { ifr.attr("src") }
            if (src.isBlank()) continue
            // قيمة معامل src في رابط البوابة — قبل «#» (تلميح المسار الحقيقي)
            var embed = src.substringAfter("src=", "").substringBefore("#").substringBefore("&")
            if (!embed.startsWith("http")) {
                // احتياط: قد يرمَّز المعامل بالنسبة المئوية
                embed = runCatching { java.net.URLDecoder.decode(embed, "UTF-8") }.getOrDefault(embed)
            }
            if (!embed.startsWith("http")) continue
            val host = runCatching { URI(embed).host }.getOrNull() ?: continue
            if (out.containsKey(embed)) continue
            out[embed] = VideoSource(
                id = "alooy-kleeji-${embed.hashCode()}",
                label = "سيرفر — $host",
                quality = null,
                url = embed,
                kind = SourceKind.HLS // الحل النهائي m3u8 (يُحل عبر resolveKleeji)
            )
        }
        return out.values.toList()
    }

    /** المصادر المباشرة القديمة <source> — احتياط إن رجعت يوماً */
    private fun legacySources(doc: Document): List<VideoSource> =
        doc.select("source[src]")
            .map { it.absUrl("src") }
            .filter { it.isNotBlank() && !dummySource.containsMatchIn(it) }
            .distinct()
            .mapIndexed { i, u ->
                val host = runCatching { URI(u).host }.getOrNull() ?: ""
                VideoSource(
                    id = "alooy-$i",
                    label = "سيرفر ${i + 1} — $host",
                    quality = null,
                    url = u,
                    kind = SourceKind.DIRECT
                )
            }

    /** بطاقات div.movie-img — العنوان من div.movie-title الشقيق والصورة من data-src */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (box in doc.select("div.movie-img")) {
            val a = box.selectFirst("a[href*=\"/watch/\"]") ?: continue
            val href = a.absUrl("href").substringBefore("#")
            if (href.isBlank() || out.containsKey(href)) continue
            val img = box.selectFirst("img")
            val poster = img?.attr("abs:data-src")?.ifBlank { img.attr("abs:src") }
            val title = box.parent()?.selectFirst(".movie-title a")?.text()?.trim()
                ?.ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: continue
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = poster?.takeIf { it.isNotBlank() },
                type = ItemType.MOVIE // سيتضح كونها مسلسلاً من شبكة الحلقات في التفاصيل
            )
        }
        return out.values.toList()
    }

    private fun extractEpisodes(doc: Document): List<EpisodeRef> {
        val seen = LinkedHashMap<String, EpisodeRef>()
        for (a in doc.select("a.btn-ep[href*=\"key=\"]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (href.isBlank() || seen.containsKey(href)) continue
            val text = a.text().trim() // مثل Ep#1
            val num = Regex("(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
                ?: (seen.size + 1)
            seen[href] = EpisodeRef(
                number = num,
                label = text.ifBlank { "الحلقة $num" },
                url = href
            )
        }
        return seen.values.sortedBy { it.number }
    }

    private fun plotOf(doc: Document): String? =
        doc.selectFirst("meta[name=description]")?.attr("content")?.takeIf { it.isNotBlank() }

    private fun posterOf(doc: Document): String? =
        doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("video[poster]")?.attr("abs:poster")?.takeIf { it.isNotBlank() }
}
