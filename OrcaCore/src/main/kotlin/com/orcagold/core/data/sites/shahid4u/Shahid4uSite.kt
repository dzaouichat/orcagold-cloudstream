package com.orcagold.core.data.sites.shahid4u
import com.orcagold.core.shim.Base64Shim

import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.almstba.MelodyConfig
import com.orcagold.core.data.sites.almstba.MelodyTemplateSite
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI

/**
 * ★★ v42 — المصدر 19 (بعد إعادة ترقيم v44): شاهد فور يو — إعادة بناء كاملة بعد قياس حي
 * شامل (2026-10-22 — curl مباشر بلا أي حجب على المرايا الجديدة):
 *
 * القصة الكاملة: v41 أعادت بناء المصدر على قالب CimaClub بقياس
 * أرشيف جوجل — وبناء 41 على الجهاز الحقيقي جاء صفر بطاقات في كل
 * الأقسام والبحث مع أن الدومين shahid4u.mobile يرد 200/180KB
 * بلا تحدٍّ. القياس الحي الجديد حسم السبب: قالب shahid4u.mobile
 * واجهة JS حديثة تُبنى بعد التحميل — البطاقات ليست في HTML الخام
 * إطلاقاً (مراسيها غائبة عن الجلب المباشر، وتُرسم في المتصفح فقط)،
 * والقوائم/الفئات فيها بمسارات /films/foreign و/series/foreign
 * (قياس العرض المُصيَّر) لا يمكن تحليلها بلا DOM مُصيَّر.
 *
 * الحل الجذري المقيس: شبكة «شاهد فور يو» نفسها (الحساب الرسمي
 * @Shahid4Utv على X ينشر روابطها للمستخدمين مباشرة) تدير مرايا
 * على محرك PHP Melody — نفس محرك المصطبة/كيو فيلم المُثبت في
 * التطبيق (قالب 3arbserv) — والدومين الرسمي المُعلن للزوار sh4u.buzz
 * (ومرآته sh4u.news بنفس البنية حرفياً — ومثلها shahhiiid4u.online):
 *
 *  - البطاقات: ul#pm-grid > li > div.thumbnail > div.pm-video-thumb >
 *    a[href][title] + img[data-echo] — مطابقة حرفية لمحرك القالب
 *    الموجود (قياس مباشر: بطاقة كاملة مقتبسة نصاً من صفحة الفئة)
 *  - الفئات: /category.php?cat={slug} + &page=N (قياس: افلام
 *    أجنبية 64 بطاقة، ترقيم صفحة 2 بمحتوى مختلف — يعمل)
 *  - الرئيسية: /newvideos.php — أحدث الإضافات (100 بطاقة مقيسة)
 *    + ترقيم ?page=N (دعم المسارات المطلقة أُضيف للقالب في v42)
 *  - البحث: /search.php?keywords={q} — يعيد نتائج حية (قياس
 *    «محمد الفاتح» و«حبك نار»: 64 بطاقة لكل منهما)
 *  - سلاجات الفئات المقيسة: foreign-films / arabic-films /
 *    anime-movies / subtitled-foreign-series / arabic-series /
 *    anime / turkish-series — كلها أُكّدت بمحتواها الصحيح
 *  - صفحة العمل: /watch.php?vid={hex9} — بلا play.php (404 مقيساً)
 *    وفيها زر المشاهدة: وصلة بوابة //3sktvtr.com/watch/?rand&hash=
 *    {BASE64} — فك الشيفرة (قياس نصي): «سيرفرات المشاهدة =>
 *    https://w.froozla.pro/albaplayer/{slug}» (وw.aflamy.pro للأفلام)
 *  - صفحة المشغل: إضافة AlbaPlayer نفسها المُثبتة في التطبيق
 *    (شوف لايف/قرمزي يعملان بها على أجهزة المستخدمين): قائمة
 *    a.aplr-link?serv=N بأسماء MP4Plus · AnaFast · Vidoba ·
 *    VidSpeed · OK، وكل سيرفر iframe المضيف (قياس: mp4plus.space/
 *    embed-*.html) — كلها عائلات يفكها الموزّع الموحد أصلاً
 *  - محتوى طازج (قياس 2026-10-22): حبك نار ج9، تحت الارض ج19،
 *    قسمة و نصيب ج30 (21-10 مساءً)، One Piece ج1123 — نفس مكتبة
 *    شاهد فور يو الأصلية بأحدث حلقاتها
 *
 * دفاع الدومين المزدوج: قواعد v17 البعيدة تحمل «shahid4u.mobile»
 * (قالب JS غير قابل للتحليل) — (أ) rules.json المحزّمة v18 تتفوق
 * تلقائياً على المخزّنة v17 (آلية المستودع نفسها)، و(ب) base()
 * هنا تتجاهل القيمة المتقادمة تلك حرفياً ولو ساقتها قواعد بعيدة
 * أحدث — أي دومين آخر (مرآة جديدة من الشبكة) يُعتمد كما هو.
 */

