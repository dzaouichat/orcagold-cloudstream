package com.orcagold.core.data.sites

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.ByseResolver
import com.orcagold.core.extract.DoodResolver
import com.orcagold.core.extract.PackerUnpacker
import com.orcagold.core.extract.FirestreamResolver
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.extract.StreamtapeResolver
import com.orcagold.core.extract.VidaraResolver
import com.orcagold.core.extract.UpnsPayload
import com.orcagold.core.extract.VidzyDecoder
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.extract.WebViewPlayerSource
import com.orcagold.core.net.Http
import kotlinx.coroutines.delay
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.jsoup.Jsoup

/**
 * الموزّع الموحد لفك سيرفرات الطرف الثالث — القلب المشترك
 * بين topcinema و french-stream:
 *
 *  ترتيب المحاولات لكل تضمين:
 *   1) إن كان الرابط وسائط مباشرة أصلاً → تشغيل فوري
 *   2) Vidzy → XOR بالمضيف
 *   3) Vidara (filmoon) → POST /api/stream
 *   4) FireStream → token-blob + resolve
 *   5) Dood ودوداته → pass_md5
 *   6) StreamTape → الروابط المخفية
 *   7) عائلة packer (vidtube/streamwish/lulu/mixdrop/updown/uqload/filelions…)
 *   8) Voe/Byse عبر WebView (اعتراض jwplayer)
 *
 * كل الأنماط مستخرجة من الفحص المختبري الفعلي للمواقع.
 *
 * ★★★ v90 (2026-11-09 — سجل تشخيص witanime 771 حدثاً): ثلاثة إصلاحات
 * جذرية من القياس المباشر للمضيفين:
 *   1) mp4upload: رابط التضمين صار صفحة تنزيل بعدّ تنازلي بلا مشغل —
 *      صيغة embed-{id}.html تعطي مشغل videojs بالرابط المباشر نصاً،
 *      والرابط المباشر يتطلب مرجع mp4upload نفسه (403 بدونه — مقيس)،
 *      والملف الميت يرد «File was deleted» بـ 16 بايت (كشف فوري).
 *   2) المنارة الشبه فارغة (wingsmob.com/23?uuid برد 1B): فشل فوري
 *      صادق — كانت تحرق 24 ثانية في «فشل فك حزمة المشغل» المضللة.
 *   3) صفحة ثابتة بلا مرشحين: جولة واحدة تكفي (كانت 3 جلبات متطابقة
 *      تحرق ~3ث قبل إنقاذ المتصفح) · وكشف «الملف محذوف» صار بأي طول
 *      صفحة بشرط خلوّها من علامات مشغل (كان حد 2500 يعطّله).
 */
object EmbedResolver {

    // ★★★ V1.0.47 — عائلة يوتيوب: مضيفو embed المتعرَّف عليهم — أي رابط
    //   تضمين منها هو مشغل يوتيوب الحقيقي (سكربت + معمار innertube) لا
    //   صفحة packer أبداً؛ الفاكّ المركزي كان يحرقها ثلاث جولات × 10ث +
    //   إنقاذ متصفح 40ث ثم «فشل فك حزمة المشغل» المضللة (سجل جهاز
    //   المستخدم snoem73 2026-11-19 على سيما ناو: كل سيرفراتها
    //   يوتيوب embed — 30-38ث انتظار ثم رسالة بلا معنى)
    private val YOUTUBE_HOSTS = listOf(
        "youtube.com", "youtube-nocookie.com", "youtu.be", "youtube.google"
    )

    private val PACKER_HOSTS = listOf(
        "vidtube", "streamwish", "earnvids", "luluvdo", "lulustream",
        "mixdrop", "mxdrop", "updown", "uqload", "filelions", "filelion",
        "vidmoly", "streamplay", "mvidoo", "embtaku",
        // ★ v2.4.0 — عائلات لودي نت (قياس 2026-10-06)
        "morencius", "vidlo", "vinovo", "strm8",
        // ★ V1 — مرايا فليميكس الجديدة (قياس 2026-11-10): luluvido =
        //   واجهة Lulustream (صفحة jwplayer بحزمة packer — مقيس حي)،
        //   anonmp4 = مشغل jwplayer بحزمة مكشوفة — كلاهما كان يُجبر
        //   خطأً على مسار فيدارا القديم من وحدة فليميكس
        "luluvido", "anonmp4",
        // ★★★ V1.0.72 — عائلات فوستا (قياس حي 2026-11-22 من
        //   play.php?vid=d0097fae2 — قائمة pm-servers كاملة):
        //   1vid.xyz/vidoba.org/mp4plus.org صفحاتها تحمل
        //   eval(function(p,a,c,k,e,d — packer قياسي، وokstream.online
        //   بنية /dl POST (op=embed&file_code) نفس uqload مقيسة
        "1vid", "vidoba", "mp4plus", "okstream",
        // ★ فحص فوستا الحي 2026-11-22 (مسلسل آسر ح1): سيرفرات إضافية
        //   vidspeed.org (جذر 200) وvidhideplus.com وlisteamed.net —
        //   عائلة packer نفسها (مرايا vidhide/earnvids الموثقة أعلاه
        //   في resolvePacker) — قياسها الجذري أعلاه في السجل
        "vidspeed", "vidhide", "listeamed"
    )

    private val DOOD_HOSTS = listOf("d0o0d", "dood", "playmogo", "doodstream", "dood.yt", "dsvplay", "vide0", "myvidplay", "d000d") // dsvplay/vide0: مرايا داد من لودي نت (vide0.net → 301 playmogo — قياس 2026-10-07) · ★ v54 myvidplay: مرآة داد جديدة (قياس زرفلكس 2026-10-28) · ★ v73 d000d: مرآة داد في فينكس (قياس 2026-11-07 — Yu-Gi-Oh التراثية)

    private val VOE_HOSTS = listOf("voe", "vidora", "tubeless") // voe تدفق مبهم — WebView
    // ★ v1.1.1 — عائلة Byse (قشور SPA عشوائية الاسم تقاس حياً: byseqekaho.com
    //   من توب سينما — العنوان «Byse Frontend» ونمط /e/{code} نفسه)
    //   ★ v52 — savefiles.com انضمت للعائلة (قياس موفي غيت 2026-10-28:
    //   صفحة /e/{code} تحمل العنوان «Byse Frontend» نفسه حرفياً)
    private val BYSE_HOSTS = listOf("byse", "byseqekaho", "savefiles")

    /**
     * ★ v2.3.8 — StreamHG: نطاقات أمامية صفحتها قشرة 452B يحملها main.js
     * فتوجّه (JS مشوش) إلى خلفية حقيقية packer — الخريطة الحية (قياس 2026-10-06):
     *   hgcloud.to → audinifer.com   (أُكدت على 5 ملفات حية)
     *   streamwish.to → hgplaycdn.com (اكتشاف Playwright — نفس عائلة hls2/hls3)
     *   dhcplay.com → vibuxer.com     (قياس risto السابق)
     * الملفات المفحوصة (Silo/Akira/Naruto) تعمل عبر hls2
     * (premilkyway.com — m3u8 حقيقي 200 بلا مرجع) وhls3 ميّت غالباً (403/404).
     */
    private val streamHgBackends = mapOf(
        "hgcloud.to" to "https://audinifer.com",
        "streamwish.to" to "https://hgplaycdn.com",
        "dhcplay.com" to "https://vibuxer.com",
        // ★ v2.4.2 — واجهة لودي نت الجديدة (Playersb في الأفلام):
        // قشرة 452B يحملها main.js مشوشاً فتوجّه إلى hglamioz (كشف Playwright)
        "gradehgplus.com" to "https://hglamioz.com",
        // ★ v80 — واجهة hglink.to من ويت أنمي (المصدر 35): نفس عائلة
        //   hgcloud القشرية — نفس المسار يعمل على خلفية audinifer
        //   (قياس الامتداد المرجعي: مرايا hanerix/vibuxer/audinifer
        //   تتبادل نفس المسار)
        "hglink.to" to "https://audinifer.com",
        // ★ V1 — hanerix.com من فليميكس (قياس 2026-11-10): يقدّم صفحة
        //   المشغل المعبأة (packer مع hls2/hls3) مباشرة على مسار /e/{id}
        //   — خلفية hg بذاتها فتكون مفتاحاً وهدفاً معاً (مقيس حي على
        //   فيلم Hope: صفحة 17KB بعلامات hls2/hls3 داخل حزمة eval)
        "hanerix.com" to "https://hanerix.com"
    )

    /** يحدد نوع الفاكّ من رابط التضمين */
    fun kindOf(embedUrl: String): SourceKind {
        val host = runCatching { URI(embedUrl).host?.lowercase() }.getOrNull() ?: ""
        val dom = host.removePrefix("www.")
        // ★★★ V1.0.33 — عائلة hdup (قياس مباشر 2026-11-16 على برستيج،
        //   أعمال أفلام/مسلسلات/حلقات — المضيف الوحيد فيها جميعاً):
        //   embed.php?vid= يرد إطار s1.hdup400.com/embed-{code}.html وصفحته
        //   حزمة packer (eval) بـjwplayer sources:{file:"…vhdup200.com/hls2/
        //   …master.m3u8"} — البث 403 عارياً ويعمل حصرياً بمرجس1.hdup400.com
        //   (جذر المضيف أو أي مسار فيه — مقيس: master→variant→688 مقطعاً،
        //   المقطع 1.4MB سليم). الفاكّ المركزي resolvePacker يفك الحزمة
        //   تلقائياً؛ الفرع هنا يضمن مرجع الجذر الصحيح عند الفحص والتسليم.
        return when {
            // ★★★ V1.0.47 — يوتيوب أولاً وقبل كل شيء: مضيفو embed هم
            //   مشغل يوتيوب الحقيقي — تصنيفه packer كان يعني ثلاث جولات
            //   فك حزم عبثية على صفحة سليمة بلا أي حزمة
            dom in YOUTUBE_HOSTS || dom.endsWith(".youtube.com") ||
                dom.endsWith(".youtube-nocookie.com") -> SourceKind.WEBVIEW
            dom.contains("hdup") -> SourceKind.PACKER
            streamHgBackends.containsKey(dom) -> SourceKind.STREAMHG
            dom.contains("firestream") -> SourceKind.FIRESTREAM
            DOOD_HOSTS.any { dom.startsWith(it) } -> SourceKind.DOOD
            dom.contains("trakx") && embedUrl.contains("doood") -> SourceKind.DOOD
            dom.contains("trakx") && embedUrl.contains("voe3") -> SourceKind.WEBVIEW
            dom.contains("streamtape") || dom.contains("adblocktape") || dom.contains("tapewithadblock") -> SourceKind.STREAMTAPE
            dom.contains("vidzy") || dom.contains("fsvid") -> SourceKind.VIDZY
            dom.contains("vidara") -> SourceKind.VIDARA
            dom == "ok.ru" || dom.endsWith(".ok.ru") -> SourceKind.WEBVIEW
            dom.contains("filemoon") || dom.contains("n1mwq") -> SourceKind.WEBVIEW
            // ★ v52 — مشغل MyVid الخاص بموفيزلاند (upbom.cam — قياس 2026-10-28:
            //   صفحة مشغل مستقلة بلا packer ولا jwplayer مكشوف — يُلتقط
            //   رابط الوسائط من حركة الشبكة بالمتصفح الخفي فقط)
            dom.contains("upbom") -> SourceKind.WEBVIEW
            // ★★★ V1.0.71 (فيديو المستخدم 2026-11-22 — دو لورد): VOE
            //   هو أول سيرفر في القائمة (Lien 1) لكن VOE_HOSTS لم تكن
            //   مستعملة في التصنيف إطلاقاً فسقط voe.cx إلى مسار packer
            //   الافتراضي — SPA متقلب لا يُفك ساكناً. صُنّف إلى مسار
            //   WebView الصحيح (اعتراض حركة الشبكة بالمتصفح الخفي)
            VOE_HOSTS.any { dom == it || dom.startsWith("$it.") || dom.contains("$it") } -> SourceKind.WEBVIEW
            // ★ v1.0.0 — قياس 2026-10-14: rpmplay.me (عائلة Rpmshare ب loadyNet)
            //   قشرة Vite SPA (1753 ب) تستدعي /api/v1/info?id=… وتفك AES داخل
            //   JS — لا رابط في HTML الخام أبداً؛ فقط متصفح حقيقي ينفذها ويلتقط
            //   الـm3u8 من حركة الشبكة. وكذلك kokoflix.lol (بوابات سيرفر E
            //   الفرنسي): صفحة انتظار تدور + فحوصات مضادة للبوتات ثم توجيه —
            //   مستحيلة بلا متصفح. الاثنان → مسار WebView مباشرة
            dom.contains("rpmplay") || dom.contains("kokoflix") -> SourceKind.WEBVIEW
            // ★ v77 — عائلة Netu/DivxPlayer (قياس 2026-11-07 من بوابة فريمبد
            //   link2 المسطحة): مشغّل netu.frembed.bond ذاتي الاستضافة صفحته
            //   136KB JS سداسي مشوّش بالكامل + فحوص VPN/DNS — لا يُفك ساكنياً
            //   أبداً؛ المتصفح الخفي (بمحارب الإعلانات وIP المستخدم الحقيقي)
            //   يلتقط الوسائط من حركة الشبكة (cfglobalcdn)
            dom.contains("frembed.bond") || dom.startsWith("netu.") ||
                dom.endsWith(".netu.tv") || dom.contains("divxplayer") ||
                dom.contains("cvary.org") || dom.contains("metaverseid") ||
                dom.contains("akpdm.top") -> SourceKind.WEBVIEW
            // ★ v2.1.0 — عائلة strp2p (مرايا Streamp2p من megamax — قياس 2026-10-15:
            //   megamax.strp2p.site/#ebsnw6 قشرة Vite SPA نفس تطبيق rpmplay تماماً:
            //   type="module" + /assets/index- + Loading بـ1291 بايت): مسار packer
            //   كان يحرق 3 جولات × 37ث عليها فتسبقها مهلة الطبيب 50ث بلا رسالة
            dom.contains("strp2p") || dom.contains("streamp2p") -> SourceKind.WEBVIEW
            // ★ v2.1.0 — vk: قياس 2026-10-15: صفحات video_ext صارت SPA كاملة
            //   (spa_root + core_spa.js + بث DASH يُطلب عبر XHR — لا m3u8/mp4
            //   ثابت في HTML الخام إطلاقاً) — نفس عائلة ok.ru التي تنجح عبر
            //   مسار WEBVIEW فكانت تبقى في else → packer بلا فائدة
            // ★ v73 — قياس 2026-11-07: vk.ru (بدون .com!) نفس SPA تماماً
            //   (موفيزلاند + تاكسي السيما: 3 مسلسلات سيرفرها الوحيد vk.ru
            //   كانت تسقط في packer → فشل حتمي)
            dom == "vk.com" || dom.endsWith(".vk.com") || dom.contains("vkvideo") ||
                dom == "vk.ru" || dom.endsWith(".vk.ru") -> SourceKind.WEBVIEW
            // ★ v1.0.0 — عائلة Byse صارت تُفك مباشرة عبر API المشفّر (قياس
            //   حي: domينان للعائلة كلاهما أرجع HLS قابل للتشغيل 206)
            BYSE_HOSTS.any { dom.contains(it) } -> SourceKind.BYSE
            PACKER_HOSTS.any { dom.startsWith(it) || dom.contains("$it.") } -> SourceKind.PACKER
            else -> SourceKind.PACKER // التخمين الافتراضي — الغالبية عائلة packer
        }
    }

