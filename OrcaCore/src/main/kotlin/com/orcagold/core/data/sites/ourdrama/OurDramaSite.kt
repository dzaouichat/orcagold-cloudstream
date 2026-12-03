package com.orcagold.core.data.sites.ourdrama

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.53 — طلب المستخدم 2026-11-20: «ضف هذا المصدر
 *   https://www.b.ourdrama.me/» — اور دراما (المصدر 47): دراما
 *   آسيوية مترجمة (كورية/يابانية/صينية) — محرك scriptsia مخصص.
 *   قياس حي كامل قبل التنفيذ (2026-11-20):
 *
 *   1) الكتالوج: /movies و/series (HTML grids: .post-movie) +
 *      ترقيم /movies?page=N · رابط العمل /serie/{slug} أو
 *      /movie/{slug} والحلقة /episode/{slug} (الصفحة الرئيسية
 *      تعرض episode-movie-grid للحلقات الجديدة).
 *
 *   2) البحث: POST لا يعمل — الموقع Laravel AJAX مع CSRF:
 *      كل صفحة تحمل name="_token" value="{t}".
 *
 *   3) السيرفرات: أزرار .getplay data-code="{serie-id}-{sig}:{hash}"
 *      تُحل عبر POST /ajax-request مع الهيدر X-CSRF-TOKEN:
 *        _token من الصفحة (نفس الجلسة) + action=iframe_server
 *        → {status:true, codeplay:"<iframe src=…>"}
 *      السيرفرات: ok.ru (embed مباشر) + EarnVids (ourdrama.cc/v/)
 *      + Rp2 + Sh37 (abyssplayer).
 *
 *   4) بث EarnVids (VidHide): صفحة /v/{code} تحتوي jwplayer
 *      مخلوطة p.a.c.k.e.r eval — فكّها يكشف q = {file|direct}
 *      بـ m3u8 موقّع كامل (480/720/1080p) على CDN VidHide
 *      (قياس حي: master 200 بلا مرجع بعد فك الحزمة).
 */
object OurDramaSite : SiteModule {

    override val id = "ourdrama"
    override val title = "30 · اور دراما"
    override val tagline = "دراما آسيوية مترجمة — كوري وياباني وصيني"
    override val accentColor = 0xFF7A5CFFL

    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("newepisode", "أحدث الحلقات"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + (rules.domain.ifBlank { "www.b.ourdrama.me" })

    /** حد أقصى احترازي للحلقات في عمل واحد */
    private const val MAX_EPISODES = 400

    // ═══════════════════════════════════════════════════════════
    // الكتالوج — HTML grids + ترقيم ?page=N
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val path = when (tabId) {
                "movies" -> "/movies"
                "series" -> "/series"
                "newepisode" -> "/newepisode"
                else -> return@withContext emptyList()
            }
            val url = "${base()}$path" + if (page > 1) "?page=$page" else ""
            val r = runCatching { Http.fetchWithRetry(url, referer = "${base()}/") }.getOrNull()
                ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            parseGrid(r.body, url)
        }

