package com.orcagold.core.data.sites.risto

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.extract.PackerUnpacker
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ★ السيرفر 6 — ristoanime.me (خليفة WITAnime الرسمي، أُعيد بناؤه بالكامل v2.3.5
 *   ثم أُصلح جذرياً v2.3.6 بعد سجل جهاز حقيقي — انبع تعليقات ★ v2.3.6).
 *
 * سلسلة ويت أنمي الحالية: witanime.you → witanime.com (CF) → witaanime.com
 * → **ristoanime.me** (WordPress بقالب TopAnime — بلا أي حماية تُذكر).
 *
 * البنية الحية المُقاسة بالكامل 2026-10-05 (كل نقطة أدناه مُتحقَّق منها):
 *  - الرئيسية: بطاقات div.MovieItem (حلقات جديدة) — ترقيم **?page=N**
 *    /series/ (قائمة الأنمي) و /movies/ — ترقيم **?offset=N**
 *    (قياس حاسم: /page/N/ القديمة لم تعد تُستخدم إطلاقاً!)
 *  - البطاقة: <a href> + .poster بخلفية style أو **data-style** +
 *    .quality + .title>h4 + .Episode (رقم الحلقة) + .ribbon
 *  - البحث: /?s={q} (صفحة واحدة بلا ترقيم — قياس)
 *  - صفحة المسلسل /series/{slug}: المواسم .SeasonsList li a[data-season]
 *    والحلقات المعروضة = الموسم النشط فقط؛ حلقات بقية المواسم عبر
 *    POST {base}/wp-content/themes/TopAnime/Ajaxt/Single/Episodes.php
 *    بجسد season={id} — (post_id يُتجاهل من الخادم! قياس: post_id خاطئ
 *    أو غائب → نفس النتيجة الصحيحة — يقي من كاش WP القديم في الصفحات)
 *  - صفحة الحلقة /{slug}-الحلقة-{N}/ → زر المشاهدة → {url}/watch
 *  - صفحة المشاهدة: ul#watch li[data-watch="{EMBED}"] — مضيفون:
 *    ristoanime.upns.online (مشغل الموقع نفسه) / vidmoly.org|.net /
 *    sendvid / uqload.vc / mp4upload / hgcloud.to / dhcplay.com / mega
 *
 * حل المضيفين (كلها روابط مباشرة حقيقية — لا WebView ولا تضمين):
 *  1) upns: GET api/v1/video?id={id} → هيكس AES-128-CBC (المفتاح والIV
 *     ثابتان مشتقان من location.protocol في مشغلهم — مُقاس حياً:
 *     key="kiemtienmua911ca", IV="1234567890oiuytr") → JSON فيه
 *     cfNative = HLS 1080p/720p عبر بروكسي upns بتوكنات k/kx جاهزة.
 *     ⚠ الرابط يعمل **بلا Referer** ويرفض مرجع ristoanime (403!).
 *  2) mp4upload: صفحة embed تحمل player.src({src:"https://a4…mp4"})
 *     نصاً — والملف المباشر يتطلب Referer mp4upload (عاري = 403).
 *  3) vidmoly: sources:[{ file:'https://…master.m3u8' }] بمفتاح غير
 *     مقتبس في JS صريح — عبور EmbedResolver بفك الحزمة (تحسّن regex).
 *  4) sendvid: <source src="https://videos*.sendvid.com/…mp4?validfrom..
 *     &validto.."> موقّع — MP4 مباشر بلا أي قيود مرجع.
 *  5) uqload.vc/e/{code}: POST /dl (op=embed,file_code,auto=1) → packer
 *     → jwplayer sources → m3u8 (توليد جديد بكل طلب — e=14400).
 *  6) StreamHG (hgcloud.to/dhcplay.com): نطاقات أمامية 452B تحوّل
 *     (JS مشوش) إلى خلفيات ثابتة — الخريطة المُقاسة: hgcloud.to →
 *     audinifer.com ، dhcplay.com → vibuxer.com — صفحة الخلفية packer
 *     يفك إلى links{"hls2":"…master.m3u8","hls3":"…master.txt"}
 *     (نفضل hls2 — m3u8 حقيقي؛ e=129600).
 *  7) mega/megaup/4shared/videa: لا روابط مباشرة أصلاً — تُستثنى من
 *     القائمة (سياسة v2.3.3: لا متصفح).
 */
object RistoAnimeSite : SiteModule {

    private const val TAG = "RISTO"

