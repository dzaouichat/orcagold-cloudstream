package com.orcagold.core.data.sites.animedar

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
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.diag.Diag
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

/**
 * ★★★ V1.0.25 — انمي دار Animedar — https://web.animedar.net حصراً
 *   (طلب المستخدم الحرفي: «ضف لي هذا المصدر https://web.animedar.net/
 *   ولا تخلط بينه وبين المواقع الاخرى ولا السيرفرات الاخرى») — تنفيذاً حرفياً:
 *
 *   · العاصمة https://web.animedar.net وحدها (قياس مباشر 2026-11-14:
 *     القوائم/الفلترة/البحث/صفحات الأنمي كلها 200 مباشرة بلا تحدي —
 *     ووردبريس بقالب themesia/animestream). animedar.net → 301 →
 *     web.animedar.net فالقاعدة على النطاق المُعطى بذاته.
 *   · السيرفرات معزولة عزلاً صارماً: تُبنى حصراً من كتلة المشغّل
 *     المخصّصة داخل صفحة الأنمي نفسها (#ServerList1 div.divv11 >
 *     li[data][class][quality-data]) — لا يُقبل رابط من أي موقع آخر
 *     ولا يُضاف سيرفر من عندنا.
 *
 * البنية (قياس حي 2026-11-14):
 *  - البطاقات:     article.bs > .bsx > a.tip[href=/anime-page/{slug}/]
 *    + img.ts-post-image + .bt .epx (الحالة: يعرض الأن/مكتمل/قادم)
 *  - القوائم:      /anime-page/?status=ongoing|completed&type=&order=update|popular
 *    والترقيم /anime-page/page/N/ (الفلترة لا تعبر الصفحات — تُستعمل
 *    لصف 1 فقط؛ الأقسام العامة تُرقّم كاملة)
 *  - الأقسام:      /genres/{g}/ بترقيم /page/N/ (قياس: action صفحة 2+)
 *  - البحث:        /?s={q} (قياس «naruto»: 3 نتائج)
 *  - صفحة الأنمي:   h1 + .infox (.spe الإحصاءات + .genxed التصنيفات) +
 *    .desc القصة + كتلة المشغّل المخصّصة:
 *      #tocDiv .quality_container (الكل/FHD/HD/SD)
 *      #Alpha1 > #PlayerBody12 > #ServerList1 > div.divv11 (كتلة لكل
 *        حلقة بالترتيب: li source/quality-data/data/class)
 *      #PlayerBody11 > #EpList1 > .CSB#IDSB{n} (أزرار «الحلقة {n}»
 *        بالترتيب نفسه — العدد قد يزيد عن الكتل: حلقات بلا سيرفرات)
 *  - السيرفر li:   class=yourupload/videa/mega/dailymotion/mp4upload/
 *    dood/ok/4shared/drive/uqload/fembed/vanfem/asnwish/mailru/highload/
 *    vidbam/vidshar/upvideo/vidfast/soraplay/vidhd/ninjastream/userload/
 *    sendvid/playtube/clipwatching/myviid/govid/segavid/samaup/streamhub/
 *    mixdrop/upstream/openload… — القوالب من jqu.js (فكّ التشويش):
 *    li[data] يُلحق بقالب المضيف (قياس yourupload: embed/{data} →
 *    vidcache mp4 مباشر 206).
 */
object AnimedarSite : SiteModule {

