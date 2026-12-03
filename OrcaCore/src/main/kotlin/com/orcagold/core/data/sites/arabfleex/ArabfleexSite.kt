package com.orcagold.core.data.sites.arabfleex

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

/**
 * ★★ v62 — المصدر 31: عرب فليكس — arabfleex.live — إعادة بناء كاملة (قياس حي 2026-10-31)
 *
 * تشريح الموقع الفعلي بعد عبور تحديه بالمتصفح الحقيقي (الموقع SPA — كل
 * مساراته ترد قشرة الرئيسية 803KB نفسها والـJS هو الذي يرسم):
 *
 *  1) ★ فهرس البيانات المضمّن: الصفحة تحمل كائن JS ضخماً
 *     `const db = {movies[], series[], latest_episodes[], ...}` فيه
 *     كل الأعمال (id/title/poster/year/quality/genre/description/
 *     created_at/id_prefix) — 353 فيلماً و266 مسلسلاً و48 حلقة حديثة!
 *     القوائم والبحث كلاهما محليان عنده (بحث الـSPA نفسه فلترة محلية
 *     على db — بلا أي نداء شبكي!)
 *  2) ★ واجهة الحلقات الخفية: GET /index.php?ajax_action=get_details&
 *     type=series&id={n} → JSON: بيانات المسلسل الكاملة + episodes[]
 *     لكل حلقة id/title (قياس s99: 90 حلقة!)
 *  3) ★ صفحة التشغيل الخادمية: play.php?movie_id={n} أو ep_id={n} →
 *     HTML خادمي حقيقي يحمل iframe المشغل:
 *     (أ) القالب القديم: arabfleex_player.php?vid=1080|رابط,720|رابط,…
 *         → روابط MP4 مباشرة على Cloudflare R2 (pub-*.r2.dev) مفتوحة
 *         بلا أي حجب هوية (قياس: 206 بأي UA حتى المكرر!)
 *     (ب) ★ v63 القالب الجديد (قياس حي 2026-10-31 بعد لوغ بناء 62):
 *         iframe مضيف تضمين خارجي — mp4.okhd.site/embed-{token}.html —
 *         صفحة XFileSharing (xupload.js + packer) تفكّ إلى jwplayer
 *         بملف hls2 على okprimeone.site؛ ★ الـm3u8 لا يقبل إلا مرجع
 *         صفحة okhd نفسها (403 بلا مرجع وبمرجع عرب فليكس — قياس) —
 *         يتكفل به الموزّع الموحد (probeAlive بمرجع التضمين)
 *     النداءات الشبكية الأخرى (action=heartbeat كل 60 ثانية) تتبع
 *     الجلسة فقط — لا تُطلب للفك.
 *
 * ★★ v70 — قياس حي 2026-11-06: بوابة AES __test تُعبر بنجاح محلياً
 *     (الكوكي المحسوب صحيح والرد 200 بجلسة PHPSESSID) لكن الموقع نفسه
 *     صار يرد «قشرة صيانة» أنيقة (~3KB: «نحن نقوم ببعض التحديثات!»
 *     «سنعود قريباً» + أيقونة أدوات) — أي أن رسالة «تعذر عبور الحماية»
 *     القديمة كانت تشخيصاً خاطئاً: الحماية تُعبر، والموقع معطّل مؤقتاً.
 *     الآن تُكشف صفحة الصيانة فوراً (بلا متصفح خفي ينتظر 48 ثانية
 *     عبثاً) وتُقال رسالة صادقة للمشاهد. لا نطاق بديل حي (قياس:
 *     com/xyz/net/org كلها ميتة — القناة t.me/arabbfleex للعودة).
 *
 * الطبقات الأربع = كل شيء من طلب واحد للرئيسية + طلب لكل تفاصيل.
 *
 * التحدي المضاد للبوتات (openresty): يظهر لمراكز البيانات بثلاث لغات
 * (عربي «لحظة واحدة من فضلك» / إنجليزي One moment, please / ★ v63
 * فرنسي «Un instant, s'il vous plaît…» — قياس حي 2026-10-31)؛ أجهزة
 * المستخدمين تعبر بلا كوكي أصلاً. يبقى ملاذ المتصفح الخفي للأسوأ.
 */
object ArabfleexSite : SiteModule {
    override val id = "arabfleex"
    override val title = "9 · عرب فليكس"
    override val tagline = "عرب فليكس — أفلام ومسلسلات"
    override val accentColor = 0xFF00897B

