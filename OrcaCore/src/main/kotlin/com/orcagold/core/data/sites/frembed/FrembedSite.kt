package com.orcagold.core.data.sites.frembed

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ★★ v63 — المصدر 29: فريمبد — frembed.uno (قياس حي 2026-10-31)
 *
 * موقع فرنسي (أفلام/مسلسلات/أنمي VF-VOSTFR) بواجهة Next.js و★ واجهة
 * API عامة رسمية موثقة بلا مفتاح بلا حساب (صفحة /api-docs):
 *
 *  - الدومين الحالي: GET /api/domain → {"domain":"frembed.uno"} — عند
 *    حجب الدومين يهاجرون (يُخبَّأ ساعة كاملة)
 *  - قائمة الأفلام:  GET /api/public/v1/movies?order=latest&page=N →
 *    result.items[{title, tmdb, year, quality, version, poster, link}]
 *    ★ v63: حقل poster حاضر (image.tmdb.org w780) — كان يُهدر فتبدو
 *    البطاقات كلها بلا بوسترات!
 *  - أحدث الحلقات:  GET /api/public/v1/tv?page=N (بلا poster — واجهة
 *    الموقع نفسها كذلك؛ الحلقات بلا بوستر من أي نداء)
 *  - الأنمي:        GET /api/public/v1/anime?type=all&page=N (بلا poster
 *    — تُكمل بطاقات الأفلام منها من /api/films الخفيفة بنداءات متوازية)
 *
 * ★★ v63 — كشف خوادم التشغيل الحقيقية (كان المسار القديم يحمّل صفحة
 * التضمين في متصفح خفي وينتظر وسائط لا تُطلب أبداً — مشغّل الموقع لا
 * يطلب أي وسائط إلا بعد نقرة زر سيرفر يدوية! قياس Playwright: صفر
 * طلبات وسائط خلال 12 ثانية):
 *
 *  - ★ بيانات المشغّل: GET /api/films?id={tmdb}&idType=tmdb (فيلم) أو
 *    GET /api/series?id={tmdb}&sa={س}&epi={ح}&idType=tmdb (حلقة) → JSON
 *    فيه links[]: كل سيرفر {label, lang, host:{slug,name}, quality,
 *    url:"/api/stream?type=…&server=id:{n}"} — المضيفون الحقيقيون:
 *    Voe · Uqload · Vidara … (قياس Hope: Voe+Uqload، NCIS م1ح4:
 *    Voe+Vidara)
 *  - ★ بوابة التوجيه: GET /api/stream?… بمرجع frembed → 302 لمضيف
 *    الوسائط مباشرة (قياس: derricknationtop.com/e/{code} لعائلة Voe
 *    وuqload.vc/embed-*.html) — بلا مرجع ترد 403
 *  - الروابط الناتجة تُفك بالموزّع الموحد (EmbedResolver): Uqload/Vidara
 *    مباشرة، وعائلة Voe عبر إنقاذ المتصفح الخفي (قشرة Redirecting)
 *
 *  - تفاصيل الفيلم نفسها من /api/films: poster + overview_fr/en (قصة)
 *    + title/year/quality
 *  - حلقات مسلسل أنمي: GET /api/public/v1/tv/{tmdb} → الحلقات (sa/epi/link)
 *
 * البحث: ★★ v66 — الموقع أضاف بحثاً خادمياً حقيقياً: GET /search?query={q}
 * (و&type=movies|tvshows) بترويسة RSC:1 يرد حمولة Flight فيها النتائج
 * كاملة (قياس batman: 16 فيلماً + 2 مسلسلاً) — البحث القديم كان فلترة
 * محلية على أول ~80 عنصراً فقط فأي عنوان أقدم = «لا نتائج» (شكوى
 * المستخدم) · ★ الأفلام /api/films صارت مسطحة: link1..link7 +
 * link1vostfr..link7vostfr + link1vo..link7vo (مصفوفة links[] ما زالت
 * في الحلقات فقط) — سقط المصدر كله عن السيرفرات قبل هذا الإصلاح ·
 * الدومين الرئيس صار fanstream.surf (frembed.uno احتياطي — /api/dns/domains)
 *
 * ★★ v76 (قياس حي 2026-11-07 من سجل جهاز المستخدم + curl):
 *  - قسم «المسلسلات» الجديد (طلب المستخدم بدل «أحدث الحلقات») من
 *    /api/public/vip-catalog الرسمية: بطاقات ببوسترات جاهزة + مواسم
 *    + حلقات + 706 مسلسلاً — وتحقق متوازٍ يسقط ~20% عناوين VIP
 *    الحصرية (بلا حلقات مجانية)
 *  - /api/series?id={tmdb}&idType=tmdb بلا sa/epi ترد 400 («ID, IDType,
 *    season (sa), and episode (epi) must be provided») وبلا مرجع 403 —
 *    هذا كان يُفشل إكمال بوسترات المسلسلات (89 خطأ في سجل الجلسة)؛
 *    الحل: نداءها دائماً بsa+epi من تغذية الحلقة نفسها + مرجع الصفحة
 *  - حلقات المسلسل: /api/public/v1/tv/{tmdb} (بلا بوستر) — بوستر
 *    التفاصيل من posterImage في نداء /api/series لأول حلقة
 *
 * ★★ v77 (قياس حي 2026-11-07 من سجل جهاز المستخدم s6ltr8v + curl):
 *  شكوى المستخدم: «المسلسلات لم تشتغل» — ثلاث علل مقيسة بالدليل:
 *  (1) بوابة /api/stream لسيرفر Uqload ترد Location مشوّهاً «e;bed-…»
 *      بدل «embed-…» (تشويه من frembed نفسها — قياس curl مباشر) فيُطلب
 *      الرابط 404 دائماً — يُصلَح فور الالتقاط
 *  (2) حلقات links[] تحمل 3 سيرفرات فقط بينما الحقول المسطحة
 *      link1..link4 تكشف رابعاً حياً (netu.frembed.bond — مشغّل
 *      DivxPlayer ذاتي الاستضافة) لا يظهر في المصفوفة أبداً — الآن
 *      يُدمج المصدران معاً (قياس A Knight: كل حلقة فيها 4 سيرفرات)
 *  (3) مرجع تشغيل Voe كان سكربت إعلان interstitial (cloudpiko) لا صفحة
 *      المشغل — الإصلاح في WebViewPlayerSource/EmbedResolver المشترك
 *
 * ★★★ v92 (قياس حي 2026-11-10 — شكوى المستخدم: «في بعض الأعمال يتم جلب
 *  VOSTFR وليس VF، مثلاً مسلسل His & Hers»): ثلاث علل مقيسة بالدليل:
 *  (1) سيرفرات links[] تُبنى بترتيب الـAPI بلا وسم لغة للنسخة المدبلجة
 *      (Voe بلا تمييز) بينما المترجمة تُوسم «· VOSTFR» — فلا يعرف
 *      المستخدم أيها المدبلجة أصلاً.
 *  (2) الدمج links[]+المسطحة يترك الترتيب متعاكساً: مدبلجة-المصفوفة،
 *      مترجمة-المصفوفة، مدبلجة-المسطحة، مترجمة-المسطحة — فلو فشل أول
 *      مضيف مدبلج جُرِّبت المترجمة قبل المضيف المدبلج الثاني!
 *  (3) الأخطر: سباق البداية الذكية في المشغل كان يُشغّل أول سيرفر
 *      يكتمل حلُّه — ومضيفو Voe يُحلّون عبر المتصفح الخفي بأزمنة
 *      متفاوتة فتفوز النسخة المترجمة بالسباق رغم تقدم المدبلجة في
 *      القائمة (قياس His & Hers 259731: كل حلقاته الأربع سيرفراتِها
 *      عائلة Voe — مدبلجة derricknationtop+voe.sx ومترجمة كذلك).
 *  الإصلاح: وسم لغوي عربي لكل سيرفر («مدبلجة VF»/«مترجمة VOSTFR»/
 *  «أصلية VO») + حقل priority الجديد (VF=0 · VOSTFR=1 · VO=2) +
 *  فرز مستقر بالأولوية بعد الدمج + موجات الأولوية في سباق المشغل
 *  (PlayerActivity v92) — فتُشغَّل VF متى وُجد لها سيرفر حي، ولا
 *  تُشغَّل VOSTFR إلا بعد فشل كل خوادم VF (طلب المستخدم الحرفي).
 */