    override val id = "witanime" // نفس معرف السيرفر 6 القديم — تحديث فوق المثبت
    override val title = "51 · ريتو"
    override val tagline = "أنمي مترجم" // ★ v1.1.5 — حُذف «المشغل الرسمي…» بطلب المستخدم
    override val accentColor = 0xFFFF6A2B
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("eps", "أحدث الحلقات"),
        BrowseTab("series", "مسلسلات الأنمي"),
        BrowseTab("movies", "أفلام الأنمي"),
    )

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "ristoanime.cc" }).trimEnd('/')

    /** نقطة AJAX حلقات الموسم (season يكفي — post_id يتجاهله الخادم) */
    private fun ajaxEpisodesUrl(): String =
        base() + "/wp-content/themes/TopAnime/Ajaxt/Single/Episodes.php"

    /** معامل الموسم الاصطناعي في روابط المواسم */
    private const val SEASON_PARAM = "risto_season"

    // =====================================================================
    //  القوائم والبحث
    // =====================================================================

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val url = when (tabId) {
                "eps" -> if (page > 1) base() + "/?page=$page" else base() + "/"
                "series" -> if (page > 1) base() + "/series/?offset=$page" else base() + "/series/"
                "movies" -> if (page > 1) base() + "/movies/?offset=$page" else base() + "/movies/"
                else -> return@withContext emptyList()
            }
            val html = runCatching { Http.fetch(url, referer = base() + "/").body }
                .getOrDefault("")
            parseSectionPage(html, url).also {
                            }
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList() // بحث بلا ترقيم (قياس)
            val q = URLEncoder.encode(query, "UTF-8")
            val html = runCatching {
                Http.fetch(base() + "/?s=$q", referer = base() + "/").body
            }.getOrDefault("")
            parseSectionPage(html, base() + "/?s=$q").also {
                            }
        }

    // =====================================================================
    //  صفحة التفاصيل (عمل / حلقة / فيلم / موسم)
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val url = item.url
            // موسم اصطناعي ?risto_season={id} → AJAX حلقاته
            if (url.contains("$SEASON_PARAM=")) return@withContext seasonDetail(item)

            val html = Http.fetch(url, referer = base() + "/").body
            val doc = Jsoup.parse(html, url)

            when {
                isEpisodeUrl(url) -> episodeDetail(item, doc)
                url.contains("/series/") || doc.selectFirst(".SeasonsList li a[data-season]") != null ->
                    seriesDetail(item, doc)
                else -> movieDetail(item, doc) // صفحات الأفلام — نفس صفحة watch
            }
        }

    /** صفحة عمل: مواسم و/أو حلقات */
    private fun seriesDetail(item: CatalogItem, doc: Document): DetailInfo {
        val meta = readMeta(doc, item.url)

        // المواسم → روابط اصطناعية تُفتح كمسلسل (AJAX حلقات الموسم)
        val seasons = parseSeasons(doc, item.url)
        val episodes: List<EpisodeRef> = if (seasons.isNotEmpty()) {
            seasons
        } else {
            parseEpisodesList(doc)
        }
                return DetailInfo(
            item = item.copy(title = meta.title.ifBlank { item.title }, posterUrl = meta.poster ?: item.posterUrl),
            plot = meta.description,
            posterUrl = meta.poster,
            episodes = episodes,
            sources = emptyList(),
            isSeries = true
        )
    }

    /** موسم اصطناعي: POST AJAX → حلقات الموسم
     *  ★ v2.3.6 (السبب الجذري لفشل كل المواسم!): المرجع كان رابط المسلسل
     *    بالعربية الخام وOkHttp يرفض قيم الترويسات غير اللاتينية
     *    (IllegalArgumentException: Unexpected char 0x627) فيُطبَق الاستثناء
     *    قبل أي طلب شبكة ← صفر حلقات دائماً وبلا أي سطر POST-FORM في السجل!
     *    القياس الحي: البوابة تقبل POST بلا أي اعتبار للمرجع (مرجع نظيف = 200
     *    و26 حلقة لكيميتسو) — نرسل مرجع الجذر اللاتيني فقط. */
    private suspend fun seasonDetail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val seasonId = item.url.substringAfter("$SEASON_PARAM=", "")
                .substringBefore('&').trim()
            val resp = runCatching {
                Http.postForm(
                    ajaxEpisodesUrl(),
                    mapOf("season" to seasonId),
                    referer = base() + "/" // لاتيني فقط — لا عربية خام أبداً
                )
            }.getOrNull()
                        val episodes = resp?.takeIf { it.isOk }?.body?.takeIf { it.length > 30 }
                ?.let { parseEpisodesHtml(it) } ?: emptyList()
                        DetailInfo(
                item = item,
                plot = null,
                posterUrl = item.posterUrl,
                episodes = episodes,
                sources = emptyList(),
                isSeries = true
            )
        }

    /** صفحة حلقة: جلب صفحة السيرفرات {url}/watch */
    private suspend fun episodeDetail(item: CatalogItem, doc: Document): DetailInfo =
        withContext(Dispatchers.IO) {
            val meta = readMeta(doc, item.url)
            val watchHtml = fetchWatchHtml(item.url)
            var servers = parseWatchServers(watchHtml ?: "")
            // ملاذ نادر: صفحة تحمل iframes بنفسها
            if (servers.isEmpty() && watchHtml == null) servers = parseIframes(doc)
                        DetailInfo(
                item = item.copy(title = meta.title.ifBlank { item.title }, posterUrl = meta.poster ?: item.posterUrl),
                plot = meta.description,
                posterUrl = meta.poster,
                episodes = parseEpisodesList(doc), // حلقات الموسم نفسه للتنقل
                sources = servers,
                isSeries = false
            )
        }

    /** صفحة فيلم: نفس صفحة watch (فيلم-mononoke…/watch — قياس) */
    private suspend fun movieDetail(item: CatalogItem, doc: Document): DetailInfo =
        withContext(Dispatchers.IO) {
            val meta = readMeta(doc, item.url)
            val watchHtml = fetchWatchHtml(item.url)
            var servers = parseWatchServers(watchHtml ?: "")
            if (servers.isEmpty() && watchHtml == null) servers = parseIframes(doc)
                        DetailInfo(
                item = item.copy(title = meta.title.ifBlank { item.title }, posterUrl = meta.poster ?: item.posterUrl),
                plot = meta.description,
                posterUrl = meta.poster,
                episodes = emptyList(),
                sources = servers,
                isSeries = false
            )
        }

    private suspend fun fetchWatchHtml(episodeUrl: String): String? =
        runCatching {
            val r = Http.fetch(watchPageUrlFor(episodeUrl), referer = base() + "/")
            if (r.isOk && r.body.length > 1000) r.body else null
        }.getOrNull()

    // =====================================================================
    //  الحل — توجيه حسب المضيف إلى الروابط المباشرة
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val embed = source.url
            val host = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()
            
            when {
                host.endsWith("upns.online") -> resolveUpns(embed)

                host.contains("mp4upload.com") -> resolveMp4Upload(embed)

                host.contains("sendvid.com") -> resolveSendvid(embed)

                host.contains("uqload.") -> resolveUqload(embed)

                host == "hgcloud.to" || host == "dhcplay.com" -> resolveStreamHg(embed)

                host.contains("sibnet.ru") -> resolveSibnet(embed)

                host.contains("mega.nz") || host.contains("megaup.") ||
                    host.contains("4shared.com") || host.contains("videa.hu") ->
                    throw IllegalStateException("هذا المضيف لا يوفر رابطا مباشرا — جرّب سيرفرا آخر")

                else -> {
                    // vidmoly وبقية عائلات packer/dood/streamtape — الموزّع الموحد
                    val es = VideoSource(
                        id = source.id,
                        label = source.label,
                        quality = source.quality,
                        url = embed,
                        kind = EmbedResolver.kindOf(embed),
                        note = base() + "/"
                    )
                    EmbedResolver.resolve(es, base() + "/")
                }
            }
        }

    /**
     * مشغل ristoanime نفسه (upns):
     * GET api/v1/video?id={fragment} → هيكس AES-128-CBC → JSON → cfNative
     * (رابط HLS ببروكسي upns وتوكنات k/kx جاهزة — صلاحية ~3.5 ساعات).
     * ⚠ الرابط النهائي بلا Referer إطلاقاً (المرجع الأجنبي = 403!).
     */
    private fun resolveUpns(embedUrl: String): ResolvedLink {
        val id = embedUrl.substringAfter('#', "").substringBefore('&').trim()
        if (id.isBlank()) throw IllegalStateException("رابط مشغل ristoanime تالف")
        // ★★★ V1.0.8 — صيانة شاملة: عائلة upns هجرت api/v1/video كلياً
        //   (404 «Cannot GET» — قياس 2026-11-12) واستبدلته ببروتوكول
        //   /api/public/resolve?file1={hash} → JSON {ok, url} برابط
        //   الوسائط النهائي مباشرة. الجديد أولاً ثم القديم احتياطاً.
        val origin = runCatching {
            java.net.URI(embedUrl).let { it.scheme + "://" + it.host }
        }.getOrNull() ?: "https://ristoanime.upns.online"
        val v2 = runCatching {
            Http.fetch(
                "$origin/api/public/resolve?file1=" +
                    java.net.URLEncoder.encode(id, "UTF-8")
            )
        }.getOrNull()
        // ★ البروتوكول يرد 404 كرمز حالة حتى لردود JSON الصحيحة —
        //   نقرأ الجسد دائماً (وليس فقط عند 2xx).
        if (v2 != null && v2.body.trim().startsWith("{")) {
            val o2 = runCatching { JSONObject(v2.body.trim()) }.getOrNull()
            if (o2 != null) {
                val u2 = o2.optString("url").trim()
                if (u2.startsWith("http")) {
                    return ResolvedLink(
                        url = u2,
                        headers = mapOf(
                            "User-Agent" to Http.userAgent,
                            "Referer" to "$origin/"
                        ),
                        mediaKind = if (u2.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
                        ttlSeconds = 6 * 3600L,
                        resolvedAtEpochMs = System.currentTimeMillis(),
                        canSeek = true
                    )
                }
                if (o2.optString("error").contains("not found", ignoreCase = true)) {
                    throw IllegalStateException("هذا المقطع محذوف من مشغل ristoanime — جرّب سيرفرا آخر")
                }
            }
        }
        val api = "https://ristoanime.upns.online/api/v1/video?id=$id"
        val hex = runCatching { Http.fetch(api).body }.getOrNull() // بلا مرجع — الأفضل قياساً
        if (hex.isNullOrBlank() || !hex.trim().matches(Regex("[0-9a-fA-F]{64,}"))) {
            throw IllegalStateException("تعذر جلب بيانات مشغل ristoanime — جرّب سيرفرا آخر")
        }
        val json = decryptUpnsHex(hex.trim())
        val obj = runCatching { JSONObject(json) }.getOrNull()
            ?: throw IllegalStateException("تعذر فك تشفير مشغل ristoanime")
        val cf = obj.optString("cfNative").ifBlank { obj.optString("source") }
            // ★ v31 — مسح عميق: حمولات upns تختلف جغرافياً (قياس
            //   2026-10-20) — أي رابط وسائط تحت أي اسم حقل جديد
            .ifBlank {
                com.orcagold.core.extract.UpnsPayload.deepMediaLink(obj) ?: ""
            }
        if (cf.isBlank()) throw IllegalStateException("لا روابط في مشغل ristoanime — جرّب سيرفرا آخر")
        val ttl = obj.optJSONObject("pk")?.optLong("kx", 0L)?.let { kx ->
            (kx - System.currentTimeMillis() / 1000).coerceIn(60L, 14400L)
        } ?: 10800L
                return ResolvedLink(
            url = cf,
            // ★ v1.0.0 — قياس حي 2026-10-15 (kikansha S2): القوائم تقبل أي
            //   طلب، لكن القطع صارت على دومين منفصل يرفض العاري 403 ويرفض
            //   مرجع الموقع — ويقبل مرجع أصل المشغل upns حصراً (206 به فقط)
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to "https://ristoanime.upns.online/"
            ),
            mediaKind = if (cf.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** فك هيكس upns — AES-128-CBC بمفتاح وIV ثابتين (مُشتقان في مشغلهم من البروتوكول فقط — قياس حي) */
    private fun decryptUpnsHex(hex: String): String = runCatching {
        val key = SecretKeySpec("kiemtienmua911ca".toByteArray(Charsets.UTF_8), "AES")
        val iv = IvParameterSpec("1234567890oiuytr".toByteArray(Charsets.UTF_8))
        val data = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, key, iv)
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrDefault("")

    /** mp4upload — صفحة embed تحمل player.src بالرابط المباشر نصاً (قياس 2026-10-05)
     *  v2.3.6: كشف الملفات المحذوفة — الموقع يعيد جسداً 16 بايت
     *  «File was deleted» بلا أي مشغل (حالة حلقة مونستر 1) — رسالة واضحة
     *  بدل «تعذر الاستخراج» المبهمة. */
    private fun resolveMp4Upload(embedUrl: String): ResolvedLink {
        val page = Http.fetch(embedUrl, referer = base() + "/").body
        if (page.length < 200 || page.contains("File was deleted", true) ||
            page.contains("File Not Found", true)
        ) {
            throw IllegalStateException("الملف محذوف من mp4upload — جرّب سيرفرا آخر")
        }
        val m = Regex("""src\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""").find(page)
            ?: throw IllegalStateException("تعذر استخراج رابط mp4upload — جرّب سيرفرا آخر")
        val direct = m.groupValues[1]
                return ResolvedLink(
            url = direct,
            // الملف يتطلب مرجع mp4upload (العاري = 403)
            headers = mapOf(
                "Referer" to "https://www.mp4upload.com/",
                "User-Agent" to Http.userAgent
            ),
            mediaKind = MediaKind.MP4,
            ttlSeconds = 3600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** sendvid — <source src="…mp4?validfrom=..&validto=.."> موقّع ومباشر */
    private fun resolveSendvid(embedUrl: String): ResolvedLink {
        val page = Http.fetch(embedUrl, referer = base() + "/").body
        val m = Regex("""<source[^>]+src="(https?://[^"]+\.(?:mp4|mkv)[^"]*)"""").find(page)
            ?: Regex("""og:video[^>]+content="(https?://[^"]+)"""").find(page)
        val direct = m?.groupValues?.get(1)
            ?: throw IllegalStateException("تعذر استخراج رابط sendvid — جرّب سيرفرا آخر")
        val ttl = Regex("""validto=(\d+)""").find(direct)?.groupValues?.get(1)?.toLongOrNull()
            ?.let { (it - System.currentTimeMillis() / 1000).coerceIn(60L, 21600L) } ?: 10800L
                return ResolvedLink(
            url = direct,
            headers = mapOf("User-Agent" to Http.userAgent), // يقبل أي مرجع والعاري
            mediaKind = MediaKind.MP4,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /**
     * uqload — صيغتان حيّتان (قياس 2026-10-06):
     *  أ) uqload.vc/e/{code}?…  → POST /dl (op=embed) → packer → m3u8
     *  ب) uqload.ws/embed-{code}.html → صفحة XFileSharing بحزمة p,a,c,k
     *     تحمل jwplayer.setup({sources:[{file:"…master.m3u8…"}]}) نصاً —
     *     فك حزمة الصفحة نفسها يكشف الرابط (المسار القديم عبر /dl يعيد
     *     صفحة الموقع الرئيسية بلا أي مشغل!)
     * الرابط النهائي: بلا مرجع (قياس: العاري 200 والمرجع الأجنبي 403).
     */
    private fun resolveUqload(embedUrl: String): ResolvedLink {
        val host = runCatching { URI(embedUrl).let { "${it.scheme}://${it.host}" } }
            .getOrDefault("https://uqload.vc")
        val code = Regex("""/e/([A-Za-z0-9]+)""").find(embedUrl)?.groupValues?.get(1)
            ?: Regex("""/embed-([A-Za-z0-9]+)\.html""").find(embedUrl)?.groupValues?.get(1)
            ?: throw IllegalStateException("رابط uqload تالف")

        // (أ) مسار /e/ → POST /dl — مُقاس شغالاً على uqload.vc
        if (embedUrl.contains("/e/")) {
            runCatching {
                val resp = Http.postForm(
                    "$host/dl",
                    mapOf("op" to "embed", "file_code" to code, "auto" to "1", "referer" to ""),
                    referer = "$host/",
                    extraHeaders = mapOf("Origin" to host)
                )
                val unpacked = PackerUnpacker.unpackAll(resp.body)
                val fromDl = unpacked?.let { JwPlayerExtractor.grabMediaUrl(it) }
                    ?: JwPlayerExtractor.grabMediaUrl(resp.body)
                if (!fromDl.isNullOrBlank()) {
                                        return JwPlayerExtractor.toLink(fromDl, referer = null)
                }
            }
        }

        // (ب) صفحة التضمين نفسها (embed-{code}.html) — فك كل كتل الحزم فيها
        val page = Http.fetch(embedUrl, referer = base() + "/").body
        if (page.length < 200 || page.contains("File was deleted", true)) {
            throw IllegalStateException("الملف محذوف من uqload — جرّب سيرفرا آخر")
        }
        val combined = PackerUnpacker.unpackAllBlocks(page) ?: page
        val url = JwPlayerExtractor.grabMediaUrl(combined)
            ?: throw IllegalStateException("لا روابط في uqload — جرّب سيرفرا آخر")
                return JwPlayerExtractor.toLink(url, referer = null) // بلا مرجع — الأضمن قياساً
    }

    /**
     * StreamHG — نطاقات أمامية (hgcloud.to/dhcplay.com) بصفحات تحميل
     * 452B تشوّش JS؛ الخريطة الحية للخلفيات الحقيقية (قياس Playwright):
     *   hgcloud.to → audinifer.com | dhcplay.com → vibuxer.com
     * صفحة الخلفية packer → links{"hls2":"…m3u8","hls3":"…master.txt"}
     * نفضل hls2 (m3u8 حقيقي e=129600) وhls3 احتياطاً.
     */
    private val streamHgBackends = mapOf(
        "hgcloud.to" to "https://audinifer.com",
        "dhcplay.com" to "https://vibuxer.com",
    )

    private fun resolveStreamHg(embedUrl: String): ResolvedLink {
        val host = runCatching { URI(embedUrl).host?.lowercase() }.getOrNull().orEmpty()
        val backend = streamHgBackends[host]
            ?: throw IllegalStateException("سيرفر احتياطي غير معروف — جرّب سيرفرا آخر")
        val path = embedUrl.substringAfter(host) // /e/{id}.html
        val page = Http.fetch(backend + path, referer = base() + "/").body
        val unpacked = PackerUnpacker.unpackAll(page)
            ?: throw IllegalStateException("تعذر فك صفحة السيرفر الاحتياطي")
        // نستخرج كائن links بأنفسنا لنضمن أفضيلة hls2 على hls3
        val links = Regex(""""(hls\d)"\s*:\s*"(https?://[^"]+)"""")
            .findAll(unpacked).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val url = links.firstOrNull { it.first == "hls2" }?.second
            ?: links.firstOrNull { it.first == "hls3" }?.second
            ?: links.firstOrNull()?.second
            ?: JwPlayerExtractor.grabMediaUrl(unpacked)
            ?: throw IllegalStateException("لا روابط في السيرفر الاحتياطي")
                return JwPlayerExtractor.toLink(url, referer = null) // بلا مرجع (قياس: العاري 200)
    }

    /** sibnet — shell.php?videoid=N → og:video → mp4 مباشر (مع مرجع سِبنت)
     *  v2.3.6: قياس حي 2026-10-06 — سِبنت يعيد 403 حتى للصفحة الرئيسية من
     *  شبكات عديدة (حجب جغرافي) — رسالة واضحة بدل الاستخراج المبهم. */
    private fun resolveSibnet(embedUrl: String): ResolvedLink {
        val resp = Http.fetch(embedUrl, referer = base() + "/")
        if (resp.code == 403) {
            throw IllegalStateException("سِبنت يحجب الوصول من شبكتك — جرّب سيرفرا آخر")
        }
        val page = resp.body
        val m = Regex("""og:video(?::url)?[^>]+content="(https?://[^"]+)"""").find(page)
            ?: Regex(""""?file"?\s*[:=]\s*"(https?://[^"]+\.(?:mp4|mkv)[^"]*)"""").find(page)
        val direct = m?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("تعذر استخراج رابط sibnet — جرّب سيرفرا آخر")
                return ResolvedLink(
            url = direct,
            headers = mapOf(
                "Referer" to "https://${runCatching { URI(embedUrl).host }.getOrNull() ?: "video.sibnet.ru"}/",
                "User-Agent" to Http.userAgent
            ),
            mediaKind = MediaKind.MP4,
            ttlSeconds = 3600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    // =====================================================================
    //  تحليل الصفحات — مُستمد من محلل المستخدم مع تصحيحات القياس الحي
    // =====================================================================

    /** بطاقات MovieItem (+ SlideItem احتياطاً في الرئيسية) */
    private fun parseSectionPage(html: String, pageUrl: String): List<CatalogItem> {
        if (html.isBlank() || isChallengePage(html)) return emptyList()
        val doc: Document = Jsoup.parse(html, pageUrl)
        val items = mutableListOf<CatalogItem>()
        val seen = mutableSetOf<String>()

        for (card in doc.select("div.MovieItem")) {
            val a = card.selectFirst("a[href]") ?: continue
            val href = a.attr("abs:href").ifBlank { a.attr("href") }
            if (!href.startsWith("http") || !isRistoUrl(href)) continue
            if (isNavOrTaxonomy(href) || seen.contains(href)) continue

            val h4 = card.selectFirst(".title h4, h3, h4")
            var title = h4?.text()?.trim().orEmpty()
            if (title.isEmpty()) title = a.attr("title").trim()
            if (title.isEmpty()) title = deriveTitleFromSlug(href)
            if (title.length < 2) continue

            seen.add(href)
            items += CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = extractPosterFromStyle(card.selectFirst(".poster"))
                    ?: extractPosterFromStyle(card),
                type = kindFromUrl(href),
                note = card.selectFirst(".quality")?.text()?.trim()?.takeIf { it.length <= 12 }
            )
        }

        // بطاقات السلايدر في الرئيسية (روابط حلقات) — إن خلت القائمة
        if (items.size < 6) {
            for (slide in doc.select("div.SlideItem")) {
                val a = slide.selectFirst("a[href]") ?: continue
                val href = a.attr("abs:href").ifBlank { a.attr("href") }
                if (!href.startsWith("http") || !isRistoUrl(href)) continue
                if (isNavOrTaxonomy(href) || seen.contains(href)) continue
                var title = slide.selectFirst(".title")?.text()?.trim().orEmpty()
                if (title.isEmpty()) title = a.attr("title").trim()
                if (title.length < 2) continue
                seen.add(href)
                items += CatalogItem(
                    siteId = id,
                    title = cleanTitle(title),
                    url = href,
                    posterUrl = extractPosterFromStyle(slide),
                    type = kindFromUrl(href),
                )
            }
        }
        return items
    }

    /** سيرفرات صفحة watch: ul#watch li[data-watch] */
    private fun parseWatchServers(html: String): List<VideoSource> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html)
        val found = mutableListOf<Pair<String, String>>() // url → label
        val seen = mutableSetOf<String>()
        for (li in doc.select("ul#watch li[data-watch]")) {
            var src = li.attr("data-watch").trim()
            // ويت القديم كان يلصق .html بذيل روابط sibnet فتتعطل — نشطبها
            if (src.contains("sibnet.ru/shell.php?videoid=") && src.endsWith(".html")) {
                src = src.removeSuffix(".html")
            }
            if (!src.startsWith("http") || seen.contains(src)) continue
            if (src.contains("googletagmanager") || src.contains("doubleclick")) continue
            // محركات متصفح خالصة — لا روابط مباشرة مطلقاً (سياسة اللا-تضمين)
            if (Regex("""(mega\.nz|megaup\.net|4shared\.com|videa\.hu)""").containsMatchIn(src)) continue
            seen.add(src)
            var label = li.text().replace(Regex("^\\s*\\d+\\s*"), "").trim()
            if (label.isBlank()) label = "سيرفر ${found.size + 1}"
            found += src to label
        }
        // ترتيب الأولوية: مشغل الموقع → mp4upload → vidmoly → sendvid → uqload → StreamHG
        val ordered = found.sortedBy { (url, _) -> hostPriority(url) }
        val servers = ordered.mapIndexed { i, (url, label) ->
            VideoSource(
                id = "risto-${i + 1}",
                label = label,
                quality = null,
                url = url,
                kind = EmbedResolver.kindOf(url),
                note = base() + "/"
            )
        }
                return servers
    }

    private fun hostPriority(url: String): Int {
        val u = url.lowercase()
        return when {
            u.contains("upns.online") -> 0        // مشغل الموقع — HLS 1080p
            u.contains("mp4upload.com") -> 1     // MP4 مباشر
            u.contains("vidmoly") -> 2           // HLS
            u.contains("sendvid.com") -> 3       // MP4 موقّع
            u.contains("uqload.") -> 4           // HLS (بوساطة /dl)
            u.contains("hgcloud.to") || u.contains("dhcplay.com") -> 5 // StreamHG
            u.contains("sibnet.ru") -> 6
            else -> 9
        }
    }

    /** iframes مباشرة داخل الصفحة (ملاذ نادر) */
    private fun parseIframes(doc: Document): List<VideoSource> {
        val servers = mutableListOf<VideoSource>()
        val seen = mutableSetOf<String>()
        for (iframe in doc.select("iframe[src]")) {
            val src = iframe.attr("abs:src").trim()
            if (!src.startsWith("http") || seen.contains(src)) continue
            if (src.contains("googletagmanager") || src.contains("google-analytics") ||
                src.contains("disqus") || src.contains("facebook")
            ) continue
            if (Regex("""(mega\.nz|megaup\.net|4shared\.com|videa\.hu)""").containsMatchIn(src)) continue
            seen.add(src)
            servers += VideoSource(
                id = "risto-iframe-${servers.size + 1}",
                label = "سيرفر ${servers.size + 1}",
                url = src,
                kind = EmbedResolver.kindOf(src),
                note = base() + "/"
            )
        }
        return servers
    }

    /** المواسم: li a[data-season] → روابط اصطناعية /series/{slug}/?risto_season={id} */
    private fun parseSeasons(doc: Document, seriesUrl: String): List<EpisodeRef> {
        val seasons = mutableListOf<EpisodeRef>()
        val seen = mutableSetOf<String>()
        for (li in doc.select(".SeasonsList li")) {
            val a = li.selectFirst("a[data-season]") ?: continue
            val seasonId = a.attr("data-season").trim()
            if (seasonId.isEmpty() || seen.contains(seasonId)) continue
            seen.add(seasonId)
            val label = a.text().trim().ifEmpty { "الموسم ${seasons.size + 1}" }
            val base = seriesUrl.substringBefore("?").trimEnd('/')
            seasons += EpisodeRef(
                number = seasons.size + 1,
                label = label,
                url = "$base/?$SEASON_PARAM=$seasonId"
            )
        }
        return seasons
    }

    /** حلقات EpisodesList داخل صفحة (الموسم النشط) */
    private fun parseEpisodesList(doc: Document): List<EpisodeRef> =
        parseEpisodesHtml(doc.select(".EpisodesList").outerHtml())

    /** حلقات من HTML خام (صفحة أو استجابة AJAX): <a href>الحلقة <em>N</em></a>
     *  v2.3.6: أساس URI = جذر الموقع — استجابة AJAX قد تحمل روابط نسبية
     *  فتضيع بلا أساس (abs:href فارغ ولا يبدأ بـhttp فَيُهمل كل شيء).
     *  ★ v39 — الحلقة الأولى في هذا القالب رابطها هو سلاف المسلسل
     *  المجرد نفسه بلا «الحلقة-N» في المسار (قياس حي: karasu-wa-aruji-
     *  wo-erabanai/ = «الحلقة <em>1</em>» داخل EpisodesList) — كان
     *  يُهمل فتبدأ القائمة من الحلقة 2 دائماً. نقبله الآن فقط إذا:
     *  رقم الحلقة مصرّح بوسم <em>N</em> داخل الوصلة + نصها يذكر
     *  «الحلقة» — فلا تمرّ روابط التنقل ولا البطاقات الدخيلة. */
    private fun parseEpisodesHtml(html: String): List<EpisodeRef> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val eps = mutableListOf<EpisodeRef>()
        val seen = mutableSetOf<String>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").ifBlank { a.attr("href") }
            if (!href.startsWith("http") || !isRistoUrl(href)) continue
            val emMatch = Regex("<em>\\s*(\\d+)").find(a.outerHtml())
            if (!decodeSegment(href).contains("الحلقة")) {
                // رابط بلا «الحلقة» في مساره: يُقبل فقط بتصريح رقم صريح
                if (emMatch == null || !a.text().contains("الحلقة")) continue
            }
            if (seen.contains(href)) continue
            seen.add(href)
            val num = emMatch?.groupValues?.get(1)?.toIntOrNull()
                ?: numberFromText(a.text())
                ?: numberFromText(decodeSegment(href))
                ?: 9999
            eps += EpisodeRef(
                number = if (num in 1..9998) num else eps.size + 1,
                label = if (num in 1..9998) "الحلقة $num" else a.text().trim().ifEmpty { "حلقة" },
                url = href
            )
        }
        return eps.sortedBy { it.number }
    }

    /** بيانات og من صفحة العمل/الحلقة */
    private class Meta(val title: String, val description: String?, val poster: String?)

    private fun readMeta(doc: Document, url: String): Meta {
        // العنوان: og:title أولاً — h1 القالب يحمل شعار «RISTO»
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("title")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: deriveTitleFromSlug(url)
        // البوستر: .Poster img الحقيقي أولاً (og:image قد يعيد شعار الموقع)
        var poster: String? = doc.selectFirst(".Poster img, .InnerPoster img")?.let { img ->
            img.attr("abs:data-src").takeIf { it.isNotBlank() }
                ?: img.attr("abs:data-original").takeIf { it.isNotBlank() }
                ?: img.attr("abs:src").takeIf { it.isNotBlank() }
        }
        if (poster == null) poster = extractPosterFromStyle(doc.selectFirst(".singleCover .BG, .singleCover"))
        if (poster == null) poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        // ★★★ V1.0.99 — القصة الحقيقية من .StoryArea أولاً (قياس حي
        //   2026-11-25: karasu-wa-aruji — og:description يرد وصف الموقع
        //   بينما القصة الكاملة في <div class="StoryArea"><p>…)
        val description = doc.selectFirst(".StoryArea p")?.text()?.trim()?.takeIf { it.length > 20 }
            ?: doc.selectFirst(".StoryArea")?.text()?.trim()?.takeIf { it.length > 20 }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".TaxContent p, .SingleDetails p, .story, .description")?.text()?.trim()
        return Meta(cleanTitle(title).ifEmpty { title }, description, poster)
    }

    // =====================================================================
    //  أدوات مساعدة (من محلل المستخدم)
    // =====================================================================

    /** رابط صفحة السيرفرات لصفحة حلقة/فيلم: {url}/watch/ */
    fun watchPageUrlFor(episodeUrl: String): String =
        episodeUrl.trimEnd('/') + "/watch/"

    /** صفحة حلقة؟ — «الحلقة» في المسار (روابط ristoanime تحملها وسط الـslug!) */
    fun isEpisodeUrl(url: String): Boolean {
        val u = decodeSegment(url.lowercase())
        return u.contains("ristoanime") && u.contains("الحلقة")
    }

    /** رابط من عائلة risto (النطاق الحالي أو نطاقات witanime القديمة)؟ */
    fun isRistoUrl(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("ristoanime") || u.contains("witanime.") || u.contains("witaanime")
    }

    private fun decodeSegment(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun isNavOrTaxonomy(href: String): Boolean {
        // ★★★ V1.0.8 — صيانة شاملة: الموقع هاجر إلى ristoanime.cc
        //   (قياس 2026-11-12: .me يرد 301 إلى .cc) — كان القص حرفياً
        //   على «ristoanime.me/» فصار كل رابط على النطاق الجديد يُقرأ
        //   فارغاً (p.isEmpty() = true) فيُرفض كتنقّل/تصنيف فتصفر
        //   القوائم والبحث. القص الآن على مضيف القواعد الفعلي —
        //   أي نطاق حاضر أو قادم.
        val host = runCatching {
            java.net.URI(base()).host?.lowercase()
        }.getOrNull() ?: "ristoanime.cc"
        val p = href.lowercase().substringAfter("$host/", "/")
        return p.startsWith("category/") || p.startsWith("genre/") || p.startsWith("quality/") ||
            p.startsWith("release-year/") || p.startsWith("page/") || p.startsWith("wp-") ||
            p.startsWith("dmca") || p.startsWith("privacy") || p.startsWith("contactus") ||
            p.startsWith("filtering") || p.startsWith("time") || p.startsWith("views") ||
            p == "/" || p.isEmpty()
    }

    /** بوستر من خلفية CSS (style أو data-style) */
    private fun extractPosterFromStyle(el: Element?): String? {
        if (el == null) return null
        val style = el.attr("style") + " " + el.attr("data-style")
        val m = Regex("""url\((['"]?)([^)'"]+)\1\)""").find(style) ?: return null
        return m.groupValues[2].trim().takeIf { it.startsWith("http") }
    }

    private fun kindFromUrl(url: String): ItemType {
        val decoded = decodeSegment(url)
        return when {
            decoded.contains("الحلقة") -> ItemType.EPISODE
            url.contains("/series/") -> ItemType.SERIES
            decoded.contains("فيلم") -> ItemType.MOVIE
            else -> ItemType.SERIES
        }
    }

    /** عنوان تقريبي من slug */
    private fun deriveTitleFromSlug(url: String): String {
        val slug = decodeSegment(url.substringBefore("?").trimEnd('/').substringAfterLast('/'))
        return slug.split('-', ' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { w ->
                when {
                    w.equals("انمي", true) || w.equals("مسلسل", true) || w.equals("فيلم", true) -> ""
                    w.length <= 2 -> w.uppercase()
                    else -> w.replaceFirstChar { it.uppercase() }
                }
            }
            .trim()
            .takeIf { it.length >= 2 }
            ?: "بدون عنوان"
    }

    private fun cleanTitle(raw: String): String {
        var t = raw.trim()
        t = Regex("^\\s*(?:انمي|أنمي|فيلم|مسلسل|مشاهدة|تحميل)\\s+").replace(t, "")
        t = Regex("\\s+مترجم(?:ة)?\\s+(?:اون|أون)\\s*لاين\\s*$").replace(t, "")
        t = Regex("\\s+\\|\\s*RistoAnime.*$").replace(t, "")
        return t.trim().ifEmpty { raw.trim() }
    }

    private fun numberFromText(text: String): Int? {
        Regex("(?:الحلقة|حلقة|episode|ep)[\\s-]*(\\d{1,4})").find(text)
            ?.groupValues?.get(1)?.let { return it.toIntOrNull() }
        return null
    }

    /** كشف صفحات تحدي Cloudflare (احتياط — النطاق الحالي مكشوف عادةً) */
    fun isChallengePage(html: String): Boolean {
        if (html.length > 50_000) return false
        val l = html.lowercase()
        return l.contains("just a moment") || l.contains("cf-challenge") ||
            l.contains("checking your browser") || l.contains("one moment, please")
    }
}
