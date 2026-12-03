package com.orcagold.core.net

import java.net.URI

/**
 * ★★ v60 — حاجب الإعلانات الجراحي (AdShield)
 *
 * الدافع المقيس (فيديو شاشة المستخدم 2026-10-29 لمسلسل East of Eden
 * على cimanow بمتصفح الهاتف): الضغط على «مشاهدة» يطلق سلسلة توجيه
 * إعلانية خادعة كاملة داخل المتصفح:
 *
 *   صفحة العمل ← rm.freex2line.online (عدّاد وهمي «سيتم إعادة توجيهك
 *   إلى البث المباشر وإشتراكك خلال 10 ثانية» + مشاهد فيديو عشوائية
 *   لجماهير ودب يمشي) ← زر «مشاهدة ومتابعة» ← q1ayxkw7uwmr.bar
 *   (موقع مراهنات 1XBET كامل بالفرنسية!) ثم omg10.com/afu.php?zone=
 *   ثم s.viikuhe.com وwilukuhe.com/dc?blockId= (شبكة Monetag نفسها
 *   المكشوفة في فك السكريبت المشوش: viiukuhe.com/dc/?blockID=
 *   420548&tb=cimanow.cc) — والفيديو الحقيقي لا يُشغَّل أبداً.
 *
 * السلسلة نفسها تهدد المتصفح الخفي داخل التطبيق: سكربت صفحة
 * المشاهدة ينقر برمجياً روابط إعلانية مخفية (id=xqeqjp) ويفتح
 * window.open لمزارع التوجيه — فيُختطف المستند بعيداً عن
 * li[aria-label=embed] ولا يمتلئ إطار السيرفر أبداً = «لا سيرفرات».
 *
 *  ═══ السياسة الجراحية — ثلاثة مبادئ مقيسة ═══
 *
 *   1) نمنع «التنقّل» إلى مزارع التوجيه والمراهنات وشبكات البوب
 *      (shouldOverrideUrlLoading): التوجيه الرئيسي هو الخطر الحقيقي —
 *      هو ما خطف صفحة المستخدم في الفيديو. window.open بلا
 *      setSupportMultipleWindows يمر من نفس البوابة فيُلغى صامتاً
 *      وسكربتات الإعلان تطلقه «أطلق ونسي» فلا تتأثر الصفحة.
 *
 *   2) نمنع «موارد» المستضيفين المقيسين حصراً في shouldInterceptRequest
 *      (إطارات إعلانية مخفية display:none بلا أبعاد — قياس viiukuhe/
 *      directyp): استجابة فارغة فورية — أسرع وأنظف من تحميلها.
 *
 *   3) ⚠️ لا نمنع googlesyndication/doubleclick/pimgad/simgad أبداً:
 *      حارس الأدبلوك المقيس في سكربت سيما ناو (فك obfuscator.io
 *      كاملاً) يرسم صورة AdSense حقيقية tpc.googlesyndication.com/
 *      pimgad/3082499568585233034 خارج الشاشة ثم يقيس أبعادها (>32×32)
 *      + عيّنات canvas 4×4 (اللون الموحد = أدبلوك) — والعقوبة: حذف
 *      كل LI داخل ARTICLE (قائمة السيرفرات كلها!) وحذف كل BUTTON
 *      وطبقة حمراء «قم بإيقاف منع الإعلانات». منع صورة القياس =
 *      تدمير الصفحة بأيدينا. لهذا أيضاً شُغّلت الصور في المتصفح الخفي
 *      (WebViewFetch v60) كي يجتاز الفحص طبيعياً كالمتصفح الحقيقي.
 *
 *  ═══ مصدران للقائمة — كلاهما مقيس لا مُخمَّن ═══
 *   • فيديو المستخدم: rm.freex2line.online · q1ayxkw7uwmr.bar (1XBET)
 *     · omg10.com/afu.php · s.viikuhe.com · wilukuhe.com
 *   • فك السكريبت المشوش x19WCM90B19F: viiukuhe.com (blockID=420548
 *     tb=cimanow.cc) · keewoach.net (بوب أندر Monetag) · llvpn.com
 *     (إعلان VPN بعمولة zone 10720370) · loijtoottuleringv.info
 *     (redirect tid=1075529) · devisaltrain.com · st.zarebasdezaley.com
 *     · viibjzia.com → ak.grauglak.com · directyp.org/4/ · clckd×2
 *     (PropellerAds) + meta تحقق: propeller وnetpub
 *
 *  عائلة «iukuhe» تستحق الترقيم: الفيديو أظهر viikuhe وwilukuhe
 *  والسكريبت viiukuhe — دومينات Monetag تدور بنمط *iukuhe* فنمنع
 *  العائلة كاملة بالجزء المشترك لا بالأسماء المفردة.
 *
 *  لا يُمنع أي مضيف وسائط أبداً: VK/OK/Filemoon/Uqload/Upnshare/
 *  forafile/b2.sfile.sbs — كلها خارج القائمة (مطابقة المضيف صارمة).
 */
