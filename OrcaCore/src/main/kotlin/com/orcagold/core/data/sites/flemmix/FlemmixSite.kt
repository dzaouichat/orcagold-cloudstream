package com.orcagold.core.data.sites.flemmix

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
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ v73 — المصدر 26 (فليميكس): إعادة بناء كاملة على النطاق الجديد
 *   flemmix.run بطلب المستخدم («ضف مصدر https://flemmix.run/ الأولوية
 *   تكون ل vf واذا لا يوجد vf استخدم vostfr») — النطاقان القديمان
 *   (flemmix.studio ثم flemmix-officiel.site) صارا مرايا ميتة: القديم
 *   يرد 404 لكل مسلسلاته المعلنة في رئيسيته (قياس 2026-11-07).
 *
 *   ★★★ القياس الحي الكامل على flemmix.run (2026-11-07):
 *
 *   المنصة: قالب DLE جديد خلف Cloudflare (قاعدة وصول 1020 متقطعة ضد
 *   آيبيات مراكز البيانات — أجهزة المستخدمين السكنية تجتازها،
 *   والمتصفح الخفي يُسقط لهوية الدومين عند أي تحدٍّ).
 *
 *   - القوائم: /film-en-streaming/ · /film-ancien/ · /serie-en-streaming/
 *     · /saison-complete/ · /vf/ (نسخ مدبلجة) · /vostfr/ (مترجمة) —
 *     الترقيم القياسي /page/N/ (قياس: مسلسلات حتى page/201).
 *   - بطاقات القوائم (div.mov): a.mov-t[href] = العنوان، img داخل
 *     .mov-i = البوستر عبر وكيل /checkimg.php?urli={اسم}.jpg (مقيس 200
 *     image/jpeg بلا مرجع)، span.block-sai يحمل «Saison N French» (VF)
 *     أو «VOSTFR»، div.block-ep «Episode N».
 *   - بطاقات الرئيسية/ذات الصلة: <a href><img src><span.title1> +
 *     span.title0 + شارات i.langue vf/vostfr.
 *   - صفحة المسلسل {فئة}/{id}-{slug}.html: شارة الموسم من العنوان
 *     («- Saison 2») وحاويتا سيرفرات لكل حلقة:
 *       div.ep{N}vf = سيرفرات النسخة المدبلجة  (أولوية قصوى)
 *       div.ep{N}vs = سيرفرات النسخة المترجمة  (احتياط عند غياب VF)
 *     كل حاوية تحمل أزرار <a data-v="fx1_{توكن}"><span.clichost>
 *     «Lecteur 1/2/3» — وأزرار اختيار الحلقة li.clicbtn[rel=epNvf/vs].
 *   - صفحة الفيلم: نفس أزرار data-v مباشرة بلا حاويات حلقات.
 *   - فك السيرفر: POST /ajax_player.php بصيغة v&k&s&t&b=1 الموقّعة
 *     (★★★ V1 — قياس حي 2026-11-10 من سجل جهاز المستخدم: الموقع أضاف
 *     درع توقيع — الطلب القديم غير الموقّع v&k=&b=1 يرد 200 برابط
 *     «خادع» ميت على المضيف نفسه (vidara 404 Video not found ·
 *     luluvido File expired · playmogo Video not found…) فتفشل
 *     كل السيرفرات حتّى الحية منها! السكربت المشوش في صفحة العمل
 *     يولّد لكل جلب صفحة: k = فك XOR لمصفوفة بايتات، salt، بذرة
 *     ومضاعف هاش، والتوقيع s = هاش متدحرج h=(h*mult+charCode)
 *     &0x7fffffff على "v|k|salt"، وعلم الثقة t=1 — والقياس حسم
 *     أن التوكن يُوقّع بدرع «نفس جلب الصفحة» الذي أُصدر فيه حصراً:
 *     توكن من جلب قديم + درع جلب أحدث = رابط خادع ميت أيضاً!) —
 *     بترويسات X-Requested-With/Origin/Referer يرد {"u":"https://…"}
 *     (بعض السيرفرات المحذوفة ترد u فارغة فتُتخطى)
 *   - عائلات المضيفين (قياس حي 2026-11-10 — فيلم Hope بسيرفراته
 *     الـ 15 + حلقات Tulsa King S4): ajax_player يعيد خليطاً وليس
 *     فيدارا فقط — vidara.to (API JSON /api/stream كما هو) · مرايا
 *     Voe بأسماء عشوائية بنمط /e/{code} (قشرة Redirecting 749B
 *     تُنقذ بالمتصفح الخفي كعائلة Voe في فريمبد) · luluvido.com
 *     (Lulustream — packer) · playmogo.com (Dood) · savefiles.com
 *     (Byse) · uqload.vc/vidmoly.org/morencius.com (packer) ·
 *     hanerix.com (StreamHG — backend مباشر) · anonmp4.art (jwplayer
 *     مكشوف) · firestream.to · بوابة flemmix.upns.pro/#code الذاتية
 *     (API عام /api/public/resolve?file1=code يعيد url الهدف — مقيس
 *     حياً يوجه إلى turboembed.com قشرة Vite تُنقذ بالمتصفح).
 *   - سياسة اللغة (طلب المستخدم الحرفي): خوادم VF أولاً دائماً
 *     («مدبلجة VF · سيرفر i») ثم خوادم VOSTFR («مترجمة · سيرفر i»)
 *     — ★ v92: تُعزّز بحقل priority (VF=0 · VOSTFR=1) فتضمن موجاتُ
 *     أولوية البداية الذكية في المشغل أن المدبلجة تُشغّل متى وُجد لها
 *     سيرفر حي، ولا تُشغّل المترجمة إلا بعد فشل كل خوادم المدبلجة.
 *   - البحث: نموذج DLE القياسي POST على الجذر (do=search&subaction=
 *     search&story={q} — مقيس في صفحة الموقع) ثم GET احتياطاً.
 */