    override val browseTabs = listOf(
        BrowseTab("latest", "أحدث الإضافات"),
        BrowseTab("movies", "أفلام"),
        BrowseTab("series", "مسلسلات"),
        BrowseTab("latest_eps", "أحدث الحلقات")
    )

    /** الدومين من القواعد البعيدة عند تغييره — وإلا عاصمة القياس */
    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base() = "https://" + rules.domain.ifBlank { "arabfleex.live" }
    private fun home() = base() + "/"

    // ═══════════════════════════════════════════════════════════
    // طبقة الجلب + ملاذ المتصفح الخفي للتحدي
    // ═══════════════════════════════════════════════════════════

    /** علامات صفحة التحدي (المحمل) — عربي/إنجليزي/فرنسي (قياس v63) */
    private fun isLoaderPage(body: String): Boolean {
        val head = body.take(4000)
        return head.contains("لحظة واحدة من فضلك") ||
            head.contains("One moment, please") ||
            // ★ v63 — القالب الفرنسي للمحمل (openresty نفسه)
            head.contains("Un instant, s'il vous plaît") ||
            (head.contains("throbber") && head.contains("location.reload")) ||
            head.contains("wsidchk") ||
            // ★ v69 — بوابة AES للاستضافة المجانية (قياس حي 2026-11-05:
            //   الموقع انتقل لاستضافة ezyro — أول رد صفحة ~841 بايت تزرع
            //   كوكي __test بslowAES) — يُحل غالباً محلياً في Http.fetch
            //   قبل الوصول لهنا؛ هذا ملاذ المتصفح إن فشل الحل المحلي
            (head.contains("__test=") && (head.contains("slowAES") || head.contains("/aes.js")))
    }

    /** مراسي انتظار المحتوى الحقيقي بعد تنفيذ التحدي في المتصفح الخفي */
    private val CONTENT_JS_PROBE =
        "document.querySelectorAll(" +
            "'a[href*=\"movie\"], a[href*=\"series\"], a[href*=\"film\"], " +
            "a[href*=\"serie\"], a[href*=\"anime\"], a[href*=\"watch\"], " +
            "a[href*=\"حلقه\"], a[href*=\"حلقة\"], a[href*=\"فيلم\"], a[href*=\"مسلسل\"], " +
            "li.video-grid, article, section article a').length > 3"

    internal data class FetchedPage(val html: String, val viaWebView: Boolean)

    /**
     * ★ v70 — صفحة «تحت الصيانة» (قياس حي 2026-11-06): قشرة صغيرة أنيقة
     * بعنوان «تحت الصيانة - عرب فليكس» ونص «نحن نقوم ببعض التحديثات!»
     * و«سنعود قريباً» — ترد بعد عبور بوابة AES بنجاح، فقول «تعذر عبور
     * الحماية» كان تشخيصاً خاطئاً يضلل المشاهد
     */
    internal fun isMaintenancePage(body: String): Boolean {
        if (body.length > 12_000) return false
        return body.contains("تحت الصيانة") ||
            body.contains("نحن نقوم ببعض التحديثات") ||
            (body.contains("سنعود قريبا") && body.contains("fa-tools"))
    }

    /** الرسالة الصادقة للمشاهد عند صيانة الموقع (ليست مشكلة حماية) */
    private fun maintenanceError(): IllegalStateException =
        IllegalStateException(
            "عرب فليكس تحت الصيانة حالياً ويحدّث واجهته — سيعود قريباً " +
                "(تابع قناتهم بتيليجرام @arabbfleex). الحماية تُعبر بنجاح، " +
                "الموقع نفسه هو المعطّل مؤقتاً"
        )