    /** ★ v43 — rpmplay.me وحده شدّد بروتوكوله (توكن جلسة P2P من JS)؛
     *  مرايا العائلة strp2p.site/uns.bio ما زالت تقبل النداء المجرد
     *  (قياس مباشر: megamax.strp2p.site/#bgizbt وuns.bio/#xlegrz
     *  ردّا cfNative كاملاً قابل للتشغيل 2026-10-22) */
    private fun rpmOriginIsHardened(origin: String): Boolean {
        val h = origin.substringAfter("//", origin).lowercase()
        return h.contains("rpmplay")
    }

    /** ★ v44 — حارس الوسائط المركزي المُوسّع لطلب المستخدم الحرفي
     *  («ممنوع منعا باتاً ان يظهر فيديو ليس للفلم او حلقة المسلسل او
     *  حلقة الانمي») — طبقتان:
     *  (1) رابط لنطاق إعلاني/إباحي خالص → رفض فوري (قياس v43: إعلان
     *      قمار cloudpiko MP4 سليم يجتاز فحص الحياة — وقياس v44: مقطع
     *      إباحي 8 ثوانٍ مكان فيلم فار بـ 7 ترواح عبر بوابة froozla→bigwarp)
     *  (2) فحص معقولية الوسائط probeMediaSanity: طلب Range واحد صغير
     *      يقرأ مدة MP4 من moov أو مدة قائمة HLS المكتملة — أقصر من
     *      90 ثانية = إعلان يُرفض؛ وأصغر من 4MB بلا moov مقروء = إعلان.
     *      الرفض بالدليل الإيجابي فقط — أي فشل فحص يمرر (لا يعاقب سليماً).
     *  المشغل يستقبل الاستثناء فيتجاوز تلقائياً للسيرفر التالي */
    private suspend fun guarded(link: ResolvedLink): ResolvedLink {
        if (JwPlayerExtractor.isAdLink(link.url)) {
            throw IllegalStateException(
                "التقط السيرفر رابطاً إعلانياً زائفاً — جرّب سيرفراً آخر"
            )
        }
        // ★★★ V1.0.14 — «متحقق من الصفحة» لم يعد يعفي وسائط mp4 من مضيف
        //   المرجع نفسه من فحص المدة (قياس جلسة 11-13 01:21: إعلان فجر
        //   50ث اجتاز الحارس لأن الشهادة تعفي من الفحص — والإعلانات تحصل
        //   على الشهادة مثل البث تماماً). مضيف يقدّم ملفاته بنفسه يقبل
        //   طلب OkHttp دائماً (فحص السلسلة أثبته: 130-450ms) فلا خطر
        //   رفضٍ زائف على CDNs الغاضبة — الاستثناء محصور بهذا النمط
        val sameHostMp4 = link.url.startsWith("http") &&
            link.mediaKind != MediaKind.OTHER &&
            Regex("""\.mp4([?#]|$)""").containsMatchIn(link.url) &&
            runCatching {
                val uh = URI(link.url).host?.lowercase()?.removePrefix("www.")
                val rh = link.headers["Referer"]
                    ?.let { URI(it).host?.lowercase()?.removePrefix("www.") }
                uh != null && rh != null && uh == rh
            }.getOrDefault(false)
        if ((!link.probeVerified || sameHostMp4) &&
            link.url.startsWith("http") && link.mediaKind != MediaKind.OTHER
        ) {
            val sanity = runCatching {
                Http.probeMediaSanity(link.url, link.headers)
            }.getOrNull()
            if (sanity != null && !sanity.ok) {
                throw IllegalStateException(sanity.reason ?: "رابط إعلاني قصير — جرّب سيرفراً آخر")
            }
        }
        return link
    }