object FlemmixSite : SiteModule {

    override val id = "flemmix"
    override val title = "36 · فليميكس"
    override val tagline = "فليميكس — أفلام ومسلسلات فرنسية VF/VOSTFR"
    override val accentColor = 0xFF8E24AA
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.FRENCH

    override val browseTabs = listOf(
        BrowseTab("series", "مسلسلات"),
        BrowseTab("vf", "مسلسلات مدبلجة VF"),
        BrowseTab("vostfr", "مسلسلات مترجمة"),
        BrowseTab("films", "أفلام جديدة"),
        BrowseTab("old_films", "أفلام قديمة"),
        BrowseTab("seasons", "مواسم كاملة")
    )

    /** مسارات قوائم DLE المقيسة */
    private val tabPaths = mapOf(
        "series" to "/serie-en-streaming/",
        "vf" to "/vf/",
        "vostfr" to "/vostfr/",
        "films" to "/film-en-streaming/",
        "old_films" to "/film-ancien/",
        "seasons" to "/saison-complete/"
    )

    // ★ v73 — النطاق الجديد الحي (القديمان ميتان — قياس 2026-11-07)
    // ★★★ v125 (2026-11-30 — سجل المستخدم s35ur9y): flemmix.uno صار يوجّه
    //   كل مساراته إلى بوابة neufneuf.space الفارغة (قياس السجل: كل
    //   التبويبات 200 لكنها 4.3KB بلا أي عنصر) — والنطاق الحي الذي قدّمه
    //   المستخدم هو flemmix.co (قياس مباشر من بيئة البناء: نفس قالب
    //   div.mov بكامل بطاقاته — /serie-en-streaming/ حي 116KB بلا تحويل)
    private const val DEFAULT_HOST = "flemmix.co"

    // ═══════════════════════════════════════════════════════════
    // ★★★ V1 — درع التوقيع على ajax_player.php (قياس 2026-11-10)
    // ═══════════════════════════════════════════════════════════

    /** معطيات درع التوقيع لجلب صفحةٍ واحد (قيم عشوائية لكل جلب) */
    private class AjaxShield(
        val key: String,
        val salt: String,
        private val seed: Long,
        private val mult: Long
    ) {
        /** s = هاش متدحرج على "v|k|salt" — مطابق حرفياً لسكربت الموقع */
        fun signature(v: String): String {
            var h = seed
            for (c in "$v|$key|$salt") h = ((h * mult) + c.code) and 0x7FFFFFFFL
            return "%08x".format(h)
        }
    }

    /**
     * يفك درع التوقيع من HTML صفحة العمل: السكربت المشوش
     * `var _a=[…],_m=…,_in=…,_mu=…` — مصفوفة البايتات تُفك XOR مع
     * _m فتعطي "k|salt"، و_in/_mu بذرة ومضاعف الهاش.
     */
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

    /** كاش التوكن → درع جلب الصفحة الذي أُصدر فيه (قياس: الربط حتمي) */
    private val shieldByToken =
        java.util.concurrent.ConcurrentHashMap<String, AjaxShield>()

