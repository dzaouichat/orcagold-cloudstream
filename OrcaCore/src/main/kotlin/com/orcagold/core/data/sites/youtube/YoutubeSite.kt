package com.orcagold.core.data.sites.youtube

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
import com.orcagold.core.data.SubtitleTrack
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ★★★ V1.0.120 — طلب المستخدم 2026-11-29: «ضف لي مصدر اليوتيوب
 *   الموجود في نفس المستودع السابق» (github.com/Abodabodd/re-3arabi
 *   — مجلد Youtube/YoutubeProvider).
 *
 * البنية منقولة من تنفيذ المستودع المرجعي حرفياً (مع تكييفها لواجهة
 * أوركا الموحدة):
 *  ① الرئيسية «الاتجاهات»: GET / (ytInitialData) — استخراج بطاقات
 *     videoRenderer/compactVideoRenderer/gridVideoRenderer عبر
 *     processRecursive (مثل المستودع): العنوان title، القناة
 *     ownerText/shortBylineText، المشاهدات viewCountText، والصورة
 *     thumbnails (آخرها الأعلى).
 *  ② البحث: GET /results?search_query={q} — نفس ytInitialData
 *     والاستخراج processRecursive نفسه.
 *  ③ التفاصيل: البطاقة تمرَّر كما هي (الفيلم = watch?v={id})، وحلقات
 *     «القناة» تُبنى من /@{handle}/videos (مثل load للمستودع —
 *     نفس videoRenderer).
 *  ④ الحل: الإرسال إلى الموزّع الموحد (EmbedResolver له مسار
 *     يوتيوب خاص مُقاس حياً بالمتصفح الخفي — resolveYouTubeEmbed)،
 *     مع جلب الترجمات من youtubei/v1/player captionTracks (نفس
 *     loadLinks للمستودع: &fmt=vtt) وتمريرها مع الرابط.
 *
 * عزلة صارمة: كل الروابط من youtube.com فقط (قاعدة أوركا).
 */
object YoutubeSite : SiteModule {

    override val id = "youtube"
    override val title = "يوتيوب"
    override val tagline = "YouTube — اتجاهات وبحث وقنوات وترجمات عربية"
    override val accentColor = 0xFFFF0033
    override val category = SiteCategory.GENERAL

    override val browseTabs = listOf(
        BrowseTab("home", "الاتجاهات"),
        BrowseTab("music", "موسيقى رائجة"),
        BrowseTab("gaming", "ألعاب"),
        BrowseTab("movies", "أفلام"),
    )

    private const val BASE = "https://www.youtube.com"

    /** هوية سطح مكتب — نفس هوية المستودع المرجعي */
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/116.0.0.0 Safari/537.36"