object AdShield {

    /** مضيفون مقيسون — مطابقة لاحقة المضيف حصراً (لا مسارات) */
    private val BLOCKED_HOSTS = listOf(
        // مزارع التوجيه والعدّاد الوهمي (فيديو المستخدم)
        "freex2line.online",
        // شبكة Monetag الدوّارة (فيديو + سكريبت مشوش)
        "viikuhe.com", "viiukuhe.com", "wilukuhe.com",
        // بوب أندر Monetag بـ blockID مرتبط بسيما ناو
        "keewoach.net",
        // شركاء عمولات وموجهات مقيسة في السكريبت المشوش
        "llvpn.com", "loijtoottuleringv.info", "devisaltrain.com",
        "zarebasdezaley.com", "viibjzia.com", "grauglak.com",
        "directyp.org",
        // PropellerAds clck tracker (تحقق meta مقيس ×2)
        "clckd.com",
        // صفحات إعلان afu.php?zone= (فيديو المستخدم)
        "omg10.com",
        // مراهنات 1XBET (فيديو المستخدم — البوابة النهائية للسلسلة)
        "q1ayxkw7uwmr.bar",
        // ★★★ v79 — إعلان قمار cloudpiko مقيس مرتين (سجلا 42 و78):
        //   MP4 إعلاني سليم «يجتاز فحص الحياة» اكتُضيف مرة كمصدر وفاً
        //   (سيرفر Voe كامل ضاع عليه) ومرة كمرجع زائف — يُمنع موردياً
        //   فلا يُحمّل أصلاً داخل WebView
        "cloudpiko.com",
        // ★★★ v79 — popunder مقيس في صفحة Voe نفسها (سكربت u7)
        "rendingdecreasehere.com",
        // ★★★ V1.0.15 — مقيس في فيديو شاشة المستخدم 2026-11-13 01:34
        //   (فجر شو «خلي بالك من نفسك»): مزرعة توجيه afu.php فارغة
        //   تفتح بوب أندر مع كل نقرة سيرفر + بوب إباحي stripchat
        "bblaa.com",
        "stripchat.com"
    )

    /** أجزاء مضيف دوّارة — المضيف «يحتوي» (تغطي الدورات القادمة) */
    private val HOST_MARKERS = listOf(
        "iukuhe",       // عائلة Monetag: viikuhe/viiukuhe/wilukuhe/…
        "freex2line",   // مزرعة العدّاد وأخواتها المحتملات
        "grauglak",     // ak.grauglak.com — شبكة أكياس الإعلانات
        "1xbet"         // مراهنات: q1ayxkw7uwmr.bar وكل دورانها
    )