    /** يربط توكنات هذه الصفحة بدرعها قبل بناء مصادرها */
    private fun rememberShields(html: String, tokens: List<String>) {
        if (tokens.isEmpty()) return
        val shield = crackAjaxShield(html) ?: run {
            Diag.w(Diag.Cat.PARSE, id,
                "لم يُعثر على سكربت درع التوقيع في الصفحة",
                "الطلبات سترسل غير موقعة — قد ترد روابط خادعة إن كان الدرع مفعلاً")
            return
        }
        if (shieldByToken.size > 4000) shieldByToken.clear()
        for (t in tokens) shieldByToken[t] = shield
        Diag.i(Diag.Cat.PARSE, id,
            "درع توقيع السيرفرات مثبّت لـ${tokens.size} توكناً",
            "k=${shield.key.take(6)}… · salt=${shield.salt.take(4)}…")
    }

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return "https://$DEFAULT_HOST"
        return if (d.startsWith("http")) d else "https://$d"
    }

    /** فئات روابط الأعمال المقيسة */
    private val ITEM_CATS =
        "film-en-streaming|film-ancien|serie-en-streaming|saison-complete|films-prochainement|vf|vostfr"
    private val itemHrefRegex = Regex("""/(?:$ITEM_CATS)/\d+-[^/?#]+\.html""")

    private const val MAX_CARDS = 90
    private const val MAX_SERVERS = 10

    // ═══════════════════════════════════════════════════════════
    // الجلب (مباشر ← متصفح خفي عند حجب/تحدٍّ Cloudflare)
    // ═══════════════════════════════════════════════════════════

    private fun looksBlocked(body: String): Boolean =
        Http.isChallenge(body) ||
            body.contains("Attention Required") ||
            body.contains("Sorry, you have been blocked") ||
            body.contains("error code: 1020") ||
            // ★ v75 — بوابة درع البحث الأصلية (نص 18 بايت بحالة 200)
            // وصفحة «Access denied» من الخادم الأصلي
            body.contains("Bot shield active") ||
            body.contains("Access denied") ||
            // ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: النطاق
            //   القديم flemmix.run صار يوجّه إلى بوابة «Acces securise»
            //   (neufneuf.space — 4.3KB: سكربت XOR يحسب location.replace
            //   إلى النطاق الحي flemmix.uno وزر «Accéder maintenant») —
            //   ليست صفحة تحدي Cloudflare فلم تُعد «محجوبة» وكان الجلب
            //   ينجح بقشرة البوابة = 0 بطاقة بكل الأقسام. الآن تُعامَل
            //   كمحجوبة فيسقط الجلب للمتصفح الخفي الذي ينفذ سكربتها
            //   ويتبع التوجيه إلى الموقع الحقيقي
            body.contains("Acces securise") ||
            body.contains("Accéder maintenant")

    /**
     * ★ v75 — ترويسات ملاحية كاملة كالمتصفح الحقيقي (قياس حي
     * 2026-11-07): درع الأصل يصفع الطلبات التي تحمل Referer بلا
     * Accept (سمة السكربتات المكتوبة يدوياً) بينما تمر بواجهة
     * المتصفح الكاملة — قدّمنا GET عليها قبل POST الجذر الذي
     * تحجبه قاعدة CF ضد آيبيات مراكز البيانات.
     */
    private fun navHeaders(refererSet: Boolean): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
        "Accept-Language" to "fr-FR,fr;q=0.9,en-US;q=0.8,en;q=0.7",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to if (refererSet) "same-origin" else "none",
        "Sec-Fetch-User" to "?1",
        "Upgrade-Insecure-Requests" to "1"
    )

    // ★ v75 — درع البحث h_check (قياس حي 2026-11-07): صفحات البحث
    // وحدها محمية ببوابة أصلية ترد نص «Bot shield active.» (18 بايت
    // بحالة 200) ما لم يحمل الطلب كوكي h_check الذي يزرعه سكربت
    // الرئيسية: document.cookie = "h_check=" + (10+15) — القيمة
    // مكشوفة حرفياً في نص الصفحة فنجلبها ونحسبها ونثبتها في مخزن
    // كوكيز الجلسة (وتمر كل طلبات الموقع تلقائياً بعد اليوم).
    // القوائم والتفاصيل وأياكس السيرفرات مفتوحة بلا الدرع — لهذا
    // كان التصفح يعمل والبحث لا يجلب شيئاً.
    @Volatile private var shieldCookieAt = 0L

    private suspend fun ensureShieldCookie() {
        if (System.currentTimeMillis() - shieldCookieAt < 3_600_000L) return // ساعة
        val host = runCatching { URI(base()).host?.lowercase() }.getOrNull() ?: return
        // القيمة الافتراضية المقيسة فوراً — تكفي حتى لو فشل جلب الرئيسية
        Http.setCookie(host, "h_check=25; path=/; max-age=86400")
        var note = "القيمة الافتراضية 25 (مقيسة) — الرئيسية لم تُجلب"
        runCatching {
            val root = Http.fetch(base() + "/", base() + "/", timeoutSec = 12)
            if (root.isOk) {
                val m = Regex("""h_check="\s*\+\s*\((\d+)\s*\+\s*(\d+)\)""").find(root.body)
                if (m != null) {
                    val sum = (m.groupValues[1].toIntOrNull() ?: 0) +
                        (m.groupValues[2].toIntOrNull() ?: 0)
                    if (sum in 1..9999 && sum != 25) {
                        Http.setCookie(host, "h_check=$sum; path=/; max-age=86400")
                        note = "القيمة المقيسة من الرئيسية: $sum"
                    } else if (sum == 25) {
                        note = "القيمة المقيسة من الرئيسية: 25 (كالافتراضية)"
                    }
                }
            }
        }
        shieldCookieAt = System.currentTimeMillis()
        Diag.i(Diag.Cat.NET, id, "درع البحث h_check مُثبّت في كوكيز الجلسة", note)
    }

    private suspend fun fetchPage(url: String, referer: String): String? {
        val direct = runCatching {
            Http.fetchWithRetry(url, referer, extraHeaders = navHeaders(true))
        }.getOrNull()
        if (direct != null && direct.isOk &&
            direct.body.isNotBlank() && !looksBlocked(direct.body)
        ) return direct.body
        return runCatching {
            WebViewFetch.fetch(AppContext.instance, url)
        }.getOrNull()?.takeIf { it.isNotBlank() && !looksBlocked(it) }
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val path = tabPaths[tabId] ?: return@withContext emptyList()
            if (page < 1) return@withContext emptyList()
            val full = if (page == 1) path else "$path" + "page/$page/"
            val url = base() + full
            val html = fetchPage(url, base() + "/") ?: return@withContext emptyList()
            parseCards(html).take(MAX_CARDS)
        }

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isBlank()) return@withContext emptyList()
            ensureShieldCookie()
            val enc = URLEncoder.encode(q, "UTF-8")
            Diag.i(Diag.Cat.PARSE, id, "بحث فليميكس: «$q» — GET ← POST ← متصفح خفي")
            // (1) ★ v75 — GET القياسي بترويسات ملاحية كاملة + كوكي
            //     الدرع: المسار المقيس الناجح (118KB نتائج حقيقية
            //     لـ«one piece» = 8 أعمال) — fetchWithRetry يعيد المحاولة
            //     تلقائياً على صفحات حجب CF (قاعدة 1020 متقطعة)
            val get = runCatching {
                Http.fetchWithRetry(
                    base() + "/index.php?do=search&subaction=search&story=$enc",
                    base() + "/",
                    extraHeaders = navHeaders(refererSet = true)
                )
            }.getOrNull()
            if (get != null && get.isOk && !looksBlocked(get.body)) {
                val cards = parseCards(get.body, allowAnchorFallback = false)
                if (cards.isNotEmpty()) {
                    Diag.i(Diag.Cat.PARSE, id,
                        "نتائج البحث (GET مباشر): ${cards.size} عملاً",
                        cards.joinToString("\n") { "• ${it.title}" }.take(900))
                    return@withContext cards
                }
            }
            // (2) POST نموذج DLE الأصلي — يعبر على بعض الشبكات السكنية
            val post = runCatching {
                Http.postForm(
                    base() + "/index.php",
                    mapOf(
                        "do" to "search",
                        "subaction" to "search",
                        "story" to q
                    ),
                    referer = base() + "/",
                    extraHeaders = navHeaders(refererSet = true) + ("Origin" to base())
                )
            }.getOrNull()
            if (post != null && post.isOk && !looksBlocked(post.body)) {
                val cards = parseCards(post.body, allowAnchorFallback = false)
                if (cards.isNotEmpty()) {
                    Diag.i(Diag.Cat.PARSE, id, "نتائج البحث (POST): ${cards.size} عملاً",
                        cards.joinToString("\n") { "• ${it.title}" }.take(900))
                    return@withContext cards
                }
            }
            // (3) ★ v75 — المتصفح الخفي بتسخين الرئيسية أولاً: سكربتها
            //     يزرع كوكي h_check في مخزن كوكيز النظام (ويحصده
            //     WebViewFetch لطبقة Http فتستفيد الطلبات المباشرة
            //     اللاحقة) — ثم تُحمّل صفحة البحث نفسها فتجتاز الدرع.
            //     (بدون التسخين كان البحث يحمّل صفحة الدرع النصية 18
            //     بايت فترميها عتبة الفراغ في WebViewFetch)
            runCatching {
                WebViewFetch.fetch(AppContext.instance, base() + "/", timeoutMs = 20_000L)
            }
            val wv = runCatching {
                WebViewFetch.fetch(
                    AppContext.instance,
                    base() + "/index.php?do=search&subaction=search&story=$enc",
                    timeoutMs = 30_000L
                )
            }.getOrNull()
            if (wv != null && !looksBlocked(wv)) {
                val cards = parseCards(wv, allowAnchorFallback = false)
                Diag.i(Diag.Cat.PARSE, id, "نتائج البحث (متصفح خفي): ${cards.size} عملاً",
                    cards.joinToString("\n") { "• ${it.title}" }.take(900))
                return@withContext cards
            }
            Diag.w(Diag.Cat.PARSE, id,
                "البحث لم يجلب نتائج عبر المسارات الثلاثة",
                "الاستعلام: $q\n" +
                    "GET: ${get?.code?.toString() ?: "فشل"} · " +
                    "POST: ${post?.code?.toString() ?: "فشل"} · " +
                    "متصفح: ${if (wv != null) "جلب ${wv.length} حرفاً" else "فشل"}")
            emptyList()
        }

    /**
     * فك بطاقات صفحة قائمة/بحث — قالبان مقيسان:
     *  (أ) div.mov: a.mov-t[href] + img داخل .mov-i + span.block-sai
     *      (شارة اللغة French=VF / VOSTFR) + div.block-ep
     *  (ب) مرساة بطاقة الرئيسية: <a href><img src><span.title1> —
     *      تُقبل للفهرسة حين تعمل من دون قالب القوائم
     *
     * ★ v75 — إصلاحان مقيسان على نتائج البحث الحية (8 نتائج حقيقية
     *   لـ«one piece»):
     *   1) قصّ حاوية «توصيات غياب النتائج» المخفية (#no-results-rec):
     *      بطاقات div.mov داخلها (10 توصيات عامة عرضية — «Projet
     *      dernière chance», «Mortal Kombat 2»…) كانت تُفكّ وتُقدّم
     *      كأنها نتائج البحث — القصّ من فتح الحاوية حتى </form> الذي
     *      يليها (بعده تبدأ النتائج الحقيقية دائماً في قالب DLE).
     *   2) نافذة ثابتة 3000 حرف لكل بطاقة بدل حدود الكتلة المتطلبة
     *      فاصلاً تالياً — البطاقة الأخيرة في كل قائمة كانت تُسقط
     *      لأن لا شيء يليها (قياس: صفحة بحث 8 نتائج ← 7 فقط!).
     *   3) allowAnchorFallback=false من البحث: مسار المراسي
     *      الاحتياطي كان يقدم 30 بطاقة شريط جانبي كـ«نتائج» عند
     *      غياب المطابقات — في البحث نفضّل نتيجة فارغة نظيفة.
     */
    private fun parseCards(
        html: String,
        allowAnchorFallback: Boolean = true
    ): List<CatalogItem> {
        if (html.isBlank()) return emptyList()

        // (1) قصّ حاوية التوصيات المخفية (صفحات البحث)
        var body = html
        val recStart = Regex("""<div class="no-results-recommendations"""").find(body)?.range?.first
        if (recStart != null) {
            val formEnd = body.indexOf("</form>", recStart)
            if (formEnd > recStart) {
                body = body.substring(0, recStart) +
                    body.substring(formEnd + "</form>".length)
            }
        }

        val out = LinkedHashMap<String, CatalogItem>()

        // (أ) بطاقات div.mov — نافذة 3000 حرف لكل بطاقة: المحتوى
        //     المفيد كله في أول ~1500 (الفجوات المقيسة بين البطاقات
        //     1812–3755 فأول مطابقة في النافذة تملك للبطاقة الحالية)
        for (m in Regex("""<div class="mov clearfix">""").findAll(body)) {
            val from = m.range.last + 1
            val block = body.substring(from, minOf(body.length, from + 3000))
            val a = Regex("""<a class="mov-t nowrap" href="([^"]+)"[^>]*>([^<]+)""").find(block)
                ?: continue
            var href = a.groupValues[1].trim()
            if (href.startsWith("//")) href = "https:$href"
            if (!itemHrefRegex.containsMatchIn(href)) continue
            val abs = absolutize(href) ?: continue
            val title = clean(a.groupValues[2])
            if (title.isBlank()) continue
            val img = Regex("""<img src="([^"]+)"""").find(block)?.groupValues?.get(1)
            val sai = Regex("""block-sai">\s*([^<]*(?:<[^>]*>[^<]*)*)""").find(block)
                ?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
            val langBadge = when {
                sai.contains("French", true) -> "VF"
                sai.contains("VOSTFR", true) -> "VOSTFR"
                else -> ""
            }
            out.putIfAbsent(
                abs,
                CatalogItem(
                    siteId = id,
                    title = title,
                    url = abs,
                    posterUrl = img?.let { absolutize(it) },
                    type = seriesTypeOf(abs),
                    note = langBadge.takeIf { it.isNotBlank() }
                )
            )
        }

        // (ب) بطاقات المراسي (الرئيسية/ذات الصلة) عند خلو القالب الأول
        if (out.isEmpty() && allowAnchorFallback) {
            for (m in Regex("""<a href="([^"]+)"[^>]*>\s*<img[^>]+src="([^"]+)"[^>]*alt="([^"]*)"""",
                RegexOption.DOT_MATCHES_ALL).findAll(body)) {
                var href = m.groupValues[1].trim()
                if (href.startsWith("//")) href = "https:$href"
                if (!itemHrefRegex.containsMatchIn(href)) continue
                val abs = absolutize(href) ?: continue
                val img = absolutize(m.groupValues[2]) ?: continue
                val alt = clean(m.groupValues[3]).removeSuffix(" flemmix")
                val title1 = Regex("""<span class="title1">([^<]+)<""").find(
                    body.substring(m.range.last, minOf(body.length, m.range.last + 400))
                )?.groupValues?.get(1)?.let { clean(it) }
                val title = title1?.takeIf { it.isNotBlank() } ?: alt
                if (title.isBlank()) continue
                out.putIfAbsent(
                    abs,
                    CatalogItem(
                        siteId = id,
                        title = title,
                        url = abs,
                        posterUrl = img,
                        type = seriesTypeOf(abs)
                    )
                )
            }
        }
        return out.values.toList()
    }

    /** نوع البطاقة من فئة الرابط */
    private fun seriesTypeOf(absUrl: String): ItemType = when {
        absUrl.contains("/serie-en-streaming/") ||
            absUrl.contains("/saison-complete/") ||
            absUrl.contains("/vf/") ||
            absUrl.contains("/vostfr/") -> ItemType.SERIES
        else -> ItemType.MOVIE
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#")
            // حلقة مشفرة …#fxep=N — سيرفراتها من صفحة العمل نفسها
            val epMark = Regex("""#fxep=(\d+)""").find(item.url)?.groupValues?.get(1)
            val html = fetchPage(pageUrl, base() + "/")
                ?: throw IllegalStateException("تعذر جلب صفحة العمل — حماية الموقع نشطة الآن، أعد المحاولة")
            val meta = readMeta(html, item)
            val serverMap = parseEpisodeServerTokens(html)

            if (epMark != null) {
                // ---------- حلقة مسلسل: VF أولاً ثم VOSTFR ----------
                val n = epMark.toIntOrNull()
                    ?: throw IllegalStateException("رقم حلقة غير صالح")
                val (vfTokens, vsTokens) = serverMap[n]
                    ?: (emptyList<String>() to emptyList<String>())
                // ★ V1 — ربط توكنات هذه الحلقة بدرع جلب الصفحة الحالي
                rememberShields(html, vfTokens + vsTokens)
                val sources = ArrayList<VideoSource>()
                vfTokens.take(MAX_SERVERS / 2).forEachIndexed { i, tok ->
                    sources += fxSource(pageUrl, n, true, i, tok)
                }
                vsTokens.take(MAX_SERVERS / 2).forEachIndexed { i, tok ->
                    sources += fxSource(pageUrl, n, false, i, tok)
                }
                if (sources.isEmpty()) {
                    throw IllegalStateException(
                        "لا سيرفرات لهذه الحلقة في فليميكس — قد تكون محذوفة من الموقع"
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
                // ---------- صفحة مسلسل: حلقاته (VF ∪ VOSTFR) ----------
                val season = Regex("""Saison\s*(\d{1,2})""")
                    .find(meta.title.ifBlank { item.title })?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""-saison-(\d{1,2})""").find(pageUrl)?.groupValues?.get(1)?.toIntOrNull()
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

            // ---------- صفحة فيلم: أزرار data-v مباشرة ----------
            val filmTokens = Regex("""data-v="(fx1_[^"]+)"""").findAll(html)
                .map { it.groupValues[1] }.distinct().take(MAX_SERVERS).toList()
            if (filmTokens.isEmpty()) {
                throw IllegalStateException(
                    "لا سيرفرات مشاهدة لهذا العمل في فليميكس حالياً — جرّب عملاً آخر"
                )
            }
            // ★ V1 — ربط توكنات الفيلم بدرع جلب الصفحة الحالي
            rememberShields(html, filmTokens)
            val sources = filmTokens.mapIndexed { i, tok ->
                VideoSource(
                    id = "$id:film:$i",
                    label = "سيرفر ${i + 1}",
                    url = tok,
                    kind = SourceKind.WEB, // placeholder — resolve() يبدّله بعد الأياكس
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

    /** بطاقة سيرفر حلقة: توكن fx1_ + وسم اللغة (VF أولوية) */
    private fun fxSource(
        pageUrl: String,
        ep: Int,
        vf: Boolean,
        idx: Int,
        token: String
    ): VideoSource = VideoSource(
        id = "$id:ep$ep:${if (vf) "vf" else "vs"}$idx",
        label = if (vf) "مدبلجة VF · سيرفر ${idx + 1}"
                else "مترجمة · سيرفر ${idx + 1}",
        url = token,
        kind = SourceKind.WEB, // placeholder — resolve() يبدّله بعد الأياكس
        note = pageUrl,
        // ★★★ V1.0.130 — طلب المستخدم (2026-12-01، عكس سياسة v92):
        //   «اريده ان يتم جلب الدبلجة للفرنسية ايضا و يشغل النسخة
        //   الاصلية و يجلب الفرنسية الفرنسية تكون مكتوب عليها VF حتى
        //   اقدر افرق بينهما» — السيرفران معروضان معاً دائماً (الوسم
        //   يميزهما: «مدبلجة VF» / «مترجمة»)، والافتراضي الآن النسخة
        //   الأصلية (المترجمة VOSTFR أولاً)، والمدبلجة VF خيار يفتحه
        //   المشاهد من قائمة السيرفرات — وموجات الأولوية في المشغل
        //   تستهلك خوادم الأصلية كاملة قبل أي مدبلجة
        priority = if (vf) 1 else 0
    )

    /**
     * خريطة حلقات → (توكنات VF، توكنات VOSTFR): حاويات
     * div.ep{N}vf / div.ep{N}vs المتتالية — حدود كل حاوية عند بداية
     * الحاوية التالية (نفس أسلوب شبيكة المواسم الخفيف).
     */
    private fun parseEpisodeServerTokens(html: String): Map<Int, Pair<List<String>, List<String>>> {
        val marks = Regex("""class="(ep(\d+)v([fs]))"""").findAll(html).toList()
        if (marks.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Int, Pair<MutableList<String>, MutableList<String>>>()
        for ((i, m) in marks.withIndex()) {
            val n = m.groupValues[2].toIntOrNull() ?: continue
            if (n < 1) continue // ep00 = قالب فارغ
            val isVf = m.groupValues[3] == "f"
            val start = m.range.last + 1
            val end = marks.getOrNull(i + 1)?.range?.first
                ?: minOf(html.length, start + 6000)
            val block = html.substring(start, end.coerceAtMost(html.length))
            val toks = Regex("""data-v="(fx1_[^"]+)"""").findAll(block)
                .map { it.groupValues[1] }.distinct().toList()
            if (toks.isEmpty()) continue
            val pair = out.getOrPut(n) { mutableListOf<String>() to mutableListOf<String>() }
            if (isVf) pair.first.addAll(toks) else pair.second.addAll(toks)
        }
        return out
    }

    /** وسوم og:* من الصفحة (العنوان يُنظف من لاحقة اسم الموقع) */
    private fun readMeta(html: String, item: CatalogItem): Meta {
        val title = Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)?.trim()
            ?.substringBefore(" » ")?.substringBefore(" &raquo; ")
            ?.takeIf { it.isNotBlank() } ?: item.title
        val poster = Regex("""<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.startsWith("http") } ?: item.posterUrl
        val plot = Regex("""<meta[^>]*property=["']og:description["'][^>]*content=["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.length > 10 }
        return Meta(title, poster, plot)
    }

    private data class Meta(val title: String, val poster: String?, val plot: String?)

    // ═══════════════════════════════════════════════════════════
    // الحل — أياكس السيرفر ← مضيف التضمين ← الموزّع الموحد
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val referer = source.note?.takeIf { it.startsWith("http") } ?: base() + "/"
            var embed = source.url.trim()
            // توكن fx1_ يُفك عبر أياكس الموقع الموقّع (رابط طازج لكل
            // طلب) — أي رابط http احتياطي يُمرر كما هو للموزّع
            if (embed.startsWith("fx1_")) {
                embed = ajaxPlayer(embed, referer)
            }
            if (embed.isBlank()) {
                throw IllegalStateException("هذا السيرفر محذوف من الموقع — جرّب سيرفراً آخر")
            }
            // ★ V1 — بوابة upns الذاتية تُحل لهدفها الحقيقي أولاً
            embed = unwrapUpns(embed)
            val kind = embedKind(embed)
            EmbedResolver.resolve(source.copy(url = embed, kind = kind), referer)
        }

    /**
     * ★ V1 — بوابة flemmix.upns.pro/#code الذاتية (قياس حي 2026-11-10):
     * API عام GET /api/public/resolve?file1={code} يرد
     * {"ok":true,"url":"https://turboembed.com/…",…} — الهدف يُصنّف بعدها
     * طبيعياً (turboembed قشرة Vite تُنقذ بالمتصفح الخفي كعائلات SPA).
     */
    private suspend fun unwrapUpns(embed: String): String {
        val host = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()
        if (!host.contains("upns")) return embed
        val code = embed.substringAfter("#", "").trim().takeIf { it.isNotBlank() }
            ?: embed.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: return embed
        val r = runCatching {
            Http.fetch(
                "https://$host/api/public/resolve?file1=" +
                    URLEncoder.encode(code, "UTF-8"),
                referer = "https://$host/",
                timeoutSec = 15
            )
        }.getOrNull()
        if (r == null || !r.isOk) {
            throw IllegalStateException("بوابة upns لا تستجيب — جرّب سيرفراً آخر")
        }
        val url = runCatching {
            JSONObject(r.body).optString("url", "").trim()
        }.getOrDefault("")
        if (url.startsWith("http")) {
            Diag.i(Diag.Cat.VIDEO, id, "بوابة upns حُلّت إلى هدفها", url)
            return url
        }
        throw IllegalStateException("بوابة upns تحت الصيانة — جرّب سيرفراً آخر")
    }

    /**
     * ★★★ V1 — تصنيف مضيف التضمين (قياس 2026-11-10): ajax_player يعيد
     *   خليط عائلات — فيدارا فقط لمن يحمل «vidara» في اسمه (API JSON
     *   المقيس يعمل كما هو)، وكل ما عداه يُصنّفه الموزّع الموحد
     *   (Dood/Byse/packer/StreamHG/firestream…) — ومرايا Voe العشوائية
     *   تسقط في packer الافتراضي فتلتقطها قشرة Redirecting ويُنقذها
     *   المتصفح الخفي. كان الكود القديم يجبر كل مسار /e/{code} على
     *   VIDARA فتفشل كل العائلات الأخرى ببروتوكول خاطئ.
     */
    private fun embedKind(embed: String): SourceKind {
        val host = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()
        if (host.contains("vidara")) return SourceKind.VIDARA
        return EmbedResolver.kindOf(embed)
    }

    /**
     * POST /ajax_player.php — ★★★ V1: موقّع إلزامياً (v&k&s&t&b=1):
     * الطلب غير الموقّع يرد 200 برابط «خادع» ميت على المضيف نفسه
     * (honeypot — قياس مباشر)، والموقّع يرد الرابط الحي. جولات إعادة
     * قصيرة على حجب CF المتقطع (قاعدة 1020).
     */
    private suspend fun ajaxPlayer(token: String, referer: String): String {
        val shield = shieldByToken[token]
        val form: Map<String, String> = if (shield != null) {
            mapOf(
                "v" to token,
                "k" to shield.key,
                "s" to shield.signature(token),
                "t" to "1",
                "b" to "1"
            )
        } else {
            Diag.w(Diag.Cat.NET, id,
                "نداء سيرفر بلا درع توقيع (توكن غير معروف) — قد يرد رابطاً خادعاً",
                "أعد فتح صفحة العمل ثم جرّب السيرفر من جديد")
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
                    // ★ v75 — قبول JSON ولغة كالمتصفح (كوكي h_check يرافق
                    // الطلب تلقائياً من مخزن الجلسة الموحد)
                    "Accept" to "application/json, text/javascript, */*; q=0.01",
                    "Accept-Language" to "fr-FR,fr;q=0.9,en-US;q=0.8,en;q=0.7"
                )
            )
            lastBody = r.body
            if (r.isOk && !looksBlocked(lastBody)) break
            // حجب CF متقطع — جولة جديدة بعد مهلة قصيرة
            if (attempt < 2) kotlinx.coroutines.delay(900L)
        }
        if (lastBody.isBlank() || looksBlocked(lastBody)) {
            throw IllegalStateException("بوابة سيرفرات فليميكس محجوبة الآن (حماية) — أعد المحاولة")
        }
        return runCatching {
            JSONObject(lastBody).optString("u", "").trim()
        }.getOrDefault("")
    }

    // ═══════════════════════════════════════════════════════════
    // أدوات
    // ═══════════════════════════════════════════════════════════

    private fun absolutize(href: String): String? {
        if (href.startsWith("http")) return href
        if (href.startsWith("//")) return "https:$href"
        if (href.startsWith("/")) return base() + href
        return null
    }

    private fun clean(s: String?): String =
        (s ?: "").replace("&amp;", "&").replace("&#039;", "'")
            .replace(Regex("\\s+"), " ").trim()
}