    private suspend fun fetchPage(url: String, waitForJs: String? = null): FetchedPage {
        val direct = runCatching {
            withContext(Dispatchers.IO) { Http.fetchWithRetry(url, home()) }
        }.getOrNull()
        if (direct != null && direct.isOk) {
            // ★ v70 — الصيانة تُقال فوراً برسالة صادقة: لا متصفح خفي
            //   ينتظر 48 ثانية عبثاً على صفحة لن تحمل المحتوى أبداً
            if (isMaintenancePage(direct.body)) throw maintenanceError()
        }
        if (direct != null && direct.isOk && !isLoaderPage(direct.body) &&
            !Http.isChallenge(direct.body)
        ) {
            return FetchedPage(direct.body, false)
        }
        // ★ التحدي (مراكز البيانات غالباً) — المتصفح الخفي ينفذه فعلياً
        val body = runCatching {
            WebViewFetch.fetch(
                AppContext.instance, url,
                timeoutMs = 48_000L,
                waitForJs = waitForJs ?: CONTENT_JS_PROBE
            )
        }.getOrElse {
            throw IllegalStateException(
                "تعذر تحميل صفحة عرب فليكس — أعد المحاولة (المتصفح الخفي ينفذ التحقق)"
            )
        }
        // ★ v70 — الصيانة قد تظهر حتى عبر المتصفح الخفي — نفس الرسالة الصادقة
        if (isMaintenancePage(body)) throw maintenanceError()
        if (isLoaderPage(body)) {
            throw IllegalStateException(
                "حماية عرب فليكس لم تُحل بعد — جرّب مرة ثانية بعد لحظات"
            )
        }
        return FetchedPage(body, true)
    }

    // ═══════════════════════════════════════════════════════════
    // ★ v62 — فهرس db المضمّن (كاش 10 دقائق)
    // ═══════════════════════════════════════════════════════════

    @Volatile private var dbCache: JSONObject? = null
    @Volatile private var dbAt: Long = 0L