object FrembedSite : SiteModule {
    override val id = "frembed"
    override val title = "37 · فريمبيد"
    override val tagline = "فريمبد — أفلام ومسلسلات وأنمي فرنسية"
    override val accentColor = 0xFFE53935
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.FRENCH

    // ★★ v76 — طلب المستخدم: «احذف قسم أحدث الحلقات وعوّضه بقسم
    //   المسلسلات» — التبويب صار كتالوج مسلسلات حقيقياً من واجهة
    //   vip-catalog الرسمية (بوسترات جاهزة + مواسم + حلقات) بدل
    //   تغذية حلقات tv التي كانت تظهر عناصر قليلة بلا بوسترات
    override val browseTabs = listOf(
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "المسلسلات"),
        BrowseTab("anime", "أنمي")
    )

    /** الدومين من القواعد البعيدة — وإلا اكتشاف /api/domain
     *  ★★★ V1.0.99 — الاحتياطي صار frembed.pics (قياس 2026-11-25:
     *    .uno صار صفحة انتظار Cloudflare فارغة 4.7KB بينما .pics يخدم
     *    الموقع والواجهات كاملة — و/api/domain على كليهما يعيد pics) */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private val fallbackDomain get() = rules.domain.ifBlank { "frembed.pics" }

    /** الدومين المكتشف من /api/domain (تخزين ساعة) */
    @Volatile
    private var liveDomain: String? = null
    @Volatile
    private var domainAt: Long = 0

    /**
     * ★ v66 — سلسلة اكتشاف الدومين: الدومين من القواعد ثم fanstream.surf
     * (الدومين الرئيس الجديد — /api/dns/domains) — كل واحد يُسأل /api/domain
     */
    private suspend fun domain(): String {
        liveDomain?.let { d ->
            if (System.currentTimeMillis() - domainAt < 3_600_000L) return d
        }
        val candidates = listOf(fallbackDomain, "frembed.uno", "fanstream.surf")
            .filter { it.isNotBlank() }.distinct()
        for (cand in candidates) {
            val r = withContext(Dispatchers.IO) {
                runCatching { Http.fetch("https://$cand/api/domain") }.getOrNull()
            }
            val discovered = r?.takeIf { it.isOk }?.body?.let { body ->
                runCatching { JSONObject(body).optString("domain") }.getOrNull()
            }?.takeIf { it.isNotBlank() && it.contains(".") }
            if (discovered != null) {
                if (discovered != fallbackDomain) {
                }
                liveDomain = discovered
                domainAt = System.currentTimeMillis()
                return discovered
            }
        }
        val d = fallbackDomain
        liveDomain = d
        domainAt = System.currentTimeMillis()
        return d
    }

    private suspend fun base() = "https://" + domain()
    private suspend fun home() = base() + "/"

    /** GET JSON لعموم الواجهة العامة */
    private suspend fun apiGet(path: String): JSONObject {
        val url = base() + path
        val r = withContext(Dispatchers.IO) { Http.fetch(url, home()) }
        val body = r.body.trim()
        if (!r.isOk || !body.startsWith("{")) {
            throw IllegalStateException(
                "واجهة فريمبد لم ترد JSON (HTTP ${r.code}) — ${Http.short(url)}"
            )
        }
        return JSONObject(body)
    }

    /** ★ v63 — بوستر API: مطلق كما هو، أو مسار TMDB نسبي → w780 كاملة */
    internal fun posterUrlOf(p: String?): String? {
        val t = p?.trim() ?: return null
        return when {
            t.startsWith("http") -> t
            t.startsWith("/") && t.length > 5 -> "https://image.tmdb.org/t/p/w780$t"
            else -> null
        }
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        // ★★ v76 — «المسلسلات» من كتالوج vip الرسمي (و"tv" القديم
        //   محفوظ كمرادف لمن حفظ التبويب في تفضيلاته)
        if (tabId == "series" || tabId == "tv") return listSeriesCatalog(page)
        val path = when (tabId) {
            "movies" -> "/api/public/v1/movies?order=latest&page=$page"
            "anime" -> "/api/public/v1/anime?type=all&page=$page"
            else -> return emptyList()
        }
        val root = apiGet(path)
        val items = root.optJSONObject("result")?.optJSONArray("items")
            ?: return emptyList()
        val out = ArrayList<CatalogItem>(items.length())
        for (i in 0 until items.length()) {
            items.optJSONObject(i)?.let { o -> itemToCard(o)?.let { out.add(it) } }
        }
        // ★ v63 — الأنمي: واجهة قائمته بلا بوسترات — بطاقات الأفلام تُكمل
        // من /api/films الخفيفة (1.6KB لكل بطاقة، نداءات متوازية بلا حجب)
        return if (tabId == "anime") enrichMoviePosters(out) else out
    }

    // ═══════════════════════════════════════════════════════════
    // ★★ v76 — قسم «المسلسلات» (طلب المستخدم: عوض «أحدث الحلقات»)
    // ═══════════════════════════════════════════════════════════

    /**
     * كتالوج المسلسلات من الواجهة الرسمية الموثقة (صفحة /api-docs):
     * GET /api/public/vip-catalog?type=series&sort=recent&page=N&perPage=32
     * → items[{type, tmdb_id, title, poster(w600 themoviedb.org), year,
     * seasons, episodes, genres}] — 706 مسلسلاً ببوسترات جاهزة.
     *
     * ★ قياس حي 2026-11-07: ~20% من عناوين الكتالوج VIP-حصرية بلا حلقات
     *   مجانية (واجهة /api/public/v1/tv/{id} ترد 0 عناصر — مثل «56 jours»
     *   و«XO Kitty») — فتحها كان سيظهر «مسلسل بلا حلقات». الحل: تحقق
     *   متوازٍ خفيف بنداء tv/{id} لكل بطاقة (~1KB) فنسقط الميت، ونكتب
     *   المواسم/الحلقات الحقيقية في وصف البطاقة (قياس: Breaking Bad
     *   م1-م5 = 62 حلقة، Elementary = 154 حلقة عبر 7 مواسم).
     */
    private suspend fun listSeriesCatalog(page: Int): List<CatalogItem> {
        val root = apiGet("/api/public/vip-catalog?type=series&sort=recent&page=$page&perPage=32")
        val items = root.optJSONArray("items") ?: return emptyList()
        val dom = domain()
        data class VipEntry(
            val tmdb: String,
            val title: String,
            val poster: String?,
            val year: String
        )
        val entries = ArrayList<VipEntry>(items.length())
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val tmdb = o.optString("tmdb_id").trim()
            if (!tmdb.matches(Regex("""\d+"""))) continue
            val title = o.optString("title").trim().ifBlank { "مسلسل $tmdb" }
            entries.add(
                VipEntry(
                    tmdb = tmdb,
                    title = title,
                    poster = vipPosterUrlOf(o.optString("poster")),
                    year = o.optString("year").trim().take(4)
                )
            )
        }
        if (entries.isEmpty()) return emptyList()

        // تحقق متوازٍ: لكل مسلسل حلقات مجانية فعلية؟ (سقوط بطاقات VIP الميتة)
        val alive = HashMap<String, Pair<Int, Int>>() // tmdb -> (حلقات، مواسم)
        coroutineScope {
            entries.forEach { e ->
                launch(Dispatchers.IO) {
                    runCatching {
                        val r = apiGet("/api/public/v1/tv/${e.tmdb}")
                        val its = r.optJSONObject("result")?.optJSONArray("items")
                            ?: return@runCatching
                        if (its.length() == 0) return@runCatching
                        val seasons = HashSet<Int>()
                        for (j in 0 until its.length()) {
                            its.optJSONObject(j)?.optString("sa")?.trim()
                                ?.toIntOrNull()?.let { s -> if (s > 0) seasons.add(s) }
                        }
                        synchronized(alive) {
                            alive[e.tmdb] = its.length() to seasons.size.coerceAtLeast(1)
                        }
                    }
                }
            }
        }
        return entries.mapNotNull { e ->
            val a = alive[e.tmdb] ?: return@mapNotNull null
            val (eps, seasons) = a
            val note = buildString {
                append(seasonWord(seasons))
                append(" · ")
                append(episodeWord(eps))
                if (e.year.length == 4) append(" · ${e.year}")
            }
            CatalogItem(
                siteId = id,
                title = e.title,
                url = "https://$dom/embed/serie/${e.tmdb}",
                posterUrl = e.poster,
                type = ItemType.SERIES,
                note = note
            )
        }
    }

    /** ★ v76 — بوستر الكتالوج: رابط themoviedb.org كامل ← الصيغة
     *  الموحدة image.tmdb.org/t/p/w780 (نفس مضيف بوسترات الأفلام)؛
     *  المسارات النسبية تمر عبر posterUrlOf كالعادة */
    internal fun vipPosterUrlOf(raw: String?): String? {
        val t = raw?.trim() ?: return null
        if (t.isBlank() || t == "null") return null
        if (!t.startsWith("http")) return posterUrlOf(t)
        // https://www.themoviedb.org/t/p/w600_and_h900_bestv2/{hash}.jpg
        val m = Regex("""/t/p/[^/]+/([A-Za-z0-9]{15,40}\.[a-zA-Z]{3,4})""").find(t)
        return if (m != null) "https://image.tmdb.org/t/p/w780/${m.groupValues[1]}" else t
    }

    /** ★ v76 — صيغ العدد العربية لوصف البطاقة (موسم/موسمان/مواسم…) */
    internal fun seasonWord(n: Int): String = when (n) {
        1 -> "موسم واحد"
        2 -> "موسمان"
        in 3..10 -> "$n مواسم"
        else -> "$n موسماً"
    }

    internal fun episodeWord(n: Int): String = when (n) {
        1 -> "حلقة واحدة"
        2 -> "حلقتان"
        in 3..10 -> "$n حلقات"
        else -> "$n حلقة"
    }

    /** بطاقة من عنصر API: فيلم/حلقة/مسلسل أنمي */
    private fun itemToCard(o: JSONObject): CatalogItem? {
        val link = o.optString("link").trim()
        if (!link.startsWith("http") && !link.startsWith("/")) return null
        val url = if (link.startsWith("http")) link else "https://" + fallbackDomain + link
        var title = o.optString("title").trim()
        if (title.isBlank()) return null
        val tmdb = o.optString("tmdb").trim()
        val year = o.optString("year").trim()
        val version = o.optString("version").trim()
        val quality = o.optString("quality").trim()
        val sa = o.optString("sa").trim()
        val epi = o.optString("epi").trim()
        val type = o.optString("type").trim()

        val notes = ArrayList<String>(3)
        if (version.isNotBlank()) notes.add(version)
        if (quality.isNotBlank()) notes.add(quality)

        val isEpisode = (epi.isNotBlank() && sa.isNotBlank()) ||
            url.contains(Regex("""[?&]epi=\d+"""))
        val isSeriesRoot = url.contains("/embed/serie/") && !isEpisode

        if (isEpisode && sa.isNotBlank() && epi.isNotBlank()) {
            title = "$title — م$sa ح$epi"
        }
        return CatalogItem(
            siteId = id,
            title = title,
            url = url,
            // ★ v63 — حقل poster كان يُهدر (قياس fb_list: w780 حاضرة)
            posterUrl = posterUrlOf(
                o.optString("poster").takeIf { it.isNotBlank() && it != "null" }
            ),
            type = when {
                isSeriesRoot -> ItemType.SERIES
                isEpisode -> ItemType.EPISODE
                url.contains("/embed/movie/") -> ItemType.MOVIE
                type.equals("tv", true) -> ItemType.SERIES
                else -> ItemType.MOVIE
            },
            note = notes.joinToString(" · ").takeIf { it.isNotBlank() }
                ?: year.takeIf { it.isNotBlank() }
        )
    }

    /**
     * ★ v63 — إكمال بوسترات بطاقات أفلام بلا بوستر (تبويب الأنمي) من
     * /api/films?id={tmdb}&idType=tmdb — متوازٍ، فشل أي بطاقة يتخطاها.
     */
    private suspend fun enrichMoviePosters(cards: List<CatalogItem>): List<CatalogItem> {
        val movieRe = Regex("""/embed/movie/(\d+)""")
        val targets = cards.filter { it.posterUrl == null && movieRe.containsMatchIn(it.url) }
        if (targets.isEmpty()) return cards
        val posters = HashMap<String, String>()
        coroutineScope {
            targets.take(24).forEach { card ->
                val tmdb = movieRe.find(card.url)?.groupValues?.get(1) ?: return@forEach
                launch(Dispatchers.IO) {
                    runCatching {
                        val root = apiGet("/api/films?id=$tmdb&idType=tmdb")
                        posterUrlOf(root.optString("poster"))?.let { p ->
                            synchronized(posters) { posters[card.url] = p }
                        }
                    }
                }
            }
        }
        if (posters.isEmpty()) return cards
        return cards.map { c ->
            if (c.posterUrl == null) posters[c.url]?.let { c.copy(posterUrl = it) } ?: c else c
        }
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        // ★★ v66 — البحث الخادمي الجديد عبر مسار RSC (قياس 2026-11-01):
        //   GET /search?query={q}&type=movies (و type=tvshows) بترويسة
        //   RSC:1 يرد حمولة Flight فيها النتائج كاملة — بطاقة كل نتيجة
        //   ["$","li","movie-{tmdb}-",…] مع href وposter وalt وquality.
        //   البحث القديم (فلترة محلية على أول ~80 عنصراً) كان يرد «لا
        //   نتائج» لأي عنوان أقدم من آخر يومين — سبب شكوى المستخدم.
        val dom = domain()
        val out = LinkedHashMap<String, CatalogItem>()
        for (typ in listOf("movies", "tvshows")) {
            runCatching {
                val url = "https://$dom/search?query=" +
                    URLEncoder.encode(q, "UTF-8") + "&type=$typ"
                val r = withContext(Dispatchers.IO) {
                    Http.fetch(url, "https://$dom/", mapOf("RSC" to "1"))
                }
                if (r.isOk) {
                    parseRscSearch(r.body, isSeries = typ == "tvshows", dom)
                        .forEach { out.putIfAbsent(it.url, it) }
                }
            }
        }
        if (out.isNotEmpty()) return out.values.toList()
        // ملاذ قديم: فلترة محلية على أول الصفحات — بحد 100 عنصر/صفحة
        //   الآن (توثيق الواجهة الرسمي: limit حتى 100 — قياس مقبول)
        val ql = q.lowercase()
        val pools = listOf(
            "/api/public/v1/movies?order=latest&limit=100&page=1",
            "/api/public/v1/movies?order=latest&limit=100&page=2",
            "/api/public/v1/tv?limit=100&page=1",
            "/api/public/v1/anime?type=all&limit=100&page=1"
        )
        for (p in pools) {
            val root = runCatching { apiGet(p) }.getOrNull() ?: continue
            val items = root.optJSONObject("result")?.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                val card = itemToCard(o) ?: continue
                if (card.title.lowercase().contains(ql)) {
                    out.putIfAbsent(card.url, card)
                }
            }
        }
        return out.values.toList()
    }

    /**
     * ★ v66 — فك نتائج بحث RSC من حمولة Flight الخام: عناصر
     * ["$","li","(movie|tvshow)-{tmdb}-",{…}] يتبعها مباشرة href
     * وposter (w342) وalt=العنوان وشرائح quality/version/year
     * (قياس batman: 16 فيلماً؛ jet: 16 فيلماً + 5 مسلسلات)
     */
    internal fun parseRscSearch(
        payload: String,
        isSeries: Boolean,
        dom: String
    ): List<CatalogItem> {
        if (payload.isBlank()) return emptyList()
        val kind = if (isSeries) "tvshow" else "movie"
        val itemRe = Regex("""\["\$","li","$kind-(\d+)-""")
        // ★ v73 — قياس 2026-11-07: href المسلسلات صار /tv-show/{slug}/{tmdb}
        //   ومفتاح li صار المعرّف الداخلي في قاعدة بيانات الموقع (ليس tmdb!) —
        //   كان يُبنى /embed/serie/{معرف داخلي} فيرد API صفر حلقات فتنفجر كل
        //   نتيجة بحث مسلسلات عند الفتح — الآن tmdb يُؤخذ من نهاية href
        val hrefRe = Regex(""""href":"(/(?:movies|tv-show|series|animes)/[^"]+/(\d+))"""")
        val posterRe = Regex(""""src":"(https://image\.tmdb\.org/t/p/w342/[^"]+)"""")
        val altRe = Regex(""""alt":"([^"]{2,120})"""")
        val qualityRe = Regex(""""children":"(HD|CAM|DVDSCR|4K|1080p|720p)"""")
        val versionRe = Regex(""""children":"(VOSTFR|TrueFrench|French|VF|VO)"""")
        val yearRe = Regex(""""children":"(\d{4})"""")
        val matches = itemRe.findAll(payload).toList()
        if (matches.isEmpty()) return emptyList()
        val out = ArrayList<CatalogItem>(matches.size)
        for ((idx, m) in matches.withIndex()) {
            var tmdb = m.groupValues[1]
            val end = matches.getOrNull(idx + 1)?.range?.start
                ?: (m.range.last + 2000).coerceAtMost(payload.length)
            val seg = payload.substring(m.range.start, end.coerceAtMost(payload.length))
            // ★ v73 — للمسلسلات: معرف href هو tmdb الحقيقي (مفتاح li صار
            //   معرفاً داخلياً)؛ للأفلام المفتاح وhref متطابقان (414906=414906)
            val hrefTmdb = hrefRe.find(seg)?.groupValues?.get(2)
            if (hrefTmdb != null) {
                if (isSeries) tmdb = hrefTmdb
                else if (hrefTmdb != tmdb) continue
            }
            val title = altRe.find(seg)?.groupValues?.get(1)?.trim() ?: continue
            val poster = posterRe.find(seg)?.groupValues?.get(1)
                ?.replace("/w342/", "/w780/")
            val quality = qualityRe.find(seg)?.groupValues?.get(1)
            val version = versionRe.find(seg)?.groupValues?.get(1)
            val year = yearRe.find(seg)?.groupValues?.get(1)
            val notes = listOfNotNull(quality, version, year)
                .filter { it.isNotBlank() && it.length <= 10 }
            out.add(
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = if (isSeries) "https://$dom/embed/serie/$tmdb"
                          else "https://$dom/embed/movie/$tmdb",
                    posterUrl = poster,
                    type = if (isSeries) ItemType.SERIES else ItemType.MOVIE,
                    note = notes.joinToString(" · ").takeIf { it.isNotBlank() }
                )
            )
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // ★ v63 — الخوادم من links[] عبر بوابة /api/stream
    // ═══════════════════════════════════════════════════════════

    /**
     * ★★ v77 — إصلاح تشويه بوابة التوجيه (قياس curl مباشر 2026-11-07):
     * Location لسيرفر Uqload يرد حرفياً «https://uqload.vc/e;bed-{code}.html»
     * بدل «embed-» — تشويه مضاد للكشط من frembed نفسها فيُطلب الرابط 404
     * دائماً ويسقط السيرفر (حلقة 1 من A Knight كاملة كانت ضحيتها) — نصلح
     * المسار فور الالتقاط مع تسجيل الإصلاح في سجل المصدر
     */
    private fun repairGatewayTarget(target: String?): String? {
        if (target == null || !target.contains("e;bed")) return target
        val fixed = target.replace("e;bed", "embed")
        Diag.i(Diag.Cat.NET, id,
            "أُصلح رابط بوابة مشوّه من فريمبد: ${Http.short(target)} ← ${Http.short(fixed)}"
        )
        return fixed
    }

    /**
     * يبني الخوادم من مصفوفة links: كل عنصر يحمل بوابة
     * /api/stream?…&server=id:{n} توجّه 302 (بمرجع frembed) لمضيف
     * الوسائط الحقيقي — نلتقط الهدف ونترك فكّه للموزّع الموحد.
     */
    private suspend fun serversFromLinks(
        links: JSONArray?,
        refererNote: String
    ): List<VideoSource> {
        if (links == null || links.length() == 0) return emptyList()
        val out = ArrayList<VideoSource>(links.length())
        for (i in 0 until links.length()) {
            val o = links.optJSONObject(i) ?: continue
            val raw = o.optString("url").trim()
            if (raw.isBlank()) continue
            val streamUrl = if (raw.startsWith("http")) raw else base() + raw
            // بوابة التوجيه 302 — بلا مرجع frembed ترد 403 (قياس حي)
            // ★ v77 — الهدف يُصلح من تشويه e;bed (قياس Uqload أعلاه)
            val target = repairGatewayTarget(
                withContext(Dispatchers.IO) {
                    runCatching { Http.locationOf(streamUrl, home()) }.getOrNull()
                }
            )
            var label = o.optString("label").trim()
                .ifBlank { o.optJSONObject("host")?.optString("name")?.trim() ?: "" }
                .ifBlank { "سيرفر ${out.size + 1}" }
            // ★★★ v92 — لغة كل سيرفر من الحقل الرسمي lang (قياس حي
            //   2026-11-10: "vf" | "vostfr" | "vo"): وسم عربي واضح
            //   للجميع (كانت المدبلجة بلا وسم فلا تُميَّز) + أولوية
            //   التشغيل VF=0 · VOSTFR=1 · VO=2 — والفراغ وكل قيمة
            //   مجهولة تُعامل كنسخة أساسية مدبلجة (اتفاقية الموقع نفسه:
            //   الحقول المسطحة بلا لاحقة = VF)
            val lang = o.optString("lang").trim().lowercase()
            // ★★★ V1.0.130 — عكس سياسة v92 (طلب المستخدم 2026-12-01: «يشغل
            //   النسخة الاصلية و يجلب الفرنسية الفرنسية تكون مكتوب عليها VF
            //   حتى اقدر افرق بينهما»): الأصلية أولاً (VOSTFR ثم VO)،
            //   والمدبلجة VF خيار موسوم يفتحه المشاهد من السيرفرات
            val (langTag, prio) = when {
                lang.contains("vostfr") -> "مترجمة VOSTFR" to 0
                lang == "vo" || lang == "original" -> "أصلية VO" to 1
                else -> "مدبلجة VF" to 2
            }
            label = "$label · $langTag"
            val quality = o.optString("quality").trim().takeIf { it.isNotBlank() }
            val (url, kind) = if (!target.isNullOrEmpty() && target.startsWith("http")) {
                target to EmbedResolver.kindOf(target)
            } else {
                // لم تُوجَّه البوابة — المتصفح الخفي يتبعها بنفسه (302 داخلية)
                streamUrl to SourceKind.WEBVIEW
            }
            out.add(
                VideoSource(
                    id = "$id:s${out.size}",
                    label = label,
                    quality = quality,
                    url = url,
                    kind = kind,
                    note = refererNote,
                    priority = prio
                )
            )
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // ★★ v66 — الصيغة المسطحة الجديدة لأفلام /api/films: link1..link7
    // + link{N}vostfr + link{N}vo (كل قيمة بوابة /api/stream تُوجّه 302
    // بمرجع frembed للمضيف الحقيقي) — الحلقات تحمل links[] كما هي
    // ═══════════════════════════════════════════════════════════

    /** أسماء مألوفة للمضيفين المعروفين — للعرض فقط */
    private val hostLabels = listOf(
        "uqload" to "Uqload",
        "playmogo" to "Dood", "dood" to "Dood", "dsvplay" to "Dood",
        "derricknationtop" to "Voe", "voe" to "Voe", "vidora" to "Voe",
        "tubeless" to "Voe",
        // ★ v77 — مشغّل Netu/DivxPlayer الذاتي (بوابات link2 المسطحة)
        "frembed.bond" to "Netu", "netu" to "Netu", "divxplayer" to "Netu",
        "vidara" to "Vidara", "filmoon" to "Vidara",
        "filemoon" to "Filemoon", "mixdrop" to "Mixdrop",
        "vidmoly" to "Vidmoly", "streamwish" to "StreamWish",
        "vidtube" to "VidTube", "luluvdo" to "LuluStream"
    )

    private fun labelForHost(url: String?): String? =
        url?.let { u ->
            hostLabels.firstOrNull { (h, _) -> u.contains(h, ignoreCase = true) }?.second
        }

    /**
     * ★ v66 — يبني الخوادم من الحقول المسطحة link1..link7 (+vostfr/+vo):
     * لكل قيمة يتبع بوابة /api/stream (302 بمرجع frembed — بلا مرجع 403،
     * قياس حي) ويترك فك المضيف للموزّع الموحد. الحلقة تحمل «link» المفرد
     * (server=link) والفيلم «link1» — نتعامل معهما معاً (قياس Pennyworth
     * مقابل The Dark Knight).
     */
    private suspend fun serversFromFlatLinks(
        root: JSONObject,
        refererNote: String
    ): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val homeRef = home()
        val baseVf = root.optString("quality").trim().takeIf { it.isNotBlank() }
        val baseVost = root.optString("qualityVostfr").trim()
            .takeIf { it.isNotBlank() } ?: baseVf
        val baseVo = root.optString("qualityVo").trim()
            .takeIf { it.isNotBlank() } ?: baseVf

        suspend fun addGateway(raw: String, langTag: String?, prio: Int, quality: String?) {
            val t = raw.trim()
            if (t.isBlank() || t == "null" || t.length < 8) return
            if (!t.startsWith("/api/stream") && !t.startsWith("http")) return
            val streamUrl = if (t.startsWith("http")) t else base() + t
            // ★ v77 — نفس إصلاح التشويه e;bed لمسار المسطحة أيضاً
            val target = repairGatewayTarget(
                withContext(Dispatchers.IO) {
                    runCatching { Http.locationOf(streamUrl, homeRef) }.getOrNull()
                }
            )
            val n = out.size + 1
            val host = labelForHost(target)
            val label = buildString {
                append(host ?: "سيرفر $n")
                // ★ v92 — وسم اللغة كذلك للحقول المسطحة (كانت بلا وسم)
                if (langTag != null) append(" · $langTag")
            }
            val (url, kind) = if (!target.isNullOrEmpty() && target.startsWith("http")) {
                target to EmbedResolver.kindOf(target)
            } else {
                // لم تُوجَّه البوابة — المتصفح الخفي يتبعها بنفسه
                streamUrl to SourceKind.WEBVIEW
            }
            out.add(
                VideoSource(
                    id = "$id:s$n",
                    label = label,
                    quality = quality,
                    url = url,
                    kind = kind,
                    note = refererNote,
                    priority = prio
                )
            )
        }

        // «link» المفرد (الحلقات) و«link1» (الأفلام) ثم link2..link7 —
        // كلها النسخة الأساسية المدبلجة VF (اتفاقية الموقع: بلا لاحقة =
        // VF — قياس link3 مقابل link3vostfr على His & Hers) — ★★★ V1.0.130: الأصلية أولاً والمدبلجة خيار موسوم بعدها (عكس v92)
        for (f in listOf("link", "link1")) {
            addGateway(root.optString(f), "مدبلجة VF", 2, baseVf)
        }
        for (i in 2..7) {
            addGateway(root.optString("link$i"), "مدبلجة VF", 2, baseVf)
        }
        // النسخ المترجمة فرنسياً (vostfr) والأصلية (vo)
        for (suffix in listOf("_vostfr", "1vostfr")) {
            addGateway(root.optString("link$suffix"), "مترجمة VOSTFR", 0, baseVost)
        }
        for (i in 2..7) {
            addGateway(root.optString("link${i}vostfr"), "مترجمة VOSTFR", 0, baseVost)
        }
        for (suffix in listOf("_vo", "1vo")) {
            addGateway(root.optString("link$suffix"), "أصلية VO", 1, baseVo)
        }
        for (i in 2..7) {
            addGateway(root.optString("link${i}vo"), "أصلية VO", 1, baseVo)
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val url = item.url

        // ---------- (أ) حلقة مستقلة: /embed/serie/{tmdb}?sa=N&epi=M ----------
        val epiMatch = Regex("""/embed/(?:serie|anime)/(\d+).*?[?&]epi=(\d+)""")
            .find(url)
        if (epiMatch != null) {
            val tmdb = epiMatch.groupValues[1]
            val sa = Regex("""[?&]sa=(\d+)""").find(url)?.groupValues?.get(1) ?: "1"
            val epi = epiMatch.groupValues[2]
            val root = runCatching { apiGet("/api/series?id=$tmdb&sa=$sa&epi=$epi&idType=tmdb") }
                .getOrNull()
                ?: throw IllegalStateException(
                    "تعذر جلب بيانات الحلقة من واجهة فريمبد — ${Http.short(url)}"
                )
            // ★★ v66 — links[] أولاً (ما زالت في الحلقات) ثم الحقول المسطحة
            //   ★★ v77 — دمج لا «أو»: قياس 2026-11-07 (A Knight) — المصفوفة
            //   تحمل 3 سيرفرات (Voe/Dood/Uqload) بينما المسطحة link1..link4
            //   تكشف رابعاً حياً (netu.frembed.bond — مشغّل ذاتي بفحوص
            //   مضادة للVPN) لا يظهر في links[] أبداً؛ التكرار يُزال برابط
            //   الهدف النهائي فيفوز صاحب التسمية الأجمل من المصفوفة
            //   ★★★ v92 — ثم فرز مستقر بأولوية اللغة: كل خوادم VF أولاً ثم
            //   VOSTFR ثم VO (كان الدمج يترك الترتيب متعاكساً: مدبلجة،
            //   مترجمة، مدبلجة، مترجمة — فيُجرَّب مضيف مترجم قبل المضيف
            //   المدبلج الثاني عند التجاوز التلقائي)
            val servers = (serversFromLinks(root.optJSONArray("links"), url) +
                serversFromFlatLinks(root, url)).distinctBy { it.url }
                .sortedBy { it.priority }
            if (servers.isEmpty()) {
                throw IllegalStateException(
                    "لا سيرفرات لهذه الحلقة في فريمبد — قد تكون محذوفة من الموقع"
                )
            }
            return DetailInfo(
                item = item,
                plot = root.optString("overview_fr").trim().takeIf { it.length > 10 }
                    ?: root.optString("overview_en").trim().takeIf { it.length > 10 },
                posterUrl = posterUrlOf(
                    // ★ v73 — /api/series أعادت تسمية الحقل poster →
                    //   posterImage (مسار TMDB نسبي) — نقرأ الجديد ثم القديم
                    root.optString("posterImage").trim()
                        .ifBlank { root.optString("poster") }
                        .takeIf { it.isNotBlank() && it != "null" }
                ) ?: item.posterUrl,
                sources = servers,
                isSeries = true
            )
        }

        // ---------- (ب) مسلسل (بلا epi): حلقاته من واجهة TV ----------
        if (url.contains("/embed/serie/")) {
            val tmdb = Regex("""/embed/serie/(\d+)""").find(url)?.groupValues?.get(1)
                ?: throw IllegalStateException("رابط مسلسل فريمبد بلا معرف")
            val root = apiGet("/api/public/v1/tv/$tmdb")
            val items = root.optJSONObject("result")?.optJSONArray("items")
                ?: throw IllegalStateException("ورد JSON بلا حلقات للمسلسل")
            val episodes = ArrayList<EpisodeRef>(items.length())
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                val link = o.optString("link").trim()
                if (!link.startsWith("http") && !link.startsWith("/")) continue
                val epUrl = if (link.startsWith("http")) link else base() + link
                val epi = o.optString("epi").trim().toIntOrNull() ?: (i + 1)
                val sa = o.optString("sa").trim().toIntOrNull() ?: 1
                val name = o.optString("title").trim()
                episodes.add(
                    EpisodeRef(
                        number = epi,
                        label = name.ifBlank { "الحلقة $epi" },
                        url = epUrl,
                        season = sa
                    )
                )
            }
            if (episodes.isEmpty()) {
                throw IllegalStateException("مسلسل بلا حلقات في واجهة فريمبد")
            }
            val sorted = episodes.sortedWith(
                compareBy({ it.season ?: 0 }, { it.number })
            )
            // ★ v76 — بوستر التفاصيل: /api/public/v1/tv/{id} بلا بوستر
            //   بالتصميم — نداء واحد لـ/api/series بأول حلقة (متطلباتها:
            //   sa+epi+مرجع — قياس 2026-11-07: بدونها 400/403) يعيد
            //   posterImage النسبي ← w780 — وإلا بوستر البطاقة نفسها
            val first = sorted.first()
            val detailPoster = runCatching {
                val epRoot = apiGet(
                    "/api/series?id=$tmdb&sa=${first.season ?: 1}&epi=${first.number}&idType=tmdb"
                )
                val raw = epRoot.optString("posterImage").trim()
                    .ifBlank { epRoot.optString("poster").trim() }
                posterUrlOf(raw.takeIf { it.isNotBlank() && it != "null" })
            }.getOrNull()
            return DetailInfo(
                item = item,
                plot = null,
                posterUrl = detailPoster ?: item.posterUrl,
                episodes = sorted,
                sources = emptyList(),
                isSeries = true
            )
        }

        // ---------- (ج) فيلم: /api/films → بيانات + links[] ----------
        val tmdb = Regex("""/embed/(?:movie|anime)/(\d+)""").find(url)?.groupValues?.get(1)
            ?: throw IllegalStateException("رابط فيلم فريمبد بلا معرف")
        val root = apiGet("/api/films?id=$tmdb&idType=tmdb")
        // ★★ v66 — قياس 2026-11-01: أفلام /api/films هجرت مصفوفة links[]
        //   إلى حقول مسططة link1..link7 (+vostfr/+vo) — الحلقة فقط ما زالت
        //   تحمل المصفوفة. نحاول المصفوفة أولاً ثم المسطح دائماً.
        // ★ v77 — دمج المصفوفة والمسطح (نفس منطق الحلقات): قياس A Knight
        //   كشف سيرفر netu الرابع في الحقول المسطحة فقط
        // ★★★ v92 — فرز مستقر بأولوية اللغة بعد الدمج (VF ثم VOSTFR ثم VO)
        val servers = (serversFromLinks(root.optJSONArray("links"), url) +
            serversFromFlatLinks(root, url)).distinctBy { it.url }
            .sortedBy { it.priority }
        if (servers.isEmpty()) {
            throw IllegalStateException("لا سيرفرات لهذا العمل في فريمبد")
        }
        val apiTitle = root.optString("title").trim()
        // ★★★ V1.0.99 — القصة: واجهة /api/films صارت تعيد overview_fr
        //   فارغاً دائماً (قياس 2026-11-25 على Breeder/Rise/Fjord) —
        //   القصة الحقيقية على صفحة العمل العامة /movies/{slug}/{tmdb}
        //   في meta[name=description] («Dans un proche futur, les
        //   États‐Unis…» لـ Hunger Games). نجلب صفحة العمل بمسارها
        //   المحفوظ في البطاقة، أو نبنيها من العنوان، وإلا نسقط للحقول.
        val plot = fetchMoviePagePlot(item.url, tmdb, apiTitle.ifBlank { item.title })
            ?: root.optString("overview_fr").trim().takeIf { it.length > 10 }
            ?: root.optString("overview_en").trim().takeIf { it.length > 10 }
        val apiQuality = root.optString("quality").trim().takeIf { it.isNotBlank() }
        return DetailInfo(
            item = item.copy(
                title = apiTitle.ifBlank { item.title },
                note = listOf(item.note, apiQuality)
                    .filter { !it.isNullOrBlank() }
                    .joinToString(" · ").ifBlank { item.note }
            ),
            plot = plot,
            posterUrl = posterUrlOf(root.optString("poster")) ?: item.posterUrl,
            sources = servers,
            isSeries = false
        )
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — الموزّع الموحد (Uqload/Vidara مباشرة، Voe عبر
    // إنقاذ قشرة Redirecting بالمتصفح الخفي — قياس v63)
    // ═══════════════════════════════════════════════════════════

    /**
     * ★★★ V1.0.99 — قصة الفيلم من صفحة العمل العامة.
     * بطاقة الفيلم تحمل url على صيغة /embed/movie/{tmdb}؛ الصفحة
     * العامة بصيغة /movies/{slug}/{tmdb} تحمل القصة في
     * meta[name=description]. نجرّب مسار البطاقة نفسه إن كان عاماً،
     * ثم نبني السلاگ من العنوان (Hunger Games → hunger-games)،
     * وكل فشل يُرد null بصمت (القصة ترفيهية لا توقف التشغيل).
     */
    private suspend fun fetchMoviePagePlot(embedUrl: String, tmdb: String, title: String): String? {
        return withContext(Dispatchers.IO) {
            runCatching {
                // (أ) مسار عام جاهز في البطاقة
                val candidates = ArrayList<String>(2)
                if (!embedUrl.contains("/embed/")) {
                    candidates.add(embedUrl)
                }
                // (ب) سلاگ من العنوان
                val slug = title.lowercase()
                    .replace(Regex("""[^\p{L}\p{Nd}\s-]"""), "")
                    .trim()
                    .replace(Regex("""\s+"""), "-")
                if (slug.isNotBlank()) {
                    candidates.add("${base()}/movies/$slug/$tmdb")
                }
                for (u in candidates) {
                    val r = runCatching { Http.fetch(u, home()) }.getOrNull() ?: continue
                    if (!r.isOk) continue
                    val m = Regex(
                        """<meta\s+name="description"\s+content="([^"]{40,})""""
                    ).find(r.body) ?: continue
                    val txt = m.groupValues[1].trim()
                        .replace("&amp;", "&").replace("&quot;", "\"")
                        .replace("&#8217;", "'")
                    if (txt.length >= 40) return@runCatching txt
                }
                null
            }.getOrNull()
        }
    }

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
