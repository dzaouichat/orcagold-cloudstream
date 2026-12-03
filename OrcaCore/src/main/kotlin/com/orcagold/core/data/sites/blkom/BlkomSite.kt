package com.orcagold.core.data.sites.blkom

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.SourceKind
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.1 (إعادة بناء V1.0.2) — المصدر 36: بلكوم — www.blkom.com
 *
 * أنمي بالكوم: أكبر مكتبة أنمي عربية مترجمة (مسلسلات + أفلام + أوفا/أونا).
 *
 * ═════════════════════════════════════════════════════════════════
 *  التحدي: كل نقاط النهاية خلف Cloudflare صارم (403 «لحظة…» لأي
 *  عميل بلا جافاسكربت حقيقي) — قياس مختبري مباشر 2026-11-11:
 *  الصفحة الرئيسية و/anime-list و/watch وواجهة api.blkom.com كلها
 *  ترد صفحة التحدي للجلب المباشر.
 *
 *  آلية العبور (نفس درس ويت أنمي v80):
 *   1) تسخين جلسة واحدة عبر المتصفح الخفي (WebView حقيقي بجافاسكربت
 *      كامل) يحل التحدي ويثبّت cf_clearance في مخزن كوكيز النظام،
 *      ويحصد WebViewFetch هوية المضيف (UA + كوكيز) لطبقة Http.
 *   2) بعد التسخين: كل الطلبات تمضي مباشرة عبر OkHttp بسرعة كاملة
 *      — صفوف الرئيسية الستة تعمل بالتوازي ولا تنتظر سوى أول تسخين.
 *   3) جلسة التسخين مشتركة بقفل Mutex: الصفوف المتوازية الستة تنتظر
 *      تسخيناً واحداً فقط ثم تنطلق جميعها (هذا يصلح «مهلة الـ45ث»
 *      التي كان يسببها تحدي مستقل لكل صف).
 *   4) انتهاء صلاحية الجلسة بعد 20 دقيقة (cf_clearance يعيش عادة
 *      ~30 دقيقة) — أول طلب بعدها يعيد التسخين مرة واحدة.
 *
 *  البنية (من الامتداد المرجعي AnimeBlkom لـCloudStream + فهرسة
 *  جوجل الحية لصفحات blkom.com):
 *   • القوائم:  /anime-list?sort_by=created_at&sort_dir=desc&page=N
 *               /anime-list?sort_by=rate&sort_dir=desc&page=N
 *               /anime-list?states=finished&page=N
 *               /anime-list?genres={g}&page=N (action/adventure/comedy…)
 *   • البحث:    /search?query={q}
 *   • بطاقة:    div.content-inner → div.poster a (الرابط) +
 *               div.name a (الاسم) + div.poster img[data-original] +
 *               div[title="سنة الانتاج"] + div[title="النوع"]
 *   • العمل:    /anime/{slug} — القصة .story p، الحلقات .episode-link
 *   • المشاهدة: /watch/{slug}/{N} — السيرفرات div.item a[data-src]:
 *               سيرفر «Blkom» ذاتي بوسوم <source src res> (MP4 مباشر
 *               بجودات)، وسيرفر animetitans.net (m3u8 من سكربت
 *               source:)، وروابط تحميل .panel .panel-body a.
 *   • المحلّل متعدد الطبقات: كل محدد له بدائل مرتّبة + طبقة إنقاذ
 *     أخيرة تجمع كل a[href*="/anime/"] — ولو صفر البطاقات سُجّل
 *     تشخيص كامل بمقتطف HTML (درس النسخة السابقة: صفوف تُحلّل إلى
 *     صفر بلا أي أثر تشخيصي).
 * ═════════════════════════════════════════════════════════════════
 */
object BlkomSite : SiteModule {

    override val id = "blkom"
    override val title = "47 · بلكوم"
    override val tagline = "بلكوم — أنمي مترجم وأفلام وأوفا"
    override val accentColor = 0xFF00B8D9

    // ★★★ V1.0.1 — فئة الأنمي: آخر كتلة في شاشة المصادر
    override val category = SiteCategory.ANIME