object Shahid4uSite : MelodyTemplateSite(
    MelodyConfig(
        id = "shahid4u",
        // ★ v54 — 18 بعد حذف سيما ناو بطلب المستخدم وإعادة الترقيم
        title = "25 · شاهد فور يو",
        // ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم
        tagline = "أفلام ومسلسلات وأنمي",
        accentColor = 0xFF7B1FA2,
        domain = "sh4u.buzz",
        tabs = listOf(
            Triple("home", "الرئيسية", "/newvideos.php"),
            Triple("movies-foreign", "أفلام أجنبية", "foreign-films"),
            Triple("movies-arabic", "أفلام عربية", "arabic-films"),
            Triple("movies-anime", "أفلام أنمي", "anime-movies"),
            Triple("series-foreign", "مسلسلات أجنبية", "subtitled-foreign-series"),
            Triple("series-arabic", "مسلسلات عربية", "arabic-series"),
            Triple("series-anime", "مسلسلات أنمي", "anime"),
            Triple("series-turkish", "مسلسلات تركية", "turkish-series")
        )
    )
) {

    /** الدومين القديم القالب-JS غير القابل للتحليل — لا يُعتمد من القواعد */
    private const val STALE_DOMAIN = "shahid4u.mobile"

    /** أقصى عدد مضيفي تضمين نفكهم لكل عمل (سياسة شوف لايف/قرمزي) */
    private const val MAX_SERVERS = 8

    /** أقصى عدد مراسي بوابة hash نفك شيفرتها لكل صفحة عمل */
    private const val MAX_PLAYERS = 3

    /** ★ v42 — تجاوز الدومين المتقادم إن ساقته قواعد بعيدة قديمة */
    override fun base() = "https://" + (
        rules.domain.takeUnless { it.isBlank() || it == STALE_DOMAIN }
            ?: cfg.domain
        )

    // ═══════════════════════════════════════════════════════════
    // التفاصيل والسيرفرات (نمط Melody للبطاقات + AlbaPlayer للمشغل)
    // ═══════════════════════════════════════════════════════════

    override suspend fun detail(item: CatalogItem): DetailInfo {
        val vid = Regex("[?&]vid=([a-zA-Z0-9]+)").find(item.url)
            ?.groupValues?.get(1)
            ?: throw IllegalStateException("رابط ${cfg.title} بلا معرف عمل")
        val watchUrl = base() + "/watch.php?vid=$vid"
        val r = Http.fetchWithRetry(watchUrl, home())
        val doc = Jsoup.parse(r.body, watchUrl)

        // العنوان والقصة من وصف OpenGraph (قياس: وصف كامل بطولة العمل)
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?.trim()?.takeIf { it.length > 1 } ?: item.title
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.trim()?.takeIf { it.length > 10 }
        // البوستر: نمط uploads/thumbs/{vid}-1.jpg مؤكد قياساً (خلفية
        // حامل المشغل في صفحة العمل) — og:image هنا رقعة اجتماعية
        val poster = item.posterUrl?.takeIf { it.startsWith("http") }
            ?: (base() + "/uploads/thumbs/$vid-1.jpg")
                .takeIf { r.body.contains("/uploads/thumbs/$vid-1") }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.startsWith("http") }

        // ★ v52 — المسار الجديد أولاً: خريطة السيرفرات المباشرة من هاش
        //   البوابة (سيرفر 1 => anafast.online/embed-… إلخ) — مضيفون
        //   حقيقيون بلا وسطاء، يُغنون عن مشغلات albaplayer كلياً.
        //   لا تحتاجه إلا صفحات الأعمال الحديثة؛ القديمة (والبعض من
        //   الأفلام) ما زالت بالصيغة القديمة → تجمع من playerLinks.
        val directServers = LinkedHashMap<String, VideoSource>()
        for (a in doc.select("a[href*=\"hash=\"]").take(MAX_PLAYERS * 2)) {
            val b64 = a.attr("href").substringAfter("hash=").substringBefore("&")
            for ((name, embed) in hashServerMap(b64)) {
                // ★ v73 — vk.com صار قابلاً للفك (WEBVIEW في الموزّع الموحد)
                if (directServers.containsKey(embed)) continue
                directServers[embed] = VideoSource(
                    id = "$id:d${directServers.size}",
                    label = "سيرفر ${directServers.size + 1}",
                    quality = name.take(14).ifBlank { null },
                    url = embed,
                    kind = EmbedResolver.kindOf(embed),
                    note = watchUrl
                )
            }
        }

        // مراسي صفحات المشغل: بوابة hash المشفرة + احتياط albaplayer مباشر
        val players = playerLinks(doc)
        val sources = if (directServers.isNotEmpty()) {
            directServers.values.toList().sortedBy { embedRank(it.url) }
        } else {
            collectServers(players, watchUrl)
        }
        if (sources.isEmpty()) {
            throw IllegalStateException("لا سيرفرات مشاهدة لهذا العمل حالياً — جرّب عملاً آخر")
        }
        return DetailInfo(
            item = item.copy(title = title),
            plot = plot,
            posterUrl = poster,
            sources = sources,
            isSeries = title.contains("مسلسل") || title.contains("برنامج")
        )
    }

    /**
     * مراسي صفحات المشغل من صفحة العمل:
     *  1) ★ v52 — وصلات البوابة //3sktvtr.com/watch/?rand&hash={BASE64} —
     *     الصيغة الجديدة (قياس حي 2026-10-28 على «One Piece الحلقة 1116»)
     *     صارت خريطة سيرفرات كاملة مشفرة داخل الهاش:
     *       {b64("سيرفر 1 =>")}__{b64(" https://anafast.online/embed-xxx.html\nسيرفر 2 =")}__{b64(" https://vidoba.cc/…")}
     *     مقاطع base64 متناوبة يفصلها «__» — فك كل مقطع على حدة ثم
     *     دمجها يعطي النص الكامل:
     *       «سيرفر 1 => https://anafast.online/embed-xxx.html
     *        سيرفر 2 => https://vidoba.cc/embed-xxx.html …»
     *     والروابط مضيفو تضمين مباشرون (لا صفحات albaplayer بعد اليوم).
     *     الفاك القديم كان يفك الهاش ككامل واحد فتكسره محارف «_» غير
     *     الصالحة في أبجدية Base64 القياسية → صفر سيرفرات كلياً
     *  2) الصيغة القديمة: هاش نظيف واحد يفك إلى رابط albaplayer واحد
     *  3) احتياط: أي إطار/وصلة albaplayer مباشرة إن ظهرت بلا بوابة
     */
    private fun playerLinks(doc: Document): List<String> {
        val out = LinkedHashSet<String>()
        for (a in doc.select("a[href*=\"hash=\"]").take(MAX_PLAYERS * 2)) {
            val raw = a.attr("href")
            val b64 = raw.substringAfter("hash=").substringBefore("&")
            val decoded = decodeHashSegments(b64) ?: decodeB64(b64) ?: continue
            Regex("""https?://\S+""").find(decoded)?.value
                ?.takeIf { it.startsWith("http") }?.let { out.add(it) }
        }
        for (a in doc.select("a[href*=\"albaplayer/\"]")) {
            val href = a.absUrl("href").substringBefore("#")
            if (href.startsWith("http")) out.add(href)
        }
        for (f in doc.select("iframe[src*=\"albaplayer/\"]")) {
            val src = f.attr("abs:src").substringBefore("#")
            if (src.startsWith("http")) out.add(src)
        }
        return out.toList().take(MAX_PLAYERS)
    }

    /**
     * ★ v52 — خريطة السيرفرات المباشرة من هاش البوابة بالصيغة الجديدة:
     * يفك كل مقطع بين فواصل «__» على حدة (كل مقطع base64 سليم
     * بمحاذاته الخاصة) ويدمج النواتج — ثم يستخرج أزواج
     * (اسم السيرفر، رابط المضيف) من النص الكامل.
     * يعيد null إن لم تُنتج الصيغة أي روابط (صيغة قديمة → المتصل يجرب فاكّ النص الواحد).
     */
    internal fun hashServerMap(hash: String): List<Pair<String, String>> {
        val text = decodeHashSegments(hash) ?: return emptyList()
        val out = LinkedHashMap<String, String>()
        // «سيرفر 1 => https://…» أو «سيرفر 1 = https://…» (المقاطع الأولى تقسم قبل «=>»)
        for (m in Regex("""(سيرفر\s*\d+|[A-Za-z][A-Za-z0-9 .#-]{1,24})\s*=+>?\s*(https?://[^\s"'<>]+)""")
            .findAll(text)
        ) {
            val name = m.groupValues[1].trim()
            val url = m.groupValues[2].trim()
            if (url.startsWith("http") && !out.containsKey(url)) out[url] = name
        }
        return out.entries.map { it.value to it.key }
    }

    /** فك مقاطع «__» المتناوبة ودمج نصوصها (كل مقطع يفك باستقلال مع ترميم الحشو) */
    private fun decodeHashSegments(hash: String): String? {
        if (!hash.contains("__")) return null
        val sb = StringBuilder()
        for (part in hash.split("__")) {
            val cleaned = part.trim()
            if (cleaned.isEmpty()) continue
            decodeB64(cleaned)?.let { sb.append(it) }
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }

    /** فك Base64 (نمط لودي نت/وي سيما المعتمد في المشروع — نفس
     *  android.util.Base64 لأن java.util.Base64 يتطلب API 26 وminSdk هنا 24)
     *  مع ترميم الحشو إلى مضاعف 4 قبل الفك */
    private fun decodeB64(s: String): String? {
        val cleaned = s.trim()
            .replace("%3D", "=").replace("%2F", "/").replace("%2B", "+")
            .filterNot { it.isWhitespace() }
        val padded = when (cleaned.length % 4) {
            2 -> cleaned + "=="
            3 -> cleaned + "="
            else -> cleaned
        }
        return runCatching {
            String(Base64Shim.decode(padded), Charsets.UTF_8)
        }.getOrNull()
    }

    /**
     * ★★ v43 — سيرفرات صفحة AlbaPlayer بقالبها الجديد (قياس حي
     * 2026-10-22 بعد فشل بناء 42 على الجهاز):
     *  - قالب الأفلام w.aflamy.pro: أبقى قائمة الخدمات
     *    a.aplr-link?serv=N (AflaMP4 · anamov · vidoba) وكل صفحة
     *    خدمة تحمل إطار مضيفها مباشرة (mp4plus.cyou/embed-*.html)
     *  - قالب المسلسلات w.anaplayer.online: لا قائمة أصلاً — سُلّم
     *    إطارات: صفحة الحلقة تحيل بإطارها إلى صفحة albaplayer
     *    أخرى (غالباً الحلقة السابقة: e22 → e21) التي تحمل بدورها
     *    إطار المضيف الحقيقي (cdnplus.sbs/embed-*.html → HLS حي
     *    على brqz.online بعد فك packer — قياس كامل بالسلاسل)
     *  الحل الموحّد: ladderEmbed يمشي السُلّم (عمق ≤3 وبلا تكرار)
     *  من أي صفحة albaplayer ويلتقط أول مضيف خارجي حقيقي؛ يعمل
     *  للقالبين معاً وأي دومين دوّار قادم (توقيع /albaplayer/ بالمسار)
     */
    private suspend fun collectServers(
        playerUrls: List<String>,
        watchUrl: String
    ): List<VideoSource> = coroutineScope {
        val out = LinkedHashMap<String, VideoSource>()
        var parkedPages = 0
        for (player in playerUrls) {
            val r = runCatching { Http.fetchWithRetry(player, watchUrl) }.getOrNull()
                ?: continue
            if (!r.isOk) continue
            // ★ v73 — كشف صفحات الإيقاف (طلب المستخدم: «المسلسلات العربية
            //   غير شغالة» — قياس 2026-11-07: 24/26 حلقة عربية على
            //   w.froozla.pro الذي صار دومين Sedo متوقفاً — رسالة صادقة
            //   بدل «لا سيرفرات» المضللة، فالخلل عند الموقع لا عندنا)
            if (isParkedPage(r.body)) {
                parkedPages++
                continue
            }
            val doc = Jsoup.parse(r.body, player)
            val menu = LinkedHashMap<String, String>()
            for (a in doc.select("a.aplr-link[href]")) {
                val href = a.absUrl("href").substringBefore("#")
                val name = a.text().trim()
                // زر تحديث/مشاركة القالب الجديد يحمل javascript: — يُستبعد
                // تلقائياً بشرط http هنا
                if (href.startsWith("http") && name.isNotBlank() && !menu.containsKey(href)) {
                    menu[href] = name
                }
            }
            if (menu.isEmpty()) {
                // قالب السُلّم (anaplayer): المشغل الحقيقي في نهاية السلم
                val emb = ladderEmbed(player, watchUrl)
                if (emb != null) addSource(out, emb, "سيرفر 1", player)
                continue
            }
            val fetched = menu.entries.take(MAX_SERVERS).map { (href, name) ->
                async(Dispatchers.IO) {
                    val emb = ladderEmbed(href, player)
                    if (emb == null) null
                    else Triple(name, emb, embedRank(emb))
                }
            }.awaitAll().filterNotNull().sortedBy { it.third }
            for ((name, emb, _) in fetched) addSource(out, emb, name, player)
        }
        // ★ v73 — كل مراسي هذه الحلقة على مشغلات متوقفة لدى الموقع نفسه
        if (out.isEmpty() && parkedPages > 0 && parkedPages >= playerUrls.size - 1) {
            throw IllegalStateException(
                "سيرفرات هذا العمل على مشغل متوقف لدى الموقع نفسه " +
                    "(دومين المشغل ساقط) — جرّب مصدراً آخر"
            )
        }
        out.values.toList()
    }

    /** ★ v73 — بصمات صفحات إيقاف الدومينات (Sedo و نظائرها) */
    private fun isParkedPage(body: String): Boolean {
        if (body.isBlank()) return false
        return body.contains("sedoparking", ignoreCase = true) ||
            body.contains("sedo.com", ignoreCase = true) ||
            body.contains("This domain is for sale", ignoreCase = true) ||
            body.contains("Buy this domain", ignoreCase = true) ||
            body.contains("Resources and Information", ignoreCase = true) ||
            body.contains("Domain parked", ignoreCase = true) ||
            body.contains("parked domain", ignoreCase = true)
    }

    /** أبعاد بانرات الإعلانات النمطية — إطار بهذه الأبعاد الرقمية
     *  الصريحة ليس مشغل فيديو أبداً (مشغلات القالب عرضها 100% أو
     *  ارتفاعها ≥300) — قياس صفحات ألبا المحشوة بإطارات إعلانية */
    private val AD_BANNER_SIZES = setOf(
        "300x250", "250x250", "240x400", "336x280", "180x150",
        "720x300", "468x60", "234x60", "88x31", "120x90", "120x60",
        "120x240", "125x125", "728x90", "160x600", "120x600", "300x600",
        "300x125", "320x50", "320x100", "970x90", "970x250", "300x50"
    )

    /**
     * ★ v43 — سُلّم إطارات AlbaPlayer: يمشي صفحات albaplayer
     * (المرجع دائماً صفحة العمل الأصلية) حتى أول مضيف تضمين خارجي
     * حقيقي — إطارات albaplayer الداخلية تُتدرّج لا تُحسم، وإطار
     * التضمين الذاتي ?serv=0 وإطارات مواقعنا تُتجاهل
     * ★ v44 — حارس الإعلانات داخل السُلّم: صفحات المشغل هذه محشوة
     *  بإطارات إعلانية (قياس فيلم «فار بـ 7 ترواح»: البوابة تفتح
     *  مشغلاً يحمل إطارات إعلانات بالغة بجانب الفيديو) — أي إطار
     *  إعلاني معروف أو بأبعاد بانر نمطية يُستبعد فلا يُلتقط مكان
     *  المضيف الحقيقي أبداً
     */
    private suspend fun ladderEmbed(startUrl: String, referer: String): String? {
        val visited = LinkedHashSet<String>()
        var url: String = startUrl
        var hops = 0
        while (hops < 3) {
            val key = url.substringBefore("?").trimEnd('/')
            if (!visited.add(key)) return null // حلقة سلم — لا دوّار بلا نهاية
            val r = runCatching { Http.fetchWithRetry(url, referer) }.getOrNull()
                ?: return null
            if (!r.isOk) return null
            val doc = Jsoup.parse(r.body, url)
            var next: String? = null
            for (frame in doc.select("iframe[src]")) {
                val src = frame.attr("abs:src").trim().substringBefore("#")
                if (!src.startsWith("http") || src.contains("cloudflareinsights")) continue
                // ★ v44 — إعلان معروف المضيف/النمط: يُستبعد من السُلّم
                if (JwPlayerExtractor.isAdLink(src)) continue
                val w = frame.attr("width").trim()
                val h = frame.attr("height").trim()
                if (w.isNotEmpty() && h.isNotEmpty() && "${w}x$h" in AD_BANNER_SIZES) continue
                if (src.substringBefore("?").trimEnd('/') == key) continue // ?serv=0 الذاتي
                if (src.contains("/albaplayer/")) {
                    if (next == null) next = src // درجة سلم أعلى — تُتدرّج بعد بقية الإطارات
                    continue
                }
                val host = runCatching { URI(src).host?.lowercase() }.getOrNull().orEmpty()
                if (host.isEmpty()) continue
                return src // ★ المضيف الحقيقي
            }
            if (next == null) return null
            url = next
            hops++
        }
        return null
    }

    private fun addSource(
        out: LinkedHashMap<String, VideoSource>,
        embed: String,
        serverName: String,
        playerUrl: String
    ) {
        if (out.containsKey(embed)) return
        out[embed] = VideoSource(
            id = "$id:${out.size}",
            label = "سيرفر ${out.size + 1}",
            quality = serverName.take(14).ifBlank { null },
            url = embed,
            kind = EmbedResolver.kindOf(embed),
            note = playerUrl // مرجع صفحة المشغل هو المرجع الطبيعي للمضيف
        )
    }

    /** أفقية المضيف بالقياس الحي (سياسة شوف لايف/قرمزي نفسها)
     *  ★ v52 — ترتيب من قياس جهاز المستخدم الفعلي (لوغ 2026-10-27):
     *    anafast/vidoba/vidspeed حية مؤكدة على شبكته — تتقدم؛
     *    cdnplus محجوبة من مزوده وmp4plus/larhu تعطي روابط بلا وسائط — تتأخر */
    private fun embedRank(embedUrl: String): Int {
        val h = embedUrl.substringAfter("//").substringBefore('/')
        return when {
            h.contains("anafast") || h.contains("vidoba") || h.contains("vidspeed") -> 0
            h.contains("vidmoly") || h.contains("streamwish") -> 1
            h.contains("cdnplus") || h.contains("mp4plus") || h.contains("larhu") -> 2
            h.contains("voe") || h.contains("vidora") || h.contains("tubeless") -> 90
            else -> 3
        }
    }

    // ═══════════════════════════════════════════════════════════
    // الحل النهائي
    // ═══════════════════════════════════════════════════════════

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        EmbedResolver.resolve(source, source.note ?: home())
}