    /** شبكات بوب/بوب أندر — تُمنع على مستوى «التنقّل» فقط (URL كاملة):
     *  منعها «موردياً» قد يكسر مولّدات إيراد تعتمدها بعض الصفحات،
     *  أما منع «الاختطاف» إليها فمكسب خالص — لا مشغل شرعي ينقل
     *  المستخدم إليها ليشاهد الفيلم */
    private val NAV_URL_MARKERS = listOf(
        "popads", "adsterra", "propellerads", "monetag", "clickadu",
        "hilltopads", "adcash", "popcash", "exoclick", "juicyads",
        "popunder", "trafficjunky", "onclickads",
        // ★★★ v79 — مقيسة من سجل جهاز المستخدم (بناء 78 — voe من فريمبد):
        //   phruk.org وid5-sync.com اختطفا الإطار الرئيسي للWebView فصار
        //   «مرجع تشغيل» الوسائط رابط إعلاناً — يُمنع اختطاف التنقل
        //   إليهما هنا فتبقى صفحة المشغل هي المرجع المسجل
        "phruk", "id5-sync",
        // ★★★ V1.0.15 — afu.php?zone مقيسة على مضيفين مختلفين
        //   (omg10.com سابقاً وbblaa.com الآن) — لا مشغل شرعي
        //   ينقل المستخدم إليها أبداً
        "afu.php",
        // ★★★ V1.0.71 (فيديو المستخدم 2026-11-22 — دو لورد): بوابات
        //   التحقق الإعلانية الملتفة حول المشغلات مرصودة حرفياً:
        //   bclsa.com/airu.php?zone1 · ayz367.com/iru.php?zone1 ·
        //   b6las.com/aiu.php?vonet= — عائلة واحدة تدور مضيفيها؛
        //   الحجب بنمط المسار يقتلها جميعاً أياً كان المضيف التالي.
        //   وكذلك تحويلات القمار 1xolymp.yqeoze.com/r/1reg (1xBet)
        //   وcruzswim.org — كلها اختطافات تنقّل لا مشغلات شرعية.
        "airu.php", "iru.php", "aiu.php", "vuonet=",
        "1xolymp", "yqeoze", "cruzswim", "1xbet"
    )
    // ⚠️ googlesyndication وdoubleclick مقصودان استثناءهما هنا:
    // صورة pimgad هي أداة قياس حارس الأدبلوك — يجب أن تُحمَّل.

    /** استجابة فارغة قانونية تُغلق بها الطلبات الممنوعة في
     *  shouldInterceptRequest (بدل null التي تعني «تابع عادي») */
    class BlockedResponse : android.webkit.WebResourceResponse(
        "text/plain", "utf-8",
        java.io.ByteArrayInputStream(ByteArray(0))
    )

    /** المضيف من الرابط بأمان (أي خلل = null فلا منع) */
    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()

    /** هل يُمنع «تنقّل» المتصفح إلى هذا الرابط؟ (إطار رئيسي أو popup) */
    fun isBlockedNavigation(url: String): Boolean {
        if (!url.startsWith("http")) return false
        val host = hostOf(url) ?: return false
        if (BLOCKED_HOSTS.any { host == it || host.endsWith(".$it") }) return true
        if (HOST_MARKERS.any { host.contains(it) }) return true
        val lower = url.lowercase()
        return NAV_URL_MARKERS.any { lower.contains(it) }
    }

    /** هل تُمنع «موردة» هذا الرابط؟ (أضيق من التنقّل: المستضيفون
     *  المقيسون حصراً — لا نلمس أي شبكة إعلانية عامة على مستوى
     *  الموارد كي لا نكسر فحوصات حياة الصفحات وحرّاس الأدبلوك) */
    fun isBlockedResource(url: String): Boolean {
        if (!url.startsWith("http")) return false
        val host = hostOf(url) ?: return false
        if (BLOCKED_HOSTS.any { host == it || host.endsWith(".$it") }) return true
        // عائلة Monetag الدوّارة تُمنع موردياً أيضاً — إطاراتها المخفية
        // (display:none بلا أبعاد) لا وظيفة لها غير التسمم، ومرجعها
        // tb=cimanow.cc مقيس في السكريبت المشوش
        if (host.contains("iukuhe")) return true
        return false
    }
}