    private val rules get() =
        RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "www.blkom.com" }).trimEnd('/')

    /** أقصى عدد بطاقات في القائمة الواحدة */
    private const val MAX_CARDS = 40

    // ═══════════════════════════════════════════════════════════
    //  التبويبات الستة (نقاط النهاية من الامتداد المرجعي وفهرسة
    //  جوجل الحية — كلها على نفس مسار /anime-list)
    // ═══════════════════════════════════════════════════════════
    override val browseTabs = listOf(
        BrowseTab("latest", "آخر الإضافات"),
        BrowseTab("rated", "الأعلى تقييماً"),
        BrowseTab("finished", "مكتملة"),
        BrowseTab("action", "أكشن"),
        BrowseTab("adventure", "مغامرات"),
        BrowseTab("comedy", "كوميدي")
    )

    private fun tabPath(tabId: String, page: Int): String? = when (tabId) {
        "latest" -> "/anime-list?sort_by=created_at&sort_dir=desc&page=$page"
        "rated" -> "/anime-list?sort_by=rate&sort_dir=desc&page=$page"
        "finished" -> "/anime-list?states=finished&page=$page"
        "action" -> "/anime-list?genres=action&page=$page"
        "adventure" -> "/anime-list?genres=adventure&page=$page"
        "comedy" -> "/anime-list?genres=comedy&page=$page"
        else -> null
    }

    // ═══════════════════════════════════════════════════════════
    //  طبقة الجلب — تسخين Cloudflare مرة واحدة ثم مباشر دائم
    // ═══════════════════════════════════════════════════════════

    /** قفل تسخين الجلسة: تسخين واحد فقط مهما تعددت الصفوف المتوازية */
    private val sessionMutex = Mutex()

    /** لحظة انتهاء صلاحية الجلسة الحالية (0 = لا جلسة) */
    @Volatile private var sessionOkUntil = 0L

    /** صلاحية الجلسة المُسخّنة: 20 دقيقة (cf_clearance يعيش ~30) */
    private const val SESSION_TTL_MS = 20L * 60 * 1000

    /** ترويسات مستند ملاحية كاملة (مثل متصفح أندرويد عربي حقيقي) */
    private fun docHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Upgrade-Insecure-Requests" to "1",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "same-origin",
        "Sec-Fetch-User" to "?1"
    )

    /** فحص صفحات الحجب/التحدي */
    private fun looksBlocked(body: String): Boolean =
        Http.isChallenge(body) ||
            body.contains("Attention Required", ignoreCase = true) ||
            body.contains("Sorry, you have been blocked", ignoreCase = true) ||
            body.contains("error code: 1020", ignoreCase = true) ||
            body.contains("Enable JavaScript and cookies", ignoreCase = true)

    /**
     * تسخين جلسة كلاودفلير مرة واحدة: فحص سريع بالمباشر أولاً
     * (الجلسة قد تكون حية من طبقة Http بعد تحدي سابق)، وإلا عبور
     * المتصفح الخفي للرئيسية — يثبّت الكوكيز والهوية للجميع.
     */
    private suspend fun ensureSession(): Boolean {
        if (System.currentTimeMillis() < sessionOkUntil) return true
        return sessionMutex.withLock {
            if (System.currentTimeMillis() < sessionOkUntil) return@withLock true
            // (1) فحص سريع: الهوية المحصودة قد تكون كافية أصلاً
            val probe = runCatching {
                Http.fetch(base() + "/", referer = base() + "/", extraHeaders = docHeaders())
            }.getOrNull()
            if (probe != null && probe.isOk &&
                !looksBlocked(probe.body) && probe.body.length > 20_000
            ) {
                sessionOkUntil = System.currentTimeMillis() + SESSION_TTL_MS
                return@withLock true
            }
            // (2) عبور المتصفح الخفي — تسخين واحد للجميع
            Diag.w(Diag.Cat.NET, id,
                "تحدي Cloudflare في بلكوم — تسخين جلسة واحدة بالمتصفح الخفي (نفس آلية ويت أنمي)",
                "الفحص المباشر: HTTP ${probe?.code ?: "فشل"} · ${probe?.body?.length ?: 0} حرفاً")
            val t0 = System.currentTimeMillis()
            val html = runCatching {
                WebViewFetch.fetch(AppContext.instance, base() + "/", timeoutMs = 40_000L)
            }.getOrNull()
            val ok = !html.isNullOrBlank() && !looksBlocked(html)
            if (ok) {
                sessionOkUntil = System.currentTimeMillis() + SESSION_TTL_MS
                Diag.i(Diag.Cat.NET, id,
                    "جلسة بلكوم سُخّنت — كل الطلبات تمضي مباشرة الآن",
                    "حجم الرئيسية: ${html!!.length} حرفاً",
                    System.currentTimeMillis() - t0)
            } else {
                Diag.e(Diag.Cat.NET, id,
                    "فشل عبور تحدي Cloudflare لبلكوم بالمتصفح الخفي",
                    "الحجم المُعاد: ${html?.length ?: 0} حرفاً",
                    System.currentTimeMillis() - t0)
            }
            ok
        }
    }

    /** فحص ظهور البطاقات داخل الصفحة (لانتظار JS في المتصفح الخفي) */
    private const val CARDS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'div.content-inner, div.contents .content, a[href*=\"/anime/\"]').length>0" +
            "}catch(e){return false}})()"

    /** فحص ظهور أزرار السيرفرات في صفحة المشاهدة */
    private const val SERVERS_PROBE =
        "(function(){try{return document.querySelectorAll(" +
            "'a[data-src], source[src], .panel .panel-body a').length>0" +
            "}catch(e){return false}})()"

    /**
     * جلب صفحة: مباشر أولاً (سريع بجلسة حية)، وإلا تسخين الجلسة
     * ثم مباشر مجدداً، والمتصفح الخفي ملاذاً أخيراً لهذه الصفحة.
     */
    private suspend fun fetchPage(url: String, waitForJs: String? = null): String {
        // (1) المباشر بلا إعادة محاولة — فشل CF سريع أصلاً
        val direct = runCatching {
            Http.fetch(url, referer = base() + "/", extraHeaders = docHeaders())
        }.getOrNull()
        if (direct != null && direct.isOk &&
            !looksBlocked(direct.body) && direct.body.length > 8_000
        ) return direct.body

        // (2) تسخين الجلسة (قفل مشترك — تسخين واحد للصفوف المتوازية)
        if (!ensureSession()) {
            throw IllegalStateException(
                "تعذر عبور حماية Cloudflare لموقع بلكوم — أعد المحاولة بعد لحظات"
            )
        }
        // (3) مباشر مجدداً بالهوية المحصودة (إعادة واحدة عند التقلب)
        val retry = runCatching {
            Http.fetchWithRetry(
                url, base() + "/",
                retries = 1, extraHeaders = docHeaders()
            )
        }.getOrNull()
        if (retry != null && retry.isOk &&
            !looksBlocked(retry.body) && retry.body.length > 8_000
        ) return retry.body

        // (4) المتصفح الخفي لهذه الصفحة نفسها
        val wv = runCatching {
            WebViewFetch.fetch(
                AppContext.instance, url,
                timeoutMs = 42_000L, waitForJs = waitForJs
            )
        }.getOrNull()
        if (!wv.isNullOrBlank() && !looksBlocked(wv)) return wv
        Diag.w(Diag.Cat.NET, id,
            "جلب بلكوم لم يصل لمحتوى مفيد بعد التسخين",
            "الرابط: ${Http.short(url)}\nمباشر: HTTP ${retry?.code} " +
                "${retry?.body?.length ?: 0}ح · خفي: ${wv?.length ?: 0}ح")
        return retry?.body?.takeIf { it.isNotBlank() && !looksBlocked(it) }
            ?: wv.orEmpty()
    }

    // ═══════════════════════════════════════════════════════════
    //  القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPath(tabId, page) ?: return@withContext emptyList()
            if (page < 1) return@withContext emptyList()
            val html = fetchPage(base() + path, CARDS_PROBE)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) htmlSnippetForDiag(html) else null)
            cards
        }

    private fun tabLabel(tabId: String): String =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isBlank()) return@withContext emptyList()
            val enc = URLEncoder.encode(q, "UTF-8")
            val html = fetchPage(base() + "/search?query=$enc", CARDS_PROBE)
            if (html.isBlank()) return@withContext emptyList()
            val cards = parseCards(html, allowAnchorFallback = false)
            Diag.i(Diag.Cat.PARSE, id,
                "بحث بلكوم «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) htmlSnippetForDiag(html) else null)
            cards
        }

    // ═══════════════════════════════════════════════════════════
    //  تحليل البطاقات — متعدد الطبقات ببدائل مرتّبة
    // ═══════════════════════════════════════════════════════════

    /** محددات حاويات البطاقات بالترتيب (المرجعية أولاً) */
    private val CARD_CONTAINERS = listOf(
        "div.content-inner",          // قياس الامتداد المرجعي (القوائم)
        "div.contents .content",      // قياس الامتداد المرجعي (البحث)
        "div.contents div.content-inner",
        "#content div.content",
        "div.anime-card",
        "div.cards div.card"
    )

    private fun parseCards(
        html: String,
        allowAnchorFallback: Boolean = true
    ): List<CatalogItem> {
        val doc = Jsoup.parse(html, base())
        var usedSelector = ""
        var cards: List<Element> = emptyList()
        for (sel in CARD_CONTAINERS) {
            val found = doc.select(sel)
            // عتبة 3: قائمة حقيقية لا شظايا عرضية
            if (found.size >= 3) {
                cards = found.toList()
                usedSelector = sel
                break
            }
        }
        var out = cards.mapNotNull { parseCard(it) }
        // ★ طبقة الإنقاذ: كل روابط الأنمي الفريدة (البطاقات قد تغيّر
        //   قالبها — الروابط /anime/{slug} تبقى ثابتة)
        if (out.isEmpty() && allowAnchorFallback) {
            val anchors = doc.select("a[href*=\"/anime/\"]")
                .filter { it.attr("href").matches(Regex(""".*/anime/[^/?#]+/?$""")) }
            val seen = HashSet<String>()
            out = anchors.mapNotNull { a ->
                val url = cleanUrl(a.absUrl("href").ifBlank { a.attr("href") })
                if (url.isBlank() || !seen.add(url)) null
                else parseAnchorCard(a, url)
            }
            if (out.isNotEmpty()) usedSelector = "anchor-fallback(/anime/)"
        }
        if (out.isNotEmpty() && usedSelector.isNotBlank()) {
            Diag.d(Diag.Cat.PARSE, id, "محلّل البطاقات: $usedSelector ← ${out.size} بطاقة")
        }
        return out.distinctBy { it.url }.take(MAX_CARDS)
    }

    /** بطاقة واحدة من حاويته (بنية الامتداد المرجعي + بدائل) */
    private fun parseCard(card: Element): CatalogItem? {
        val a = card.selectFirst("div.poster a") ?: card.selectFirst("a[href]")
            ?: return null
        val url = cleanUrl(a.absUrl("href").ifBlank { a.attr("href") })
        if (url.isBlank()) return null
        val title = card.selectFirst("div.name a")?.text()?.trim()
            ?: card.selectFirst(".name")?.text()?.trim()
            ?: a.text().trim()
        if (title.isBlank()) return null
        val poster = imgSrc(
            card.selectFirst("div.poster img") ?: card.selectFirst("img")
        )
        val note = typeNote(card)
        return CatalogItem(
            siteId = id,
            title = title,
            url = url,
            posterUrl = poster,
            type = noteToType(note),
            note = note?.takeIf { it.isNotBlank() }
        )
    }

    /** بطاقة من مرساة إنقاذ: العنوان من النص أو alt الصورة */
    private fun parseAnchorCard(a: Element, url: String): CatalogItem? {
        val title = a.text().trim().ifBlank {
            a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
        }.ifBlank { a.attr("title").trim() }
        if (title.isBlank() || title.length < 2) return null
        val poster = imgSrc(a.selectFirst("img"))
        return CatalogItem(
            siteId = id,
            title = title,
            url = url,
            posterUrl = poster,
            type = ItemType.SERIES
        )
    }

    /** نوع العمل من شارة النوع (فيلم/خاصة → فيلم، أوفا/أونا → ملاحظة) */
    private fun typeNote(card: Element): String? {
        val t = card.selectFirst("div[title=\"النوع\"]")?.text()?.trim()
            ?: card.selectFirst("[title=\"النوع\"]")?.text()?.trim()
            ?: return null
        return when {
            t.contains("فيلم") || t.contains("خاصة") -> "فيلم أنمي"
            t.contains("أوفا") -> "أوفا"
            t.contains("أونا") -> "أونا"
            else -> "أنمي"
        }
    }

    private fun noteToType(note: String?): ItemType = when (note) {
        "فيلم أنمي" -> ItemType.MOVIE
        else -> ItemType.SERIES
    }

    /** رابط صورة من وسم img بكل صيغ التحميل الكسول */
    private fun imgSrc(img: Element?): String? {
        img ?: return null
        val raw = listOf("data-original", "data-src", "data-lazy-src", "src")
            .firstNotNullOfOrNull { attr -> img.attr(attr).takeIf { it.isNotBlank() } }
            ?: return null
        return cleanUrl(
            if (raw.startsWith("http")) raw
            else if (raw.startsWith("//")) "https:$raw"
            else if (raw.startsWith("/")) base() + raw
            else return null
        ).takeIf { it.isNotBlank() }
    }

    /** تنقية روابط الموقع من الهروب والفضاء وتحويل النسبي لمطلق */
    private fun cleanUrl(raw: String): String {
        val u = raw.replace("\\/", "/").replace(" ", "%20").trim()
        return when {
            u.startsWith("http") -> u
            u.startsWith("/") -> base() + u
            else -> ""
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  التفاصيل — صفحة العمل وصفحة الحلقة معاً
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val isWatch = item.url.contains("/watch/")
            val html = fetchPage(item.url, SERVERS_PROBE)
            if (html.isBlank()) {
                throw IllegalStateException("تعذر جلب صفحة العمل من بلكوم — أعد المحاولة")
            }
            val doc = Jsoup.parse(html, base())
            if (isWatch) parseWatchDetail(item, doc)
            else parseAnimeDetail(item, doc)
        }

    /** صفحة العمل /anime/{slug}: القصة + الحلقات (+ سيرفرات الأفلام) */
    private fun parseAnimeDetail(item: CatalogItem, doc: Document): DetailInfo {
        val title = (doc.selectFirst("span h1") ?: doc.selectFirst("h1"))
            ?.text()?.replace(Regex("""\(.*$"""), "")?.trim()
            ?.takeIf { it.isNotBlank() } ?: item.title

        val poster = imgSrc(doc.selectFirst("div.poster img"))
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }
            ?: item.posterUrl

        // القصة العربية: فقرات .story ثم البدائل الوصفية
        val plot = doc.select(".story p").joinToString(" ") { it.text() }.trim()
            .takeIf { it.length > 10 }
            ?: doc.selectFirst(".story")?.text()?.trim()?.takeIf { it.length > 10 }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
                ?.takeIf { it.length > 10 }

        // الحالة (مستمر/مكتمل) لملاحظة العمل
        val ongoing = doc.select(".info-table div:contains(حالة الأنمي)").text()
            .contains("مستمر")

        // الحلقات: .episode-link ثم روابط /watch/
        val epElements = doc.select(".episode-link")
        val episodes = ArrayList<EpisodeRef>()
        if (epElements.isNotEmpty()) {
            epElements.forEachIndexed { i, el ->
                val a = el.selectFirst("a") ?: el
                val url = cleanUrl(a.absUrl("href").ifBlank { a.attr("href") })
                if (url.isBlank()) return@forEachIndexed
                val label = a.text().replace(":", " ").trim()
                    .ifBlank { el.text().replace(":", " ").trim() }
                val num = a.select("span").not(".pull-left").last()
                    ?.text()?.trim()?.toIntOrNull()
                    ?: Regex("""(\d+)""").find(label)?.groupValues?.get(1)?.toIntOrNull()
                    ?: (i + 1)
                episodes.add(
                    EpisodeRef(number = num, label = label.ifBlank { "الحلقة $num" }, url = url)
                )
            }
        } else {
            // لا روابط حلقات؟ اجمعها من كل روابط /watch/ في الصفحة
            val watchLinks = doc.select("a[href*=\"/watch/\"]")
            val seen = HashSet<String>()
            watchLinks.forEachIndexed { i, a ->
                val url = cleanUrl(a.absUrl("href").ifBlank { a.attr("href") })
                if (url.isBlank() || !seen.add(url)) return@forEachIndexed
                val label = a.text().replace(":", " ").trim()
                val num = Regex("""(\d+)""").find(label)?.groupValues?.get(1)?.toIntOrNull()
                    ?: (i + 1)
                episodes.add(
                    EpisodeRef(number = num, label = label.ifBlank { "الحلقة $num" }, url = url)
                )
            }
        }

        val isMovie = episodes.isEmpty()
        val sources = parseServers(doc, item.url)

        return DetailInfo(
            item = item.copy(
                title = title,
                type = if (isMovie) ItemType.MOVIE else ItemType.SERIES,
                note = listOf(item.note, if (ongoing) "مستمر" else null)
                    .filter { !it.isNullOrBlank() }
                    .joinToString(" · ").ifBlank { item.note }
            ),
            plot = plot,
            posterUrl = poster,
            episodes = if (isMovie) {
                // فيلم: المشاهدة على صفحة العمل نفسها (قياس الامتداد المرجعي)
                if (sources.isNotEmpty()) {
                    listOf(EpisodeRef(number = 1, label = "مشاهدة", url = item.url))
                } else emptyList()
            } else episodes.sortedBy { it.number },
            sources = sources,
            isSeries = !isMovie,
            sourcesNote = if (sources.isEmpty() && isMovie) {
                "لا سيرفرات مشاهدة لهذا العمل في بلكوم حالياً"
            } else null
        )
    }

    /** صفحة الحلقة /watch/{slug}/{N}: عنوانها + سيرفراتها */
    private fun parseWatchDetail(item: CatalogItem, doc: Document): DetailInfo {
        val title = (doc.selectFirst("span h1") ?: doc.selectFirst("h1"))
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("title")?.text()?.trim()
            ?: item.title
        val sources = parseServers(doc, item.url)
        return DetailInfo(
            item = item.copy(title = title),
            plot = null,
            posterUrl = item.posterUrl,
            episodes = if (sources.isEmpty()) emptyList()
            else listOf(EpisodeRef(number = 1, label = "مشاهدة", url = item.url)),
            sources = sources,
            isSeries = false,
            sourcesNote = if (sources.isEmpty()) {
                "لا سيرفرات لهذه الحلقة في بلكوم — جرّب حلقة أو عملاً آخر"
            } else null
        )
    }

    // ═══════════════════════════════════════════════════════════
    //  السيرفرات — a[data-src] + روابط التحميل المباشرة
    // ═══════════════════════════════════════════════════════════

    private fun parseServers(doc: Document, pageUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = HashSet<String>()

        // (1) أزرار المشاهدة: div.item a[data-src] ثم أي a[data-src]
        val serverAnchors = (
            doc.select("div.item a[data-src]") + doc.select("a[data-src]")
            ).distinctBy { it.attr("data-src") }
        serverAnchors.forEachIndexed { i, a ->
            val url = cleanUrl(a.attr("data-src"))
            if (url.isBlank() || !seen.add(url)) return@forEachIndexed
            val label = a.text().trim().ifBlank { "سيرفر ${i + 1}" }
            val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: ""
            out.add(
                VideoSource(
                    id = "$id:sv$i",
                    label = if (host.contains("blkom")) "بلكوم — $label" else label,
                    url = url,
                    kind = when {
                        host.contains("blkom") -> SourceKind.WEB
                        host.contains("animetitans") -> SourceKind.WEB
                        host.contains("drive.google.com") ||
                            host.contains("docs.google.com") -> SourceKind.GDRIVE
                        else -> EmbedResolver.kindOf(url)
                    },
                    note = pageUrl
                )
            )
        }

        // (2) روابط التحميل المباشرة: .panel .panel-body a
        doc.select(".panel .panel-body a[href]").forEachIndexed { i, a ->
            val url = cleanUrl(a.absUrl("href").ifBlank { a.attr("href") })
            if (url.isBlank() || !seen.add(url)) return@forEachIndexed
            if (!Regex("""\.(mp4|mkv|m3u8)(\?|$)""").containsMatchIn(url)) {
                return@forEachIndexed // ليس ملف وسائط مباشراً
            }
            val sizeTxt = a.selectFirst("small")?.text()?.trim().orEmpty()
            out.add(
                VideoSource(
                    id = "$id:dl$i",
                    label = "تحميل $sizeTxt".trim(),
                    url = url,
                    kind = SourceKind.DIRECT,
                    quality = a.attr("title").takeIf { it.isNotBlank() },
                    note = pageUrl
                )
            )
        }

        return out
    }

    // ═══════════════════════════════════════════════════════════
    //  الحل النهائي — مشغّل بلكوم الذاتي وanimetitans ثم المعتاد
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val referer = source.note ?: base() + "/"
            val host = runCatching { URI(source.url).host?.lowercase() }.getOrNull() ?: ""

            // (1) ملف وسائط مباشر أصلاً
            if (Regex("""\.(m3u8|mp4|mkv)(\?|$)""").containsMatchIn(source.url)) {
                return@withContext ResolvedLink(
                    url = source.url,
                    headers = playHeaders(referer),
                    mediaKind = if (source.url.contains(".m3u8")) MediaKind.HLS
                    else MediaKind.MP4
                )
            }
            // (2) صفحات مشغّل بلكوم الذاتية وanimetitans: نحللها بأنفسنا
            if (source.kind == SourceKind.WEB &&
                (host.contains("blkom") || host.contains("animetitans"))
            ) {
                resolveBlkomPlayer(source, referer)?.let { return@withContext it }
            }
            // (3) بقية العائلات عبر المحلّل الموحد
            EmbedResolver.resolve(source, referer)
        }

    /**
     * مشغّل بلكوم الذاتي: صفحة بوسوم <source src res> (جودات MP4
     * مباشرة)، وصفحات animetitans بشيفرة source: "…" (m3u8) —
     * نختار أعلى جودة متاحة.
     */
    private suspend fun resolveBlkomPlayer(
        source: VideoSource,
        referer: String
    ): ResolvedLink? {
        val html = runCatching { fetchPage(source.url, SERVERS_PROBE) }.getOrNull()
        if (html.isNullOrBlank()) return null
        val doc = Jsoup.parse(html, base())

        // وسوم <source src res> — جودات MP4 المباشرة
        val sources = doc.select("source[src]")
        if (sources.isNotEmpty()) {
            val best = sources.maxByOrNull { el ->
                el.attr("res").toIntOrNull()
                    ?: Regex("""(\d{3,4})p?""").find(el.attr("src"))
                        ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            } ?: return null
            val src = cleanUrl(best.absUrl("src").ifBlank { best.attr("src") })
            if (src.isBlank()) return null
            Diag.i(Diag.Cat.VIDEO, id,
                "مشغّل بلكوم الذاتي حُلّ: ${best.attr("res").ifBlank { "؟" }}p",
                "الرابط: ${Http.short(src)}")
            return ResolvedLink(
                url = src,
                headers = playHeaders(referer),
                mediaKind = if (src.contains(".m3u8")) MediaKind.HLS else MediaKind.MP4
            )
        }
        // شيفرة source: "…" داخل السكربت (animetitans — m3u8)
        val m3u8 = Regex("""source:\s*["']([^"']+\.m3u8[^"']*)["']""")
            .find(html)?.groupValues?.get(1)
        if (!m3u8.isNullOrBlank()) {
            val url = cleanUrl(m3u8)
            if (url.isNotBlank()) {
                Diag.i(Diag.Cat.VIDEO, id,
                    "سيرفر animetitans حُلّ (m3u8)", "الرابط: ${Http.short(url)}")
                return ResolvedLink(
                    url = url,
                    headers = playHeaders(source.url),
                    mediaKind = MediaKind.HLS
                )
            }
        }
        return null
    }

    /** ترويسات التشغيل: نفس هوية الجلسة التي عبرت كلاودفلير */
    private fun playHeaders(referer: String): Map<String, String> = mapOf(
        "Referer" to Http.safeHeaderValue(referer),
        "User-Agent" to Http.uaFor(base() + "/")
    )

    // ═══════════════════════════════════════════════════════════
    //  التشخيص
    // ═══════════════════════════════════════════════════════════

    /** مقتطف HTML للتشخيص عند صفر بطاقة (درس النسخة السابقة) */
    private fun htmlSnippetForDiag(html: String): String {
        val textOnly = html.replace(Regex("""\s+"""), " ")
        val head = textOnly.take(400)
        val hasStory = html.contains("story")
        val hasEpisodeLink = html.contains("episode-link")
        val hasDataSrc = html.contains("data-src")
        return ("بداية الصفحة: $head\n" +
            "علامات: story=$hasStory · episode-link=$hasEpisodeLink · " +
            "data-src=$hasDataSrc · الحجم=${html.length}")
    }
}
