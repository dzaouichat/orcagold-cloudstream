package com.orcagold.core.data.sites.fluneo

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.extract.WebViewPlayerSource
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ★★★ V1.0.65 — إصلاح المصادر الأربعة (سجل مستخدم sqkhd8b 2026-11-21
 *   16:32-16:38): مسارات V64 الثابتة كانت كلها خاطئة (404/403).
 *   ★ اكتشاف القوالب الحقيقية عبر فهرس جوجل (قياس 2026-11-21 —
 *     المواقع خلف تحدي CF صارم فلا تُفتح من الرمل، فقُيست بنيتها من
 *     صفحاتها المفهرسة، والسجل أثبت أن جهاز المستخدم يجلبها فعلاً):
 *
 *   1) myfluneo.eu (Fluneo) — قالب أنمي SPA مخصوص:
 *      · القوائم: /catalog?genre={Derniers ajouts|Action|Aventure|…}
 *      · صفحة الأنمي: /anime/{slug} → /anime/{slug}/saison-{N}/episode-{M}
 *      · النسخ المدبلجة: لاحقة -vf في السلَغ (…-s2-vf)
 *      · جدول الحلقات: /schedule
 *   2) streaming-integrale.com — قالب Dooplay WordPress:
 *      · الأعمال: /serie/{slug} · /movie/{slug} · /season/{slug}-{N}
 *      · القوائم: /episodes-animes/page/N · /category/{slug}/page/N
 *      · الفهرس الأبجدي: /letter/{حرف}
 *   3) french-anime.com — قالب DLE أنمي:
 *      · القوائم: /animes-vf/page/N · /animes-vostfr/page/N · /genre/{slug}
 *      · الأحدث: /lastnews
 *   4) www.dulourd.cash — قالب DLE كلاسيكي:
 *      · المسلسلات: /voir-series/{cat}/{id}-{slug}.html (مثال مقيس من
 *        الفهرس: /voir-series/drame_s/702-gomorra.html) و
 *        /voir-series/annee/2011 … والأفلام: /voir-films/ (بنية DLE
 *        القياسية — تُكتشف ذاتياً من الرئيسية)
 *
 *   ★ كل الوحدات تعتمد «مكتشف المسارات الذاتي»: الرئيسية تُجلب أولاً
 *     وتُستخرج مسارات القوائم الفعلية من قائمة تنقل الموقع (لا مسار
 *     ثابت أعمى) — هذا علاج جذر 404s في V64: المسارات الثابتة
 *     /films/ //vf/ لم تكن موجودة أصلاً في هذه المواقع.
 *   ★ بوابة الجلب: OkHttp مباشر بترويسات ملاحية ← هبوط للمتصفح الخفي
 *     عند التحدي (نجح فعلاً من هاتف المستخدم — سجل 16:33: أجسام
 *     42-54KB وصلت حتى على 404 — التصفح يعمل والصفحات تُحل).
 */
open class FluneoTemplateSite(private val cfg: Cfg) : SiteModule {

    data class Cfg(
        val id: String,
        val title: String,
        val tagline: String,
        val accentColor: Long,
        val domain: String,
        /** مسارات القوائم الافتتاحية (قد تُصحَّح ذاتياً من التنقل) */
        val tabs: List<Triple<String, String, String>>,
        /** نمط البطاقات حسب القالب */
        val cardStyle: CardStyle,
        /** فئة المصدر في شاشة المصادر */
        val category: SiteCategory = SiteCategory.FRENCH,
        /** أسلوب ترقيم الصفحات */
        val pageStyle: PageStyle = PageStyle.PATH_N,
    )

    /** أنماط البطاقات المكتشفة */
    enum class CardStyle { DLE, DOOPLAY, FLUNEO_SPA }

    /** أسلوب ترقيم الصفحات */
    enum class PageStyle { PATH_N, QUERY_PAGE }

    override val id get() = cfg.id
    override val title get() = cfg.title
    override val tagline get() = cfg.tagline
    override val accentColor get() = cfg.accentColor
    override val category get() = cfg.category
    override val browseTabs: List<BrowseTab> get() = cfg.tabs.map { BrowseTab(it.first, it.second) }

    private val rules get() = RulesRepository.current(AppContext.instance).site(cfg.id)

