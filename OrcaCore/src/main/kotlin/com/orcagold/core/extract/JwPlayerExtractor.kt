package com.orcagold.core.extract

import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import java.net.URI

/**
 * استخراج رابط الوسائط من شيفرة مشغل jwplayer / MDCore المفكوكة،
 * مع قراءة زمن صلاحية التوكن (e=) من الرابط نفسه.
 */
object JwPlayerExtractor {

    private val URL_RE = Regex("""(?:https?:)?//[^\s"'\\<>)]+""")

    /** المصيدة الكلاسيكية في عائلة Voe — فيديو Big Buck Bunny وهمي */
    private val DECOY_HINTS = listOf("bigbuckbunny", "bunny", "sample-videos", "testpattern")

    /**
     * ★ v2.3.6 — نطاقات إعلانية خالصة: أي «رابط وسائط» منها هو فخ
     *  (حالة listeamed: صفحات إعلانات تُوجّه ل click-v4 عبر http عادي!)
     *  ★ v43 — cloudpiko/gambling/casino: إعلانات قمار حقيقية تعمل
     *  (MP4 سليم تجتاز فحص الحياة!) فتُعرض كوسائط — قياس لوغ بناء 42:
     *  فرينش ستريم «سيرفر D» وشوف لايف «سيرفر 4» حلاّ إلى
     *  cdn.cloudpiko.com/sb/…/gambling/… — ملف إعلان قمار قابل
     *  للتشغيل يفتح أمام المستخدم إعلاناً بدل الفيلم.
     *  تطابق أي جزء من الرابط الكامل (بما في ذلك المسار — إعلانات
     *  cloudpiko مميزة بمسار gambling/).
     */
    private val AD_URL_MARKERS = listOf(
        "doubleclick", "expclknb", "click-v", "cdn-fileserver", "bping.php",
        "searchresultsworld", "buzukiabateful", "4xfreedom", "googlesyndication",
        "popads", "adservice", "outbrain", "taboola", "mgid", "propellerads",
        "cloudpiko", "gambling", "casino", "juicyads", "exoclick", "trafficjunky",
        "hilltopads", "adsterra", "clickadu", "popcash", "popunder", "adcash",
        "adsrvmedia", "onclickads", "adskeeper", "bitads", "reklame",
        // ★ v77 — شبكات تحليلات/إعلانات قيست كمراجع زائفة من سجل جهاز
        //   المستخدم (voe من فريمبد 2026-11-07: مرجع التشغيل كان سكربت
        //   إعلان interstitial وأخرى رابط phruk/id5-sync) — لا تكون
        //   مرجعاً صالحاً ولا مصدر وسائط حقيقياً أبداً
        "phruk", "id5-sync", "connatix", "rubiconproject", "pubmatic",
        "ingage.tech", "lijit", "openx", "gumgum", "liadm", "adnxs",
        "adform", "mathtag", "simpli.fi", "sharethrough", "1rx.io",
        "ottadvisors", "creativecdn", "rendingdecreasehere", "yellowblue",
        "jwpltx", "bigboxads", "profitableexactly", "your-notice",
        "vkcdnservice", "commentsmodule", "videocdnmetrika", "unruly",
        // ★★★ v60 — عائلات مقيسة من فيديو المستخدم (2026-10-29) وفك
        //   السكريبت المشوش x19WCM90B19F: أي «مصدر وسائط» من هذه
        //   العائلات هو إعلان/توجيه قمار وليس فيديو العمل أبداً
        "freex2line",   // مزرعة العدّاد الوهمي «سيتم إعادة توجيهك خلال…»
        "iukuhe",       // عائلة Monetag الدوّارة: viikuhe/viiukuhe/wilukuhe
        "keewoach",     // بوب أندر Monetag (blockID=420548 tb=cimanow.cc)
        "grauglak",     // ak.grauglak.com — أكياس إعلانات
        "directyp",     // directyp.org/4/…
        "loijtoottuleringv", // redirect tid=
        "devisaltrain", "zarebasdezaley", "viibjzia",
        "llvpn",        // إعلان VPN بعمولة (zone 10720370)
        "clckd",        // PropellerAds tracker (تحقق meta ×2 مقيس)
        "omg10",        // omg10.com/afu.php?zone= (فيديو المستخدم)
        "1xbet",        // مراهنات — البوابة النهائية لسلسلة التوجيه
        "monetag"
    )

    /**
     * ★ v44 — كلمات المحتوى الإباحي والإعلانات البالغة: تُفحص على
     *  «المضيف» حصراً لا الرابط الكامل — قياس سقيمة حقيقية: عناوين
     *  أفلام وثائقية مشروعة مثل «After Porn Ends 3» (مقيسة في هوت
     *  سيما) تحمل porn في مسارها فلا يجوز رفضها؛ بينما مضيفو شبكات
     *  البالغين (porn*.com / *.xxx / *hentai* / *jav*) لا يشاركهم
     *  مضيفو وسائط حقيقيون أبداً.
     */
    private val AD_HOST_MARKERS = listOf(
        "porn", "xxx", "hentai", "javhd", "javclub", "redtube", "xnxx",
        "xvideos", "pornhub", "stripchat", "chaturbate", "brazzers",
        "xxxcdn", "adsbook", "a-ads", "waframedia"
    )