    /** يفك أي تضمين إلى رابط نهائي قابل للتشغيل
     *  v2.3.3 — بلا مشغل WebView إطلاقاً (طلب المستخدم): الفشل =
     *  استثناء يتجاوز المشغل تلقائياً للسيرفر التالي */
    suspend fun resolve(
        source: VideoSource,
        fallbackReferer: String
    ): ResolvedLink {
        val embed = source.url
        val referer = source.note ?: fallbackReferer
        
        // ★★★ v74 — السجل المتقدم: نقطة الدخول المركزية لحل كل المضيفين
        //   المضمّنين (داد/فايرموون/باكر/فيديرا…) — يُسجَّل النوع والمضيف
        //   والمدة والنتيجة في قناة المصدر الذي طلب الحل
        val diagSite = Diag.threadSite() ?: Diag.siteForUrl(embed) ?: "all"
        val diagT0 = System.currentTimeMillis()
        val diagHost = runCatching {
            URI(embed).host?.lowercase()?.removePrefix("www.")
        }.getOrNull() ?: embed.take(30)
        Diag.i(Diag.Cat.VIDEO, diagSite,
            "بدء حل السيرفر «${source.label}»: $diagHost (${source.kind})",
            "رابط التضمين: $embed")
        
        // ★★★ V1.0.47 — يوتيوب embed: مساره الخاص قبل المصنِّفات كلها —
        //   القياس الحي 2026-11-19: صفحة embed سليمة 200 (156KB) بلا أي
        //   حزمة packer ولا jwplayer ولا m3u8 في HTML الخام (المشغل يُبنى
        //   بالجافاسكربت عبر innertube)، فأي مسار آخر = جولات عبثية ثم
        //   «فشل فك حزمة المشغل». المسار: متصفح خفي واحد بميزانية 22ث
        //   يلتقط رابط الوسائط من حركة الشبكة إن كان التضمين مسموحاً،
        //   وإلا رسالة صادقة باسم يوتيوب خلال نصف دقيقة لا 38ث من
        //   الانتظار الصامت ثم رسالة مضللة (خطأ التضمين 152 شائع في
        //   إعلانات القنوات الرسمية التي يضيفها سيما ناو سيرفر «1»)
        if (diagHost in YOUTUBE_HOSTS || diagHost.endsWith(".youtube.com") ||
            diagHost.endsWith(".youtube-nocookie.com")
        ) {
            return guardedLogged(
                resolveYouTubeEmbed(embed, referer),
                source.label, diagT0, diagSite
            )
        }

        // 0) رابط وسائط مباشر أصلاً
        //   ★★★ V1.0.92 (سجل sudmvcn ×2: سيرفر «بث الحلقة (DASH)»
        //     manifest.mpd سليم 3.3KB رُفض «أصغر من أي حلقة»): mpd لم
        //     يكن ضمن الوسائط المباشرة فسقط للتصنيف الافتراضي PACKER
        //     الذي حاول فك حزمة مشغل من ملف XML! mpd قائمة تمثيلات
        //     DASH نصية — وسائط مباشرة صريحة مثل m3u8.
        if (Regex("""\.(m3u8|mp4|mkv|mpd)(\?|$)""").containsMatchIn(embed) ||
            embed.contains("workers.dev")
        ) {
            // ★★★ v90 — وسائط mp4upload المسحوبة من شبكة صفحة المشاهدة
            //   تتطلب مرجع mp4upload نفسه: القياس المباشر 2026-11-09 —
            //   رابط a4.mp4upload.com:183/d/…/video.mp4 يرد 206 بمرجع
            //   https://www.mp4upload.com/ و 403 بدونه أو بمرجع witanime
            val mediaReferer = if (diagHost.contains("mp4upload")) "https://www.mp4upload.com/" else referer
            return guardedLogged(
                JwPlayerExtractor.toLink(embed, mediaReferer),
                source.label, diagT0, diagSite
            )
        }

        // ★★★ v90 — mp4upload: صيغة المشغل embed-{id}.html تعطي صفحة
        //   videojs بالرابط المباشر نصاً (player.src({type:"video/mp4",
        //   src:"…mp4"})) — قياس مباشر 2026-11-09: رابط التحميل
        //   mp4upload.com/{id} صار صفحة تنزيل بعدّ تنازلي بلا أي مشغل،
        //   وصيغة embed-…html تعمل فوراً والملف الميت يرد «File was
        //   deleted» بـ 16 بايت — حل ثانيتين بلا متصفح إطلاقاً
        if (diagHost.contains("mp4upload")) {
            return guardedLogged(
                resolveMp4Upload(embed, referer),
                source.label, diagT0, diagSite
            )
        }

        // ★ v2.2.0 — عائلة rpm (rpmplay/strp2p/streamp2p/uns.bio): واجهة API
        //   مشفرة تُفك مباشرة بلا WebView إطلاقاً (انظر resolveRpmFamily) —
        //   الاعتراض هنا قبل when حتى لا يحرق مسار WEBVIEW أربعين ثانية
        val rpmHost = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()
        if (rpmHost.contains("rpmplay") || rpmHost.contains("strp2p") ||
            rpmHost.contains("streamp2p") || rpmHost.contains("uns.bio")
        ) {
            return guardedLogged(resolveRpmFamily(embed, referer), source.label, diagT0, diagSite)
        }

        val link = when (source.kind) {
            SourceKind.FIRESTREAM -> {
                val slug = embed.trimEnd('/').substringAfterLast('/')
                    .takeIf { it.length in 4..24 }
                    ?: embed.substringAfter("firestream.to/e/").substringBefore("/")
                FirestreamResolver.resolve(slug)
            }

            SourceKind.STREAMHG -> resolveStreamHg(embed, referer)

            SourceKind.DOOD -> resolveDood(embed, referer)

            SourceKind.STREAMTAPE -> StreamtapeResolver.resolve(embed, referer)

            SourceKind.VIDZY -> resolveVidzy(embed, referer)

            SourceKind.VIDARA -> VidaraResolver.resolve(embed, referer)

            SourceKind.BYSE -> ByseResolver.resolve(embed, referer)

            // ★ v41 — روابط قالب CimaClub الموحّنة (شاهد فور يو)
            SourceKind.CLOAK -> resolveCloak(embed, referer)

            SourceKind.WEBVIEW -> {
                // ★ v1.0.0 — مهلة أعلى لعائلة ok.ru (صفحات ثقيلة) — ومرجع
                //   الرابط يُختار بالقياس لا بالتخمين (انظر webViewLinkWithWorkingReferer)
                // ★★★ V1.0.10 — سياق فجر شو (قياس سجل 11-12 19:17-19:19):
                //   صفحات أعماله تشغّل إعلاناً قصيراً (مرسيدس 38ث/بريق
                //   سمارت 30ث على wp-content/uploads) قبل البث الحقيقي
                //   ★★★ V1.0.13 — قياس سجل 11-13 00:41-00:44 (V1.0.12):
                //   البث الحقيقي لم يظهر قط خلال 55ث (آخر إعلان 45ث +
                //   بناء المشغل بعده) فسُلّم الإعلان عند حدود المهلة —
                //   الميزانية الآن 90ث تغطي أطول إعلان مقيس + البناء،
                //   وبوابات التسليم الحصيفة (حبر الإعلانات + نمط الحلقات
                //   + قاعدة الفجوة) تمنع الإعلان عن كل مسارات التسليم
                val fajerPage = diagHost == "fajer.show" || embed.contains("fajer.show")
                // ★★★ V1.0.38 — قياس سجل المستخدم 2026-11-18 (V1.0.37:
                //   «لم يظهر بث العمل الحقيقي بعد الإعلان التمهيدي» على
                //   play.php مرتين + فحص حي): مشغل أنمي زد الجديد
                //   web-playback يُنشئ جلسة CSRF تلقائياً عند تحميل الصفحة
                //   ثم يعرض أزرار السيرفرات [data-source-id] — لكن لا
                //   شيء ينقرها فلا يُضبط iframe المشغل أبداً. الحل: مسار
                //   نقر خاص: زر البدء [data-player-start] أولاً ثم أزرار
                //   السيرفرات تباعاً (clickServers مع تأخير أول أقصر —
                //   السيرفرات تظهر بعد ~3-5ث من إنشاء الجلسة) + ميزانية
                //   100ث تغطي الجلسة + السلسلة + حل تضمين iframe الخارجي
                val animezidPlay = diagHost == "animezid" || embed.contains("animezid.org/play.php")
                // ★★★ V1.0.78 — العربي بلس (سجل المستخدم ssahjff:
                //   «لم يظهر بث العمل الحقيقي» على /ar وصفحات العمل):
                //   مشغل movie-web يعرض زر تشغيل كبير (poster + ▶) بعد
                //   تحميل JS — لا بث يظهر بلا نقر. المستخدم أكد أن الموقع
                //   مجاني بالكامل (بلا اشتراك حتى بلا بريد) فالبث يظهر
                //   بالنقر مباشرة. المسار: clickStartButton (نقر زر ▶
                //   الرئيسي) + clickServers (أزرار الحلقات/السيرفرات إن
                //   ظهرت) + ميزانية 100ث تغطي التحميل + النقر + البث.
                val alarabyPage = diagHost == "alarabyplus.com" || embed.contains("alarabyplus.com/")
                // ★★★ V1.0.102 — فينكس (سجل المستخدم swcal2n: خمس حلقات
                //   فشلت كلها «لم يظهر بث العمل الحقيقي»): القالب صار
                //   خزينة px-vlt مشفرة — روابط السيرفرات تُفك في الذاكرة
                //   بالنقر على أزرار a.server-link[data-k] فقط. النقر العام
                //   لا يعمل هنا (رأس «سيرفر» النصي يقود لأزرار التبرع)؛
                //   clickServersJs فيه منتقي فينكس المباشر الآن، وميزانية
                //   90ث تغطي التحدي + النقر بعد 8ث + ظهور <video>
                val phoenixPage = diagHost == "anime-phoenix.com" || embed.contains("anime-phoenix.com/")
                // ★★★ V1.0.15 — فيديو شاشة المستخدم 01:34: السيرفر
                //   الافتراضي في فجر محجوب («author's rights») والبث
                //   الحقيقي خلف أزرار السيرفرات (الرابع = ستريم تيب) —
                //   انقر السيرفرات التالية وحل تضمينات tape الملتقطة،
                //   والميزانية 110ث تغطي الإعلان + سلسلة النقر + الحل
                val g = WebViewPlayerSource.grabSource(
                    AppContext.instance, embed, referer,
                    timeoutMs = when {
                        fajerPage -> 110_000L
                        animezidPlay -> 100_000L
                        // ★ V1.0.78 — العربي بلس: تحميل Next.js + نقر ▶
                        //   + بناء المشغل البث (مقيس: صفحاته 90-200KB)
                        alarabyPage -> 100_000L
                        phoenixPage -> 90_000L
                        // ★★★ V1.0.71 (فيديو المستخدم): تحقق «Vérification»
                        //   في مضيفي الفيديو الخارجيين (بوابات Adsterra) يستغرق
                        //   ~60ث كاملة قبل ظهور البوستر وزر التشغيل — 40ث كانت
                        //   تقتل الحل قبل اكتمال التحقق. 75ث تغطي التحقق + البناء.
                        else -> 75_000L
                    },
                    options = when {
                        fajerPage -> WebViewPlayerSource.GrabOptions(
                            minDurationSec = 180.0,
                            parkSameHostMp4 = true,
                            diagSiteId = diagSite,
                            clickServers = true,
                            resolveEmbeds = true,
                            // ★★★ V1.0.103 — سجل المستخدم swe7rfx («لا
                            //   يشتغل في المرة الأولى»): القالب الحديث لا
                            //   يبني المشغل إلا بنقرة ▶ playSelected،
                            //   وأزرار السيرفرات قد تتأخر خلف الإعلان
                            //   التمهيدي — نقر مبكر + سلسلة لا تُلغى
                            firstClickDelayMs = 9_000L,
                            keepClickChainAlive = true
                        )
                        // ★ V1.0.38 — أنمي زد: نقر زر البدء/السيرفرات +
                        //   حل تضمين iframe الخارجي الذي يضبطه النقر
                        animezidPlay -> WebViewPlayerSource.GrabOptions(
                            diagSiteId = diagSite,
                            clickServers = true,
                            clickStartButton = true,
                            firstClickDelayMs = 8_000L,
                            resolveEmbeds = true
                        )
                        // ★ V1.0.78 — العربي بلس: انقر زر التشغيل الرئيسي
                        //   (poster ▶) ثم أزرار الحلقات/السيرفرات إن ظهرت —
                        //   بث kwikmotion m3u8 يُعترض من حركة الشبكة
                        alarabyPage -> WebViewPlayerSource.GrabOptions(
                            diagSiteId = diagSite,
                            clickServers = true,
                            clickStartButton = true,
                            firstClickDelayMs = 10_000L
                        )
                        // ★★★ V1.0.102 — فينكس: نقر السيرفرات الحرة أولاً
                        //   (المنتقي المباشر داخل clickServersJs) — البث mkv
                        //   يظهر كعنصر <video> بمدة كاملة فيثبته الاستقصاء
                        // ★★★ V1.0.103 — keepClickChainAlive: خزنة px-vlt قد
                        //   ترد «لا أزرار» قبل جهوزيتها — لا تُلغى السلسلة؛
                        //   وسيرفر ميت DNS (مرآة new.anime-phoenix — قياس
                        //   حي) يعلّق plyr بلا خطأ فينتقل النقر للتالي
                        // ★★★ V1.0.106 — سجل المستخدم swlxx4a/swjghsz المحكم:
                        //   كل نجاح (4/4) بدأ بنقرة سيرفر، وكل فشل (35) بلا
                        //   أي نقرة، وفي 3 نجاحات من 4 كان «آخر مستند» هو
                        //   صفحة إعلان ay267.com — أي أن سكربتاً إعلانياً
                        //   ينقل الإطار الرئيسي إلى إعلان (window.open أو
                        //   target=_blank — والمتصفح الخفي بلا نوافذ متعددة
                        //   ينقل نفسه إليه) فيمحو صفحة الحلقة قبل نقرتنا
                        //   أو بعدها بلحظات؛ ننجح فقط حين يكون خادم الإعلان
                        //   بطيئاً. pageGuard: لا نوافذ ولا انتقال خارج
                        //   الموقع + استقصاء زمني + تشخيص مشهد الصفحة
                        phoenixPage -> WebViewPlayerSource.GrabOptions(
                            diagSiteId = diagSite,
                            clickServers = true,
                            firstClickDelayMs = 8_000L,
                            keepClickChainAlive = true,
                            pageGuard = true,
                            firstServerIdx = phoenixStartIdx(embed)
                        )
                        else -> WebViewPlayerSource.GrabOptions()
                    }
                )
                webViewLinkWithWorkingReferer(g, embed, referer)
            }

            else -> resolvePacker(embed, referer) // PACKER وغيره
        }
        return guardedLogged(link, source.label, diagT0, diagSite)
    }