    /** كوكي زائر المستودع (يتيح نتائج الاتجاهات بلا تسجيل دخول) */
    private const val VISITOR = "VISITOR_INFO1_LIVE=_Mk3UVhY40g"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Cookie" to VISITOR
    )

    /**
     * ★★★ V1.0.130 — ترويسة سطح المكتب لصفحات القوائم والقنوات: قياس حي
     *   2026-12-01 (طلب المستخدم: «عند البحث يجلب البلايليستات ويضغطها
     *   فتُجلب الحلقات كاملة»): صفحة البحث تعمل برأس الجوال 200، لكن
     *   صفحة playlist برأس الجوال تُحوَّل 302 إلى m.youtube.com (قذيفة
     *   ناقصة) فتعود التفاصيل بلا حلقات — بنفس الطلب ورأس سطح المكتب
     *   ترد 200 كاملة بـ30 lockupViewModel بعناوينها (مسلسل الكواسر).
     */
    private fun desktopHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Cookie" to VISITOR
    )

    // ═══════════════════════════════════════════════════════════
    // استخراج ytInitialData — ماسح أقواز متوازن (v121)
    // ═══════════════════════════════════════════════════════════

    /**
     * ★★★ v121 — regex المستودع الجشع (\{.*\}) يلتقط ما بعد نهاية
     *   JSON الفعلية فيفشل تحليله (قياس الساندبوكس: بحث 2.9MB أعطى
     *   «Extra data» بعد المحرف 2,023,374). ماسح الأقواز المتوازن
     *   يحدد النهاية الصحيحة حرفياً بغضّ النظر عمّا بعدها.
     */
    private fun extractYtInitialData(html: String): JSONObject? {
        val m = Regex(
            """(?:var ytInitialData|window\["ytInitialData"\])\s*=\s*\{"""
        ).find(html) ?: return null
        val start = m.range.last // محرف { نفسه (آخر مطابقة الرمز)
        // ماسح متوازن واعٍ بالنصوص والشرطات المهرّبة
        var bal = 0
        var inStr = false
        var esc = false
        var end = -1
        for (i in start until html.length) {
            val c = html[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when {
                c == '"' -> inStr = true
                c == '{' -> bal++
                c == '}' -> {
                    bal--
                    if (bal == 0) {
                        end = i + 1
                        break
                    }
                }
            }
        }
        if (end < 0) return null
        return runCatching { JSONObject(html.substring(start, end)) }.getOrNull()
    }

    /** getText للمستودع — simpleText أو runs أو text */
    private fun getText(o: Any?): String? {
        val m = o as? JSONObject ?: return (o as? String)
        return m.optString("simpleText").takeIf { it.isNotBlank() }
            ?: runCatching {
                (m.optJSONArray("runs") ?: return@runCatching null)
                    .let { arr ->
                        (0 until arr.length()).mapNotNull { i ->
                            arr.optJSONObject(i)?.optString("text")
                        }.joinToString("")
                    }
            }.getOrNull()
            ?: m.optString("text").takeIf { it.isNotBlank() }
    }

    /** getBestThumbnail للمستودع — آخر المصغرات الأعلى دقة */
    private fun getBestThumbnail(thumbData: Any?): String? {
        val thumbs = when (thumbData) {
            is JSONObject -> thumbData.optJSONArray("thumbnails")
                ?: thumbData.optJSONArray("sources")
            is JSONArray -> thumbData
            else -> null
        } ?: return null
        val last = thumbs.optJSONObject(thumbs.length() - 1) ?: return null
        var url = last.optString("url")
        if (url.startsWith("//")) url = "https:$url"
        return url.takeIf { it.startsWith("http") }
    }

    private fun buildThumbnailFromId(videoId: String): String =
        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    // ═══════════════════════════════════════════════════════════
    // استخراج البطاقات — collectFromRenderer/processRecursive
    // للمستودع (videoRenderer + lockupViewModel + القنوات)
    // ═══════════════════════════════════════════════════════════

    private class CardCollector(val seenIds: MutableSet<String>) {
        val out = ArrayList<CatalogItem>()

        private fun addVideo(videoId: String, title: String, channel: String, views: String, poster: String?) {
            if (!seenIds.add(videoId)) return
            val note = listOfNotNull(
                channel.takeIf { it.isNotBlank() },
                views.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            out.add(
                CatalogItem(
                    siteId = "youtube",
                    title = title,
                    url = "$BASE/watch?v=$videoId",
                    posterUrl = poster ?: buildThumbnailFromId(videoId),
                    type = ItemType.MOVIE,
                    note = note.takeIf { it.isNotBlank() }
                )
            )
        }

        fun collect(renderer: JSONObject) {
            // ★ videoRenderer + compactVideoRenderer + gridVideoRenderer
            val videoData = renderer.optJSONObject("videoRenderer")
                ?: renderer.optJSONObject("compactVideoRenderer")
                ?: renderer.optJSONObject("gridVideoRenderer")
            if (videoData != null) {
                val videoId = videoData.optString("videoId")
                if (videoId.isNotBlank()) {
                    val title = getText(videoData.optJSONObject("title")) ?: "Video"
                    val viewText = getText(videoData.optJSONObject("viewCountText"))
                        ?: getText(videoData.optJSONObject("shortViewCountText")) ?: ""
                    val channel = getText(videoData.optJSONObject("ownerText"))
                        ?: getText(videoData.optJSONObject("shortBylineText")) ?: ""
                    addVideo(videoId, title, channel, viewText, getBestThumbnail(videoData.optJSONObject("thumbnail")))
                }
                return
            }
            // ★ lockupViewModel (قوائم التشغيل — قالب 2026 الجديد)
            val lockup = renderer.optJSONObject("lockupViewModel")
            if (lockup != null) {
                val vId = lockup.optString("contentId").takeIf { it.isNotBlank() }
                    ?: lockup.optJSONObject("content")?.optString("videoId")
                val lockupTitle = getText(
                    lockup.optJSONObject("metadata")
                        ?.optJSONObject("lockupMetadataViewModel")
                        ?.optJSONObject("title")
                )?.takeIf { it.isNotBlank() } ?: "YouTube Video"
                // ★★★ v122 — قياس حي 2026-11-29 (بحث «مسلسل الكواسر»):
                //   قوائم التشغيل الكاملة تظهر كlockupViewModel بcontentId
                //   يبدأ بـPL… («مسلسل الكواسر» PLLQwpniKaZ80 و«الكواسر»
                //   PLTEdkdp0FK8P0xObtuZv0ACsStKYuZv8K ظهرتا هكذا حرفياً) —
                //   كان الموجّه يفرغها كفيديو واحد. الآن: قائمة ببوستر
                //   واحد، detail يفتح حلقاتها كلها مرتبة. القوائم القديمة
                //   الكلاسيكية ( playlists) تصل playlistRenderer أيضاً.
                if (!vId.isNullOrBlank() && vId.startsWith("PL") && seenIds.add("PL:$vId")) {
                    val plThumb = getBestThumbnail(
                        lockup.optJSONObject("contentImage")
                            ?.optJSONObject("collectionThumbnailViewModel")
                            ?.optJSONObject("primaryThumbnail")
                            ?.optJSONObject("thumbnailViewModel")
                            ?.optJSONObject("image")
                            ?.optJSONArray("sources")
                    ) ?: getBestThumbnail(
                        lockup.optJSONObject("contentImage")
                            ?.optJSONObject("thumbnailViewModel")
                            ?.optJSONObject("image")
                            ?.optJSONArray("sources")
                    )
                    out.add(
                        CatalogItem(
                            siteId = "youtube",
                            title = lockupTitle,
                            url = "$BASE/playlist?list=$vId",
                            posterUrl = plThumb,
                            type = ItemType.SERIES,
                            note = "قائمة تشغيل — حلقات مرتبة"
                        )
                    )
                    return
                }
                if (!vId.isNullOrBlank()) {
                    addVideo(vId, lockupTitle, "", "",
                        getBestThumbnail(
                            lockup.optJSONObject("contentImage")
                                ?.optJSONObject("thumbnailViewModel")
                                ?.optJSONObject("image")
                                ?.optJSONArray("sources")
                        )
                    )
                }
                return
            }
            // ★ playlistVideoRenderer (قوائم التشغيل الكلاسيكية)
            renderer.optJSONObject("playlistVideoRenderer")?.let { pr ->
                val vId = pr.optString("videoId")
                if (vId.isNotBlank()) {
                    val title = getText(pr.optJSONObject("title")) ?: "Video"
                    addVideo(vId, title, "", "", getBestThumbnail(pr.optJSONObject("thumbnail")))
                }
                return
            }
            // ★★★ v122 — playlistRenderer: قوائم التشغيل نفسها في نتائج
            //   البحث (طلب المستخدم: البحث عن عمل يجلب بلايليست ببوستر
            //   واحد يجمع حلقاته كلها مرتبة). سلسلة قائمة واضحة، معيار
            //   SERIES — detail() على الرابط يفتح حلقاتها مرتبة.
            renderer.optJSONObject("playlistRenderer")?.let { pl ->
                val plId = pl.optString("playlistId")
                if (plId.isNotBlank() && seenIds.add("PL:$plId")) {
                    val plTitle = getText(pl.optJSONObject("title")) ?: "قائمة تشغيل"
                    val count = getText(pl.optJSONObject("videoCountText"))
                        ?: pl.optJSONObject("videoCount")?.toString() ?: ""
                    val thumb = getBestThumbnail(pl.optJSONObject("thumbnails"))
                        // قوالب 2026: البوستر أحياناً في thumbnail.thumbnails
                        ?: getBestThumbnail(pl.optJSONObject("thumbnail"))
                    out.add(
                        CatalogItem(
                            siteId = "youtube",
                            title = "$plTitle${if (count.isNotBlank()) " ($count)" else ""}",
                            url = "$BASE/playlist?list=$plId",
                            posterUrl = thumb,
                            type = ItemType.SERIES,
                            note = "قائمة تشغيل — ${count.ifBlank { "حلقات مرتبة" }}"
                        )
                    )
                }
                return
            }
            // ★ القنوات — channelRenderer (تُعرض كعناصر قابلة للفتح)
            renderer.optJSONObject("channelRenderer")?.let { ch ->
                val chId = ch.optString("channelId")
                if (chId.isNotBlank() && seenIds.add(chId)) {
                    val title = getText(ch.optJSONObject("title")) ?: "Channel"
                    val stats = getText(ch.optJSONObject("videoCountText"))
                        ?: getText(ch.optJSONObject("subscriberCountText")) ?: ""
                    out.add(
                        CatalogItem(
                            siteId = "youtube",
                            title = title + (stats.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""),
                            url = "$BASE/channel/$chId",
                            posterUrl = getBestThumbnail(ch.optJSONObject("thumbnail")),
                            type = ItemType.SERIES,
                            note = "قناة"
                        )
                    )
                }
                return
            }
        }

        /** processRecursive للمستودع حرفياً (بحاويات yt المعروفة) */
        fun processRecursive(data: Any?) {
            when (data) {
                is JSONObject -> {
                    collect(data)
                    val keysToCheck = listOf(
                        "contents", "items", "gridShelfViewModel",
                        "verticalListRenderer", "horizontalListRenderer",
                        "shelfRenderer", "itemSectionRenderer", "richShelfRenderer",
                        "reelShelfRenderer", "appendContinuationItemsAction",
                        "onResponseReceivedCommands", "richGridRenderer",
                        "twoColumnBrowseResultsRenderer", "tabs", "content"
                    )
                    var found = false
                    for (key in keysToCheck) {
                        if (data.has(key)) {
                            processRecursive(data.opt(key)); found = true
                        }
                    }
                    if (!found) {
                        for (k in data.keys().asSequence().take(200)) {
                            val v = data.opt(k) ?: continue
                            if (v is JSONObject || v is JSONArray) processRecursive(v)
                        }
                    }
                }

                is JSONArray -> {
                    for (i in 0 until data.length()) processRecursive(data.opt(i))
                }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم — الاتجاهات + الأقسام (تصفح التبويبات)
    // ═══════════════════════════════════════════════════════════

    /**
     * ★★★ v121 — سجل الجهاز s1rbvid: صفحات الاتجاهات/الرئيسية تُجلب
     *   200 (829-912KB) لكن «0 عنصر» — القياس الحي هنا (الساندبوكس):
     *   يوتيوب يرد للزوار بجلسة نظيفة بقائمة فارغة («ابدأ بمشاهدة
     *   الفيديوهات…» — feedNudge بلا بيانات) لأن trending الجديد
     *   يتطلب سجل مشاهدة/جلسة مسجلة. البحث (results) يعمل مضموناً
     *   (سجل الجهاز: 18 عنصراً) — فالقوائم تُبنى من البحث الداخلي
     *   بكلمات رائجة حسب القسم، ويبقى trending كمحاولة أولى فورية
     *   (لو أتانا يوماً ببيانات) قبل الرجوع للبحث.
     */
    private val sectionQueries = mapOf(
        "home" to listOf("ترند", "أخبار اليوم", "أفضل الأفلام"),
        "music" to listOf("أغاني 2026", "موسيقى رائجة", "أغاني عربية"),
        "gaming" to listOf("ألعاب 2026", "جيمنج عربي", "قيمز"),
        "movies" to listOf("أفلام كاملة", "فيلم مترجم", "أفلام 2026")
    )

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val tabQueries = sectionQueries[tabId] ?: sectionQueries["home"]!!
            // ① محاولة trending الحية أولاً (قد تعمل بجلسات محظوظة)
            val trendUrl = when (tabId) {
                "home" -> home()
                "music" -> home() + "feed/trending?bp=kg0Chg0KAggB"
                "gaming" -> home() + "feed/trending?bp=kg0KAhgB"
                "movies" -> home() + "feed/trending?bp=kg0KAhgC"
                else -> home()
            }
            runCatching {
                val tr = Http.fetch(trendUrl, extraHeaders = headers())
                if (tr.isOk) {
                    extractYtInitialData(tr.body)?.let { initial ->
                        val collector = CardCollector(HashSet())
                        collector.processRecursive(initial)
                        if (collector.out.isNotEmpty()) {
                            Diag.i(Diag.Cat.PARSE, id,
                                "صف «$tabId» ← ${collector.out.size} عنصراً (اتجاهات حية)",
                                "ytInitialData — مثل المستودع المرجعي")
                            return@withContext collector.out
                        }
                    }
                }
            }
            // ② البحث الدخلي البديل — مضمون للزوار (قياس s1rbvid)
            val out = LinkedHashMap<String, CatalogItem>()
            for (q in tabQueries) {
                val encoded = URLEncoder.encode(q, "UTF-8")
                val r = runCatching {
                    Http.fetch(home() + "results?search_query=$encoded", extraHeaders = headers())
                }.getOrNull() ?: continue
                if (!r.isOk) continue
                val initial = extractYtInitialData(r.body) ?: continue
                val collector = CardCollector(HashSet())
                collector.processRecursive(initial)
                for (item in collector.out) out.putIfAbsent(item.url, item)
            }
            Diag.i(Diag.Cat.PARSE, id,
                "صف «$tabId» ← ${out.size} عنصراً (بحث داخلي — v121)",
                "الاستعلامات: ${tabQueries.joinToString(" · ")}")
            out.values.toList()
        }

    // ═══════════════════════════════════════════════════════════
    // البحث — /results?search_query (نفس المستودع)
    // ═══════════════════════════════════════════════════════════

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || page > 1) return@withContext emptyList()
            val encoded = URLEncoder.encode(q, "UTF-8")
            val url = home() + "results?search_query=$encoded"
            val r = Http.fetch(url, extraHeaders = headers())
            if (!r.isOk) return@withContext emptyList()
            val initial = extractYtInitialData(r.body) ?: return@withContext emptyList()
            val collector = CardCollector(HashSet())
            collector.processRecursive(initial)
            // ★★★ V1.0.130 — قوائم التشغيل أولاً (طلب المستخدم: «عند
            //   البحث يتم جلب البلايليستات والمشاهد يختار منها»): قياس
            //   بحث «مسلسل الكواسر» يعيد 3 قوائم PL بين ~18 فيديو — تُرفع
            //   القوائم إلى الصدارة فيراها المشاهد أولاً ويضغطها فتفتح
            //   حلقاتها كاملة مرتبة (مسار detail)
            collector.out.sortedByDescending { it.url.contains("list=") }
        }

    // ═══════════════════════════════════════════════════════════
    // التفاصيل — فيديو واحد أو قناة (حلقاتها من /videos)
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            // ★★★ v122 — قائمة تشغيل → حلقاتها كلها مرتبة (طلب
            //   المستخدم: بوستر واحد للعمل يجمع حلقاته). playlistRenderer
            //   في نتائج البحث يفتح هذا المسار، ورابط playlist يدخل
            //   هنا مباشرة أيضاً. ytInitialData لصفحة playlist يحمل
            //   playlistVideoRenderer لكل حلقة بترتيب السلسلة نفسه —
            //   عدد الحلقات من playlistVideoListRenderer (stats)
            if (item.url.contains("list=")) {
                val plId = item.url.substringAfter("list=").substringBefore('&')
                // ★★★ V1.0.130 — رأس سطح المكتب (قياس: رأس الجوال = 302
                //   إلى m.youtube.com القذيفة — انظر desktopHeaders)
                val r = Http.fetch("$BASE/playlist?list=$plId", extraHeaders = desktopHeaders())
                if (r.isOk) {
                    val initial = extractYtInitialData(r.body)
                    if (initial != null) {
                        val collector = CardCollector(HashSet())
                        collector.processRecursive(initial)
                        if (collector.out.isNotEmpty()) {
                            // عدد الحلقات الإجمالي من العنوان الجانبي إن وُجد
                            val total = Regex("""(\d+)\s*فيديو|\bv[ei]deos?\b.*?(\d+)|(\d+)\s*فيديوهات""")
                                .find(initial.toString())?.value?.filter { it.isDigit() }
                                ?: collector.out.size.toString()
                            Diag.i(Diag.Cat.PARSE, id,
                                "قائمة تشغيل «${item.title.take(40)}» ← ${collector.out.size} حلقة (v122)",
                                "playlistVideoRenderer بترتيب السلسلة · المُعلن: $total")
                            return@withContext DetailInfo(
                                item = item,
                                plot = item.note ?: "قائمة تشغيل — حلقات مرتبة",
                                posterUrl = item.posterUrl,
                                episodes = collector.out.mapIndexed { i, v ->
                                    EpisodeRef(
                                        number = i + 1,
                                        label = v.title,
                                        url = v.url,
                                        season = 1
                                    )
                                },
                                sources = emptyList(),
                                isSeries = true
                            )
                        }
                    }
                }
                return@withContext DetailInfo(item = item, isSeries = true)
            }
            // قناة → حلقات من /videos (load للمستودع)
            if (item.url.contains("/channel/") || item.url.contains("/@") ||
                item.url.contains("/user/") || item.url.contains("/c/")
            ) {
                val channelUrl = if (item.url.endsWith("/videos")) item.url else item.url.trimEnd('/') + "/videos"
                // ★★★ V1.0.130 — رأس سطح المكتب هنا أيضاً (نفس قياس
                //   صفحة playlist: صفحات القنوات تتحوّل برأس الجوال)
                val r = Http.fetch(channelUrl, extraHeaders = desktopHeaders())
                if (r.isOk) {
                    val initial = extractYtInitialData(r.body)
                    if (initial != null) {
                        val collector = CardCollector(HashSet())
                        collector.processRecursive(initial)
                        if (collector.out.isNotEmpty()) {
                            return@withContext DetailInfo(
                                item = item,
                                plot = "قناة يوتيوب — ${collector.out.size} فيديو",
                                posterUrl = item.posterUrl,
                                episodes = collector.out.mapIndexed { i, v ->
                                    EpisodeRef(
                                        number = i + 1,
                                        label = v.title,
                                        url = v.url,
                                        season = 1
                                    )
                                },
                                sources = emptyList(),
                                isSeries = true
                            )
                        }
                    }
                }
                return@withContext DetailInfo(item = item, isSeries = true)
            }

            // فيديو واحد — مصدر واحد يُحل بالموزّع الموحد
            val sources = listOf(
                VideoSource(
                    id = "yt-main",
                    label = "YouTube",
                    url = item.url,
                    kind = SourceKind.WEBVIEW,
                    note = BASE + "/"
                )
            )
            DetailInfo(
                item = item,
                plot = item.note,
                posterUrl = item.posterUrl,
                sources = sources,
                isSeries = false
            )
        }

    // ═══════════════════════════════════════════════════════════
    // الحل — الموزّع الموحد (مسار يوتيوب الخاص) + الترجمات
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val link = com.orcagold.core.data.sites.EmbedResolver.resolve(source, BASE + "/")
            // ★ الترجمات — loadLinks للمستودع حرفياً: youtubei/v1/player
            //   captionTracks → مسارات &fmt=vtt (العربية أولاً)
            val subs = fetchSubtitleTracks(source.url)
            if (subs.isEmpty()) link else link.copy(subtitles = subs)
        }

    /** ★ الترجمات: captionTracks من youtubei/v1/player (المستودع حرفياً) */
    private fun fetchSubtitleTracks(watchUrl: String): List<SubtitleTrack> =
        runCatching {
            val videoId = Regex("""(?:v=|youtu\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})""")
                .find(watchUrl)?.groupValues?.getOrNull(1) ?: return@runCatching emptyList()
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20240725.01.00")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
                put("videoId", videoId)
            }.toString()
            val r = Http.post(
                "$BASE/youtubei/v1/player", payload,
                referer = home(),
                origin = base(),
                extraHeaders = mapOf(
                    "User-Agent" to UA,
                    "Accept" to "application/json",
                    "Content-Type" to "application/json"
                )
            )
            if (!r.isOk) return@runCatching emptyList()
            val captionTracks = JSONObject(r.body)
                .optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks") ?: return@runCatching emptyList()
            val out = ArrayList<SubtitleTrack>()
            val seen = HashSet<String>()
            for (i in 0 until captionTracks.length()) {
                val t = captionTracks.optJSONObject(i) ?: continue
                val name = t.optJSONObject("name")?.optString("simpleText") ?: ""
                val lang = t.optString("languageCode")
                val url = t.optString("baseUrl") + "&fmt=vtt"
                if (seen.add(url)) {
                    out.add(
                        SubtitleTrack(
                            url = url,
                            label = "$name ($lang)",
                            language = lang
                        )
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
}