    /**
     * شبكة العناصر — ★ v54: المحرك يستخدم صنفين مختلفين (رصد حي):
     * صفحة /series → بطاقات .post-movie (تعمل)، بينما /movies و
     * /newepisode → بطاقات .postmovie (بلا شرطة!) ولذلك رجعتا صفر
     * عنصر — نضيف المحددين معاً + .postmovie-thumb-bg للصورة.
     */
    private fun parseGrid(html: String, pageUrl: String): List<CatalogItem> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()
        for (card in doc.select(".post-movie, .postmovie, .series-pro")) {
            val a = card.selectFirst("a[href]") ?: continue
            val href = a.absUrl("href").substringBefore('#').substringBefore('?')
            if (href.isBlank() || out.containsKey(href)) continue
            val title = card.selectFirst("img")?.attr("alt")?.trim()
                ?.ifBlank { a.attr("title").trim() }
                ?: a.text().trim()
            if (title.isBlank()) continue
            val img = card.selectFirst("img")?.let { im ->
                (im.attr("data-src").ifBlank { im.attr("src") }).trim().let {
                    if (it.startsWith("http")) it else null
                }
            }
            val isEpisode = href.contains("/episode/")
            out[href] = CatalogItem(
                siteId = id,
                title = title,
                url = href,
                posterUrl = img,
                type = if (isEpisode) ItemType.EPISODE else ItemType.MOVIE
            )
            if (out.size >= 60) break
        }
        return out.values.toList()
    }

    // ═══════════════════════════════════════════════════════════
    // البحث — صفحة البحث ?s= (نفس قالب grids)
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            // المحرك يعرض بحثاً عبر ?s= على نفس قالب القوائم:
            val url = "${base()}/?s=" + java.net.URLEncoder.encode(q, "UTF-8")
            val r = runCatching { Http.fetchWithRetry(url, referer = "${base()}/") }.getOrNull()
                ?: return@withContext emptyList()
            if (!r.isOk) return@withContext emptyList()
            // الشبكة نفسها؛ وإن كانت فارغة نجرّب بحث المحرك الأساسي /search/{q}:
            var res = parseGrid(r.body, url)
            if (res.isEmpty()) {
                val url2 = "${base()}/search/" + java.net.URLEncoder.encode(q, "UTF-8")
                val r2 = runCatching { Http.fetchWithRetry(url2, referer = "${base()}/") }.getOrNull()
                if (r2 != null && r2.isOk) res = parseGrid(r2.body, url2)
            }
            res
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — الحلقات من loop-episode + السيرفرات من .getplay
    // ★ v54: صفحة المسلسل /serie لا تحمل سيرفرات أصلاً (رصد حي:
    // «8 حلقات · 0 سيرفر») — السيرفرات على صفحة الحلقة نفسها.
    // للعمل متعدد الحلقات نجلب صفحة أول حلقة (أصغر رقم) ونستخرج
    // سيرفراتها نيابة عن العمل؛ ولصفحة الحلقة نأخذ سيرفراتها مباشرة.
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val r = Http.fetchWithRetry(item.url, referer = "${base()}/")
            if (!r.isOk) {
                throw IllegalStateException("تعذر جلب صفحة العمل من اور دراما — أعد المحاولة")
            }
            val html = r.body
            val doc = Jsoup.parse(html, item.url)

            // 1) الحلقات: بطاقات loop-episode بعناوين «الحلقة N» — نرتب
            //    بالرقم تصاعدياً (الموقع يعرضها تنازلياً):
            val episodes = ArrayList<EpisodeRef>()
            val epLinks = LinkedHashMap<String, String>() // url → title
            for (a in doc.select("a[href*=\"/episode/\"]")) {
                val href = a.absUrl("href").substringBefore('#').substringBefore('?')
                if (href.isBlank() || epLinks.containsKey(href)) continue
                val t = a.text().trim().ifBlank { a.attr("title").trim() }
                epLinks[href] = t
            }
            var idx = 0
            for ((href, t) in epLinks) {
                if (episodes.size >= MAX_EPISODES) break
                idx++
                val num = Regex("الحلقة\\s*(\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""[\\/](?:الحلقة|EP?)[-_ ]?(\d{1,3})""").find(href)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    ?: idx
                episodes += EpisodeRef(
                    number = num,
                    label = t.ifBlank { "الحلقة $num" },
                    url = href
                )
            }
            episodes.sortBy { it.number }

            // 2) السيرفرات من هذه الصفحة إن وُجدت (صفحة حلقة):
            var sources = extractServers(html)
            var serverFrom = item.url
            var serverHtml = html

            // 3) ★ v54 — مسلسل بلا سيرفرات على صفحته: اسحب سيرفرات
            //    أول حلقة (الأقدم رقماً) نيابة عن العمل:
            if (sources.isEmpty() && episodes.isNotEmpty()) {
                val firstEp = episodes.first()
                Diag.i(Diag.Cat.PARSE, id,
                    "صفحة المسلسل بلا سيرفرات ← جلب سيرفرات ${firstEp.label} نيابةً")
                val er = runCatching {
                    Http.fetchWithRetry(firstEp.url, referer = "${base()}/")
                }.getOrNull()
                if (er != null && er.isOk) {
                    val eps = extractServers(er.body)
                    if (eps.isNotEmpty()) {
                        sources = eps
                        serverFrom = firstEp.url
                        serverHtml = er.body
                    }
                }
            }

            // ★★★ V1.0.67 — فيلم بلا سيرفرات على صفحته (سجل المستخدم
            //   sqpvrcx 19:04:13: «فيلم مانتيس» فشل رغم 200): صفحة
            //   /movie نفسها معرض وصف فقط — السيرفرات في صفحة المشاهدة
            //   المقيسة حياً: /movie/watch/{slug} (رابط داخل بطاقة
            //   أجزاء الفيلم parts-movies). نتبعها ونستخرج منها.
            if (sources.isEmpty() && episodes.isEmpty()) {
                val watchHref = doc.selectFirst("a[href*=\"/movie/watch/\"]")
                    ?.absUrl("href")?.substringBefore('#')?.takeIf { it.startsWith("http") }
                if (!watchHref.isNullOrBlank()) {
                    Diag.i(Diag.Cat.PARSE, id,
                        "صفحة الفيلم بلا سيرفرات ← جلب صفحة المشاهدة نيابةً")
                    val wr = runCatching {
                        Http.fetchWithRetry(watchHref, referer = "${base()}/")
                    }.getOrNull()
                    if (wr != null && wr.isOk) {
                        val ws = extractServers(wr.body)
                        if (ws.isNotEmpty()) {
                            sources = ws
                            serverFrom = watchHref
                            serverHtml = wr.body
                        }
                    }
                }
            }

            if (sources.isEmpty()) {
                throw IllegalStateException(
                    "لم نجد سيرفرات مشاهدة لهذا العمل في اور دراما — جرّب عملاً آخر"
                )
            }

            val plot = doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
            val poster = doc.selectFirst("meta[property=og:image]")
                ?.attr("content")?.trim()?.takeIf { it.startsWith("http") }
                ?: item.posterUrl

            // ★★★ V1.0.67 — التوكن: صفحات الأعمال المقيسة حياً قد لا
            //   تحمل أي نموذج _token (صفحة المشاهدة للفيلم مثلاً) —
            //   التوكن الحقيقي لأياكس /ajax-request هو كوكي XSRF-TOKEN
            //   (Laravel يوقّعه في الجلسة — قياس حي 2026-11-21: نفس
            //   الجلسة التي جلبت الصفحة قبلّت POST ترويسة X-XSRF-TOKEN
            //   بقيمته من الكوكي بينما رفضت X-CSRF-TOKEN بقيمة _token).
            //   نمرر الصفحة صاحبة السيرفرات نفسها (serverHtml) بدل
            //   إعادة جلب serverFrom (كان يفتح صفحة جديدة بشيفرة
            //   أكواد مختلفة عن الجلسة → «CSRF token mismatch»).
            val effectiveToken = csrfTokenOf(serverHtml)
            val withToken: List<VideoSource> = if (effectiveToken.isNotBlank()) {
                sources.map { s -> s.copy(id = "${s.id}§$effectiveToken") }
            } else sources

            DetailInfo(
                item = item.copy(
                    type = if (episodes.size > 1) ItemType.SERIES else ItemType.MOVIE
                ),
                plot = plot,
                posterUrl = poster,
                episodes = episodes,
                sources = withToken,
                isSeries = episodes.size > 1
            )
        }

    /**
     * استخراج السيرفرات من صفحة (حلقة أو مسلسل): أزرار .getplay
     * تحمل data-code والملصق من النص الداخلي.
     */
    private fun extractServers(html: String): List<VideoSource> {
        val doc = Jsoup.parse(html)
        val out = ArrayList<VideoSource>()
        for (li in doc.select(".getplay")) {
            val code = li.attr("data-code").trim()
            if (code.isBlank()) continue
            val label = li.selectFirst("a")?.text()?.trim()?.ifBlank { "سيرفر" } ?: continue
            out += VideoSource(
                id = "ourdrama-${code.hashCode()}",
                label = "اور دراما · $label",
                quality = "HD",
                url = code, // نمرر data-code نفسه (يُحل في resolve)
                kind = SourceKind.WEBVIEW, // نموّه: الحل عبر AJAX
                priority = 0
            )
        }
        return out
    }

    /** _token من أي نموذج في الصفحة (Laravel CSRF) */
    private fun csrfTokenOf(html: String): String =
        Regex("""name=["']_token["']\s+value=["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)?.trim() ?: ""

    // ═══════════════════════════════════════════════════════════
    // الحل — POST /ajax-request بCSRF من الهيدر → iframe → بث
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            // المعرّف المركّب {id}§{token} — نفكّه:
            val parts = source.id.split("§")
            val code = source.url
            val token = parts.getOrNull(1) ?: ""
            if (code.isBlank()) {
                throw IllegalStateException("سيرفر اور دراما تالف — جرّب سيرفراً آخر")
            }
            // ★★★ V1.0.67 — التوكن الصحيح (قياس حي 2026-11-21):
            //   Laravel هنا يقبل كوكي XSRF-TOKEN نفسه في ترويسة
            //   X-XSRF-TOKEN — وقيمة _token من النموذج تُرفض
            //   («CSRF token mismatch») لأن أياكس-Request مستضاف
            //   عن نموذج الصفحة. نقرأ الكوكي من مخزن جلسة العميل
            //   (نفس الجلسة التي جلبت صفحة السيرفرات) ونسقله بالاسم
            //   المطلوب، وسقوطاً نستعمل _token النموذجي.
            val xsrfCookie = Http.cookieValue("${base()}/ajax-request", "XSRF-TOKEN")
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: ""
            val csrfHeader = xsrfCookie.ifBlank { token }
            if (csrfHeader.isBlank()) {
                throw IllegalStateException("انتهت جلسة اور دراما — افتح صفحة العمل ثم جرّب مجدداً")
            }
            // 1) POST ajax-request مع ترويسة CSRF الصحيحة:
            val body = "action=iframe_server&code=" + java.net.URLEncoder.encode(code, "UTF-8")
            val r = Http.post(
                "${base()}/ajax-request", body,
                referer = "${base()}/",
                origin = base(),
                contentType = "application/x-www-form-urlencoded",
                extraHeaders = mapOf(
                    "X-XSRF-TOKEN" to csrfHeader,
                    "X-Requested-With" to "XMLHttpRequest"
                )
            )
            if (!r.isOk) {
                throw IllegalStateException("تعذر الاتصال بسيرفر اور دراما — أعد المحاولة")
            }
            var obj = runCatching { JSONObject(r.body) }.getOrNull()
                ?: throw IllegalStateException("رد اور دراما غير مفهوم — جرّب سيرفراً آخر")
            // ★ V1.0.67 — إن رُفض التوكن نجرّب الصيغة الأخرى للكوكي
            //   (URL-encoded مقابل المفكوك — OkHttp يخزن ما أرسله الخادم)
            if (!obj.optBoolean("status", false) && xsrfCookie.isNotBlank()) {
                val alt = if (csrfHeader == xsrfCookie) java.net.URLDecoder.decode(xsrfCookie, "UTF-8")
                    else java.net.URLEncoder.encode(xsrfCookie, "UTF-8")
                if (alt.isNotBlank() && alt != csrfHeader) {
                    val r2 = Http.post(
                        "${base()}/ajax-request", body,
                        referer = "${base()}/",
                        origin = base(),
                        contentType = "application/x-www-form-urlencoded",
                        extraHeaders = mapOf(
                            "X-XSRF-TOKEN" to alt,
                            "X-Requested-With" to "XMLHttpRequest"
                        )
                    )
                    val o2 = runCatching { JSONObject(r2.body) }.getOrNull()
                    if (o2 != null && o2.optBoolean("status", false)) obj = o2
                }
            }
            if (!obj.optBoolean("status", false)) {
                throw IllegalStateException(
                    "رفض اور دراما هذه الجلسة (CSRF) — افتح صفحة العمل ثم أعد المحاولة"
                )
            }
            val codeplay = obj.optString("codeplay")
            val iframeSrc = Regex("""src=["']([^"']+)["']""")
                .find(codeplay)?.groupValues?.get(1)?.trim()
                ?: throw IllegalStateException("سيرفر اور دراما بلا مشغل — جرّب سيرفراً آخر")
            // 2) ok.ru م مباشر — iframe قابل للعرض:
            if (iframeSrc.contains("ok.ru") || iframeSrc.contains("ok.")) {
                val link = ResolvedLink(
                    url = iframeSrc,
                    headers = mapOf("User-Agent" to Http.userAgent),
                    mediaKind = MediaKind.OTHER,
                    ttlSeconds = 3600L,
                    resolvedAtEpochMs = System.currentTimeMillis(),
                    canSeek = true
                )
                Diag.i(Diag.Cat.VIDEO, id, "حُلّ ok.ru عبر اور دراما", iframeSrc)
                return@withContext link
            }
            // 3) صفحة VidHide/EarnVids (/v/{code}) — فك حزمة jwplayer:
            val m3u8 = resolveVidHide(iframeSrc)
                ?: throw IllegalStateException(
                    "تعذر فك بث هذا السيرفر من اور دراما — جرّب سيرفراً آخر (ok.ru)"
                )
            val link = ResolvedLink(
                url = m3u8,
                headers = mapOf(
                    "User-Agent" to Http.userAgent,
                    "Referer" to iframeSrc.substringBefore("/v/") + "/"
                ),
                mediaKind = MediaKind.HLS,
                ttlSeconds = 3600L,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
            Diag.i(Diag.Cat.VIDEO, id, "حُلّ VidHide ← m3u8", m3u8.take(120))
            link
        }

    /**
     * فك حزمة jwplayer (p.a.c.k.e.r) من صفحة VidHide:
     * يكشف q={"file":"https://…m3u8?…"} أو {"direct":…} — نعيد
     * رابط m3u8 الكامل الموقّع.
     */
    private suspend fun resolveVidHide(iframeSrc: String): String? {
        val r = runCatching {
            Http.fetchWithRetry(
                iframeSrc,
                referer = "${base()}/",
                extraHeaders = mapOf("Referer" to "${base()}/")
            )
        }.getOrNull() ?: return null
        if (!r.isOk) return null
        val html = r.body
        // 1) رابط مباشر أحياناً في q:
        Regex(""""(file|direct)"\s*:\s*"(https?://[^"]+\.m3u8[^"]*)"""")
            .find(html)?.let { m -> return m.groupValues[2] }
        // 2) حزمة eval — فكها:
        val packed = findPacked(html) ?: return null
        val unpacked = unpackJs(packed) ?: return null
        for (key in listOf("file", "direct", "hls2", "hls3", "hls4")) {
            Regex(""""$key"\s*:\s*"(https?://[^"]+)"""")
                .find(unpacked)?.let { m -> return m.groupValues[1] }
        }
        return null
    }

    /** موقع eval(function(p,a,c,k,e,d) في HTML */
    private fun findPacked(html: String): String? {
        val i = html.indexOf("eval(function(p,a,c,k,e,d)")
        if (i < 0) return null
        val j = html.indexOf(".split('|'))", i)
        if (j < 0) return null
        return html.substring(i, j + ".split('|'))".length)
    }

    /** فك حزمة p.a.c.k.e.r القياسية (نسخة JVM من كود المتصفح) */
    private fun unpackJs(code: String): String? = runCatching {
        // eval(FN('p',a,c,'k'.split('|'))) — نفك الوسائط يدوياً:
        val tupleIdx = code.indexOf("}('")
        require(tupleIdx > 0) { "no tuple" }
        val pStart = tupleIdx + 2
        // نهاية سلسلة p:
        var j = pStart
        while (j < code.length) {
            if (code[j] == '\\') { j += 2; continue }
            if (code[j] == '\'') break
            j++
        }
        val p = code.substring(pStart + 1, j)
        // ثم ,a,c,'k…'.split('|')
        val rest = code.substring(j + 1)
        val m = Regex("""^,(\d+),(\d+),'([\s\S]*)'\.split\('\|'\)""").find(rest)
            ?: return null
        val a = m.groupValues[1].toInt()
        val c = m.groupValues[2].toInt()
        val k = m.groupValues[3].split("|")
        val charset = "0123456789abcdefghijklmnopqrstuvwxyz"
        fun b36(n: Int): String {
            if (n == 0) return "0"
            var v = n; var s = ""
            while (v > 0) { s = charset[v % a] + s; v /= a }
            return s
        }
        // الاستبدال التسلسلي من الأعلى إلى الأسفل (دلالة packer):
        var out = p
        for (idx in c - 1 downTo 0) {
            if (idx >= k.size || k[idx].isEmpty()) continue
            val token = Regex.escape(b36(idx))
            out = Regex("""\b$token\b""").replace(out) { k[idx] }
        }
        out
    }.getOrNull()
}