    /** يستخرج كائن JSON متوازن الأقواس بدءاً من موضع فتحته (سلاسل آمنة) */
    internal fun extractBalancedJson(src: String, start: Int): String? {
        if (start < 0 || start >= src.length || src[start] != '{') return null
        var depth = 0
        var instr = false
        var esc = false
        for (k in start until src.length) {
            val c = src[k]
            if (instr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> instr = false
                }
                continue
            }
            when (c) {
                '"' -> instr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(start, k + 1)
                }
            }
        }
        return null
    }

    /**
     * فهرس الموقع كاملاً من `const db = {...}` في قشرة الرئيسية
     * ★★★ v125 (2026-11-30 — سجل المستخدم s35ur9y): الرئيسية تُجلب بنجاح
     *   (200 · 1.6MB) لكن القوس لم يعد يتوازن — فصار الاستخراج متعدد
     *   المحاولات: تجربة كل مواضع العلامة (الأولى قد تكون فخاً فارغاً
     *   أو داخل نص) وأشكال العلامة البديلة (var/بلا فراغات/window)،
     *   وقبول أول كائن يُفسَّر سليماً غير فارغ، ورسالة الفشل تحمل
     *   سياقاً حقيقياً (حجم الصفحة · عدد العلامات · مقتطف ما بعد
     *   العلامة) فيكشف سجل التشخيص القادم البنية الجديدة فوراً
     */
    private suspend fun db(): JSONObject {
        dbCache?.let {
            if (System.currentTimeMillis() - dbAt < 10 * 60_000L) return it
        }
        val fp = fetchPage(home())
        val markers = listOf("const db = ", "const db=", "var db = ", "var db=", "window.db = ")
        var anyIdx = -1
        var found = 0
        var lastJson: String? = null
        for (marker in markers) {
            var i = fp.html.indexOf(marker)
            while (i >= 0) {
                found++
                if (anyIdx < 0) anyIdx = i
                val json = extractBalancedJson(fp.html, i + marker.length)
                if (json != null) {
                    val obj = runCatching { JSONObject(json) }.getOrNull()
                    if (obj != null && obj.length() > 0) {
                        dbCache = obj
                        dbAt = System.currentTimeMillis()
                        return obj
                    }
                    lastJson = json
                }
                i = fp.html.indexOf(marker, i + 1)
            }
        }
        val ctx = if (anyIdx >= 0) {
            fp.html.substring(anyIdx, minOf(anyIdx + 120, fp.html.length))
                .replace("\n", " ")
        } else ""
        throw IllegalStateException(
            "تعذر قراءة فهرس بيانات عرب فليكس — الحجم ${fp.html.length} · " +
                "علامات db: $found · " +
                (lastJson?.let { "وُجد كائن (${it.length} حرفاً) لكن تفسيره فشل" }
                    ?: "لم يتوازن قوس أي علامة") +
                (if (ctx.isNotBlank()) " · المقتطف: $ctx" else "")
        )
    }

    /** بوستر نسبي (uploads/...) → مطلق، أو TMDB كما هو */
    private fun absPoster(p: String?): String? {
        val t = p?.trim() ?: return null
        return when {
            t.startsWith("http") -> t
            t.isBlank() -> null
            else -> home() + t.removePrefix("/")
        }
    }

    // ═══════════════════════════════════════════════════════════
    // بطاقات من عناصر الفهرس
    // ═══════════════════════════════════════════════════════════

    /** فيلم → بطاقة رابطها صفحة التشغيل الخادمية مباشرة */
    private fun movieCard(o: JSONObject): CatalogItem? {
        val mid = o.optString("id").trim()
        val t = o.optString("title").trim()
        if (mid.isBlank() || t.isBlank()) return null
        val note = listOf(o.optString("year"), o.optString("quality"))
            .filter { it.isNotBlank() }.joinToString(" · ")
        return CatalogItem(
            siteId = id,
            title = t,
            url = base() + "/play.php?movie_id=" + mid,
            posterUrl = absPoster(o.optString("poster")),
            type = ItemType.MOVIE,
            note = note.takeIf { it.isNotBlank() }
        )
    }

    /** مسلسل → بطاقة رابطها واجهة get_details (تفاصيل + حلقات JSON) */
    private fun seriesCard(o: JSONObject): CatalogItem? {
        val sid = o.optString("id").trim()
        val t = o.optString("title").trim()
        if (sid.isBlank() || t.isBlank()) return null
        return CatalogItem(
            siteId = id,
            title = t,
            url = base() + "/index.php?ajax_action=get_details&type=series&id=" + sid,
            posterUrl = absPoster(o.optString("poster")),
            type = ItemType.SERIES,
            note = o.optString("year").takeIf { it.isNotBlank() }
        )
    }

    /** حلقة حديثة → بطاقة رابطها صفحة تشغيل الحلقة مباشرة */
    private fun episodeCard(o: JSONObject): CatalogItem? {
        val eid = o.optString("ep_id").trim()
        val st = o.optString("series_title").trim()
        val et = o.optString("ep_title").trim()
        if (eid.isBlank() || st.isBlank()) return null
        return CatalogItem(
            siteId = id,
            title = if (et.isNotBlank()) "$st — $et" else st,
            url = base() + "/play.php?ep_id=" + eid,
            posterUrl = absPoster(o.optString("poster")),
            type = ItemType.EPISODE,
            note = o.optString("year").takeIf { it.isNotBlank() }
        )
    }

    private fun arrCards(a: JSONArray?, card: (JSONObject) -> CatalogItem?): List<CatalogItem> {
        if (a == null) return emptyList()
        val out = ArrayList<CatalogItem>(a.length())
        for (i in 0 until a.length()) {
            a.optJSONObject(i)?.let { o -> card(o)?.let { out.add(it) } }
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث — كلاهما محلي فوق الفهرس (نفس سلوك الموقع)
    // ═══════════════════════════════════════════════════════════

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> {
        if (page < 1) return emptyList()
        val d = db()
        val perPage = 40
        fun paged(items: List<CatalogItem>): List<CatalogItem> =
            if (page == 1) items.take(perPage)
            else items.drop((page - 1) * perPage).take(perPage)
        return when (tabId) {
            "movies" -> paged(arrCards(d.optJSONArray("movies")) { movieCard(it) })
            "series" -> paged(arrCards(d.optJSONArray("series")) { seriesCard(it) })
            "latest_eps" -> paged(arrCards(d.optJSONArray("latest_episodes")) { episodeCard(it) })
            else -> {
                // أحدث الإضافات: أفلام + مسلسلات بترتيب created_at التنازلي
                data class Row(val at: String, val card: CatalogItem?)
                val rows = ArrayList<Row>()
                d.optJSONArray("movies")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        rows.add(Row(o.optString("created_at"), movieCard(o)))
                    }
                }
                d.optJSONArray("series")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        rows.add(Row(o.optString("created_at"), seriesCard(o)))
                    }
                }
                paged(rows.sortedByDescending { it.at }.mapNotNull { it.card })
            }
        }
    }

    override suspend fun search(query: String, page: Int): List<CatalogItem> {
        if (page > 1) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val d = db()
        // ★ بحث الموقع نفسه فلترة محلية على فهرسه — نطابق سلوكه حرفياً
        val words = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        fun hit(t: String) = words.all { t.contains(it, ignoreCase = true) }
        val out = ArrayList<CatalogItem>()
        for (key in listOf("movies", "series")) {
            val a = d.optJSONArray(key) ?: continue
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val t = o.optString("title")
                if (t.isBlank() || !hit(t)) continue
                val card = if (key == "movies") movieCard(o) else seriesCard(o)
                card?.let { out.add(it) }
            }
        }
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل: مسلسل (get_details) أو صفحة تشغيل (فيلم/حلقة)
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val url = item.url

        // (أ) مسلسل — واجهة get_details: بيانات كاملة + كل الحلقات
        if (url.contains("ajax_action=get_details")) {
            val sid = Regex("""[?&]id=(\d+)""").find(url)?.groupValues?.get(1)
                ?: throw IllegalStateException("رابط مسلسل عرب فليكس بلا معرف")
            val fp = fetchPage(url)
            val root = runCatching { JSONObject(fp.html) }.getOrNull()
                ?: throw IllegalStateException("واجهة تفاصيل عرب فليكس لم ترد JSON")
            if (!root.optBoolean("success")) {
                throw IllegalStateException("تعذر جلب تفاصيل المسلسل من عرب فليكس")
            }
            val d = root.optJSONObject("data")
                ?: throw IllegalStateException("ورد JSON بلا بيانات المسلسل")
            val eps = d.optJSONArray("episodes") ?: JSONArray()
            val refs = ArrayList<EpisodeRef>(eps.length())
            for (i in 0 until eps.length()) {
                val e = eps.optJSONObject(i) ?: continue
                val eid = e.optString("id").trim()
                if (eid.isBlank()) continue
                val label = e.optString("title").trim().ifBlank { "الحلقة ${i + 1}" }
                val num = Regex("""(\d+)""").find(label)?.groupValues?.get(1)?.toIntOrNull()
                    ?: (i + 1)
                refs.add(
                    EpisodeRef(
                        number = num,
                        label = label,
                        url = base() + "/play.php?ep_id=" + eid,
                        season = null
                    )
                )
            }
            if (refs.isEmpty()) {
                throw IllegalStateException("مسلسل بلا حلقات في عرب فليكس")
            }
            return DetailInfo(
                item = item.copy(
                    title = d.optString("title").trim().ifBlank { item.title }
                ),
                plot = d.optString("description").trim().takeIf { it.length > 10 },
                posterUrl = absPoster(d.optString("poster")) ?: item.posterUrl,
                episodes = refs.sortedBy { it.number },
                sources = emptyList(),
                isSeries = true
            )
        }

        // (ب) صفحة تشغيل (فيلم أو حلقة) — خادمية تحمل iframe المشغل بجوداته
        val fp = fetchPage(url)
        val sources = parsePlaySources(fp.html, url)
        if (sources.isEmpty()) {
            throw IllegalStateException(
                "لا سيرفرات في صفحة تشغيل عرب فليكس — قد يكون العمل محذوفاً من الموقع"
            )
        }
        val doc = Jsoup.parse(fp.html, url)
        val ogTitle = doc.select("meta[property=og:title]").asSequence()
            .mapNotNull { it.attr("content").trim().takeIf { it.length > 1 } }
            .maxByOrNull { it.length }
            ?.removePrefix("مشاهدة ")?.trim()
        return DetailInfo(
            item = item.copy(title = ogTitle?.takeIf { it.isNotBlank() } ?: item.title),
            plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                ?.trim()?.takeIf { it.length > 10 },
            posterUrl = item.posterUrl
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.takeIf { it.startsWith("http") },
            sources = sources,
            isSeries = item.type == ItemType.EPISODE
        )
    }

    /**
     * ★ فك صفحة play.php: القالبان معاً —
     *  (أ) iframe يحمل vid=جودة|رابط,جودة|رابط… (قياس m152:
     *      1080/720/480/360 MP4 مباشرة على r2.dev) — كل جودة سيرفر
     *      مستقل بتسميتها فيظهر «بمختلف الجودات» كما في الموقع
     *  (ب) ★ v63 — مضيف تضمين عام (قياس حي بعد لوغ بناء 62:
     *      mp4.okhd.site/embed-*.html): أول iframe خارجي غير إعلاني —
     *      صفحة XFileSharing بpacker يفكّها الموزّع الموحد (الروابط
     *      الناتجة على okprimeone تقبل مرجع صفحة okhd نفسها فقط)
     */
    internal fun parsePlaySources(html: String, pageUrl: String): List<VideoSource> {
        val out = LinkedHashMap<String, VideoSource>()
        // (أ) القالب القديم — روابط R2 المباشرة أولاً (أعلى جودة بلا وسيط)
        for (m in Regex(
            """<iframe[^>]*src=["']([^"']*vid=[^"']*)["']""",
            RegexOption.IGNORE_CASE
        ).findAll(html)) {
            // قيمة vid مرمّزة نسبة مئوية داخل عنوان iframe (%7C = | ، %2C = ,)
            val raw = m.groupValues[1]
            val vi = raw.indexOf("vid=", ignoreCase = true)
            if (vi < 0) continue
            val vidEncoded = raw.substring(vi + 4).substringBefore('&')
            val vid = pctDecode(vidEncoded)
            var pairAdded = false
            for (pair in vid.split(',')) {
                val p = pair.split('|', limit = 2)
                if (p.size != 2) continue
                var u = p[1].trim()
                if (!u.startsWith("http", ignoreCase = true)) continue
                if (u.startsWith("Https://")) u = "https://" + u.removePrefix("Https://")
                if (u.startsWith("HTTP://")) u = "http://" + u.removePrefix("HTTP://")
                if (out.containsKey(u)) continue
                pairAdded = true
                val q = p[0].trim()
                out[u] = VideoSource(
                    id = "$id:${out.size}",
                    label = if (q.isNotBlank()) "مباشر ${q}p" else "سيرفر ${out.size + 1}",
                    quality = if (q.isNotBlank()) "${q}p" else null,
                    url = u,
                    kind = EmbedResolver.kindOf(u),
                    note = pageUrl
                )
            }
            // (أ2) ★ v65 — قالب الرابط المفرد: vid=<url كامل> بلا أنبوب ولا
            //      فواصل (قياس حي 2026-11-01: 11/12 فيلماً و4/10 حلقات صارت
            //      هكذا — عامل Cloudflare Workers يلف رابط الوسائط:
            //      https://{hash}.alifalah91919.workers.dev/?url={مشفور: رابط
            //      MP4 على cdnz.quest}). مشغل الموقع نفسه يضعه في video.src
            //      مباشرة — والموزّع الموحد يعامل workers.dev وروابط
            //      الوسائط ذات الامتدادات كروابط مباشرة أصلاً (فرع 0 في
            //      resolve) فيُشغَّل كما هو بلا وسيط.
            if (!pairAdded && !vid.contains('|') && !vid.contains(',')) {
                var u = vid.trim()
                if (u.startsWith("http", ignoreCase = true)) {
                    if (u.startsWith("Https://")) u = "https://" + u.removePrefix("Https://")
                    if (u.startsWith("HTTP://")) u = "http://" + u.removePrefix("HTTP://")
                    if (!out.containsKey(u)) {
                        out[u] = VideoSource(
                            id = "$id:w${out.size}",
                            label = "مباشر · عرب فليكس",
                            quality = null,
                            url = u,
                            kind = EmbedResolver.kindOf(u),
                            note = pageUrl
                        )
                    }
                }
            }
        }
        // (ب) ★ v63 — مضيفو التضمين العامّون (okhd وأخواتها)
        if (out.size < 8) {
            val doc = Jsoup.parse(html, pageUrl)
            val dom = runCatching {
                java.net.URI(pageUrl).host?.lowercase()?.removePrefix("www.")
            }.getOrNull().orEmpty()
            for (frame in doc.select("iframe[src]")) {
                if (out.size >= 8) break
                val src = frame.attr("abs:src").trim().substringBefore("#")
                if (!src.startsWith("http")) continue
                val host = runCatching {
                    java.net.URI(src).host?.lowercase()
                }.getOrNull().orEmpty()
                if (host.isBlank() || host == dom || host.endsWith(".$dom")) continue
                if (src.contains("cloudflareinsights")) continue
                if (out.containsKey(src)) continue
                val hostName = host.removePrefix("www.").substringBefore('.')
                out[src] = VideoSource(
                    id = "$id:e${out.size}",
                    label = "سيرفر ${out.size + 1}" +
                        (if (hostName.isNotBlank()) " · $hostName" else ""),
                    quality = null,
                    url = src,
                    kind = EmbedResolver.kindOf(src),
                    note = pageUrl
                )
            }
        }
        return out.values.toList()
    }

    /** فك %XX فقط (بلا تحويل + لمسافة — روابط r2 قد تحمل + حرفياً) */
    private fun pctDecode(s: String): String {
        if (!s.contains('%')) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    sb.append(v.toChar())
                    i += 3
                    continue
                }
            }
            sb.append(s[i])
            i++
        }
        return sb.toString()
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي — روابط MP4 مباشرة (الموزّع يعرفها فتُشغل فوراً)
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
