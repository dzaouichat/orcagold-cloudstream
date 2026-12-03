package com.orcagold.core.data

import kotlinx.serialization.Serializable

/** نوع العنصر في الفهرس */
enum class ItemType { MOVIE, SERIES, EPISODE }

/** عنصر في قائمة التصفح (فيلم / مسلسل / حلقة) */
@Serializable
data class CatalogItem(
    val siteId: String,
    val title: String,
    val url: String,
    val posterUrl: String? = null,
    val type: ItemType = ItemType.MOVIE,
    /** وصف/ملاحظة إضافية (مثلاً فئة كراتين وعدد حلقاتها) */
    val note: String? = null,
    /**
     * ★★★ V1.0.129 — العنوان الأصلي (الإنجليزي غالباً): بعض المصادر
     * تعرض عنواناً معرّباً (دونكي من TMDb بلغة ar) بينما قواعد الترجمة
     * (subtitlecat) تفهرس بالعنوان الأصلي — قياس حي 2026-12-01: البحث
     * بالعنوان العربي = «No result» وبالأصلي = 120 صفاً. بحث الترجمة
     * يُبنى من هذا الحقل عند توفره.
     */
    val originalTitle: String? = null
)

/** مرجع حلقة داخل مسلسل */
@Serializable
data class EpisodeRef(
    val number: Int,
    val label: String,
    val url: String,
    /**
     * ★ v1.2.1 — رقم موسم الحلقة (طلب المستخدم: «التدقيق في أرقام
     * حلقات المسلسلات والمواسم لانها لا تظهر ولا يمكنني ان افرق بينها»).
     * null = الموقع لا يفصح عن الموسم (السلوك القديم كله).
     */
    val season: Int? = null
)

/** نوع المصدر (يحدد طريقة الحل) — DIRECT/HLS/GDRIVE/WEB نهائية، والبقية عائلات تضمين تُفك عبر EmbedResolver */
enum class SourceKind {
    DIRECT, HLS, GDRIVE, WEB,
    /** عائلة Dean Edwards packer → jwplayer (vidtube/streamwish/lulu/mixdrop/updown/uqload…) */
    PACKER,
    /** عائلة Dood — بروتوكول pass_md5 */
    DOOD,
    /** Vidzy — XOR مرتبط بالمضيف */
    VIDZY,
    /** Vidara/Filmoon — POST /api/stream */
    VIDARA,
    /** FireStream — token-blob + /api/videos/{slug}/resolve */
    FIRESTREAM,
    /** StreamTape — روابط divs مخفية */
    STREAMTAPE,
    /** ★ v2.3.8 — StreamHG: نطاقات أمامية (hgcloud/streamwish/dhcplay) خلفياتها packer حقيقية */
    STREAMHG,
    /** ★ v1.0.0 — Byse: SPA بواجهة API مشفرة AES-256-GCM (يُفك مباشرة بلا WebView) */
    BYSE,
    /** ★ v41 — روابط قالب CimaClub الموحّنة (شاهد فور يو __article_honey):
     *  شيفرة Laravel على نطاق الموقع نفسه تُطارد إلى مضيف التضمين
     *  الحقيقي وقت التشغيل — انظر EmbedResolver.resolveCloak */
    CLOAK,
    /** مشغلات JS معقدة (Voe/Filemoon SPA) — اعتراض WebView */
    WEBVIEW
}

/** سيرفر قابل للتشغيل (قبل الفك النهائي) */
@Serializable
data class VideoSource(
    val id: String,
    val label: String,
    val quality: String? = null,
    val url: String,
    val kind: SourceKind = SourceKind.DIRECT,
    val ttlSeconds: Long? = null,
    val note: String? = null,
    /**
     * ★ v92 — أولوية التشغيل: الأصغر أسبق، والجودة لا تتجاوزها أبداً.
     * سيرفر بأولوية 0 (نسخة مدبلجة VF) يُشغّل قبل سيرفر بأولوية 1
     * (مترجمة VOSTFR) مهما علت جودته أو سبق حلُّه — طلب المستخدم
     * الحرفي (فريمبد/فليميكس): «جلب VF كأولوية قصوى وإن لم يوجد VF
     * يُجلب VOSTFR». المصادر التي لا تميّز نسخاً لغوية تتركه 0
     * (سلوكها كما كان تماماً).
     */
    val priority: Int = 0
)

/** نوع الملف النهائي */
enum class MediaKind { MP4, MKV, HLS, OTHER }

/** مسار ترجمة خارجي (VTT) يُحمل مع البث ويُعرض في المشغّل */
@Serializable
data class SubtitleTrack(
    val url: String,
    /** الاسم المعروض للمستخدم (مثلاً: العربية) */
    val label: String,
    /** رمز اللغة ISO (ar / en / fr …) للاختيار التلقائي */
    val language: String
)