    fun isAdLink(url: String): Boolean {
        val u = url.lowercase()
        if (AD_URL_MARKERS.any { u.contains(it) }) return true
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return AD_HOST_MARKERS.any { host.contains(it) }
    }

    /** مرشح نظيف لروابط الوسائط: ليس إعلاناً ولا فيديو فخ */
    private fun plausible(u: String): Boolean = !isAdLink(u) && !isDecoy(u)

    /**
     * يبحث في شيفرة JS مفكوكة عن رابط الوسائط بترتيب الأولويات:
     * 1) links{}: "hls4"/"hls3"/"hls2"/"mp4"/"hd"/"sd": "URL"
     * 2) sources:[{file:"URL"}] — ★ v2.3.6: مفتاح/قيمة مقتبسان بأي نوع أو عاريان
     * 3) MDCore.wurl (Mixdrop)
     * 4) file:"…m3u8|mp4|mkv" عام — ★ v2.3.6: بأي نوع اقتباس (vidmoly أحادي!)
     * 5) أول رابط m3u8 حقيقي — ★ v2.3.6: باستثناء الروابط الإعلانية
     *
     * ★★ v44 — كل الأنماط صارت تفحص «كل» مطابقاتها وتعيد أول رابط نظيف
     *   فقط (كانت الأنماط 1-4 تعيد أول مطابقة مباشرة ولو كانت إعلاناً
     *   قصيراً: قياس فيلم «فار بـ 7 ترواح» في شاهد فور يو — أول مصدر
     *   في المشغل كان رابط الإعلان لا الفيلم فظهر مقطع 8 ثوانٍ).
     */
    fun grabMediaUrl(unpacked: String): String? {
        // 1) كائن الروابط (StreamWish وأخواتها) — كل المطابقات بأول نظيف
        Regex(""""(?:hls4|hls3|hls2|mp4|hd|sd)"\s*:\s*"(https?://[^"]+)"""")
            .findAll(unpacked).map { it.groupValues[1] }
            .firstOrNull(::plausible)?.let { return it }

        // 2) مصفوفة sources لـ jwplayer — مفتاح/قيمة مقتبسان أو عاريان
        Regex("""sources\s*:\s*\[\s*\{\s*["']?file["']?\s*:\s*["'](https?://[^"']+)""")
            .findAll(unpacked).map { it.groupValues[1] }
            .firstOrNull(::plausible)?.let { return it }

        // 3) Mixdrop — MDCore.wurl (قد يكون // بلا بروتوكول)
        Regex("""MDCore\.wurl\s*=\s*"((?:https?:)?//[^"]+)"""")
            .findAll(unpacked).map { it.groupValues[1] }
            .firstOrNull(::plausible)?.let {
                return if (it.startsWith("//")) "https:$it" else it
            }

        // 4) عام: file: "…m3u8/mp4/mkv" بأي نوع اقتباس
        Regex(""""?file"?\s*[:=]\s*["']?(https?://[^\s"'<>]+\.(?:m3u8|mp4|mkv)[^\s"'<>]*)""")
            .findAll(unpacked).map { it.groupValues[1] }
            .firstOrNull(::plausible)?.let { return it }

        // 5) احتياط أخير: أول رابط m3u8 يبدو حقيقياً (ليس فخاً ولا إعلاناً)
        URL_RE.findAll(unpacked)
            .map { if (it.value.startsWith("//")) "https:${it.value}" else it.value }
            .firstOrNull { it.contains(".m3u8") && !isDecoy(it) && !isAdLink(it) }
            ?.let { return it }

        return null
    }

    fun isDecoy(url: String): Boolean = DECOY_HINTS.any { url.contains(it, ignoreCase = true) }

    /** يقرأ TTL من معامل e= في رابط HLS/MP4 الموقّع */
    fun ttlOf(url: String): Long? =
        Regex("""[?&]e=(\d+)""").find(url)?.groupValues?.get(1)?.toLongOrNull()

    fun kindOf(url: String): MediaKind =
        // ★ V1.0.92 — مانيفست DASH نصي XML (mpd): ليس HLS وليس MP4
        //   ثنائياً — فكّه كـMP4 يجعل فاحص المدة يبحث عن moov في XML
        if (url.substringBefore('?').contains(".mpd")) MediaKind.OTHER
        else if (url.substringBefore('?').contains(".m3u8") ||
            Regex("""/hls\d?/|\.m3u8[?/]|master\.txt""").containsMatchIn(url)
        ) MediaKind.HLS else MediaKind.MP4

    /** يحوّل رابطاً مستخرجاً إلى ResolvedLink جاهز بالرؤوس الافتراضية */
    fun toLink(
        url: String,
        referer: String?,
        extraHeaders: Map<String, String> = emptyMap()
    ): ResolvedLink {
        val headers = buildMap {
            put("User-Agent", com.orcagold.core.net.Http.userAgent)
            referer?.let { put("Referer", it) }
            putAll(extraHeaders)
        }
        return ResolvedLink(
            url = url,
            headers = headers,
            mediaKind = kindOf(url),
            ttlSeconds = ttlOf(url),
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }
}