    override val id = "animedar"
    override val title = "54 · انمي دار"
    override val tagline = "انمي دار — أنمي مترجم بجودات متعددة"
    override val accentColor = 0xFFE53637L

    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("update", "أحدث التحديثات"),
        BrowseTab("ongoing", "يعرض الآن"),
        BrowseTab("popular", "الأكثر شعبية"),
        BrowseTab("action", "أكشن"),
        BrowseTab("adventure", "مغامرة"),
        BrowseTab("comedy", "كوميديا"),
        BrowseTab("drama", "دراما"),
        BrowseTab("fantasy", "خيال"),
        BrowseTab("romance", "رومانسي"),
        BrowseTab("shounen", "شونن")
    )

    /** ★ الأصل فقط — الرابط المعطى بذاته (animedar.net يوجّه إليه 301) */
    private const val BASE = "https://web.animedar.net"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)

    private fun base(): String {
        val d = rules.domain.trim().trimEnd('/')
        if (d.isBlank()) return BASE
        return if (d.startsWith("http")) d else "https://$d"
    }

    private fun home() = base() + "/"

    private const val MAX_SERVERS = 24
    private const val MAX_CARDS = 60

    /** مضيف الأصل فقط — أي نطاق آخر يُرفض صراحة (أمر المستخدم) */
    private fun isOurHost(url: String): Boolean = runCatching {
        val host = URI(url).host?.lowercase() ?: return@runCatching false
        host == "web.animedar.net" || host.endsWith(".animedar.net") ||
            host == "animedar.net" || host.endsWith(".animedar.net")
    }.getOrDefault(false)

    // ═══════════════════════════════════════════════════════════
    // قوالب سيرفرات كتلة المشغّل (من فكّ تشويش jqu.js — قياس)
    // ═══════════════════════════════════════════════════════════

    private val EMBED_TEMPLATES = mapOf(
        "yourupload" to "https://www.yourupload.com/embed/",
        "videa" to "https://videa.hu/player?v=",
        "mega" to "https://mega.nz/embed/",
        "dailymotion" to "https://www.dailymotion.com/embed/video/",
        "mp4upload" to "https://www.mp4upload.com/embed-",
        "dood" to "https://dood.so/e/",
        "doodstream" to "https://dood.so/e/",
        "ok" to "https://www.ok.ru/videoembed/",
        "4shared" to "https://www.4shared.com/web/embed/file/",
        "drive" to "https://drive.google.com/file/d/",
        "uqload" to "https://uqload.com/embed-",
        "fembed" to "https://www.fembed.com/v/",
        "vanfem" to "https://vanfem.com/v/",
        "asnwish" to "https://asnwish.com/e/",
        "mailru" to "https://my.mail.ru/video/embed/",
        "highload" to "https://highload.to/v/",
        "vidbam" to "https://vidbam.org/embed-",
        "vidshar" to "https://vidshar.org/embed-",
        "upvideo" to "https://upvideo.to/e/",
        "vidfast" to "https://vidfast.co/embed-",
        "soraplay" to "https://soraplay.xyz/embed/",
        "vidhd" to "https://vidhd.net/embed-",
        "ninjastream" to "https://ninjastream.to/watch/",
        "userload" to "https://userload.co/embed/",
        "sendvid" to "https://sendvid.com/embed/",
        "playtube" to "https://playtube.ws/embed-",
        "clipwatching" to "https://clipwatching.com/embed-",
        "myviid" to "https://myviid.net/embed-",
        "govid" to "https://govid.me/embed-",
        "segavid" to "https://segavid.com/embed-",
        "samaup" to "https://samaup.cc/embed-",
        "streamhub" to "https://streamhub.to/e/",
        "mixdrop" to "https://mixdrop.to/e/",
        "upstream" to "https://upstream.to/embed-",
        "openload" to "https://openload.co/embed/",
        "vidbem" to "https://vidbem.com/embed-",
        "vid4up" to "https://cdn2.vid4up.xyz/embedvideo/",
        "vedbom" to "https://vedbom.com/embed-",
        "yuistream" to "https://yuistream.xyz/v/",
        "watchsb" to "https://watchsb.com/e/",
        "holavid" to "https://holavid.com/embed-",
        "uptostream" to "https://uptostream.com/iframe/",
        "sblanh" to "https://sblanh.com/e/",
        "videaselect" to "https://vedshare.com/embed-",
        "vidyard" to "https://play.vidyard.com/",
        "streamhub2" to "https://streamhub.to/e/"
    )

    // ═══════════════════════════════════════════════════════════
    // الجلب — مباشر دائماً (لا تحدي كلاودفلير على أي مسار مقيس)
    // ═══════════════════════════════════════════════════════════

    private suspend fun fetchPage(url: String): String? = withContext(Dispatchers.IO) {
        val r = runCatching { Http.fetchWithRetry(url, home()) }.getOrNull()
        r?.takeIf { it.isOk && it.body.isNotBlank() && !Http.isChallenge(it.body) }?.body
    }

    // ═══════════════════════════════════════════════════════════
    // القوائم والبحث
    // ═══════════════════════════════════════════════════════════

    private val genreTabs = setOf(
        "action", "adventure", "comedy", "drama", "fantasy", "romance", "shounen"
    )

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page < 1) return@withContext emptyList()
            val b = base()
            val url = when {
                tabId in genreTabs ->
                    if (page > 1) "$b/genres/$tabId/page/$page/" else "$b/genres/$tabId/"
                tabId == "ongoing" && page == 1 ->
                    "$b/anime-page/?status=ongoing&type=&order=update"
                tabId == "popular" && page == 1 ->
                    "$b/anime-page/?status=&type=&order=popular"
                tabId == "update" || (tabId == "ongoing") || (tabId == "popular") ->
                    "$b/anime-page/page/$page/"
                else ->
                    if (page > 1) "$b/anime-page/page/$page/" else "$b/anime-page/"
            }
            val html = fetchPage(url) ?: return@withContext emptyList()
            val cards = parseCards(html, url).take(MAX_CARDS)
            Diag.i(Diag.Cat.PARSE, id,
                "صف «${tabLabel(tabId)}» ← ${cards.size} بطاقة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    private fun tabLabel(tabId: String) =
        browseTabs.firstOrNull { it.id == tabId }?.label ?: tabId

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val url = home() + "?s=" + URLEncoder.encode(q, "UTF-8")
            val html = fetchPage(url) ?: return@withContext emptyList()
            val cards = parseCards(html, url)
            Diag.i(Diag.Cat.PARSE, id, "بحث انمي دار «$q» ← ${cards.size} نتيجة",
                if (cards.isEmpty()) "الرابط: ${Http.short(url)}" else null)
            cards
        }

    /** بطاقات themesia: article.bs > .bsx > a.tip[href=/anime-page/…] */
    private fun parseCards(html: String, pageUrl: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashMap<String, CatalogItem>()

        fun posterOf(img: Element?): String? {
            img ?: return null
            return img.attr("abs:data-src").takeIf { it.startsWith("http") }
                ?: img.attr("abs:src").takeIf { it.startsWith("http") && !it.startsWith("data:") }
        }

        for (art in doc.select("article.bs")) {
            val a = art.selectFirst(".bsx a.tip[href]") ?: continue
            val href = a.attr("abs:href").substringBefore("#").trim()
            if (!href.startsWith("http") || !isOurHost(href)) continue
            if (!href.contains("/anime-page/")) continue
            if (out.containsKey(href)) continue
            val img = art.selectFirst(".bsx img")
            val title = a.attr("title").trim()
                .ifBlank { art.selectFirst("h2")?.text()?.trim().orEmpty() }
                .ifBlank { img?.attr("title")?.trim().orEmpty() }
            if (title.isBlank()) continue
            // الفيلم = typez movie أو epx مكتمل بلا حلقات — نعتمد مسار
            // الحالة فقط للنوع الظاهر: الكل مسلسلات أنمي أساساً؛ الأفلام
            // تظهر من typez «فيلم» إن وُجد
            val typez = art.selectFirst(".typez")?.text()?.trim().orEmpty()
            val type = if (typez.contains("فيلم") || typez.contains("Movie"))
                ItemType.MOVIE else ItemType.SERIES
            out[href] = CatalogItem(
                siteId = id,
                title = cleanTitle(title),
                url = href,
                posterUrl = posterOf(img),
                type = type
            )
        }
        return out.values.toList()
    }

    private fun cleanTitle(t: String): String = t
        .replace(Regex("""\s*[|–-]\s*(?:انمي دار|animedar|AnimeDar)[^|–-]*\s*$"""), "")
        .trim()

    // ═══════════════════════════════════════════════════════════
    // التفاصيل: صفحة الأنمي تحمل كتلة المشغّل المخصّصة كاملة
    // (أزرار الحلقات .CSB بالترتيب + كتلة سيرفرات لكل حلقة divv11
    // بالترتيب نفسه — القياس: 1201 زر مقابل 1198 كتلة: الزر الأخير
    // بلا كتلة = حلقة بلا سيرفرات بعد)
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            val pageUrl = item.url.substringBefore("#")
            val html = fetchPage(pageUrl)
                ?: return@withContext DetailInfo(
                    item = item, sourcesNote = FETCH_FAIL_NOTE)
            val doc = Jsoup.parse(html, pageUrl)

            val title = doc.selectFirst("h1.entry-title")?.text()?.trim()
                ?.takeIf { it.length > 1 }
                ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.length > 1 }
                ?: item.title
            val poster = doc.selectFirst(".bigcover img[src], .thumb img[src], meta[property=og:image]")
                ?.let {
                    when (it.tagName()) {
                        "meta" -> it.attr("content")
                        else -> it.attr("abs:src")
                    }
                }?.takeIf { it.startsWith("http") } ?: item.posterUrl
            val plot = doc.selectFirst(".desc")?.text()?.trim()
                ?.takeIf { it.length > 20 }
                ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()

            // ── أزرار الحلقات (بالترتيب) ──
            val epButtons = ArrayList<Pair<String, String>>() // (label, id
            for (div in doc.select("#EpList1 .CSB")) {
                val label = div.text().trim()
                if (label.isEmpty()) continue
                epButtons += label to div.attr("id")
            }

            // ── كتل السيرفرات (بترتيب الحلقات نفسه) ──
            val blocks = ArrayList<List<Element>>()
            for (dv in doc.select("#ServerList1 div.divv11")) {
                blocks += dv.select("li[source]").toList()
            }

            val isSeries = epButtons.isNotEmpty() && blocks.size > 1 ||
                doc.selectFirst(".spe")?.text()?.contains("مسلسل") == true

            if (epButtons.isEmpty() && blocks.isEmpty()) {
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title)),
                    plot = plot, posterUrl = poster,
                    sourcesNote = NO_SERVERS_NOTE)
            }

            if (epButtons.isEmpty() || blocks.size <= 1) {
                // فيلم أو حلقة وحيدة: السيرفرات من الكتلة الأولى مباشرة
                val servers = blocks.firstOrNull()?.let { buildServers(it, pageUrl) }
                    ?: emptyList()
                return@withContext DetailInfo(
                    item = item.copy(title = cleanTitle(title), type = ItemType.MOVIE),
                    plot = plot, posterUrl = poster,
                    sources = servers,
                    isSeries = false)
            }

            // مسلسل: كل زر حلقة → كتلته (بترتيب واحد)؛ الحلقات الزائدة
            // بلا كتلة تُسقط (بلا سيرفرات أصلاً) — القياس: 1201 زر/1198 كتلة
            val eps = ArrayList<EpisodeRef>()
            val perEp = ArrayList<List<VideoSource>>()
            for ((i, pair) in epButtons.withIndex()) {
                val label = pair.first
                val block = blocks.getOrNull(i) ?: continue
                val servers = buildServers(block, pageUrl)
                if (servers.isEmpty()) continue
                val num = epNumOf(label) ?: (i + 1)
                eps += EpisodeRef(
                    number = num,
                    label = label,
                    url = pageUrl + "#ep" + (i + 1)
                )
                perEp += servers
            }

            // التفاصيل تُرجع سيرفرات الحلقة الأولى افتراضياً؛ الواجهة
            // تستبدلها عند اختيار حلقة عبر serversByEpisode
            DetailInfo(
                item = item.copy(title = cleanTitle(title), type = ItemType.SERIES),
                plot = plot, posterUrl = poster,
                episodes = eps,
                sources = perEp.firstOrNull() ?: emptyList(),
                isSeries = true,
                sourcesNote = if (eps.isEmpty()) NO_SERVERS_NOTE else
                    "اختر حلقة لعرض سيرفراتها"
            )
        }

    /** رقم الحلقة من نص الزر: «الحلقة 12» أو «الحلقة الخاصة 1022.5» */
    private fun epNumOf(label: String): Int? {
        Regex("""(?:الحلقة|حلقه)[^\d]*([0-9٠-٩]+(?:\.[0-9]+)?)""").find(label)
            ?.groupValues?.get(1)?.let { raw ->
                val norm = raw.map { c ->
                    when (c) {
                        '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                        '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                        else -> c
                    }
                }.joinToString("")
                return norm.toFloatOrNull()?.let { if (it % 1f == 0f) it.toInt() else null }
            }
        return null
    }

    /**
     * بناء سيرفرات كتلة حلقة واحدة — حصراً من li[data] بالصفحة نفسها
     * (عزل صارم: قالب المضيف من jqu.js المفكوك + بيانات li فقط)
     */
    private fun buildServers(lis: List<Element>, pageUrl: String): List<VideoSource> {
        val out = ArrayList<VideoSource>()
        val seen = LinkedHashSet<String>()
        for (li in lis) {
            if (out.size >= MAX_SERVERS) break
            val cls = li.attr("class").trim().lowercase()
                .substringBefore(" ").substringBefore("https")
            val data = li.attr("data").trim()
            val quality = li.attr("quality-data").trim()
            if (data.isBlank()) continue
            val name = li.text().trim().ifBlank { cls }
            val tmpl = EMBED_TEMPLATES[cls]
            val embed = when {
                // ★ V1.0.26 صيانة: yourupload قياس سجل sh327yy — embed/{data}.html
                //   يرد 404؛ الصحيح embed/{data} مباشرة (قياس حي: 200 + mp4)
                cls == "yourupload" -> tmpl?.let { it + data }
                cls == "drive" -> tmpl?.let { it + data + "/preview" }
                // مضيفون بلاحقة .html (قياس jqu.js المفكوك)
                cls in setOf(
                    "videa", "mega", "dailymotion", "ok", "4shared", "fembed",
                    "vanfem", "mailru", "highload", "soraplay", "ninjastream",
                    "userload", "sendvid", "watchsb", "uptostream", "sblanh",
                    "vidyard", "streamhub", "mixdrop", "upstream", "openload",
                    "govid", "segavid", "vedbom", "yuistream", "holavid"
                ) -> tmpl?.let { it + data }
                // مضيفون بلاحقة .html
                tmpl != null -> tmpl + data + ".html"
                else -> null // مضيف مجهول القالب → يُتجاهل (عزل صارم)
            }
            if (embed == null || !seen.add(embed)) continue
            out += VideoSource(
                id = "$id:s${out.size}",
                label = label(name, quality),
                quality = quality.takeIf { it.isNotBlank() },
                url = embed,
                kind = kindOf(cls, embed),
                note = pageUrl
            )
        }
        return out
    }

    private fun label(name: String, quality: String): String {
        val q = quality.trim().removeSuffix("*")
        return if (q.isNotBlank()) "$name $q" else name
    }

    /** نوع الفاكّ: مضيفونا المعروفون + خريطة EmbedResolver العامة */
    private fun kindOf(cls: String, embed: String): SourceKind {
        // yourupload يكشف mp4 مباشر نصاً في صفحة embed (قياس vidcache 206)
        if (cls == "yourupload") return SourceKind.DIRECT
        return EmbedResolver.kindOf(embed)
    }

    private const val FETCH_FAIL_NOTE =
        "تعذر فتح هذا العمل في موقع الأصل — أعد المحاولة"
    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذا العمل في هذا المصدر حالياً — " +
            "جرّب مصدراً آخر من قائمة المصادر."

    // ═══════════════════════════════════════════════════════════
    // الحل — الموزّع الموحد
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink {
        // ★★★ V1.0.48 — سجل المستخدم snr1di5 2026-11-19: سيرفرات Mega
        //   (mega.nz/embed/{H}#{K}) كانت تُرسل لـEmbedResolver.resolvePacker
        //   (تصنيفها الافتراضي) فتحرق 30ث ثم «فشل فك حزمة المشغل» —
        //   بينما روابط Mega زوج (معرّف ملف + مفتاح تشفير) يُحل بواجهة
        //   MEGA العامة مباشرة (نفس مسار سبيس باور فان المُثبت) ويتشغّل
        //   عبر MegaCtrDataSource بمفتاح الرابط
        val url = source.url
        if (url.contains("mega.nz/")) return resolveMega(url)
        return EmbedResolver.resolve(source, source.note ?: home())
    }

    /** ★★★ V1.0.48 — حل ملف MEGA (مطابق مسار سبيس باور فان المُثبت):
     * زوج (handle#key) → واجهة g.api.mega.co.nz → رابط g مشفّر
     * AES-128-CTR يُفك جارياً في المشغّل بمفتاح الرابط نفسه */
    private fun resolveMega(embedUrl: String): ResolvedLink {
        val frag = embedUrl.substringAfter("mega.nz/").substringAfter("embed/", embedUrl)
        val handle = frag.substringBefore("#").trim()
        val key = frag.substringAfter("#", "").trim()
        if (handle.length !in 6..12 || key.length < 40)
            throw IllegalStateException("رابط Mega غير صالح — جرّب سيرفراً آخر")
        val r = Http.post(
            url = "https://g.api.mega.co.nz/cs?id=0&n=$handle",
            body = """[{"a":"g","p":"$handle","g":1,"ssl":1}]""",
            contentType = "text/plain;charset=UTF-8"
        )
        if (!r.isOk || r.body.isBlank())
            throw IllegalStateException("تعذر الوصول إلى سيرفر Mega — أعد المحاولة")
        val arr = runCatching { JSONArray(r.body) }.getOrNull()
            ?: throw IllegalStateException("استجابة MEGA غير مفهومة")
        if (arr.length() == 0)
            throw IllegalStateException("رابط Mega لم يعد متاحاً — جرّب سيرفراً آخر")
        val obj = arr.optJSONObject(0)
            ?: throw IllegalStateException("ملف Mega محذوف أو منتهي الصلاحية — جرّب سيرفراً آخر")
        val g = obj.optString("g").trim()
        if (g.isBlank())
            throw IllegalStateException("ملف Mega محذوف أو منتهي الصلاحية — جرّب سيرفراً آخر")
        return ResolvedLink(
            url = g,
            headers = mapOf("User-Agent" to Http.userAgent),
            mediaKind = MediaKind.MP4,
            megaKeyB64Url = key,
            // توكن g طويل العمر عملياً — نجدده كل 6 ساعات
            ttlSeconds = 6L * 3_600L,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }
}