/** الرابط النهائي الجاهز للتشغيل مع الهيدرز المطلوبة */
@Serializable
data class ResolvedLink(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mediaKind: MediaKind = MediaKind.MP4,
    val ttlSeconds: Long? = null,
    val resolvedAtEpochMs: Long = 0L,
    val canSeek: Boolean = true,
    /** مسارات ترجمة خارجية تُحمّل مع البث (عند توفرها من المصدر) */
    val subtitles: List<SubtitleTrack> = emptyList(),
    /**
     * ★★★ V1.0.5 — مفتاح سيرفر Mega (المصدر 38 — سبيس باور فان):
     * ملفات mega.nz تُخدَّم عبر g URL وهي AES-128-CTR مشفّرة — هذا
     * الحقل يحمل مفتاح الرابط (43 محرفاً base64url = 32 بايت مفتاح
     * العقدة) فيُمرَّر للمشغّل ليُفك التشفير جارياً فوق الدفق
     * (MegaCtrDataSource). null (كل المواقع الأخرى) = رابط صريح
     * بلا فك تشفير — سلوك قديم كما هو تماماً.
     */
    val megaKeyB64Url: String? = null,
    /**
     * ★ v76 — هل تحقق الموزّع من هذا الرابط بفحص سلسلة كاملة بنفس
     * ترويسات التشغيل قبل تسليمه؟ (مسار webViewLinkWithWorkingReferer)
     * حين يكون true تخطي البدايةُ الذكية إعادةَالفحص نفسها — فحصان
     * متطابقان على نفس الرابط خلال أجزاء من الثانية كانا يضاعمان رشقة
     * الطلبات على CDNs متقلبة (عائلة Voe: ~30% من الطلبات تُرد 403
     * عشوائياً والرشقات تلوّنها كلها رفضاً — قياس حي 2026-11-07)
     */
    val probeVerified: Boolean = false,
    /**
     * ★★★ V1.0.72 — لغة الصوت المطلوبة من المصدر (إصلاح «الصوت لا
     *  يشتغل» في سويتفوكس): بث HLS قد يحمل عدة مسارات صوتية، وقد
     *  يلتقط المشغل المسار الأول/الصامت إن لم تُحدد لغة صريحة.
     *  المصدر (SweetFox) يمرر "fr"/"en"/"original" — المشغل يعيّنها
     *  preferredAudioLanguage فور التحضير. null = أي مسار.
     */
    val audioLanguage: String? = null,
    /**
     * ★★★ V1.0.106 — هل التُقط هذا الرابط من صفحة الموقع داخل المتصفح
     *  الخفي (WebViewPlayerSource)؟ رابط كهذا رأته صفحة الموقع نفسها
     *  تبني مشغلها به، وعادةً يكون ملفاً كبيراً (mkv مباشر) قد يتجاوز
     *  أول بايت منه مهلة فحص السلسلة على خط بطيء. مهلة الفحص عنده
     *  ليست حكماً: يُسلَّم للمشغل كما هو بدل إعادة الالتقاط من الصفر
     *  (سجل swlxx4a: 22:00:56 حُلّ ← 22:01:14 «رُفض» بعد 18.4ث مهلة ←
     *  إعادة التقاط 88ث فاشلة، والرابط كان حياً 206).
     */
    val grabbedViaWebView: Boolean = false,
) {
    // ★★★ V1.0.7 — درع حلقة التجديد اللانهائية: ttlSeconds بلا طابع حل
    //   صالح (resolvedAtEpochMs=0) كان يعطي انتهاءً بعهد 1970 فيشتعل
    //   مراقبةُ الصلاحية فوراً وتعيد الحل والتشغيل كل ~ثانية بلا توقف
    //   (سجل تشخيص المصدر 39). بلا طابع حل صالح لا معنى لصلاحية
    //   محسوبة — نعتبر الرابط دائماً ولا نُراقب انتهاءه إطلاقاً.
    val expiresAtMs: Long?
        get() = ttlSeconds?.let {
            if (resolvedAtEpochMs <= 0L) null else resolvedAtEpochMs + it * 1000L
        }
}

/** نتيجة صفحة التفاصيل */
data class DetailInfo(
    val item: CatalogItem,
    val plot: String? = null,
    /**
     * ★★★ V1.0.2 — القصة العربية (طلب المستخدم: «الفرنسية تبقى
     * بالجهة اليسرى كما هي + العربية بالجهة اليمنى»): تعبّئها
     * المصادر التي توفر قصة عربية أصلاً، أو يجلبها DetailViewModel
     * بالخلفية من مصادر MTDb العربية (إيجي ديد/إيجي بست) لنفس
     * العمل عندما تكون قصة المصدر الأصلي فرنسية/أجنبية — فتُعرض
     * بعمود يميني RTL بجوار القصة الفرنسية اليسرى.
     */
    val plotAr: String? = null,
    val posterUrl: String? = null,
    val episodes: List<EpisodeRef> = emptyList(),
    val sources: List<VideoSource> = emptyList(),
    val isSeries: Boolean = false,
    /**
     * ★ v2.4.2 — سبب غياب السيرفرات (يُعرض مكان قائمة السيرفرات):
     * مثلاً «هذه الحلقة VIP في موقع المصدر» عندما يحجب الموقع الأصلي
     * حلقات خلف اشتراك مدفوع (لودي نت والمسلسلات الهندية).
     */
    val sourcesNote: String? = null,
    /**
     * ★ v1.0.3 — محمّل مؤجل للسيرفرات: التفاصيل (بوستر/قصة/حلقات) تُعرض
     * فوراً بينما تُجلب السيرفرات البطيئة بالخلفية. يستدعي الشاشةُ الVMُّ
     * هذا المحمّل ويمرر له دالة بث: يستدعيها المحمّل كلما وصلت جودة
     * جديدة (عرض تدريجي) ويعيد القائمة النهائية المجمعة عند الاكتمال.
     * null (كل المواقع الأخرى) = التفاصيل مكتملة من البداية — سلوك قديم.
     */
    val sourcesLoader: (suspend (emit: (List<VideoSource>) -> Unit) -> List<VideoSource>)? = null
)

/** تبويب تصفح داخل موقع */
data class BrowseTab(
    val id: String,
    val label: String
)