    /** نطاق حي: قواعد rules.json أولاً (قابل للتحديث عن بعد) وإلا cfg */
    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return "https://" + cfg.domain
        return if (d.startsWith("http")) d else "https://$d"
    }

    private companion object {
        const val MAX_CARDS = 90
        const val MAX_SERVERS = 12
    }

    // ═══════════════════════════════════════════════════════════
    // الجلب: مباشر ← متصفح خفي عند التحدي/الحجب (نجح من جهاز المستخدم)
    // ═══════════════════════════════════════════════════════════

    private fun looksBlocked(body: String): Boolean =
        Http.isChallenge(body) ||
            body.contains("Attention Required") ||
            body.contains("Sorry, you have been blocked") ||
            body.contains("error code: 1020") ||
            body.contains("Access denied")

    private fun navHeaders(refererSet: Boolean): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "fr-FR,fr;q=0.9,en-US;q=0.8,en;q=0.7",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to if (refererSet) "same-origin" else "none",
        "Upgrade-Insecure-Requests" to "1"
    )

    /** ★ V1.0.66 — نمط بوابة الجلب حسب شراسة الحماية:
     *  · LENIENT (دو لورد/أنمي فرنسي): المباشر أولاً (يعمل من أجهزة
     *    المستخدمين — سجل sqn1dgc 17:44: 200 مباشر فوري) ثم هبوط.
     *  · STRICT (إنتغرال — سجل sqn1dgc: 403 على المباشر دائماً حتى
     *    بعد تسخين): المتصفح الخفي أولاً بمهلة 60ث (تحدي CF التفاعلي
     *    يحتاج 45-60ث — كانت 42ث تنتهي قبله فتنشأ مهلة 45ث)، وبعد
     *    نجاحه تُحصد الهوية (UA+كوكيز cf_clearance) في Http فيعمل
     *    المباشر للطلبات اللاحقة أسرع. */
    private val strictGate: Boolean get() = cfg.id == "streamingintegrale"

    private suspend fun fetchPage(url: String, referer: String): String? {
        if (strictGate) {
            val wv = runCatching {
                WebViewFetch.fetch(AppContext.instance, url, timeoutMs = 60_000L)
            }.getOrNull()?.takeIf { it.isNotBlank() && !looksBlocked(it) }
            if (wv != null) return wv
            // هبوط: المباشر بعد حصاد هوية المتصفح ربما نجا
            val direct = runCatching {
                Http.fetchWithRetry(url, referer, extraHeaders = navHeaders(true))
            }.getOrNull()
            if (direct != null && direct.isOk &&
                direct.body.isNotBlank() && !looksBlocked(direct.body)
            ) return direct.body
            return null
        }
        val direct = runCatching {
            Http.fetchWithRetry(url, referer, extraHeaders = navHeaders(true))
        }.getOrNull()
        if (direct != null && direct.isOk &&
            direct.body.isNotBlank() && !looksBlocked(direct.body)
        ) return direct.body
        // الهبوط للمتصفح الخفي — يحل تحدي Cloudflare على شبكات المستخدمين
        return runCatching {
            WebViewFetch.fetch(AppContext.instance, url, timeoutMs = 55_000L)
        }.getOrNull()?.takeIf { it.isNotBlank() && !looksBlocked(it) }
    }

    // ═══════════════════════════════════════════════════════════
    // مكتشف المسارات الذاتي — من قائمة تنقل الرئيسية
    // ═══════════════════════════════════════════════════════════

    /** كاش روابط التنقل للجلسة: «دليل المسار» → «مساره الفعلي» */
    private var navCache: List<String>? = null

    private suspend fun navLinks(): List<String> {
        navCache?.let { return it }
        val html = fetchPage(base() + "/", base() + "/") ?: ""
        val links = Regex("""href="([^"#]+)"""").findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.startsWith("/") || it.contains(cfg.domain) }
            .map { l -> if (l.startsWith("http")) l.substringAfter(cfg.domain) else l }
            .map { it.trim() }
            .filter { it.length > 1 }
            .distinct().toList()
        navCache = links
        return links
    }

    /**
     * يصحّح مسار التبويب من قائمة التنقل الفعلية: المسار الابتدائي
     * (مثل /voir-films) إن لم يُوجد حرفياً نبحث عن أقرب دليل يحتويه
     * (مثل /voir-films-action) — ويبقى الابتدائي إن لم يُوجد شيء.
     * إن كان المسار يحمل استعلاماً (مثل /catalog?genre=…) فهو نهائي.
     */
    private suspend fun resolveTabPath(tabPath: String): String {
        if (tabPath.contains("?")) return tabPath
        val hint = tabPath.trim('/').substringBefore('/')
        if (hint.isBlank()) return tabPath
        val nav = navLinks()
        if (nav.isEmpty()) return tabPath
        val trimmed = nav.map { it.trimEnd('/') }
        // مطابقة حرفية أولاً
        trimmed.firstOrNull { it == "/$hint" }?.let { return it }
        // ثم بادئة دليلية (نفس البادئة على الأقل)
        trimmed.firstOrNull { it.startsWith("/$hint/") || it.startsWith("/$hint-") }?.let { return it }
        // ★★★ V1.0.69 (سجل دو لورد sqsx82m: /voir-films 404 دائماً
        //   بينما الموقع أظهر مساراً جديداً للأفلام): اكتشاف دلالي من
        //   تنقل الرئيسية — دليل يحمل كلمة الأفلام (film|movie) أو
        //   المسلسلات (serie) حسب المسار الأصلي المطلوب:
        val wantsFilms = hint.contains("film") || hint.contains("movie")
        val wantsSeries = hint.contains("serie") || hint.contains("series")
        if (wantsFilms || wantsSeries) {
            val semantic = trimmed.filter { dir ->
                dir.count { it == '/' } <= 1 && dir.length > 1 &&
                    !dir.contains("annee") && !dir.contains("page")
            }.filter { dir ->
                val d = dir.lowercase()
                (wantsFilms && (d.contains("film") || d.contains("movie"))) ||
                    (wantsSeries && d.contains("serie"))
            }
            semantic.firstOrNull()?.let { return it }
        }
        return tabPath.trimEnd('/')
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = cfg.tabs.firstOrNull { it.first == tabId }?.third
                ?: return@withContext emptyList()
            if (page < 1) return@withContext emptyList()
            val realPath = resolveTabPath(path)
            val url = when {
                realPath.contains("?") && cfg.pageStyle == PageStyle.QUERY_PAGE ->
                    if (page > 1) base() + realPath + "&page=$page" else base() + realPath
                cfg.pageStyle == PageStyle.QUERY_PAGE ->
                    base() + realPath + "?page=$page"
                else ->
                    if (page == 1) base() + realPath + "/"
                    else base() + realPath.trimEnd('/') + "/page/$page/"
            }
            val html = fetchPage(url, base() + "/") ?: return@withContext emptyList()
            var cards = parseCards(html)
            // ★★★ V1.0.91 (سجل stydsqw: كتالوج /catalog قشرة SPA تعيد
            //   بطاقة واحدة فقط): صفحات البحث ?s= يعيدها الخادم HTML
            //   كاملة قابلة للتحليل (البحث «dragon» يعيد 129). عند فراغ
            //   التبويب نجلب نفس النوع عبر ?s={genre الفرنسي} — كلمات
            //   النوع من المسار نفسه (?genre=Action → action).
            if (cards.isEmpty() && page == 1 && cfg.cardStyle == CardStyle.FLUNEO_SPA) {
                val genreFr = Regex("""[?&]genre=([A-Za-z%+ ]+)""").find(url)
                    ?.groupValues?.get(1)?.lowercase()?.replace("%20", " ")
                val probe = if (genreFr.isNullOrBlank()) "anime" else genreFr
                val wpList = runCatching {
                    Http.fetchWithRetry(
                        base() + "/?s=" + URLEncoder.encode(probe, "UTF-8"),
                        base() + "/",
                        extraHeaders = navHeaders(refererSet = true)
                    )
                }.getOrNull()
                if (wpList != null && wpList.isOk && !looksBlocked(wpList.body)) {
                    val alt = parseCards(wpList.body, allowAnchorFallback = false)
                    if (alt.size > cards.size) {
                        cards = alt
                        Diag.i(Diag.Cat.PARSE, cfg.id,
                            "قائمة $tabId عبر بحث الخادم ($probe): ${alt.size} عنصراً")
                    }
                }
            }
            if (cards.isEmpty() && page == 1) {
                Diag.w(Diag.Cat.PARSE, cfg.id,
                    "قائمة فارغة في التبويب $tabId",
                    "المسار المكتشف: $realPath\nالعنوان: $url\n" +
                        "أول 400 حرف من الصفحة: ${html.take(400)}")
            }
            cards.take(MAX_CARDS)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isBlank()) return@withContext emptyList()
            val enc = URLEncoder.encode(q, "UTF-8")
            // ★★★ V1.0.90 (سجل stw6p85: نمط DLE الميت يُضرب 3 مرات
            //   404 قبل التراجع إلى ?s= — ~6ث هدر لكل بحث على قالب SPA):
            //   FLUNEO_SPA ووردبريس أصلاً فلا DLE — نقفز مباشرة إلى ?s=.
            if (cfg.cardStyle == CardStyle.FLUNEO_SPA) {
                val wpDirect = runCatching {
                    Http.fetchWithRetry(
                        base() + "/?s=$enc",
                        base() + "/",
                        extraHeaders = navHeaders(refererSet = true)
                    )
                }.getOrNull()
                if (wpDirect != null && wpDirect.isOk && !looksBlocked(wpDirect.body)) {
                    val cards = parseCards(wpDirect.body, allowAnchorFallback = false)
                    if (cards.isNotEmpty()) return@withContext cards
                }
            } else {
            // (1) GET بحث DLE القياسي:
            val get = runCatching {
                Http.fetchWithRetry(
                    base() + "/index.php?do=search&subaction=search&story=$enc",
                    base() + "/",
                    extraHeaders = navHeaders(refererSet = true)
                )
            }.getOrNull()
            if (get != null && get.isOk && !looksBlocked(get.body)) {
                val cards = parseCards(get.body, allowAnchorFallback = false)
                if (cards.isNotEmpty()) return@withContext cards
            }
            }
            // (2) بحث WordPress (s=):
            val wp = runCatching {
                Http.fetchWithRetry(
                    base() + "/?s=$enc",
                    base() + "/",
                    extraHeaders = navHeaders(refererSet = true)
                )
            }.getOrNull()
            if (wp != null && wp.isOk && !looksBlocked(wp.body)) {
                val cards = parseCards(wp.body, allowAnchorFallback = false)
                if (cards.isNotEmpty()) return@withContext cards
            }
            // (3) المتصفح الخفي (تسخين الرئيسية أولاً):
            runCatching {
                WebViewFetch.fetch(AppContext.instance, base() + "/", timeoutMs = 20_000L)
            }
            val wv = runCatching {
                WebViewFetch.fetch(
                    AppContext.instance,
                    base() + "/?s=$enc",
                    timeoutMs = 30_000L
                )
            }.getOrNull()
            if (wv != null && !looksBlocked(wv)) {
                val cards = parseCards(wv, allowAnchorFallback = false)
                if (cards.isNotEmpty()) return@withContext cards
            }
            emptyList()
        }

    /**
     * محلل بطاقات موحد ثلاثي القوالب:
     *  DLE: div.mov + مراسي {id}-{slug}.html + كرتات عامة
     *  DOOPLAY: div.result-item مع روابط /movie|/serie|/season
     *  FLUNEO_SPA: مراسي /anime/{slug} + بيانات JSON داخلية
     */
    private fun parseCards(
        html: String,
        allowAnchorFallback: Boolean = true
    ): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val out = LinkedHashMap<String, CatalogItem>()
        when (cfg.cardStyle) {
            CardStyle.DLE -> {
                // (أ) بطاقات div.mov القياسية
                for (m in Regex("""<div class="mov[^"]*">""").findAll(html)) {
                    val from = m.range.last + 1
                    val block = html.substring(from, minOf(html.length, from + 3000))
                    val a = Regex("""<a[^>]+href="([^"]+)"[^>]*>([^<]{2,})<""").find(block) ?: continue
                    val href = absolutize(a.groupValues[1]) ?: continue
                    val title = clean(a.groupValues[2])
                    if (title.isBlank()) continue
                    // ★★★ V1.0.72 (طلب المستخدم: «البوسترات لا تظهر
                    //   كلها»): DLE يضع الصور src مباشرة أو data-src
                    //   تأجيلية أو background-image CSS — نلتقطها كلها
                    // ★★★ v126 (سجل s3fkmw0 — دو لورد: «البوسترات لا
                    //   تظهر في الصفحة الرئيسية»): قوالب DLE الكلاسيكية
                    //   تؤجل التحميل بـ data-original/data-lazy-src
                    //   (الفروع الأدنى في هذا الملف تقرؤها أصلاً) —
                    //   تُلحق هنا كذلك
                    val img = Regex(
                        """<img[^>]+(?:src|data-src|data-original|data-lazy-src)="([^"]+)""""
                    ).find(block)?.groupValues?.get(1)
                        ?: Regex("""background(?:-image)?:\s*url\(['"]?([^'")]+)""")
                            .find(block)?.groupValues?.get(1)
                    out.putIfAbsent(
                        href.substringBefore("#"),
                        CatalogItem(
                            siteId = cfg.id, title = title,
                            url = href.substringBefore("#"),
                            posterUrl = img?.let { absolutize(it) }?.let { p -> realPoster(p) },
                            type = seriesTypeOf(href)
                        )
                    )
                }
                // (ب) مراسي DLE {id}-{slug}.html العامة
                if (out.isEmpty()) {
                    for (m in Regex(
                        """<a[^>]+href="([^"]*(?:/[0-9]{2,}-|/voir-|/animes-|/[a-z]+_s/)[^"]*\.html)""""
                    ).findAll(html)) {
                        val href = absolutize(m.groupValues[1]) ?: continue
                        val after = html.substring(
                            m.range.first,
                            minOf(html.length, m.range.first + 350)
                        )
                        val before = html.substring(
                            maxOf(0, m.range.first - 500), m.range.first
                        )
                        val title = Regex("""(?:alt|title)="([^"]{2,})"""").find(after)?.groupValues?.get(1)
                            ?: Regex("""(?:alt|title)="([^"]{2,})"""").find(before)?.groupValues?.get(1)
                            ?: continue
                        // ★ v126 — data-original هنا أيضاً (تأجيل DLE الكلاسيكي)
                        val img = Regex("""(?:src|data-src|data-original|data-lazy-src)="([^"]+)"""")
                            .find(before)?.groupValues?.get(1)
                            ?: Regex("""background(?:-image)?:\s*url\(['"]?([^'")]+)""")
                                .find(before)?.groupValues?.get(1)
                            ?: Regex("""(?:src|data-src|data-original|data-lazy-src)="([^"]+)"""")
                                .find(after)?.groupValues?.get(1)
                        out.putIfAbsent(
                            href.substringBefore("#"),
                            CatalogItem(
                                siteId = cfg.id, title = clean(title),
                                url = href.substringBefore("#"),
                                posterUrl = img?.let { absolutize(it) }?.let { p -> realPoster(p) },
                                type = seriesTypeOf(href)
                            )
                        )
                    }
                }
                // ★★★ V1.0.85 — سجل stf30rr + صور المستخدم 2026-11-23:
                //   قالب دو لورد الجديد (poster عمودي + شارة سنة/VF +
                //   سطر «Ajout de l'épisode SxxEyy») بلا div.mov ولا
                //   نمط (ب): أي مرساة voir-series/…html مع صورة قريبة
                //   نلتقطها، والعنوان من alt ثم من نص المرساة/العناوين
                //   القريبة (h3/h4/strong) — ونستبعد أسطر «Ajout…»
                //   وأيقونات النسبة والسنة من كونها عناوين.
                if (out.isEmpty()) {
                    val badTitle = Regex(
                        """(?i)^(?:ajout[^a-z]{0,3}|\d{1,2}[ .:-]+(?:s\d{1,2}e\d{1,2}|\d{1,2}(?:\.\d{1,2})?[ .:-])|s\d{1,2} ?e\d{1,2}|vf|vostfr|hd|%)"""
                    )
                    for (m in Regex(
                        """<a[^>]+href="([^"]*/voir-series/[^"]+/[0-9]{1,6}-[^"]+\.html)"|<a[^>]+href='([^']*/voir-series/[^']+/[0-9]{1,6}-[^']+\.html)'"""
                    ).findAll(html)) {
                        val href = absolutize(m.groupValues[1].ifEmpty { m.groupValues[2] }) ?: continue
                        val anchorClose = html.indexOf('>', m.range.first)
                        val after = html.substring(
                            anchorClose,
                            minOf(html.length, anchorClose + 500)
                        )
                        val before = html.substring(
                            maxOf(0, m.range.first - 900), m.range.first
                        )
                        // صورة: داخل المرساة أو قبلها (نطاق واسع)
                        val img = Regex(
                            """(?:src|data-src|data-original)="(https?://[^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""",
                            RegexOption.DOT_MATCHES_ALL
                        ).find(after)?.groupValues?.get(1)
                            ?: Regex(
                                """(?:src|data-src|data-original)="(https?://[^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""",
                                RegexOption.DOT_MATCHES_ALL
                            ).find(before)?.groupValues?.get(1)
                            ?: Regex(
                                """background(?:-image)?:\s*url\(['"]?(https?://[^'")]+\.(?:jpg|jpeg|png|webp)[^'")]*)""",
                                RegexOption.DOT_MATCHES_ALL
                            ).find(before)?.groupValues?.get(1)
                        // عنوان: alt الصورة أولاً ثم نص المرساة ثم h3/h4 قريب
                        val title = Regex("""alt="([^"]{2,})"""").find(after)?.groupValues?.get(1)
                            ?: Regex("""<img[^>]+title="([^"]{2,})"""").find(after)?.groupValues?.get(1)
                            ?: Regex("""<h[2-5][^>]*>\s*([^<]{2,})\s*<""").find(after)?.groupValues?.get(1)
                            ?: Regex("""<strong[^>]*>\s*([^<]{2,})\s*<""").find(after)?.groupValues?.get(1)
                            ?: continue
                        val t = clean(title)
                        if (t.isBlank() || badTitle.matches(t)) continue
                        out.putIfAbsent(
                            href.substringBefore("#"),
                            CatalogItem(
                                siteId = cfg.id, title = t,
                                url = href.substringBefore("#"),
                                posterUrl = img,
                                type = ItemType.SERIES
                            )
                        )
                    }
                }
            }
            CardStyle.DOOPLAY -> {
                // بطاقات Dooplay: article/div.result-item > a[href] + img + عنوان
                for (m in Regex(
                    """<(?:article|div)[^>]+class="[^"]*result-item[^"]*"[^>]*>""",
                    RegexOption.DOT_MATCHES_ALL
                ).findAll(html)) {
                    val block = html.substring(
                        m.range.last + 1,
                        minOf(html.length, m.range.last + 2500)
                    )
                    val a = Regex("""<a[^>]+href="([^"]+)"[^>]*>""").find(block) ?: continue
                    val href = absolutize(a.groupValues[1]) ?: continue
                    if (!(href.contains("/movie/") || href.contains("/serie/") ||
                        href.contains("/season/") || href.contains("/episodes"))
                    ) continue
                    val title = Regex("""(?:alt|title)="([^"]{2,})"""").find(block)?.groupValues?.get(1)
                        ?: Regex("""<h[34][^>]*>([^<]{2,})<""").find(block)?.groupValues?.get(1)
                        ?: continue
                    val img = Regex("""src="([^"]+)"""").find(block)?.groupValues?.get(1)
                    out.putIfAbsent(
                        href.substringBefore("#"),
                        CatalogItem(
                            siteId = cfg.id, title = clean(title),
                            url = href.substringBefore("#"),
                            posterUrl = img?.let { absolutize(it) }?.let { p -> realPoster(p) },
                            type = seriesTypeOf(href)
                        )
                    )
                }
                // Dooplay البطاقات بأصناف شقيقة (poster/imdb-TPL)
                if (out.isEmpty() && allowAnchorFallback) {
                    for (m in Regex(
                        """<a[^>]+href="([^"]+/(?:movie|serie|season|episodes-animes)/[^"]+)"[^>]*>\s*<img[^>]+src="([^"]+)""""
                    ).findAll(html)) {
                        val href = absolutize(m.groupValues[1]) ?: continue
                        val img = absolutize(m.groupValues[2]) ?: continue
                        val after = html.substring(
                            m.range.last, minOf(html.length, m.range.last + 400)
                        )
                        val title = Regex("""(?:alt|title)="([^"]{2,})"""").find(after)?.groupValues?.get(1)
                            ?: href.substringAfterLast('/')
                        out.putIfAbsent(
                            href.substringBefore("#"),
                            CatalogItem(
                                siteId = cfg.id, title = clean(title),
                                url = href.substringBefore("#"),
                                posterUrl = img,
                                type = seriesTypeOf(href)
                            )
                        )
                    }
                }
            }
            CardStyle.FLUNEO_SPA -> {
                // ★★★ V1.0.90 (سجل stw6p85: كل صفوف الكتالوج تعيد
                //   عنصراً واحداً بينما البحث يجد 129): النطاق القديم
                //   ±600 حول كل مرساة كان يتقاطع مع البطاقة التالية
                //   فيُلغي التكرار المتطابق. الآن نقسمّ الصفحة على مراسي
                //   /anime/ نفسها — كل مرساة بطاقة مستقلة بنطاقها
                //   الخاص (من نهاية المرساة إلى بداية التالية) بلا
                //   تقاطع: العنوان من alt/title، والبوستر من أول صورة
                //   داخل النطاق — فتظهر كل بطاقات الكتالوج.
                val anchors = Regex(
                    """<a[^>]+href="([^"]*anime/[^"]+)"|<a[^>]+href='([^']*anime/[^']+)'""",
                    RegexOption.DOT_MATCHES_ALL
                ).findAll(html).toList()
                for ((ai, m) in anchors.withIndex()) {
                    val href = absolutize(
                        m.groupValues[1].ifEmpty { m.groupValues[2] }
                    ) ?: continue
                    val slug = href.trimEnd('/').substringAfterLast('/')
                    if (slug.isBlank() || slug.length < 2) continue
                    if (href.contains("/saison-") || href.contains("/episode-")) continue
                    // نطاق البطاقة: من نهاية هذه المرساة حتى بداية التالية
                    val blockStart = m.range.last + 1
                    val blockEnd = anchors.getOrNull(ai + 1)?.range?.first
                        ?: minOf(html.length, blockStart + 2500)
                    val block = html.substring(blockStart, blockEnd.coerceAtMost(html.length))
                    val title = Regex("""(?:alt|title)="([^"]{2,})"""").find(block)?.groupValues?.get(1)
                        ?: Regex("""<h[2-5][^>]*>\s*([^<]{2,})\s*<""").find(block)?.groupValues?.get(1)
                        ?: slug.replace("-", " ")
                    val img = Regex("""(?:src|data-src)="([^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""")
                        .find(block)?.groupValues?.get(1)
                        ?: Regex("""background(?:-image)?:\s*url\(['"]?([^'")]+)""")
                            .find(block)?.groupValues?.get(1)
                    out.putIfAbsent(
                        base() + "/anime/" + slug,
                        CatalogItem(
                            siteId = cfg.id, title = clean(title),
                            url = base() + "/anime/" + slug,
                            posterUrl = img?.let { absolutize(it) }?.let { p -> realPoster(p) },
                            type = ItemType.SERIES
                        )
                    )
                }
                // ★★★ V1.0.97 — فك الحجب: JSON الداخلي كان يُستدعى فقط عند
                //   فراغ المراسي (كتالوج Next.js يزرع البطاقات في flight
                //   data فلا مراسي HTML أصلاً) — الآن يُدمج دائماً
                for (obj in extractJsonObjects(html, "slug")) {
                        val slug = obj.optString("slug", "")
                        if (slug.isBlank()) continue
                        out.putIfAbsent(
                            base() + "/anime/" + slug,
                            CatalogItem(
                                siteId = cfg.id,
                                title = obj.optString("title", slug).ifBlank { slug },
                                url = base() + "/anime/" + slug,
                                posterUrl = (obj.optString("poster", "") +
                                    obj.optString("image", "")).takeIf { it.startsWith("http") },
                                type = ItemType.SERIES
                            )
                        )
                }
            }
        }
        // سقوط أخير لأي قالب: مراسي عامة a[href]>img بعنوان alt
        if (out.isEmpty() && allowAnchorFallback && cfg.cardStyle != CardStyle.DLE) {
            for (m in Regex(
                """<a[^>]+href="([^"]+)"[^>]*>\s*<img[^>]+(?:src|data-src)="([^"]+)"[^>]*alt="([^"]*)"""",
                RegexOption.DOT_MATCHES_ALL
            ).findAll(html)) {
                var href = m.groupValues[1].trim()
                if (href.startsWith("//")) href = "https:$href"
                if (!href.startsWith("http")) continue
                if (href.contains("cloudflareinsights")) continue
                val abs = href.substringBefore("#")
                val img = absolutize(m.groupValues[2]) ?: continue
                val title = clean(m.groupValues[3])
                if (title.isBlank() || title.length < 2) continue
                out.putIfAbsent(
                    abs,
                    CatalogItem(
                        siteId = cfg.id, title = title,
                        url = abs, posterUrl = img,
                        type = seriesTypeOf(abs)
                    )
                )
            }
        }
        return out.values.toList()
    }

    /** يستخرج كائنات JSON فيها الحقل المطلوب من نص الصفحة */
    private fun extractJsonObjects(html: String, mustHave: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (m in Regex("""\{[^{}]*"\w+"\s*:[^{}]*\}""").findAll(html)) {
            val body = m.value
            if (!body.contains("\"$mustHave\"")) continue
            runCatching {
                val o = JSONObject(body)
                if (o.has(mustHave)) out += o
            }
        }
        if (out.isEmpty()) {
            // مصفوفات كاملة: [{...},{...}]
            for (m in Regex("""\[\s*\{[\s\S]{0,200000}?\}\s*\]""").findAll(html)) {
                if (!m.value.contains("\"$mustHave\"")) continue
                runCatching {
                    val arr = JSONArray(m.value)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (o.has(mustHave)) out += o
                    }
                }
                if (out.isNotEmpty()) return out
            }
        }
        return out
    }

    private fun seriesTypeOf(absUrl: String): ItemType = when {
        absUrl.contains("/serie") || absUrl.contains("/season") ||
            absUrl.contains("/voir-series") || absUrl.contains("/anime") ||
            absUrl.contains("/animes-") || absUrl.contains("/episodes") ||
            absUrl.contains("/episode") -> ItemType.SERIES
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#")
            val epMark = Regex("""#(?:fx)?ep(?:isode)?=(\d+)""").find(item.url)?.groupValues?.get(1)
                // ★★★ V1.0.90: روابط حلقات Fluneo SPA الصريحة
                //   /anime/{slug}/saison-N/episode-M (السجل: الحلقات
                //   ظهرت بلا سيرفرات) تُعامل كصفحة حلقة كاملة.
                ?: Regex("""/saison-\d{1,2}/episode-\d{1,4}""")
                    .find(item.url)?.groupValues?.let { "spa" }
            val html = fetchPage(pageUrl, base() + "/")
                ?: throw IllegalStateException(
                    "تعذر جلب صفحة العمل — حماية الموقع نشطة الآن، أعد المحاولة"
                )
            val meta = readMeta(html, item)
            val serverMap = parseEpisodeServerTokens(html)

            if (epMark == "spa") {
                // ★★★ V1.0.90 — صفحة حلقة Fluneo SPA: المشغّل يُبنى
                //   بالجافاسكربت (HTML الخام صامت). نحاول أولاً
                //   بالمحللات الثابتة (data-v/أزرار DLE) ثم المتصفح
                //   الخفي للإطارات الحية، ثم مشغّل الموقع احتياطاً.
                val spaSources = ArrayList<VideoSource>()
                val toks = Regex("""data-v="([^"]{4,})"""").findAll(html)
                    .map { it.groupValues[1] }.distinct().take(MAX_SERVERS).toList()
                rememberShields(html, toks)
                toks.forEachIndexed { i, tok ->
                    spaSources += VideoSource(
                        id = "${cfg.id}:spav:$i",
                        label = "سيرفر ${i + 1}",
                        url = tok,
                        kind = SourceKind.WEB,
                        note = pageUrl
                    )
                }
                val iframeEmbeds = Regex(
                    """<iframe[^>]+src="(https?://[^"]+)"""",
                    RegexOption.DOT_MATCHES_ALL
                ).findAll(html).map { it.groupValues[1].trim() }
                    // ★★★ V1.0.97 — فلتر مضيف لا substring: كان يُسقط
                    //   cdn.myfluneo.eu (يحوي myfluneo.eu) فيُهدر مشغّل
                    //   الموقع على نطاقه الفرعي
                    .filter {
                        val h = runCatching {
                            java.net.URI(it).host?.lowercase()
                        }.getOrNull().orEmpty()
                        (siteHostOf(cfg.domain) == null || h != siteHostOf(cfg.domain)) &&
                            !it.contains("cloudflareinsights")
                    }
                    .take(MAX_SERVERS).toList()
                iframeEmbeds.forEachIndexed { i, emb ->
                    if (spaSources.none { it.url == emb }) {
                        spaSources += VideoSource(
                            id = "${cfg.id}:spai:$i",
                            label = "سيرفر ${spaSources.size + 1}",
                            url = emb,
                            kind = EmbedResolver.kindOf(emb),
                            note = pageUrl
                        )
                    }
                }
                if (spaSources.isEmpty()) {
                    val live = liveEmbedsViaWebView(pageUrl)
                    live.forEachIndexed { i, emb ->
                        spaSources += VideoSource(
                            id = "${cfg.id}:spal:$i",
                            label = "سيرفر ${i + 1}",
                            url = emb,
                            kind = EmbedResolver.kindOf(emb),
                            note = pageUrl
                        )
                    }
                }
                if (spaSources.isEmpty()) {
                    spaSources += VideoSource(
                        id = cfg.id + ":wvspa",
                        label = "مشغّل الموقع",
                        quality = "الحلقة داخل الموقع",
                        url = pageUrl,
                        kind = SourceKind.WEBVIEW,
                        note = pageUrl
                    )
                }
                return@withContext DetailInfo(
                    item = item,
                    plot = meta.plot,
                    posterUrl = meta.poster ?: item.posterUrl,
                    sources = spaSources,
                    isSeries = true
                )
            }
            if (epMark != null) {
                val n = epMark.toIntOrNull()
                    ?: throw IllegalStateException("رقم حلقة غير صالح")
                val (vfToks, vsToks) = serverMap[n]
                    ?: (emptyList<String>() to emptyList<String>())
                rememberShields(html, vfToks + vsToks)
                val sources = ArrayList<VideoSource>()
                vfToks.take(MAX_SERVERS / 2).forEachIndexed { i, tok ->
                    sources += epSource(n, true, i, tok, pageUrl)
                }
                vsToks.take(MAX_SERVERS / 2).forEachIndexed { i, tok ->
                    sources += epSource(n, false, i, tok, pageUrl)
                }
                // ★ V1.0.66 — صفحة حلقة DLE مستقلة ({M}-episode.html):
                //   سيرفراتها أزرار data-v داخل الصفحة نفسها (لا حاويات
                //   ep{N}vf) — أضفها كسيرفرات حلقة مباشرة
                if (sources.isEmpty() && pageUrl.contains("-episode.")) {
                    val toks = Regex("""data-v="([^"]{4,})"""").findAll(html)
                        .map { it.groupValues[1] }.distinct().take(MAX_SERVERS).toList()
                    rememberShields(html, toks)
                    toks.forEachIndexed { i, tok ->
                        sources += VideoSource(
                            id = "${cfg.id}:epd:$i",
                            label = "سيرفر ${i + 1}",
                            url = tok,
                            kind = SourceKind.WEB,
                            note = pageUrl
                        )
                    }
                }
                // ★★★ V1.0.90 — صفحة حلقة SPA (Fluneo): المشغّل يُبنى
                //   بالجافاسكربت بعد التحميل — HTML الخام صامت دوماً.
                //   نفتحها بالمتصفح الخفي ونجمع الإطارات الحية (نفس
                //   عامل V1.0.70) قبل الاحتياط:
                if (sources.isEmpty()) {
                    val live = liveEmbedsViaWebView(pageUrl)
                    live.forEachIndexed { i, emb ->
                        sources += VideoSource(
                            id = "${cfg.id}:liveep:$i",
                            label = "سيرفر ${i + 1}",
                            url = emb,
                            kind = EmbedResolver.kindOf(emb),
                            note = pageUrl
                        )
                    }
                }
                // ★★★ V1.0.85 — احتياط مشغّل الموقع للحلقة أيضاً:
                if (sources.isEmpty()) {
                    sources += VideoSource(
                        id = cfg.id + ":wvep",
                        label = "مشغّل الموقع",
                        quality = "الحلقة داخل الموقع",
                        url = pageUrl,
                        kind = SourceKind.WEBVIEW,
                        note = pageUrl
                    )
                }
                return@withContext DetailInfo(
                    item = item,
                    plot = meta.plot,
                    posterUrl = meta.poster ?: item.posterUrl,
                    sources = sources,
                    isSeries = true
                )
            }

            if (serverMap.isNotEmpty()) {
                val season = Regex("""(?:Saison|Season|S)\s*(\d{1,2})""")
                    .find(meta.title)?.groupValues?.get(1)?.toIntOrNull()
                val eps = serverMap.keys.sorted().map { n ->
                    EpisodeRef(
                        number = n,
                        label = "الحلقة $n",
                        url = pageUrl + "#fxep=$n",
                        season = season
                    )
                }
                return@withContext DetailInfo(
                    item = item.copy(title = meta.title.ifBlank { item.title }),
                    plot = meta.plot,
                    posterUrl = meta.poster ?: item.posterUrl,
                    episodes = eps,
                    sources = emptyList(),
                    isSeries = true
                )
            }

            // حلقات قالب Fluneo SPA: روابط /saison-N/episode-M
            val spaEps = parseSpaEpisodes(html)
            if (spaEps.isNotEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = meta.title.ifBlank { item.title }),
                    plot = meta.plot,
                    posterUrl = meta.poster ?: item.posterUrl,
                    episodes = spaEps,
                    sources = emptyList(),
                    isSeries = true
                )
            }

            // حلقات Dooplay: مراسٍ إلى /episodes-animes/ أو /season/ داخل الصفحة
            val dooEps = parseDooplayEpisodes(html)
            if (dooEps.isNotEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = meta.title.ifBlank { item.title }),
                    plot = meta.plot,
                    posterUrl = meta.poster ?: item.posterUrl,
                    episodes = dooEps,
                    sources = emptyList(),
                    isSeries = true
                )
            }

            // ★ V1.0.66 — حلقات DLE الفرنسية {N}-saison/{M}-episode.html
            //   (سجل sqn1dgc: دو لورد يعرض القوائم لكن صفحة العمل بلا
            //   سيرفرات — الحلقات روابط مستقلة داخل الصفحة)
            val dleEps = parseDleSeasonEpisodes(html, pageUrl)
            if (dleEps.isNotEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = meta.title.ifBlank { item.title }),
                    plot = meta.plot,
                    posterUrl = meta.poster ?: item.posterUrl,
                    episodes = dleEps,
                    sources = emptyList(),
                    isSeries = true
                )
            }

            // فيلم/صفحة عمل: أزرار data-v + iframes مباشرة
            val filmTokens = Regex("""data-v="([^"]{4,})"""").findAll(html)
                .map { it.groupValues[1] }.distinct().take(MAX_SERVERS).toList()
            rememberShields(html, filmTokens)

            // ★★★ V1.0.69 (سجل دو لورد sqsx82m): صفحة الحلقة/العمل
            //   تُجلب 200 (75KB) لكن بلا data-v ولا iframe ظاهر — قوالب
            //   DLE الفرنسية تحمل المشغلات بأزرار [data-src] (عائلة
            //   moviz المقيسة) وروابط video.php وأطر lazy
            //   (data-litespeed-src). نجمعها كلها قبل رمي «لا سيرفرات»:
            val dleButtons = Regex(
                """(?:data-src|data-player|data-embed|data-litespeed-src)="(https?://[^"]{8,})""""
            ).findAll(html).map { it.groupValues[1].trim() }
                .filter { !it.contains(cfg.domain) && !it.contains("cloudflareinsights") }
                .distinct().take(MAX_SERVERS).toList()
            // ★★★ V1.0.71 — مراسي «Lien N : HOST» المرئية (فيديو المستخدم
            //   2026-11-22): صفحات Voir الفرنسية تكتب أزرار السيرفرات كمراسي
            //   <a href="https://voe.../e/xxx">Lien 1 : VOE</a> — العنوان نص
            //   مرئي في الصفحة الحية لكن النمط لم يُلتقط قط. أي مرساة
            //   نصها Lien {رقم} : {اسم} نلتقط رابطها (مطلق أو نسبي يُجعل
            //   مطلقاً) ونستبعد نطاق الموقع (روابط داخلية هامشية).
            val lienAnchors = Regex(
                """<a[^>]+href="([^"]+)"[^>]*>[^<]{0,40}Lien\s*\d{1,2}\s*:\s*[^<]{1,30}"""
            ).findAll(html).mapNotNull { m ->
                absolutize(m.groupValues[1].trim())
            }.filter {
                !it.contains(cfg.domain) && !it.contains("cloudflareinsights")
            }.distinct().take(MAX_SERVERS).toList()
            val dleVideoPhp = Regex(
                """href="([^"]*(?:/video\.php|/player\.php|\?video=|/lecteur/)[^"]*)""""
            ).findAll(html).mapNotNull { absolutize(it.groupValues[1]) }
                .distinct().take(MAX_SERVERS).toList()
            val iframeEmbeds = Regex(
                """<iframe[^>]+src="(https?://[^"]+)"""",
                RegexOption.DOT_MATCHES_ALL
            ).findAll(html).map { it.groupValues[1].trim() }
                .filter { !it.contains(cfg.domain) && !it.contains("cloudflareinsights") }
                .take(MAX_SERVERS).toList()

            val sources = ArrayList<VideoSource>()
            filmTokens.forEachIndexed { i, tok ->
                sources += VideoSource(
                    id = "${cfg.id}:film:$i",
                    label = "سيرفر ${i + 1}",
                    url = tok,
                    kind = SourceKind.WEB,
                    note = pageUrl
                )
            }
            iframeEmbeds.forEachIndexed { i, emb ->
                sources += VideoSource(
                    id = "${cfg.id}:embed:$i",
                    label = "سيرفر ${filmTokens.size + i + 1}",
                    url = emb,
                    kind = EmbedResolver.kindOf(emb),
                    note = pageUrl
                )
            }
            // ★ V1.0.69 — أزرار DLE [data-src] (عائلة القوالب الفرنسية):
            dleButtons.forEachIndexed { i, emb ->
                if (sources.none { it.url == emb }) {
                    sources += VideoSource(
                        id = "${cfg.id}:dle:$i",
                        label = "سيرفر ${sources.size + 1}",
                        url = emb,
                        kind = EmbedResolver.kindOf(emb),
                        note = pageUrl
                    )
                }
            }
            // ★★★ V1.0.71 — مراسي «Lien N : HOST» (فيديو المستخدم):
            //   أزرار السيرفرات المرئية بنصها — أولوية على video.php
            lienAnchors.forEachIndexed { i, emb ->
                if (sources.none { it.url == emb }) {
                    sources += VideoSource(
                        id = "${cfg.id}:lien:$i",
                        label = "سيرفر ${sources.size + 1}",
                        url = emb,
                        kind = EmbedResolver.kindOf(emb),
                        note = pageUrl
                    )
                }
            }
            // ★ V1.0.69 — روابط player.php/video.php الداخلية تُحل عبر
            //   WebView (صفحة المشغّل تنفتح وتقرأ إطارها):
            dleVideoPhp.forEachIndexed { i, vp ->
                if (sources.none { it.url == vp }) {
                    sources += VideoSource(
                        id = "${cfg.id}:vp:$i",
                        label = "سيرفر ${sources.size + 1}",
                        url = vp,
                        kind = SourceKind.WEB,
                        note = pageUrl
                    )
                }
            }
            // ★★★ V1.0.70 (سجل دو لورد sqsx82m: صفحة الحلقة تُجلب
            //   200 بـ75KB لكن لا data-v ولا iframe ولا data-src في
            //   HTML الخام — المشغّل يُبنى بجافاسكربت بعد التحميل):
            //   فتح الصفحة نفسها بمتصفح خفي وانتظار بناء المشغّل ثم
            //   جمع كل إطارات src الخارجية الحية + أزرار [data-src]
            //   التي ينشئها السكربت. ميزانية 35ث (كافية لبناء مشغلات
            //   DLE المتأخرة) ومرة واحدة فقط إن كان HTML الخام صامتاً.
            if (sources.isEmpty()) {
                val liveEmbeds = liveEmbedsViaWebView(pageUrl)
                liveEmbeds.forEachIndexed { i, emb ->
                    sources += VideoSource(
                        id = "${cfg.id}:live:$i",
                        label = "سيرفر ${i + 1}",
                        url = emb,
                        kind = EmbedResolver.kindOf(emb),
                        note = pageUrl
                    )
                }
            }
            // ★★★ V1.0.85 — سجل stf30rr: أزرار دو لورد تُبنى
            //   ديناميكياً وقد تغفل عنها كل المحللات — مشغّل الموقع
            //   يفتح الصفحة الحية داخل التطبيق (WebView) مثل العربي
            //   بلس بدل رمي «لا سيرفرات» على المستخدم.
            if (sources.isEmpty()) {
                sources += VideoSource(
                    id = cfg.id + ":wv:0",
                    label = "مشغّل الموقع",
                    quality = "المشاهدة داخل الموقع",
                    url = pageUrl,
                    kind = SourceKind.WEBVIEW,
                    note = pageUrl
                )
            }
            DetailInfo(
                item = item.copy(title = meta.title.ifBlank { item.title }),
                plot = meta.plot,
                posterUrl = meta.poster ?: item.posterUrl,
                sources = sources,
                isSeries = false
            )
        }

    /**
     * ★★★ V1.0.70 — إطارات المشغّل الحية عبر متصفح خفي: يفتح صفحة
     * العمل/الحلقة، ينتظر ~14ث لبناء الجافاسكربت (مشغّلات DLE تُبنى
     * بعد التحميل وتضبط إطاراتها بـsrc)، ثم يجمع كل src إطار خارجي +
     * أزرار [data-src]/[data-player]. يعيد الروابط المطلقة فقط ويستبعد
     * نطاق الموقع نفسه (إطارات داخلية هامشية) والتحليلات.
     */
    private suspend fun liveEmbedsViaWebView(pageUrl: String): List<String> {
        val js = """
            (function(){
              var seen = {};
              // ★★★ V1.0.71 (فيديو المستخدم): نقر «Regarder» بعد ثانيتين
              //   من التحميل — الزر يفتح قائمة السيرفرات (Lien N) بإطار
              //   مشغّل داخل الصفحة الحية. بعدها تجمع الجولات كل ما ظهر.
              setTimeout(function(){
                var btns = document.querySelectorAll(
                  'a,button,input[type="submit"]');
                for (var b = 0; b < btns.length; b++){
                  var t = (btns[b].textContent || btns[b].value || '').trim();
                  // ★★★ V1.0.97 — كلمات بدء فرنسية/عربية (كان Regarder
                  //   فقط: صفحات ماي فلونيو تستعمل Voir/Lecture/Démarrer
                  //   أيضاً) — \b لا يعمل مع العربية فنطابق الكلمة كاملة
                  if (/^(?:regarder|voir|lecture|d[ée]marrer|lire|play|مشاهدة|تشغيل)[\s:!?…]|^(?:regarder|voir|lecture|d[ée]marrer|lire|play|مشاهدة|تشغيل)$/i.test(t) ||
                      t.indexOf('Regarder') === 0){
                    try { btns[b].click(); } catch(e){}
                    break;
                  }
                }
              }, 2000);
              function grab(){
                var out = [];
                var frames = document.querySelectorAll('iframe[src]');
                for (var i = 0; i < frames.length; i++){
                  var u = frames[i].src;
                  if (u && u.indexOf('http') === 0) out.push(u);
                }
                var btns = document.querySelectorAll('[data-src],[data-player],[data-embed]');
                for (var j = 0; j < btns.length; j++){
                  var v = btns[j].getAttribute('data-src') ||
                          btns[j].getAttribute('data-player') ||
                          btns[j].getAttribute('data-embed') || '';
                  if (v && v.indexOf('http') === 0) out.push(v);
                }
                return out;
              }
              var rounds = 0;
              var timer = setInterval(function(){
                var urls = grab();
                for (var k = 0; k < urls.length; k++){
                  if (!seen[urls[k]]) seen[urls[k]] = 1;
                }
                rounds++;
                if (rounds >= 10) {  // ~20ث من الاقتناع بعد التحميل
                  clearInterval(timer);
                  var all = [];
                  for (var key in seen) all.push(key);
                  window.__wtResult = JSON.stringify({ok:true, embeds: all});
                  window.__wtDone = true;
                }
              }, 2000);
              // استسلام مبكر إن فشل كل شيء (صفحة خطأ):
              setTimeout(function(){
                if (!window.__wtDone) {
                  clearInterval(timer);
                  var all2 = [];
                  for (var key2 in seen) all2.push(key2);
                  window.__wtResult = JSON.stringify({ok:true, embeds: all2});
                  window.__wtDone = true;
                }
              }, 50000);
            })();
        """.trimIndent()
        val raw = runCatching {
            WebViewFetch.evaluateInPage(
                pageUrl,
                js,
                timeoutMs = 75_000L,
                waitForJs = null
            )
        }.getOrNull() ?: return emptyList()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (!obj.optBoolean("ok")) return emptyList()
        val arr = obj.optJSONArray("embeds") ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val u = arr.optString(i).trim()
            // ★★★ V1.0.97 — مقارنة مضيف لا substring (فرع liveEmbeds)
            val pageHost = runCatching {
                java.net.URI(u).host?.lowercase()
            }.getOrNull().orEmpty()
            if (u.startsWith("http") &&
                (siteHostOf(cfg.domain) == null || pageHost != siteHostOf(cfg.domain)) &&
                !u.contains("cloudflareinsights") &&
                !u.contains("googletagmanager") &&
                !u.contains("doubleclick") &&
                !u.contains("google-analytics")) {
                out += u
            }
        }
        return out.distinct().take(MAX_SERVERS)
    }

    /** روابط /saison-N/episode-M داخل صفحة الأنمي (Fluneo SPA) */
    private fun parseSpaEpisodes(html: String): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        for (m in Regex(
            """href="([^"]*/saison-(\d{1,2})/episode-(\d{1,4})[^"]*)""""
        ).findAll(html)) {
            val href = m.groupValues[1]
            val season = m.groupValues[2].toIntOrNull()
            val n = m.groupValues[3].toIntOrNull() ?: continue
            val abs = absolutize(href) ?: continue
            val key = "S${season ?: 1}E$n"
            out.putIfAbsent(
                key,
                EpisodeRef(
                    number = n,
                    label = "الموسم ${season ?: 1} · الحلقة $n",
                    url = abs,
                    season = season
                )
            )
        }
        return out.values.sortedBy { (it.season ?: 1) * 10000 + it.number }
    }

    /** مراسي حلقات Dooplay (/episodes-animes/{slug} أو /season/{slug}-{N}) */
    private fun parseDooplayEpisodes(html: String): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        var idx = 0
        for (m in Regex(
            """href="([^"]*(?:/episodes-animes/|/season/|/episode/)[^"]*)""""
        ).findAll(html)) {
            val href = absolutize(m.groupValues[1]) ?: continue
            // رقم الحلقة من السلَغ إن وُجد (…-episode-N أو /episode-N)
            val n = Regex("""(?:episode-|-ep-|-e)(\d{1,4})(?:[/-]|\.[a-z]+)?$""")
                .find(href.trimEnd('/'))?.groupValues?.get(1)?.toIntOrNull()
            val season = Regex("""(?:saison-|season-|-s)(\d{1,2})(?:[/-]|\.[a-z]+)?$""")
                .find(href.trimEnd('/'))?.groupValues?.get(1)?.toIntOrNull()
            val key = href.substringBefore("#")
            if (out.containsKey(key)) continue
            idx += 1
            out[key] = EpisodeRef(
                number = n ?: idx,
                label = if (n != null) "الحلقة $n" else "حلقة $idx",
                url = key,
                season = season
            )
        }
        return out.values.take(MAX_CARDS)
    }

    /**
     * ★★★ V1.0.66 — حلقات DLE الفرنسية (سجل sqn1dgc 17:44: دو لورد يعرض
     *   القوائم لكن كل صفحة عمل ترمي «لا سيرفرات»): صفحة المسلسل تحمل
     *   روابط المواسم والحلقات بصيغة الموقع نفسها المقيسة من فهرسه:
     *   /voir-series/{cat}/{id}-{slug}/{N}-saison/{M}-episode.html
     *   (مثال مقيس: action_s/1417-chicago-fire/14-saison/12-episode.html)
     *   وكذلك روابط المواسم المجردة {N}-saison/ (شبكة حلقات كاملة فيها).
     *   نلتقط: (1) روابط الحلقات المباشرة، (2) روابط المواسم المجردة
     *   وتُجلب شبكة حلقاتها في detail التالي (المستخدم يفتح «الموسم N»
     *   فتُعرض حلقاته).
     */
    private fun parseDleSeasonEpisodes(html: String, pageUrl: String? = null): List<EpisodeRef> {
        val out = LinkedHashMap<String, EpisodeRef>()
        // (أ) روابط الحلقات المباشرة {N}-saison/{M}-episode.html
        //   ★★★ V1.0.85 — سجل stf30rr: أنماط إضافية للعائلة الفرنسية
        //   الجديدة: {slug}-saison-{N}/episode-{M}.html · /saison-N/
        //   episode-M · ?season=N&episode=M · …-{M}-episode-{N}.html
        val epPatterns = listOf(
            """href="([^"]*?/(\d{1,2})-saison/(\d{1,3})-episode\.html[^"]*)"""",
            """href="([^"]*?-saison-(\d{1,2})/episode-(\d{1,3})\.html[^"]*)"""",
            """href="([^"]*?/saison-(\d{1,2})/episode-(\d{1,3})[^"\s]*)"""",
            """href="([^"]*?/(\d{1,2})-saison/(\d{1,3})-episode[^"\s]*)""""
        )
        for (pat in epPatterns) {
        for (m in Regex(pat).findAll(html)) {
            // ★ V1.0.69 — تشذيب أي شرطة ختامية (نمط دو لورد):
            val href = (absolutize(m.groupValues[1]) ?: continue).trimEnd('/')
            val season = m.groupValues[2].toIntOrNull()
            val n = m.groupValues[3].toIntOrNull() ?: continue
            val key = href.substringBefore("#")
            out.putIfAbsent(
                key,
                EpisodeRef(
                    number = n,
                    label = "الموسم ${season ?: 1} · الحلقة $n",
                    url = key,
                    season = season
                )
            )
        }
        } // نهاية نمط حلقات إضافي
        // ★★★ V1.0.85 — سجل stf30rr: صفحة عمل دو لورد تعرض المواسم
        //   بروابط جديدة: {slug}-saison-{N}.html و/voir-series/…/
        //   saison-{N} ومراسي نصها «Saison N» — نلتقطها جميعاً
        //   كحلقات وسيطة قبل النمط القديم.
        if (out.isEmpty()) {
            for (m in Regex(
                """href="([^"]*(?:saison-[0-9]{1,2}|-saison-[0-9]{1,2}\.html|/saison/[0-9]{1,2})[^"]*)""""
            ).findAll(html)) {
                val href = (absolutize(m.groupValues[1]) ?: continue).trimEnd('/')
                if (href.contains("-episode.")) continue
                val sn = Regex("""(?:saison|season)[-_/ ?]([0-9]{1,2})""", RegexOption.IGNORE_CASE)
                    .find(href)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val key = href.substringBefore("#")
                out.putIfAbsent(
                    key,
                    EpisodeRef(
                        number = sn,
                        label = "الموسم $sn",
                        url = key,
                        season = sn
                    )
                )
            }
            // مراسي نصها «Saison N» صريحاً (أزرار دون رابط مطابق أعلاه)
            if (out.isEmpty()) {
                for (m in Regex(
                    """<a[^>]+href="([^"]+)"[^>]*>\s*(?:Saison|Season|S)\s*([0-9]{1,2})\s*<""",
                    RegexOption.IGNORE_CASE
                ).findAll(html)) {
                    val href = (absolutize(m.groupValues[1]) ?: continue).trimEnd('/')
                    if (!href.contains(cfg.domain) && !href.startsWith("/")) continue
                    val sn = m.groupValues[2].toIntOrNull() ?: continue
                    out.putIfAbsent(
                        href.substringBefore("#"),
                        EpisodeRef(
                            number = sn,
                            label = "الموسم $sn",
                            url = href.substringBefore("#"),
                            season = sn
                        )
                    )
                }
            }
        }
        // (ب) روابط المواسم المجردة {N}-saison.html — تُعرض كحلقات
        //     وسيطة تُفكّ في detail التالي (شبكة حلقات الموسم داخلها).
        //     ★ V1.0.67 (سجل sqpi3z9 18:53): رابط V66 كان يضيف شرطة
        //     زائدة «{N}-saison.html/» فيرد الموقع 404 (صفحة خطأ DLE
        //     بحجم 2KB) — DLE بلا شرطة ختامية أصلاً. نحافظ على الرابط
        //     كما ورد في الصفحة حرفياً.
        if (out.isEmpty()) {
            for (m in Regex(
                """href="([^"]*?/(\d{1,2})-saison[^"]*)""""
            ).findAll(html)) {
                // ★★★ V1.0.69 (سجل sqsx82m 18:53: طلبات
                //   «{N}-saison.html/» بشرطة ختامية ترمي 404): بعض
                //   صفحات دو لورد تكتب الروابط بالشرطة حرفياً —
                //   DLE لا يقبلها. نشذّبها دائماً.
                val href = (absolutize(m.groupValues[1]) ?: continue).trimEnd('/')
                // تجاهل روابط الحلقات العميقة (طُرحت أعلاه أو فارغة)
                if (href.contains("-episode.")) continue
                // ★★★ V1.0.87 — سجل stig1nl: صفحة الموسم نفسها تحمل
                //   روابط مواسم شقيقة — نستبعد الرابط الحالي وإلا
                //   يظهر الموسم المفتوح حلقةً وسيطة لنفسه («1 حلقة»).
                if (pageUrl != null &&
                    href.substringBefore("#").equals(pageUrl.trimEnd('/'), ignoreCase = true)) continue
                val season = m.groupValues[2].toIntOrNull()
                val key = href.substringBefore("#")
                if (key.isBlank()) continue
                out.putIfAbsent(
                    key,
                    EpisodeRef(
                        number = 1,
                        label = "الموسم ${season ?: 1} — افتح لعرض الحلقات",
                        url = key,
                        season = season
                    )
                )
            }
        }
        return out.values.sortedBy { (it.season ?: 1) * 10000 + it.number }.take(MAX_CARDS)
    }

    /** بطاقة سيرفر حلقة: الأصلية أولاً والمدبلجة VF خيار موسوم (V1.0.130) */
    private fun epSource(
        ep: Int, vf: Boolean, idx: Int, token: String, pageUrl: String
    ): VideoSource = VideoSource(
        id = "${cfg.id}:ep$ep:${if (vf) "vf" else "vs"}$idx",
        label = if (vf) "مدبلجة VF · سيرفر ${idx + 1}"
                else "مترجمة · سيرفر ${idx + 1}",
        url = token,
        kind = SourceKind.WEB,
        note = pageUrl,
        // ★★★ V1.0.130 — عكس سياسة v92 (طلب المستخدم 2026-12-01: «يشغل
        //   النسخة الاصلية و يجلب الفرنسية الفرنسية تكون مكتوب عليها VF
        //   حتى اقدر افرق بينهما»): الافتراضي = الأصلية المترجمة،
        //   والمدبلجة VF خيار يفتحه المشاهد من قائمة السيرفرات (الوسم
        //   يميزهما دائماً)
        priority = if (vf) 1 else 0
    )

    /** حاويات حلقات قالب العائلة: class="ep{N}vf"/"ep{N}vs" */
    private fun parseEpisodeServerTokens(html: String): Map<Int, Pair<List<String>, List<String>>> {
        val marks = Regex("""class="ep(\d{1,3})v([fs])"""").findAll(html).toList()
        if (marks.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Int, Pair<MutableList<String>, MutableList<String>>>()
        for ((i, m) in marks.withIndex()) {
            val n = m.groupValues[1].toIntOrNull() ?: continue
            if (n < 1) continue
            val isVf = m.groupValues[2] == "f"
            val start = m.range.last + 1
            val end = marks.getOrNull(i + 1)?.range?.first
                ?: minOf(html.length, start + 6000)
            val block = html.substring(start, end.coerceAtMost(html.length))
            val toks = Regex("""data-v="([^"]{4,})"""").findAll(block)
                .map { it.groupValues[1] }.distinct().toList()
            if (toks.isEmpty()) continue
            val pair = out.getOrPut(n) { mutableListOf<String>() to mutableListOf<String>() }
            if (isVf) pair.first.addAll(toks) else pair.second.addAll(toks)
        }
        return out
    }

    /** وسوم og:* وشعار الصفحة */

    /** ★★★ V1.0.87 (سجل stig1nl) — دو لورد يضع في og:image وفي src
     *  الصور مؤقتاً loading.gif من قالب الموقع — البوستر الوهمي يعطل
     *  الحقيقي (يُحفظ في الكاش ويعرض دوارة/رمز تحميل). أي رابط يحمل
     *  مؤقتاً تحميل (loading/spinner/placeholder/blank/1x1) ليس بوستراً
     *  ويرفض مركزياً هنا — فيسقط للثابت أو يُستخرج من مصدر أصدق. */
    private fun realPoster(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val u = url.trim()
        if (!u.startsWith("http")) return null
        val low = u.lowercase()
        val fake = listOf("loading", "spinner", "placeholder", "blank", "no-image",
            "noimage", "default", "thumb-none", "1x1", "pixel", "dummy", "lazyload")
        if (fake.any { low.contains(it) }) return null
        if (low.endsWith(".gif") || low.endsWith(".svg")) return null
        return u
    }

    private fun readMeta(html: String, item: CatalogItem): Meta {
        val title = Regex(
            """<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']"""
        ).find(html)?.groupValues?.get(1)?.trim()
            ?.substringBefore(" » ")?.takeIf { it.isNotBlank() }
            ?: Regex("""<title>([^<]+)</title>""").find(html)?.groupValues?.get(1)?.trim()
                ?.substringBefore(" » ")?.takeIf { it.isNotBlank() }
            ?: item.title
        val poster = realPoster(
            Regex(
                """<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']"""
            ).find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.startsWith("http") }
        ) ?: realPoster(
            // ★ V1.0.87 — JSON-LD/image ثانوي حين تكون og:image وهمية:
            Regex(
                """"image"\s*:\s*"([^"]+)""""
            ).find(html)?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
        ) ?: realPoster(item.posterUrl)
        val plot = Regex(
            """<meta[^>]*property=["']og:description["'][^>]*content=["']([^"']+)["']"""
        ).find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.length > 10 }
        return Meta(title, poster, plot)
    }

    private data class Meta(val title: String, val poster: String?, val plot: String?)

    // ═══════════════════════════════════════════════════════════
    // الحل: أياكس السيرفر ← الموزّع الموحد
    // ═══════════════════════════════════════════════════════════

    private class AjaxShield(
        val key: String,
        val salt: String,
        private val seed: Long,
        private val mult: Long
    ) {
        fun signature(v: String): String {
            var h = seed
            for (c in "$v|$key|$salt") h = ((h * mult) + c.code) and 0x7FFFFFFFL
            return "%08x".format(h)
        }
    }

    private fun crackAjaxShield(html: String): AjaxShield? {
        val m = Regex(
            """var\s+_a\s*=\s*\[([\d,\s]+)\]\s*,\s*_m\s*=\s*(\d+)\s*,\s*_in\s*=\s*(\d+)\s*,\s*_mu\s*=\s*(\d+)"""
        ).find(html) ?: return null
        val bytes = m.groupValues[1].split(",").mapNotNull { it.trim().toIntOrNull() }
        if (bytes.size < 8) return null
        val mm = m.groupValues[2].toIntOrNull() ?: return null
        val d = StringBuilder()
        for (b in bytes) d.append((b xor mm).toChar())
        val parts = d.toString().split("|")
        if (parts.size < 2 || parts[0].length < 6 || parts[1].length < 4) return null
        val seed = m.groupValues[3].toLongOrNull() ?: return null
        val mult = m.groupValues[4].toLongOrNull() ?: return null
        if (seed <= 0 || mult <= 0) return null
        return AjaxShield(parts[0], parts[1], seed, mult)
    }

    private val shieldByToken =
        java.util.concurrent.ConcurrentHashMap<String, AjaxShield>()

    private fun rememberShields(html: String, tokens: List<String>) {
        if (tokens.isEmpty()) return
        val shield = crackAjaxShield(html) ?: return
        if (shieldByToken.size > 4000) shieldByToken.clear()
        for (t in tokens) shieldByToken[t] = shield
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val referer = source.note?.takeIf { it.startsWith("http") } ?: base() + "/"
            var embed = source.url.trim()
            // ★★★ V1.0.70 — صفحة مشغّل داخلية على نطاق الموقع نفسه
            //   (video.php / player.php / lecteur): هذه ليست تضميناً
            //   لمضيف خارجي بل صفحة DLE تُبنى بالجافاسكربت — فتحها
            //   بالمتصفح الخفي واعتراض أول بث وسائط من حركتها
            //   (نفس عامل النقر المستخدم لفجر — أزرار «Voir» تنقر).
            if (embed.startsWith("http") && embed.contains(cfg.domain)) {
                val grabbed = runCatching {
                    WebViewPlayerSource.grabSource(
                        AppContext.instance, embed, referer,
                        timeoutMs = 75_000L,
                        options = WebViewPlayerSource.GrabOptions(
                            diagSiteId = cfg.id,
                            clickServers = true,
                            firstClickDelayMs = 12_000L,
                            resolveEmbeds = false,
                            // ★★★ V1.0.97 (سجل V96 ماي فلونيو: مقطع 10
                            //   ثوانٍ قُدِّم كالبث): mp4 من مضيف الصفحة نفسها
                            //   = إعلان غالباً — يُركن مرشحاً أخيراً
                            parkSameHostMp4 = true
                        )
                    )
                }.getOrNull()
                val gu = grabbed?.url?.takeIf { it.startsWith("http") }
                if (!gu.isNullOrBlank()) {
                    // ★★★ V1.0.97 — إعلان mp4 قصير من مضيف الصفحة (قياس
                    //   V96: 10 ثوانٍ) لا يُفشل المصدر: نحاول حله، وإن
                    //   رفضه فاحص العقلانية (إعلان) نجمع الإطارات الحية
                    val solved = runCatching {
                        EmbedResolver.resolve(
                            source.copy(url = gu, kind = EmbedResolver.kindOf(gu)),
                            referer
                        )
                    }.getOrNull()
                    if (solved != null) return@withContext solved
                }
                // لم تظهر وسائط مباشرة؟ نجمع إطاراتها الخارجية ونحل أولها:
                val inner = liveEmbedsViaWebView(embed)
                // ★★★ v125 (سجل s36q1li — ماي فلونيو: فشل المشغّل بعد 95ث
                //   من متصفحين خفيين): صفحات Next.js تحمل روابط مشغلاتها في
                //   JSON التسليم SSR قبل أي نقرة — فالمسح الخام لصفحة
                //   الحلقة (تُجلب مباشرة 200) عن أي رابط تضمين قياسي (‎/e/‏
                //   أو ‎/embed…‎) لغير نطاق الموقع نفسه يلتقط المشغل فوراً
                val first = inner.firstOrNull()
                    ?: runCatching {
                        withContext(Dispatchers.IO) { Http.fetch(embed, referer = referer) }
                    }.getOrNull()?.takeIf { it.isOk }?.body.orEmpty()
                        .let { html ->
                            // ★★★ v126 (سجل s3fkmw0 — دولورد «الأعمال لا
                            //   تشتغل»): روابط تضمين عائلة DLE تأتي بصيغة
                            //   ‎embed-{id}.html‏ التاريخية (بلا مقطع مسار
                            //   بعد embed) — النمط السابق كان يفوّتها كلها
                            Regex(
                                """https?://[A-Za-z0-9.-]+/(?:e|embed(?:-[A-Za-z0-9]+)?)/[A-Za-z0-9_-]{5,}""" +
                                    """|https?://[A-Za-z0-9.-]+/embed-[A-Za-z0-9_-]{5,}\.html"""
                            ).findAll(html).map { it.value }.distinct()
                                .firstOrNull { !it.contains(cfg.domain) }
                        }
                    ?: throw IllegalStateException(
                        "تعذر استخراج المشغّل من هذه الصفحة — جرّب سيرفراً آخر"
                    )
                return@withContext EmbedResolver.resolve(
                    source.copy(url = first, kind = EmbedResolver.kindOf(first)),
                    referer
                )
            }
            if (embed.startsWith("http")) {
                return@withContext EmbedResolver.resolve(
                    source.copy(url = embed, kind = EmbedResolver.kindOf(embed)),
                    referer
                )
            }
            embed = ajaxPlayer(embed, referer)
            if (embed.isBlank()) {
                throw IllegalStateException("هذا السيرفر محذوف من الموقع — جرّب سيرفراً آخر")
            }
            EmbedResolver.resolve(
                source.copy(url = embed, kind = EmbedResolver.kindOf(embed)),
                referer
            )
        }

    private suspend fun ajaxPlayer(token: String, referer: String): String {
        val shield = shieldByToken[token]
        val form: Map<String, String> = if (shield != null) {
            mapOf(
                "v" to token, "k" to shield.key,
                "s" to shield.signature(token), "t" to "1", "b" to "1"
            )
        } else {
            mapOf("v" to token, "k" to "", "b" to "1")
        }
        var lastBody = ""
        for (attempt in 0 until 3) {
            val r = Http.postForm(
                base() + "/ajax_player.php",
                form,
                referer = referer,
                extraHeaders = mapOf(
                    "Origin" to base(),
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "application/json, text/javascript, */*; q=0.01",
                    "Accept-Language" to "fr-FR,fr;q=0.9,en-US;q=0.8,en;q=0.7"
                )
            )
            lastBody = r.body
            if (r.isOk && !looksBlocked(lastBody)) break
            if (attempt < 2) kotlinx.coroutines.delay(900L)
        }
        if (lastBody.isBlank() || looksBlocked(lastBody)) {
            throw IllegalStateException("بوابة سيرفرات الموقع محجوبة الآن (حماية) — أعد المحاولة")
        }
        return runCatching {
            JSONObject(lastBody).optString("u", "").trim()
        }.getOrDefault("")
    }

    // ═══════════════════════════════════════════════════════════
    // أدوات
    // ═══════════════════════════════════════════════════════════

    /** ★ V1.0.97 — مضيف النطاق بصيغة URI قياسية (مع https إن غاب) */
    private fun siteHostOf(domain: String): String? = runCatching {
        java.net.URI(if (domain.contains("://")) domain else "https://$domain").host?.lowercase()
    }.getOrNull()

    private fun absolutize(href: String): String? {
        if (href.startsWith("http")) return href
        if (href.startsWith("//")) return "https:$href"
        if (href.startsWith("/")) return base() + href
        return null
    }

    private fun clean(s: String?): String =
        // ★ V1.0.91 — فك كيانات HTML الشائعة (سجل stydsqw: «A
        //   Returner&#x27;s Magic» ظهر حرفياً في القائمة والبحث)
        (s ?: "").replace("&amp;", "&").replace("&#039;", "'")
            .replace("&#x27;", "'").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("\\s+"), " ").trim()
}

/** ★ المصدر — myfluneo.eu (طلب المستخدم 2026-11-21): قالب Fluneo SPA
 *  — القوائم /catalog?genre=… وصفحات /anime/{slug}/saison-N/episode-M
 *  (مقيس من الفهرس: catalog?genre=Derniers%20ajouts · schedule) */
object MyFluneoSite : FluneoTemplateSite(FluneoTemplateSite.Cfg(
    id = "myfluneo",
    title = "45 · ماي فلونيو",
    tagline = "أنمي بالدبلجة والترجمة الفرنسية",
    accentColor = 0xFF00ACC1,
    domain = "myfluneo.eu",
    cardStyle = FluneoTemplateSite.CardStyle.FLUNEO_SPA,
    category = SiteCategory.ANIME,
    pageStyle = FluneoTemplateSite.PageStyle.QUERY_PAGE,
    tabs = listOf(
        Triple("latest", "أحدث الإضافات", "/catalog?genre=Derniers%20ajouts"),
        Triple("action", "أكشن", "/catalog?genre=Action"),
        Triple("aventure", "مغامرة", "/catalog?genre=Aventure"),
        Triple("fantastique", "خيال", "/catalog?genre=Fantastique"),
    )
))

/** ★ المصدر — streaming-integrale.com (طلب المستخدم 2026-11-21):
 *  قالب Dooplay WordPress — /serie/{slug} · /movie/{slug} ·
 *  /episodes-animes/page/N · /category/{slug}/page/N · /letter/{حرف} */
object StreamingIntegraleSite : FluneoTemplateSite(FluneoTemplateSite.Cfg(
    id = "streamingintegrale",
    title = "44 · ستريمينغ إنتغرال",
    tagline = "أفلام ومسلسلات وأنمي فرنسي VF/VOSTFR",
    accentColor = 0xFF43A047,
    domain = "streaming-integrale.com",
    cardStyle = FluneoTemplateSite.CardStyle.DOOPLAY,
    tabs = listOf(
        Triple("animes", "أنمي", "/episodes-animes"),
        Triple("movies", "أفلام", "/movies"),
        Triple("series", "مسلسلات", "/series"),
    )
))

/** ★ المصدر — french-anime.com (طلب المستخدم 2026-11-21): DLE أنمي —
 *  /animes-vf/page/N · /animes-vostfr/page/N · /genre/{slug} · /lastnews */
object FrenchAnimeSite: FluneoTemplateSite(FluneoTemplateSite.Cfg(
    id = "frenchanime",
    title = "55 · أنمي فرنسي",
    tagline = "أنمي بالدبلجة والترجمة الفرنسية",
    accentColor = 0xFFEC407A,
    domain = "french-anime.com",
    cardStyle = FluneoTemplateSite.CardStyle.DLE,
    category = SiteCategory.ANIME,
    tabs = listOf(
        Triple("vf", "مدبلجة VF", "/animes-vf"),
        Triple("vostfr", "مترجمة VOSTFR", "/animes-vostfr"),
        Triple("latest", "الأحدث", "/lastnews"),
    )
))

/** ★ المصدر — dulourd.cash (طلب المستخدم 2026-11-21): DLE كلاسيكي —
 *  /voir-series/{cat}/{id}-{slug}.html (مثال مقيس: drame_s/702-gomorra.html)
 *  و/voir-series/annee/{سنة} — الأفلام عبر /voir-films (اكتشاف ذاتي) */
object DulourdSite : FluneoTemplateSite(FluneoTemplateSite.Cfg(
    id = "dulourd",
    title = "41 · دو لورد",
    tagline = "مسلسلات فرنسية VF/VOSTFR",
    accentColor = 0xFF6D4C41,
    domain = "www.dulourd.cash",
    cardStyle = FluneoTemplateSite.CardStyle.DLE,
    // ★★★ V1.0.72 (سجل sruntm4): /voir-films يرد 404 (54KB صفحة
    //   خطأ DLE) — دو لورد مسلسلات حصراً بطل المستخدم الصريح
    tabs = listOf(
        Triple("series", "مسلسلات", "/voir-series"),
    )
))