    /**
     * ★★★ v90 — حل mp4upload بلا متصفح إطلاقاً (قياس مباشر 2026-11-09):
     *  ① رابط التضمين mp4upload.com/{id} صار يقدم صفحة تنزيل بعدّ
     *     تنازلي (30ث) بلا أي مشغل — التعبئة النمطية القديمة ماتت.
     *  ② صيغة المشغل embed-{id}.html ترد صفحة videojs نظيفة فيها
     *     الرابط المباشر نصاً: player.src({type:"video/mp4",
     *     src:"https://a4.mp4upload.com:183/d/…/video.mp4"}).
     *  ③ الملف الميت (svkgg1ksujac) يرد «File was deleted» بـ 16
     *     بايت — كشف فوري صادق بدل 24 ثانية من «فشل فك حزمة المشغل»
     *     المضللة (كل سيرفرات witanime كانت تفشل بهذه الرسالة!).
     *  ④ الرابط المباشر يتطلب مرجع mp4upload (403 بدونه — مقيس)
     *     ويدعم Range فيعمل مع ExoPlayer مباشرة.
     */
    private suspend fun resolveMp4Upload(embedUrl: String, referer: String): ResolvedLink {
        // ★★★ V1.0.48 — تعقيم المعرف (قياس سجل snr1di5 2026-11-19 من
        //   انمي دار): قوالب بعض المواقع تبني الرابط بقالب «embed-» +
        //   بيانات li التي تحمل أصلاً «embed-{id}.html» فيتضاعف إلى
        //   embed-embed-{id}.html.html فتُقبل التحويل إلى /login ويُفشل
        //   الحل «لم يُعثر على رابط الوسائط» زوراً. نقبض المعرف الخام
        //   (آخر مقطع من المسار) ونجرد عنه أي «embed-»/«.html» مكررة
        //   ثم نبني الصيغة الصحيحة embed-{id}.html حصراً
        var rawId = embedUrl.trimEnd('/').substringBefore('?').substringAfterLast('/')
        while (rawId.startsWith("embed-")) rawId = rawId.removePrefix("embed-")
        while (rawId.endsWith(".html")) rawId = rawId.removeSuffix(".html")
        val id = rawId.takeIf { it.isNotBlank() && it.length in 4..32 }
            ?: throw IllegalStateException("رابط mp4upload غير مفهوم — جرّب سيرفراً آخر")
        val playerUrl = "https://www.mp4upload.com/embed-$id.html"

        var body = ""
        var ok = false
        runCatching {
            val r = Http.fetch(playerUrl, referer = referer)
            ok = r.isOk && !Http.isChallenge(r.body)
            body = r.body
        }
        // تحدي CF من مركز بيانات؟ المتصفح الخفي يحلّه ويقرأ المشغل منه
        if (!ok || body.length < 200) {
            val viaWv = runCatching {
                WebViewFetch.fetch(AppContext.instance, playerUrl, timeoutMs = 30_000L)
            }.getOrNull()
            if (viaWv != null && viaWv.length > 500 && !Http.isChallenge(viaWv)) {
                body = viaWv
                ok = true
            }
        }
        // ملف ميت / منارة شبه فارغة — فورية وصادقة
        if (body.length < 60 || body.contains("File was deleted") ||
            body.contains("File Not Found") || body.contains("file was deleted")
        ) {
            throw IllegalStateException(
                "هذا المقطع محذوف من مضيف mp4upload — جرّب سيرفراً آخر أو عملاً آخر"
            )
        }
        if (!ok) {
            throw IllegalStateException(
                "تعذر جلب صفحة مشغل mp4upload (تحدي حماية) — جرّب سيرفراً آخر"
            )
        }
        // الرابط المباشر: نمط player.src({…src:"…"}) ثم العام src:"….mp4"
        val direct = Regex(
            """player\.src\(\s*\{[\s\S]{0,300}?src\s*:\s*["'](https?://[^"']+)["']"""
        ).find(body)?.groupValues?.getOrNull(1)
            ?: Regex("""\bsrc\s*:\s*["'](https?://[^"']+\.(?:mp4|m3u8)[^"']*)["']""")
                .findAll(body).map { it.groupValues[1] }
                .firstOrNull { !JwPlayerExtractor.isAdLink(it) && !JwPlayerExtractor.isDecoy(it) }
            ?: throw IllegalStateException(
                "لم يُعثر على رابط الوسائط في مشغل mp4upload — جرّب سيرفراً آخر"
            )
        return JwPlayerExtractor.toLink(direct, "https://www.mp4upload.com/")
    }

    /**
     * ★★★ v74 — حارس الوسائط مع تسجيل النتيجة في السجل المتقدم:
     * نفس guarded تماماً (رفض الإعلانات + فحص المعقولية) لكن النجاح
     * يُسجَّل بالمضيف النهائي والمدة في قناة المصدر — والاستثناء يمر
     * لللاعب فيسجّله هو بمكدسه.
     */
    private suspend fun guardedLogged(
        link: ResolvedLink,
        label: String,
        t0: Long,
        diagSite: String
    ): ResolvedLink {
        val out = guarded(link)
        Diag.i(Diag.Cat.VIDEO, diagSite,
            "حُلّ «$label» ← ${Diag.hostDisplay(out.url)} (${out.mediaKind})" +
                // ★★★ v79 — حالة التحقق ظاهرة في السطر الأول، وقيمة
                //   المرجع نفسها في التفاصيل (كانت المفاتيح فقط — لم نكن
                //   نرى أي مرجع سُلّم فعلاً فبقي لغز phruk/id5-sync بلا تفسير)
                if (out.probeVerified) " ✓ متحقق من الصفحة نفسها" else "",
            "الرابط النهائي: ${out.url}\n" +
                "ترويسات التشغيل: ${if (out.headers.isEmpty()) "بلا" else out.headers.keys.joinToString("، ")}\n" +
                "المرجع: ${out.headers["Referer"] ?: "بلا"}",
            System.currentTimeMillis() - t0)
        return out
    }

    // ═══════════════════════════════════════════════════════════
    // ★ v41 — عائلة CLOAK: روابط قالب CimaClub الموحّنة
    // (شاهد فور يو: __article_honey/{payload-laravel})
    // ═══════════════════════════════════════════════════════════

    /**
     * ★ v41 — سيرفرات شاهد فور يو روابطها موحّنة على نطاق الموقع
     * نفسه (شيفرة Laravel) تخفي مضيف التضمين الحقيقي. المسار
     * نفسه يفعّل WAF كلودفلير للجلب من مراكز البيانات (قياس مباشر)
     * بينما أجهزة المستخدمين تجتاز المسار مباشرة — سلّم ثلاثي:
     *  (أ) مطاردة التحويلات يدوياً بمرجع صفحة العمل (بلا قراءة
     *      جسم — إن استقرت على وسائط أو مضيف خارجي فقد انتهى)
     *  (ب) جسم الصفحة إن بقيت على الموقع: إطارها iframe هو مضيف
     *      التضمين الحقيقي — تصنيف ودخول العائلة الصحيحة بالعودة
     *      في resolve نفسه
     *  (ج) ملاذ المتصفح الخفي (نفس مسار WEBVIEW المُثبت على
     *      أجهزة المستخدمين مع كوكيز cf_clearance)
     */
    private suspend fun resolveCloak(embed: String, referer: String): ResolvedLink {
        val siteHost = runCatching { URI(embed).host?.lowercase() }.getOrNull().orEmpty()

        // (أ) مطاردة التحويلات بلا قراءة جسم
        val chase = runCatching { Http.chaseRedirects(embed, referer) }.getOrNull()
        val finalUrl = chase?.finalUrl ?: embed
        val offSite = runCatching { URI(finalUrl).host?.lowercase() }.getOrNull()
            ?.let { it != siteHost } == true
        if (chase != null && chase.isOk && !Http.isChallenge(chase.body) &&
            (offSite || Regex("""\.(m3u8|mp4|mkv)(\?|$)""").containsMatchIn(finalUrl))
        ) {
            return resolve(
                VideoSource(
                    id = "cloak:${finalUrl.takeLast(24)}",
                    label = "موحّن",
                    url = finalUrl,
                    kind = kindOf(finalUrl),
                    note = referer
                ),
                fallbackReferer = referer
            )
        }

        // (ب) صفحة على الموقع نفسه — إطارها هو مضيف التضمين
        val page = runCatching { Http.fetchWithRetry(embed, referer) }.getOrNull()
            ?.takeIf { it.isOk && !Http.isChallenge(it.body) }
        if (page != null) {
            val frame = Jsoup.parse(page.body, embed).selectFirst("iframe[src]")
                ?.attr("abs:src")?.trim()?.takeIf { it.startsWith("http") }
            if (frame != null) {
                return resolve(
                    VideoSource(
                        id = "cloak:f:${frame.takeLast(24)}",
                        label = "موحّن",
                        url = frame,
                        kind = kindOf(frame),
                        note = referer
                    ),
                    fallbackReferer = referer
                )
            }
        }

        // (ج) ملاذ المتصفح الخفي
        val g = WebViewPlayerSource.grabSource(
            AppContext.instance, embed, referer, timeoutMs = 40_000L
        )
        // (مخرج resolveCloak كله يعود عبر when في resolve() فيمرّ على
        //  guarded المركزي هناك — لا حاجة لفحص مضاعف هنا)
        return webViewLinkWithWorkingReferer(g, embed, referer)
    }

    // ═══════════════════════════════════════════════════════════
    // ★ v2.2.0 — عائلة rpm (rpmplay.me / *.strp2p.site / *.uns.bio)
    // ═══════════════════════════════════════════════════════════

    /**
     * ★ v2.2.0 — عائلة rpm/Rpmshare: قشرة Vite SPA كاملة لا تحمل أي
     * رابط في HTML الخام إطلاقاً — اللاعب نفسه يجلب البث من:
     *
     *   GET /api/v1/video?id={hash من الشظية}
     *
     * ويرد هيكساً يُفك بـAES-128-CBC — **نفس مفتاح عائلة upns حرفياً**
     * (kiemtienmua911ca / 1234567890oiuytr — قياس مباشر 2026-10-15 على
     * megamax.strp2p.site وmegamax.uns.bio: النداء المجرد يرد 200 بلا
     * أي ترويسات خاصة، والـJSON المفكوك يحمل ثلاثة روابط بث:
     *
     *   cfNative — بروكسي عبر أصل الموقع نفسه (master.<v>.m3u8?k=..&kx=..)
 *              ← الوحيد الذي عبر 200 من الشبكات التي تحجب حواف CDN
     *              (content-type: application/vnd.apple.mpegurl ✓)
     *   cf       — قائمة هلس متنكرة بامتداد .txt على نطاق CDN
     *   source   — master.m3u8 مباشر على IP خام (يرفضه TLS/الحواف غالباً)
     *
     * لماذا لا WebView؟ مسار WebView القديم كان يفشل حتمياً هنا:
     * نقرة الزر تُفحص ضد الأتمتة (webdriver/UA) والخادم الجديد يرد
     * 400 «player is not recognized» لبعض الشبكات فلا يُحمَّل أي وسائط
     * إطلاقاً — 40ث بلا التقاط (قياس لوغ v10: Rpmshare فشل 8/8).
     * النداء المباشر على الواجهة نفسها يعمل من الجهاز فوراً.
     */
    private suspend fun resolveRpmFamily(embed: String, referer: String): ResolvedLink {
        val origin = runCatching {
            val u = URI(embed)
            "${u.scheme}://${u.host}"
        }.getOrNull() ?: throw IllegalStateException("رابط سيرفر تالف — جرّب سيرفراً آخر")
        val id = embed.substringAfter('#', "").substringBefore('&').trim()
        if (id.length < 3) {
            throw IllegalStateException("رابط عائلة rpm بلا معرّف — جرّب سيرفراً آخر")
        }
        // 1) النداء المجرد (يعمل مباشرة على strp2p/uns.bio)
        // 2) الشكل الموّسع w/h/r الذي يرسله لاعب rpmplay الجديد
        val refHost = runCatching { URI(referer).host }.getOrNull().orEmpty()
        val candidates = listOf(
            "$origin/api/v1/video?id=$id",
            "$origin/api/v1/video?id=$id&w=1280&h=720&" +
                (if (refHost.isNotBlank()) "r=$refHost" else "r=")
        )
        var body: String? = null
        for (u in candidates) {
            val r = runCatching { Http.fetch(u, referer = "$origin/") }.getOrNull()
            if (r != null && r.isOk) {
                val t = r.body.trim()
                // الرد الناجح هيكس خالص؛ رسائل الخطأ JSON نصي مقروء
                if (t.isNotEmpty() && !t.startsWith("{") && t.matches(Regex("[0-9a-fA-F]{64,}"))) {
                    body = t
                    break
                }
            }
        }
        if (body == null) {
            // ★ v43 — فشل سريع لـ rpmplay.me فقط: قياس مختبري 2026-10-22
            //   (معرّف حقيقي #lrk9tb من مرايا lodynet) + قياس v31 من ثلاث
            //   شبكات مستقلة: نداء الفيديو يرد 400 «player is not recognized»
            //   للجميع — المشغّل الجديد (P2P: swarmId/torrentTrackers/__pk)
            //   يبني توكن جلسة من JS خاص به لا يمكن استنساخه ساكنياً؛
            //   وحرق 25ث في متصفح خفي لا يقطف شيئاً. مرايا الجودة نفسها
            //   (StreamHG/Lulu/VidHide/strp2p/uns.bio) حية ومقيسة.
            if (rpmOriginIsHardened(origin)) {
                throw IllegalStateException(
                    "سيرفر rpmplay يتطلب مشغّله الخاص الآن — جرّب سيرفراً آخر للجودة نفسها"
                )
            }
            // ★ v31 — واجهة /api/v1/info?id= تعمل مجرداً من كل الشبكات
            //   وترد هيكساً ببيانات المقطع — نفحصها أولاً للتأكد أن
            //   المقطع حي، ثم محاولة أخيرة بالمتصفح الدائم (سياق
            //   الجهاز الحقيقي قد يختلف عن القياس) قبل الاستسلام
            val infoAlive = runCatching {
                val info = Http.fetch("$origin/api/v1/info?id=$id", referer = "$origin/")
                info.isOk && info.body.trim().matches(Regex("[0-9a-fA-F]{64,}"))
            }.getOrDefault(false)
            if (infoAlive) {
                val grabbed = runCatching {
                    val g = WebViewPlayerSource.grabSource(
                        AppContext.instance, embed, referer,
                        timeoutMs = 25_000L
                    )
                    webViewLinkWithWorkingReferer(g, embed, referer)
                }.getOrNull()
                if (grabbed != null) return grabbed
                throw IllegalStateException(
                    "سيرفر rpmplay غيّر بروتوكوله حديثاً — جرّب مرايا أخرى للجودة نفسها"
                )
            }
            throw IllegalStateException(
                "هذا المقطع غير متاح على rpmplay حالياً — جرّب مرايا أخرى للجودة نفسها"
            )
        }
        val json = runCatching { JSONObject(decryptRpmHex(body)) }.getOrNull()
            ?: throw IllegalStateException("تعذر فك تشفير بيانات المشغل — جرّب سيرفراً آخر")
        val msg = json.optString("message").lowercase()
        if (msg.contains("not found") || msg.contains("deleted") || msg.contains("not recognized")) {
            throw IllegalStateException("هذا المقطع محذوف من المزود — جرّب سيرفراً آخر")
        }
        // الأولوية المقيسة: cfNative (نفس الأصل + توكن k/kx داخل الرابط)
        val url = json.optString("cfNative").takeIf { it.startsWith("http") }
            ?: json.optString("cf").takeIf { it.startsWith("http") }
            ?: json.optString("source").takeIf { it.startsWith("http") }
            // ★ v31 — حمولات العائلة تختلف جغرافياً: أي رابط وسائط تحت
            //   أي اسم حقل جديد يُقبل بدل الرفض (قياس 2026-10-20)
            ?: UpnsPayload.deepMediaLink(json)
            ?: throw IllegalStateException("لا توجد روابط تشغيل لهذا السيرفر — جرّب سيرفراً آخر")
        // عمر التوكن kx من الرد نفسه (نفس نمط مشغل توك توك المُقاس)
        val ttl = json.optJSONObject("pk")?.optLong("kx", 0L)?.let { kx ->
            (kx - System.currentTimeMillis() / 1000).coerceIn(60L, 14400L)
        } ?: 10800L
        return ResolvedLink(
            url = url,
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                "Referer" to "$origin/"
            ),
            mediaKind = if (url.contains(".m3u8")) com.orcagold.core.data.MediaKind.HLS
                        else com.orcagold.core.data.MediaKind.MP4,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }

    /** فك هيكس AES-128-CBC لعائلة rpm — نفس مفتاح upns (قياس مشترك 2026-10-15) */
    private fun decryptRpmHex(hex: String): String = runCatching {
        val key = SecretKeySpec("kiemtienmua911ca".toByteArray(Charsets.UTF_8), "AES")
        val iv = IvParameterSpec("1234567890oiuytr".toByteArray(Charsets.UTF_8))
        val data = ByteArray(hex.length / 2) {
            hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, key, iv)
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrThrow()

    /**
     * v2.3.1 — مسار VIDZY الجديد:
     *  1) فك التشفير بالمعادلة الجديدة (H + BC)
     *  2) فحص حيوي للرابط عبر OkHttp — فإن قبل المضيف نلعب
     *     مباشرة في ExoPlayer
     *  3) إن رُفض → استثناء (تجاوز للسيرفر التالي) — v2.3.3
     *
     * v2.3.3 — عائلة fsvid (سيرفر F بفرنش ستريم) صفحاتها packer:
     *  نفك الحزمة أولاً ثم نطبّق نفس فك XOR (نفس معادلة فيدزي
     *  تماماً — مُقاس حياً على fsvid.lol: حلقة HLS فرنسية متعددة
     *  المسارات، والـCDN يقبل أي عميل بلا فحص بصمة)
     */
    private suspend fun resolveVidzy(embed: String, referer: String, preloaded: String? = null): ResolvedLink {
        val raw = preloaded ?: Http.fetchWithRetry(embed, referer).body
        // fsvid وأخواتها تحمل اللافتة داخل حزمة packer
        val page = if (PackerUnpacker.isPacked(raw)) {
            PackerUnpacker.unpackAll(raw) ?: raw
        } else raw
        val host = runCatching { URI(embed).let { "${it.scheme}://${it.host}" } }.getOrDefault("https://vidzy.cc")
        val decoded = VidzyDecoder.decode(embed, page)

        if (decoded != null) {
            // فحص حيوي سريع — هل يقبل مضيف الوسائط طلب OkHttp؟
            val alive = runCatching { Http.probeAlive(decoded, "$host/") }.getOrDefault(false)
                        if (alive) {
                // مرجع البث الذي يقبله المضيف: جذر فيدزي وليس الموقع الضامن
                return JwPlayerExtractor.toLink(decoded, "$host/")
            }
            throw IllegalStateException("هذا السيرفر (vidzy) يرفض التشغيل المباشر من شبكتك — جرّب سيرفراً آخر")
        }
        throw IllegalStateException("تعذر فك تشفير vidzy — قد يكون السيرفر مزدحماً")
    }

    /**
     * v2.3.1 — مسار DOOD المحدّث:
     *  البروتوكول القديم (pass_md5) إن وُجد في الصفحة كما هو.
     *  أما صفحات dood الجديدة فتحمل جدار Cloudflare Turnstile ولا يوجد
     *  بها pass_md5 أصلاً — v2.3.3: نرمي استثناء (تجاوز للسيرفر التالي)
     *  بدل مشغل WebView.
     */
    private suspend fun resolveDood(embed: String, referer: String): ResolvedLink {
        val direct = try {
            DoodResolver.resolve(embed, referer)
        } catch (e: IllegalStateException) {
            // ★ v53 — رسائل الموزّع الصادقة تمر كما هي (المقطع محذوف/غير
            //   متوفر — قياس 2026-10-28) ولا تُلغق بعبارة الجدار العامة
            throw e
        } catch (e: Exception) {
            null
        }
        if (direct != null && runCatching { Http.probeAlive(direct.url, direct.headers["Referer"]) }.getOrDefault(false)) {
            return direct
        }
        throw IllegalStateException("سيرفر Dood محمي بجدار تحقق — جرّب سيرفراً آخر")
    }

    /**
     * ★ v2.3.8 — StreamHG عبر الخلفية الحقيقية:
     * النطاق الأمامي (hgcloud.to…) صفحته قشرة JS — نمسك الخلفية مباشرة
     * (audinifer.com…) بنفس المسار، صفحتها packer تحمل links{"hls2":"…m3u8",
     * "hls3":"…master.txt"}. نفك الحزمة ونرشّح المرشحين بالفحص الحيوي
     * (hls2 أولاً — قياس: حي دائماً؛ hls3 ميّت غالباً) ونعيد أول حي.
     */
    private suspend fun resolveStreamHg(embedUrl: String, referer: String?): ResolvedLink {
        val host = runCatching { URI(embedUrl).host?.lowercase() }.getOrNull().orEmpty()
        val backend = streamHgBackends[host]
            ?: throw IllegalStateException("سيرفر احتياطي غير معروف — جرّب سيرفراً آخر")
        val path = embedUrl.substringAfter(host) // /e/{id}
        val page = Http.fetch(backend + path, referer = referer).body
        if (page.length < 200) {
            throw IllegalStateException("تعذر جلب صفحة السيرفر الاحتياطي — جرّب سيرفراً آخر")
        }
        val unpacked = PackerUnpacker.unpackAll(page)
            ?: throw IllegalStateException("تعذر فك صفحة السيرفر الاحتياطي — جرّب سيرفراً آخر")
        // مرشحو كائن links — أفضيلة hls2 (m3u8 حقيقي قياساً) ثم hls3
        val links = Regex(""""(hls\d)"\s*:\s*"(https?://[^"]+)"""")
            .findAll(unpacked).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val candidates = (
            links.filter { it.first == "hls2" }.map { it.second } +
                links.filter { it.first == "hls3" }.map { it.second } +
                links.map { it.second }
            ).distinct()
        // ★★★ v1.0.0 — فحص السلسلة الكاملة لا master فقط: قياس لوغ الجهاز
        //   (HGCloud من فايف تي في: «الطبقة: القطع 403» 3/4 جولات): master
        //   يقبل العاري فيمرّ probeAlive ثم القطع نفسها 403 على حواف
        //   المستخدم — أول (رابط، مرجع) يعمل «كاملاً» (master→قائمة→قطعة
        //   كما سيشغّله المشغل حرفياً) يفوز، فلا انفصال بين الفحص والتشغيل.
        //   هكذا نجح hls2 عارياً وhls3 بمرجع الخلفية في القياس الحي.
        for (u in candidates) {
            if (Http.probeMediaChain(u, emptyMap()).ok) {
                return JwPlayerExtractor.toLink(u, referer = null) // السلسلة كاملة تعمل عارياً
            }
            if (Http.probeMediaChain(u, mapOf("Referer" to backend)).ok) {
                return JwPlayerExtractor.toLink(u, referer = backend)
            }
            // توافق أوسع: رابط غير HLS قد يفشل بالسلسلة ويعمل بفحص البايت
            if (Http.probeAlive(u, null)) {
                return JwPlayerExtractor.toLink(u, referer = null)
            }
            if (Http.probeAlive(u, backend)) {
                return JwPlayerExtractor.toLink(u, referer = backend)
            }
        }
        // لا حيّ من links — ملاذ grabMediaUrl العام
        val fallback = JwPlayerExtractor.grabMediaUrl(unpacked)
            ?: throw IllegalStateException("لا روابط حية في السيرفر الاحتياطي — جرّب سيرفراً آخر")
                return JwPlayerExtractor.toLink(fallback, referer = null)
    }

    /**
     * ★★★ v79 — أُعيدت كتابته بالكامل من قياس مخبري مباشر (2026-11-08،
     * مصفوفة 6 اتصالات جديدة لكل تركيبة على عائلة Voe/cloudwindow-route):
     *   · الرفض 403 عشوائي على مستوى «الاتصال» (~30% لكل اتصال TCP/TLS
     *     جديد) ولا صلة له بالمرجع/الأصل/الهوية إطلاقاً — مرجع الإعلان
     *     نفسه مرّ 4/6! — فاختيار المرجع بالتجربة (5 مرشحين × فحوص)
     *     كان يطارد شبحاً ويشعل عاصفة الطلبات التي تحرق IP المستخدم
     *     (سجل المستخدم 78: 40 ثانية رفض كامل 100% بعد العاصفة).
     *   · المتصفح الحقيقي يرسل للوسائط العابرة للنطاقات مرجع «الأصل
     *     فقط» (strict-origin-when-cross-origin — قياس playwright:
     *     Referer: https://shannoncoldalready.com/ حرفياً) ولا يرسل
     *     Origin أبداً — فترويسة Origin المضافة في v77 حُذفت.
     *   · الرابط الذي جلبته الصفحة نفسها بـ2xx (webViewVerified) لا
     *     يُفحص إطلاقاً: الصفحة نفسها هي الفحص، وأي فحص OkHttp إضافي
     *     = اتصالات جديدة على نفس الCDN = تغذية لحاجب المعدل.
     * الآن: مرجع واحد صادق (أصل صفحة المشغل، مرشّح إعلانياً) + هوية
     * WebView نفسها — صفر فحوص داخل الموزّع، والتحقق مسؤولية المشغل
     * (البداية الذكية/درع الاتصالات) للروابط غير المتحققة فقط.
     */
    private fun webViewLinkWithWorkingReferer(
        g: WebViewPlayerSource.GrabbedSource,
        embedUrl: String,
        @Suppress("UNUSED_PARAMETER") sourceReferer: String?
    ): ResolvedLink {
        // مرجع الأصل الصافي لصفحة المشغل الفعلية — لا الرابط الكامل أبداً
        //   (المتصفح لا يرسله للوسائط العابرة) ولا مرجعاً إعلانياً (قياس
        //   سجل 78: phruk/id5-sync تسللا كمراجع فحُجب الCDN 403)
        val pageOrigin = g.pageUrl?.let { p -> originOf(p) }
            ?.takeIf { !JwPlayerExtractor.isAdLink(it) }
        // هوية WebView نفسها التي جلبت الرابط — لا هوية سطح المكتب
        //   العامة (قياس: الهوية غير مثبتة على التوكن، لكن مطابقة هوية
        //   الصفحة = طلب لا يتميز عن طلب المشغل داخل الصفحة نفسها)
        val extraHeaders = buildMap<String, String> {
            g.pageUa?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
        }
        val link = JwPlayerExtractor.toLink(g.url, pageOrigin, extraHeaders)
        // ★★★ V1.0.106 — وسم «ملتقط من صفحة الموقع»: مهلة فحص السلسلة
        //   عنده لا رفض (ملف mkv كبير على خط بطيء) — يُشغَّل كما هو
        return link.copy(probeVerified = g.webViewVerified, grabbedViaWebView = true)
    }

    /** ★★★ V1.0.106 — تدوير زر البداية عند إعادة حل صفحة فينكس نفسها:
     *  سلسلة النقر تبدأ دائماً من الزر 2، فكانت كل إعادة حل (بعد رفض
     *  فحصٍ أو فشل) تعيد النقر على السيرفر نفسه حرفياً. الآن: كل إعادة
     *  حل لنفس الصفحة خلال 3 دقائق تبدأ من الزر الذي يليه (2 ← 3 ← 4…)
     *  فتُجرَّب سيرفرات مختلفة فعلاً (6 من سيرفرات فينكس حيّة 206) */
    private val phoenixRepeat = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()

    private fun phoenixStartIdx(embed: String): Int {
        val now = System.currentTimeMillis()
        val prev = phoenixRepeat[embed]
        val n = if (prev != null && now - prev.second < 180_000L) prev.first + 1 else 0
        if (phoenixRepeat.size > 60) phoenixRepeat.clear()
        phoenixRepeat[embed] = n to now
        return 1 + n.coerceAtMost(5)
    }

    /** ★ v77 — أصل الرابط (scheme://host) لترويسة مرجع الأصل كالمتصفح
     *   ★ v79 — صار مرجع التشغيل الوحيد للروابط الملتقطة من WebView
     *   (يُعاد بلا “/” لاحقاً في originOf نفسه) */
    private fun originOf(ref: String): String? = runCatching {
        val u = URI(ref)
        (u.scheme ?: "https") + "://" + u.host + "/"
    }.getOrNull()

    /** عائلة packer: تحميل الصفحة → فك الطبقات → استخراج رابط المشغل
     *  ★ v2.3.6 — ثلاثة اكتشافات جوهرية من سجل جهاز حقيقي:
     *   1) vidmoly يحمل إعداد المشغل نصاً خاماً حتى مع وجود حزم — فحص
     *      sources الخام يجب أن يجري «دائماً» لا فقط عند غياب الحزم
     *      (البوابة القديمة كانت تتخطاه فور رؤية أي حزمة إعلانية!).
     *   2) الصفحة قد تحمل عدة كتل حزم (إعلان + مشغل) — نفكها كلها.
     *   3) بوابات الإعلانات (listeamed) تعيد توجيهاً لروابط http عادية —
     *      OkHttp يرمي CLEARTEXT فنحوّلها لرسالة عربية واضحة.
     *
     *  ★ v2.3.8 — من سجل جهاز v2.3.7:
     *   4) صفحات القشور SPA (Byse) وحاملات reCAPTCHA (Mixdrop الجديد)
     *      بلا أي رابط وسائط — فشل فوري برسالة واضحة بدل 3 محاولات × تأخير.
     *   5) مرايا vidhide/earnvids تُخرج عدة مرشحين (hls2/hls3) ومضيفوها
     *      يتبدلون مع كل تحميل وكثير منهم 502 — نفحص المرشحين حيوياً
     *      ونعيد أول حي، وإلا أعدنا الجلب (مضيفو CDN جدد) في الجولة التالية. */
    suspend fun resolvePacker(embedUrl: String, referer: String, preloaded: String? = null): ResolvedLink {
        var lastErr: Exception? = null
        var sawChallenge = false
        var webviewTried = false
        // ★ v1.0.0 — تشخيص صادق: روابط اكتُشفت فعلاً لكن المزود يحجبها
        //   (قياس vidspeed على حواف eco الميتة: الروابط تُستخرج سليمة ثم
        //   403 من كل الشبكات حتى متصفح حقيقي — عطل من جهة الموقع نفسه)
        var sawDeadCandidates = false
        var lastBody: String? = null
        // ★ v2.1.0 — صفحة قشرة حاولنا إنقاذها وفشل: القشرة حتمية (نفس
        //   الصفحة كل جولة) فلا معنى لجولات بعدها — قياس ميكس دروب الجديد
        //   وتكتوك: 3 جولات × 37ث كانت تحرق الميزانية فتنهيها مهلة الطبيب
        //   50ث قبل رسالتنا الصادقة أصلاً (ظهرت «فشل حل الرابط» بعد دقيقة
        //   انتظار بلا تفسير)
        var sawShell = false
        // ★ v2.0.0 — سقف جولات «المرشحون موتى جميعاً»: جولتان فقط
        //   (الجولة الثانية بصفحة جديدة قد تحمل مضيفي CDN جدداً) ثم
        //   خطأ صادق فوري — قياس Streamp2p من تكتوك: 3 جولات × (جلب +
        //   فحصين × 8ث) كانت تتجاوز مهلة الطبيب 50ث فيظهر «فشل حل الرابط»
        //   بعد دقيقة انتظار بينما الحقيقة كانت «مزود محجوب» خلال ~35ث
        var deadRounds = 0
        for (round in 0 until 3) {
            if (deadRounds >= 2) break
            try {
                // بعض المضيفين يرفضون المرجع الأجنبي — نجرّب به ثم بدونه
                // ★★★ v125 (سجل s36q1li — تضمينات فايف تي في): مضيفو
                //   التضمين (71stream.one وult4vid.one) يصدّون الطلبات
                //   غير الإطارية — المتصفح الحقيقي يحمّل صفحات التضمين
                //   داخل iframe فقط فيرسل Sec-Fetch-Dest: iframe — فالجولة
                //   الأولى كما كانت، والجولات التالية بهوية طلب إطارية
                val fetched = preloaded?.let {
                    com.orcagold.core.net.FetchResult(200, it, embedUrl)
                } ?: Http.fetch(
                    embedUrl,
                    referer = if (round < 2) referer else null,
                    extraHeaders = if (round >= 1) mapOf(
                        "Sec-Fetch-Dest" to "iframe",
                        "Sec-Fetch-Mode" to "navigate",
                        "Sec-Fetch-Site" to "cross-site",
                        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                    ) else emptyMap()
                )
                // ★ v53 — رابط ميت 404/410 يُقال باسمه فوراً (قياس voe.sx
                //   لفيلم Nightborn من لوغ بناء 52: رد 404 بصفحة 118KB —
                //   كانت تحرق 40ث في إنقاذ WebView ثم «فك حزمة فشل»)
                if (!fetched.isOk && (fetched.code == 404 || fetched.code == 410)) {
                    throw IllegalStateException(
                        "هذا المقطع محذوف من مضيف السيرفر (انتهت صلاحيته) — جرّب سيرفراً آخر أو عملاً آخر"
                    )
                }
                var body = fetched.body
                lastBody = body
                // ★★★ v90 — منارة تتبع شبه فارغة (قياس witanime عبر
                //   wingsmob.com/23?uuid=… برد 1B): ليست صفحة مشغل أبداً —
                //   فشل فوري صادق بدل جولات وإنقاذ متصفح عديمة الجدوى
                if (fetched.isOk && body.length < 200) {
                    throw IllegalStateException(
                        "رابط شبه فارغ (منارة تتبع) — جرّب سيرفراً آخر"
                    )
                }
                // ★★★ v91 — سكربت تتبع خام وليس صفحة مشغل (قياس مباشر
                //   2026-11-09: wingsmob.com/20 يرد Content-Type:
                //   application/javascript — سكربت بصمة FingerprintJS بحجم
                //   39KB يبدأ بـ(function(){ ولا يحمل أي وسم HTML ولا
                //   علامة مشغل): فشل فوري صادق بدل 24-30 ثانية من فك
                //   الحزم والإنقاذ بالمتصفح ثم «فشل فك حزمة المشغل»
                //   المضللة — كل سيرفرات witanime الوهمية كانت كذلك)
                if (looksLikeRawJsFile(body)) {
                    throw IllegalStateException(
                        "هذا الرابط سكربت تتبع/بصمة وليس صفحة مشغل فيديو — جرّب سيرفراً آخر"
                    )
                }
                // ★★★ V1.0.87 — سجل stjge73 (شاهد فور يو): سيرفر 1
                //   (anafast.online) جلب 200 بحجم 42.8KB لكنها صفحة
                //   دومين موقوف/معروض للبيع (abovedomains forsale) — لا
                //   مشغل فيها أصلاً؛ أحرقت resolvePacker ثلاث جولات فك
                //   حزم + إنقاذ متصفح 40ث لكل جولة (~90ث مجموعاً) ثم
                //   رسالة «فشل فك حزمة المشغل — قد يكون السيرفر
                //   مزدحماً» المضللة. نفس مصاب albaplayer (sedoparking —
                //   اكتشافه كان صحيحاً هناك). القاعدة: صفحة بيع دومين
                //   بلا أي علامة مشغل = فشل فوري صادق باسم الحقيقة
                //   (المضيف ساقط من الموقع نفسه — لا سبيل لتشغيله).
                if (isParkedDomainPage(body)) {
                    throw IllegalStateException(
                        "مضيف هذا السيرفر سقط وظهر مكانه إعلان بيع الدومين — لا يوجد مشغل أصلاً؛ جرّب سيرفراً آخر أو مصدراً آخر"
                    )
                }
                // ★ v1.0.0 — كشف صفحات حجب Cloudflare (Attention Required /
                //   Just a moment — قياس ult4vid/71stream من فايف تي في: 403
                //   بصفحة حجب 4.5KB تُبتلع كأنها صفحة بلا روابط!):
                //   إنقاذ واحد عبر WebView الخفي (يثبّت كوكيز cf_clearance
                //   ثم تعمل الجولات التالية مباشرة) — وإلا رسالة صادقة
                // ★★★ v125 (سجل s36q1li — 71stream وult4vid من فايف تي في):
                //   الصدّ نفسه صار يرد بجسد شبه فارغ (9 بايت «Forbidden»)
                //   لا يطابق كواشف صفحات التحدي فيمرّ دون إنقاذ — فوسّع
                //   الشرط: أي 403 بلا صفحة حقيقية (< 250 حرفاً) = منع حافة
                //   صريح يستجيب للمتصفح الحقيقي وحده → نفس الإنقاذ الوحيد
                if (Http.isChallenge(body) ||
                    (!fetched.isOk && fetched.code == 403 && body.length < 250)
                ) {
                    sawChallenge = true
                    if (!webviewTried) {
                        webviewTried = true
                        // ★ v2.0.0 — 30ث كانت تقطع الإنقاذ في منتصفه: ميزانية
                        //   تحدي WebViewFetch نفسها 26 محاولة × 1.5ث ≈ 39ث —
                        //   قياس updown.icu من توب سينما (3/3 فشل بمهلة المتصفح
                        //   قبل نفاد ميزانية الحل) — الآن 45ث تمنح التحدي فرصته
                        val viaWv = runCatching {
                            WebViewFetch.fetch(AppContext.instance, embedUrl, timeoutMs = 45_000L)
                        }.getOrNull()
                        if (viaWv != null && viaWv.length > 500 && !Http.isChallenge(viaWv)) {
                            body = viaWv
                        }
                    }
                }
                if (body.length > 200) {
                    // ★ v52 → ★★★ v90 — كشف صفحات «الملف محذوف/منتهي»:
                    //   كان شرط الطول < 2500 يعطل الكشف على الصفحات الكبيرة
                    //   (قياس mp4upload الميت يرد 12KB بصفحة تنزيل كاملة) —
                    //   الآن أي طول بشرط خلوّ الصفحة من علامات مشغل حقيقية
                    val hasPlayerMarker = body.contains(".m3u8") ||
                        Regex("""https?://[^\s\"'<>]+\.(mp4|mkv)""").containsMatchIn(body) ||
                        PackerUnpacker.isPacked(body) ||
                        body.contains("jwplayer") || body.contains("videojs") ||
                        body.contains("<video")
                    if (!hasPlayerMarker && (
                                body.contains("File is no longer available") ||
                                body.contains("has been deleted") ||
                                body.contains("file was deleted") ||
                                body.contains("File Not Found") ||
                                body.contains("File was deleted")
                            )
                    ) {
                        throw IllegalStateException(
                            "هذا المقطع محذوف من مضيف السيرفر (انتهت صلاحيته) — جرّب سيرفراً آخر أو عملاً آخر"
                        )
                    }
                    // (0) ★ v2.3.8 — فشل فوري لصفحات القشور التي لا تحمل أي رابط أصلاً
                    //     ★ v1.1.1 — مسار إنقاذ جديد: قشور Byse/SPA (وسيقود Voe) تُنقد
                    //     عبر WebView خفي يلتقط رابط الوسائط من حركة الشبكة أو من
                    //     jwplayer — بدل رسالة الفشل مباشرة (طلب المستخدم: كسر
                    //     تشفير هذه السيرفرات) — يستثنى جدار reCAPTCHA فقط
                    if (isBrowserOnlyShell(body, embedUrl)) {
                        if (!isRecaptchaWall(body)) {
                            try {
                                // ★ v2.1.0 — مهلة الإنقاذ 35→40ث (نفس مستوى مسار
                                //   WEBVIEW — قياس ميكس دروب: الالتقاط يحتاج كامل الميزانية)
                                val grabbed = WebViewPlayerSource.grabSource(
                                    AppContext.instance, embedUrl, referer,
                                    timeoutMs = 40_000L
                                )
                                return webViewLinkWithWorkingReferer(grabbed, embedUrl, referer)
                            } catch (e: Exception) {
                                lastErr = e
                            }
                        }
                        // ★ v2.1.0 — فشل الإنقاذ: خطأ صادق فوري (لا جولات إضافية
                        //   ولا إنقاذ أخير يعيد نفس المحاولة التي فشلت للتو)
                        sawShell = true
                        break
                    }
                    // (1) مصادر jwplayer/videojs صريحة نصاً — دائماً أولاً (vidmoly!)
                    //   ★ v44: كل المطابقات وأول رابط نظيف فقط — كان أول
                    //   مصدر فيها قد يكون إعلاناً قصيراً فيُشغّل مكان العمل
                    //   ★ v53: مفتاح src (عائلة videojs — فيدزي وأخواتها)
                    //   بجانب file (jwplayer)
                    Regex("""sources\s*:\s*\[\s*\{\s*["']?(?:file|src)["']?\s*:\s*["'](https?://[^"']+)""")
                        .findAll(body).map { it.groupValues[1] }
                        .firstOrNull {
                            !JwPlayerExtractor.isAdLink(it) && !JwPlayerExtractor.isDecoy(it)
                        }?.let { m ->
                            return JwPlayerExtractor.toLink(m, embedUrl)
                        }
                    // (2) عام: file:"رابط وسائط" (مفتاح مقتبس أو عارٍ — قيمة بأي اقتباس)
                    //   ★ v44: كل المطابقات وأول رابط نظيف (كالنمط 1 —
                    //   أول مطابقة إعلانية لم تعد تُشغّل مكان العمل)
                    Regex(""""?file"?\s*[:=]\s*["']?(https?://[^\s"'<>]+\.(?:m3u8|mp4|mkv)[^\s"'<>]*)""")
                        .findAll(body).map { it.groupValues[1] }
                        .firstOrNull { !JwPlayerExtractor.isAdLink(it) }?.let { m ->
                            return JwPlayerExtractor.toLink(m, embedUrl)
                        }
                    // (3) فك «كل» كتل الحزم (إعلان + مشغل) والبحث في المجموع
                    val combined = PackerUnpacker.unpackAllBlocks(body)
                    if (combined != null) {
                        // ★ v2.3.8 — كل مرشحي الروابط مع فحص حيوي عند تعددها
                        // ★ v1.1.2 — فحص واعٍ بالمرجع (إصلاح موت مصدر لاروزا):
                        //   قياس حي 2026-10-11 — عائلة okhd/okprimeone تقبل
                        //   رابط HLS فقط بمرجع صفحة التضمين نفسها؛ الفحص الأعمى
                        //   بلا مرجع كان يعلن كل المرشحين الحيين «موتى» فمات
                        //   المصدر كاملاً بعد أن كان يعمل في v1.1.0.
                        //   القاعدة: المرشح يفحص عارياً أولاً (upns وأخواتها
                        //   ترفض المرجع الأجنبي) ثم بمرجع التضمين — والفائز
                        //   يحمل المرجع الذي نجح به حصراً (اتساق الفحص والتشغيل).
                        val candidates = mediaCandidates(combined)
                        if (candidates.isNotEmpty()) {
                            var alive: String? = null
                            var aliveReferer: String? = null
                            // ★★★ V1.0.33 — مرجع أصل صفحة المشغل الثالث:
                            //   قياس برستيج/hdup400 (2026-11-16): البث يعمل
                            //   حصرياً بمرجس1.hdup400.com (embedUrl نفسه أو
                            //   جذره) ويرفض عارياً ويرفض مرجع الموقع الضامن
                            //   403 — المرشحون هنا يُفحصون بالثلاثة والفائز
                            //   يحمل مرجعه الحصري (نفس اتساق v1.1.2)
                            val embedOrigin = runCatching {
                                val uu = URI(embedUrl)
                                "${uu.scheme}://${uu.host}/"
                            }.getOrNull()
                            for (u in candidates) {
                                if (Http.probeAlive(u, null)) {
                                    alive = u; aliveReferer = null; break
                                }
                                if (Http.probeAlive(u, embedOrigin)) {
                                    alive = u; aliveReferer = embedOrigin; break
                                }
                                if (Http.probeAlive(u, embedUrl)) {
                                    alive = u; aliveReferer = embedUrl; break
                                }
                            }
                            if (alive != null) {
                                return JwPlayerExtractor.toLink(alive, aliveReferer)
                            }
                            // الروابط موجودة لكن كلها ميتة → عطل من جهة المزود
                            sawDeadCandidates = true
                            deadRounds++
                            // كلهم معطلون فعلاً → الجولة التالية بصفحة جديدة (مضيفون جدد)
                        } else {
                            JwPlayerExtractor.grabMediaUrl(combined)?.let { url ->
                                return JwPlayerExtractor.toLink(url, embedUrl)
                            }
                        }
                    }
                    // (4) ملاذ أخير: أول m3u8 نظيف في الصفحة الخام
                    Regex("""["'(=\s:](https?://[^\s"'<>)]+\.m3u8[^\s"'<>)]*)""")
                        .findAll(body).map { it.groupValues[1] }
                        .firstOrNull { !JwPlayerExtractor.isAdLink(it) && !JwPlayerExtractor.isDecoy(it) }
                        ?.let { return JwPlayerExtractor.toLink(it, embedUrl) }
                }
                // ★★★ v90 — صفحة ثابتة سليمة جُلبت ولم تحمل أي مرشح
                //   وسائط: إعادة جلبها مرتين إضافيتين لا تغيّر شيئاً (قياس
                //   سجل witanime: 3 جلبات متطابقة لكل مضيف = ~3ث ضائعة
                //   قبل الإنقاذ) — انكسر للإنقاذ الشامل بميزانيته الكاملة.
                //   المرشحون الموتى (deadRounds) يبقون بجولاتهم (مضيفو CDN
                //   يتبدلون بين الجلبات).
                if (fetched.isOk && !Http.isChallenge(body) && !sawDeadCandidates) break
            } catch (e: Exception) {
                lastErr = e
            }
            delay(900L)
        }
        // ★ v2.1.0 — قشرة فشل إنقاذها: رسالة فورية قبل أي محاولة أخرى
        if (sawShell) {
            throw IllegalStateException(shellErrorMessage(embedUrl))
        }
        // ★★★ v1.0.0 — إنقاذ أخير شامل: صفحات المشغلات المحضة JS (قياس
        //   71stream/ult4vid من فايف تي في: تُحمّل 200 من جهاز المستخدم لكن
        //   بلا أي رابط وسائط في HTML الخام — تُبنى بالجافاسكربت فقط):
        //   المتصفح الخفي الحقيقي ينفذها ويلتقط رابط الوسائط من حركة
        //   الشبكة مباشرة. يُتخطى إذا كانت الروابط اكتُشفت لكن المزود
        //   يحجبها (لا ينقذها متصفح — عطل الموقع نفسه) أو جدار reCAPTCHA
        //   بشري (لا يُحل آلياً أبداً)
        //   ★ v2.0.0 — الفحص الصارم (عنصر واجهة فعلي) لا مجرد كلمة
        //   recaptcha في السكربتات — صفحات ميكس دروب كلها تحمل السكربت
        //   العادي فكان الإنقاذ الأخير يُتخطى زوراً
        if (!sawDeadCandidates && lastBody?.let { isRecaptchaWall(it) } != true) {
            runCatching {
                val grabbed = WebViewPlayerSource.grabSource(
                    AppContext.instance, embedUrl, referer,
                    timeoutMs = 40_000L
                )
                webViewLinkWithWorkingReferer(grabbed, embedUrl, referer)
            }.getOrNull()?.let { return it }
        }
        val msg = lastErr?.message ?: "فشل فك حزمة المشغل — قد يكون السيرفر مزدحماً"
        throw IllegalStateException(
            when {
                msg.contains("CLEARTEXT") -> "سيرفر معطل يوجّه لإعلان — جرّب سيرفرا آخر"
                // ★ v1.0.0 — الحجب الحقيقي يُقال باسمه (كان يظهر كـ«فشل فك حزمة»)
                sawChallenge -> "هذا السيرفر محجوب بحماية Cloudflare عن شبكتك — جرّب سيرفراً آخر"
                // ★ v1.0.0 — روابط اكتُشفت فعلاً لكن المزود يحجبها (قياس حواف
                //   vidspeed eco الميتة: 403 حتى من متصفح حقيقي كامل السياق)
                sawDeadCandidates -> "روابط الوسائط لهذا السيرفر محجوبة من المزود نفسه — جرّب سيرفراً آخر"
                else -> msg
            }
        )
    }

    /**
     * ★★★ V1.0.47 — يوتيوب embed (سجل snoem73 2026-11-19 سيما ناو):
     * صفحة التضمين سليمة 200 بـ156KB لكنها قشرة نظيفة — لا حزمة packer
     * ولا jwplayer ولا أي رابط وسائط في HTML الخام؛ المشغل يُبنى بالجافا
     * سكربت (base.js + innertube) فالروابط تظهر في حركة الشبكة فقط.
     * كان المصنِّف يوقعها PACKER (الافتراضي) فتحرق resolvePacker ثلاث
     * جولات فك حزم عبثية + إنقاذ متصفح 40ث ثم «فشل فك حزمة المشغل —
     * قد يكون السيرفر مزدحماً» المضللة بعد 30-38ث انتظار.
     *
     * المسار الجديد المباشر:
     *  (أ) متصفح خفي واحد بميزانية 22ث: يفتح صفحة التضمين نفسها، ينفذ
     *      سكربتها، ويلتقط رابط الوسائط (googlevideo) من حركة الشبكة
     *      فور ظهوره — التضمينات المسموح بها تعمل مباشرة هنا.
     *  (ب) إن لم يظهر أي رابط: يوتيوب يرفض تشغيل هذا الفيديو داخل
     *      المواقع (خطأ التضمين 152 الشائع في مقاطع القنوات الرسمية —
     *      قياس snoem73: إعلانات Paramount+ وPrime Video تركّبت سيرفر
     *      «1» في سيما ناو) — رسالة صادقة باسم الحقيقة خلال ثوانٍ
     *      لا «فشل فك حزمة» بلا معنى بعد 38ث صمت.
     */
    private suspend fun resolveYouTubeEmbed(embedUrl: String, referer: String): ResolvedLink {
        // معرّف الفيديو من المسار — للسجل فقط (صفحة التضمين تكفي للمتصفح)
        val vid = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
        Diag.i(Diag.Cat.VIDEO, Diag.siteForUrl(embedUrl) ?: "all",
            "مسار يوتيوب المخصص: متصفح خفي واحد يلتقط الوسائط من الشبكة",
            "رابط التضمين: $embedUrl · معرّف: $vid")
        val grabbed = runCatching {
            WebViewPlayerSource.grabSource(
                AppContext.instance, embedUrl, referer,
                // ★★★ v121 — 30ث: ركلات التشغيل (0ث/3ث/9ث) تحتاج مهلة
                //   أوسع — سجل الجهاز s1rbvid: 22ث انتهت قبل أن يهيئ مشغل
                //   يوتيوب نفسه أصلاً
                timeoutMs = 30_000L,
                options = WebViewPlayerSource.GrabOptions(diagSiteId = Diag.siteForUrl(embedUrl) ?: "youtube")
            )
        }.getOrNull()
        if (grabbed != null) {
            val u = grabbed.url
            // روابط googlevideo هي الثمار الحقيقية — أما أي شيء آخر التقطه
            // المتصفح فمريب (سكربتات إحصاء يوتيوب أو موارد الصفحة)
            if (u.contains("googlevideo.com") &&
                (u.contains(".mp4") || u.contains("videoplayback"))
            ) {
                return webViewLinkWithWorkingReferer(grabbed, embedUrl, referer)
            }
            Diag.w(Diag.Cat.VIDEO, Diag.siteForUrl(embedUrl) ?: "all",
                "التقط المتصفح رابطاً غير googlevideo — يُتجاهل",
                "الرابط: ${u.take(120)}")
        }
        throw IllegalStateException(
            "يوتيوب يمنع تشغيل هذا المقطع داخل التطبيقات (تضمين مقيَّد) — " +
                "شاهد المقطع على يوتيوب نفسه أو جرّب سيرفراً آخر للمصدر"
        )
    }

    /**
     * ★★★ v91 — هل الجسد ملف جافاسكربت خام وليس صفحة HTML؟
     * قياس مباشر 2026-11-09 (مصدر 35 witanime): سيرفرات «وهمية» حُصدت
     * من سجل الشبكة وهي في الحقيقة موارد تتبع — wingsmob.com/20 يرد
     * Content-Type: application/javascript (سكربت بصمة FingerprintJS
     * بحجم 39KB يبدأ بـ(function(){… وبلا أي وسم HTML) وwingsmob.com/1
     * كذلك (84.7KB). هذه ليست صفحات مشغل إطلاقاً: لا تُفك ولا تُنقذ —
     * فشل فوري صادق (~ثانية) بدل 24-30 ثانية ثم «فشل فك حزمة المشغل».
     * الحدّ محافظ: أي وسم HTML أو حزمة packer أو جسد JSON يُعفى.
     */
    private fun looksLikeRawJsFile(body: String): Boolean {
        if (body.length < 200) return false // المنارات الشبه فارغة لها كشفها الخاص
        if (body.contains("<html") || body.contains("<HTML") ||
            body.contains("<body") || body.contains("<!DOCTYPE") ||
            body.contains("<script") || body.contains("<iframe") ||
            body.contains("<div") || body.contains("<head")
        ) return false // صفحة HTML حقيقية (قد يكون مشغلها خالص JS داخلها)
        if (PackerUnpacker.isPacked(body)) return false // حزمة packer قابلة للفك
        val head = body.take(400).trim()
        return head.startsWith("(function") || head.startsWith("!function") ||
            head.startsWith("var ") || head.startsWith("window.") ||
            head.startsWith("(window") || head.startsWith("(()=>") ||
            head.startsWith("\"use strict\"") || head.startsWith("'use strict'") ||
            (head.startsWith("/*") && body.indexOf("(function", 0, ignoreCase = false) in 0..2000)
    }

    /** ★ v2.3.8 — هل الصفحة قشرة SPA/تحدي بلا أي رابط وسائط؟ */
    private fun isBrowserOnlyShell(body: String, embedUrl: String): Boolean {
        val host = runCatching { URI(embedUrl).host?.lowercase() }.getOrNull().orEmpty()
        // ★ v2.0.0 — Mixdrop: مشغّله الجديد (mxdrop.click) لا يضع
        //   رابط الوسائط في HTML الخام إطلاقاً — يبنيه جافاسكربت مشوّش
        //   عبر fetch وقت التشغيل. العلامة الحاسمة: لا حزمة packer ولا
        //   MDCore.wurl داخلياً. (قياس مختبري 2026-10-15: صفحات تعمل تحمل
        //   حزمة wurl، وصفحات لا تعمل بلا حزمة — وكلاهما يحمل سكربت
        //   recaptcha/api.js العادي في <head> فهو ليس دليل حجب!)
        if ((host.contains("mixdrop") || host.contains("mxdrop")) &&
            !PackerUnpacker.isPacked(body) && !body.contains("MDCore.wurl")
        ) return true
        // ★ v1.0.0 — بوابة انتظار دوّارة (kokoflix وأخواتها): إعادة تحميل
        //   آلية setTimeout(location.reload) بلا أي رابط وسائط — التوجيه
        //   النهائي يحدث عبر الخادم بعد فحوصات المتصفح فقط (قياس سيرفر E
        //   الفرنسي: فشل 4/4 جولات «فشل فك حزمة» على صفحة انتظار!)
        if (body.length < 9000 && body.contains("location.reload()") &&
            !PackerUnpacker.isPacked(body) && !body.contains(".m3u8")
        ) return true
        if (body.length > 3000) return false
        // قشرة SPA (Byse وأخواتها) — جذر فارغ وحزمة JS
        if (body.contains("""id="root"""") && body.contains(".js")) return true
        // ★ v1.0.0 — قشرة Vite SPA (rpmplay وأخواتها): module script من
        //   /assets/index-*.js وعنوان Loading — كل المحتوى يُبنى بالجافاسكربت
        if (body.contains("""type="module"""") && body.contains("/assets/index-")) return true
        // ★ v1.1.1 — واجهة Byse الرسمية (قياس حي: byseqekaho.com/e/{code})
        if (body.contains("Byse Frontend") || body.contains("video-embed-mode")) return true
        // قشرة StreamHG الأمامية (hgcloud/streamwish…) — تحميل main.js فقط
        if (body.contains("main.js") && body.contains("Loading")) return true
        // بوابة Voe — توجيه JS لنطاق متقلب
        if (body.contains("Redirecting") && body.contains("window.location.href")) return true
        return false
    }

    /** ★★★ V1.0.87 — صفحة دومين موقوف (parked/معروض للبيع)؟
     *  قياس stjge73 2026-11-23: anafast.online (سيرفر شاهد4يو) يرد
     *  200 بحجم 42.8KB لكنه إعلانات abovedomains «This domain may be
     *  for sale»؛ وw.aflamy.pro/albaplayer يرد صفحة sedoparking
     *  «Resources and Information». شرط الصدق المزدوج: بصمة موقّف
     *  معروفة + لا أي علامة مشغل (نفس hasPlayerMarker) — فلا نلمس
     *  مشغلاً سليماً يحمل كلمة sales في نص عادي مثلاً. */
    private fun isParkedDomainPage(body: String): Boolean {
        val low = body.lowercase()
        val fingerprint = low.contains("sedoparking") ||
            low.contains("abovedomains") ||
            low.contains("forsale.min.js") ||
            low.contains("may be for sale") ||
            low.contains("this domain is for sale") ||
            low.contains("domainmaybeforsale") ||
            low.contains("buy this domain") ||
            low.contains("resources and information.") ||
            low.contains("parked") && low.contains("domain") ||
            low.contains("bodis.com") ||
            low.contains("parkcrelore") ||
            low.contains("parklogic")
        if (!fingerprint) return false
        val hasPlayerMarker = body.contains(".m3u8") ||
            Regex("""https?://[^\s"'<>]+\.(mp4|mkv)""").containsMatchIn(body) ||
            PackerUnpacker.isPacked(body) ||
            body.contains("jwplayer") || body.contains("videojs") ||
            body.contains("<video")
        return !hasPlayerMarker
    }

    /** ★ v2.0.0 — جدار reCAPTCHA البشري الحقيقي: عنصر واجهة ظاهر
     *  (div.g-recaptcha / data-sitekey) لا مجرد سكربت api.js في <head>
     *  — قياس مختبري: صفحات ميكس دروب السليمة والحجوبة جميعها تحمل
     *  السكربت العادي، فكان الفحص القديم يعطّل الإنقاذ بالخطأ دوماً. */
    private fun isRecaptchaWall(body: String): Boolean =
        body.contains("g-recaptcha") || body.contains("data-sitekey")

    /** ★ v2.3.8 — رسالة عربية واضحة حسب نوع القشرة */
    private fun shellErrorMessage(embedUrl: String): String {
        val host = runCatching { URI(embedUrl).host?.lowercase() }.getOrNull().orEmpty()
        return when {
            host.contains("mixdrop") || host.contains("mxdrop") ->
                "مشغل ميكس دروب الجديد لم يُكمل خلال المهلة — جرّب سيرفراً آخر"
            host.contains("byse") ->
                "سيرفر Byse محمي بتحدي متصفح — جرّب سيرفراً آخر"
            host.contains("voe") ->
                "سيرفر Voe يوجّه عبر JS لنطاقات متقلبة — جرّب سيرفراً آخر"
            else -> "هذا السيرفر يتطلب متصفحاً — جرّب سيرفراً آخر"
        }
    }

    /** ★ v2.3.8 — جمع كل روابط الوسائط المرشحة من شيفرة مفكوكة
     *  بترتيب أفضيلة القياس: hls2 (الأثبت في عائلة streamHG/hide) ثم
     *  hls4/hls3 ثم mp4/hd/sd ثم sources ثم MDCore ثم file العام — بلا تكرار. */
    private fun mediaCandidates(unpacked: String): List<String> {
        val byKey = LinkedHashMap<String, String>() // url -> مفتاح (hls2/hls3/mp4…)
        for (m in Regex(""""(hls\d|mp4|hd|sd)"\s*:\s*"(https?://[^"]+)"""").findAll(unpacked)) {
            val url = m.groupValues[2]
            if (!JwPlayerExtractor.isAdLink(url) && !byKey.containsKey(url)) {
                byKey[url] = m.groupValues[1]
            }
        }
        val priority = mapOf("hls2" to 0, "hls4" to 1, "hls3" to 2, "mp4" to 3, "hd" to 4, "sd" to 5)
        val out = LinkedHashSet<String>()
        byKey.entries.sortedWith(compareBy { priority[it.value] ?: 9 }).forEach { out += it.key }
        // مصادر المشغل الخام إن وُجدت
        Regex("""sources\s*:\s*\[\s*\{\s*["']?file["']?\s*:\s*["'](https?://[^"']+)""")
            .findAll(unpacked).forEach {
                if (!JwPlayerExtractor.isAdLink(it.groupValues[1])) out += it.groupValues[1]
            }
        Regex("""MDCore\.wurl\s*=\s*"((?:https?:)?//[^"]+)"""")
            .find(unpacked)?.let {
                val u = it.groupValues[1]
                out += if (u.startsWith("//")) "https:$u" else u
            }
        Regex(""""?file"?\s*[:=]\s*["']?(https?://[^\s"'<>]+\.(?:m3u8|mp4|mkv)[^\s"'<>]*)""")
            .findAll(unpacked).forEach {
                if (!JwPlayerExtractor.isAdLink(it.groupValues[1])) out += it.groupValues[1]
            }
        return out.toList()
    }
}
