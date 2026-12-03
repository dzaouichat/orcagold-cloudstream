package com.orcagold.core.data.sites.wecima

import com.orcagold.core.data.sites.hotcima.CimaConfig
import com.orcagold.core.data.sites.hotcima.CimaTemplateSite

/**
 * ★★ v49 — المصدر 20: ماي سيما / وي سيما — إعادة كتابة كاملة.
 *
 * الموت والهجرة (قياس حي 2026-10-27): الدومين القديم mycima.gdn صار
 * يرد 502 فارغاً (16 بايت) على كل مسار — الشبكة هاجرت بالكامل إلى
 * wecima.cc بقالب جديد (قالب moshahid ووردبريس) هو بنيوياً نسخة
 * حرفية من قالب هوت سيما (المصدر 17):
 *
 *  - البطاقات: li.video-grid > div.thumb > a[href] > img[data-src][alt]
 *    + العنوان الحقيقي في h2.title a («مسلسل/أنمي X الحلقة N مترجمة
 *    ماي سيما – Name») وalt يحمل اسم العمل والموسم فقط
 *    (قياس arabic-series: 30×«مسلسل المداح الموسم 5» + 10×«الموسم 4»
 *    + ميدتيرم — وanime-series: 41×Detective Conan + One Piece —
 *    فيعمل عليها تجميع المواسم ببوستر واحد v49 في القالب المشترك)
 *  - صفحة العمل: /video/{code}/?go=watch — post_id نصاً بالصيغة
 *    «post_id = 'N';» (قياس كونان: 5738 و5740 لحلقتين مختلفتين
 *    وog:title صحيح لكل منهما — الصفحة تتبع الحلقة المطلوبة فعلاً)
 *  - السيرفرات: GET /wp-admin/admin-ajax.php?action=video_info&post_id=N
 *    يرد JSON data.sources[{name,src}] (قياس: سيرفر 1-4 = liiivideo /
 *    vidmoly / upzilla / uqload — كلها عائلة packer المعروفة)
 *  - الحلقات: div.episodes-container بتبويبات #season-N وa.episode-card
 *    [data-episode-number][href] (قياس كونان: 2345 بطاقة داخل
 *    season-1) — نفس مستخرج القالب المشترك تماماً
 *  - البحث: /?s={q} (قياس «ون بيس»: 42 بطاقة)
 *  - الترقيم وهمي: /page/2/ يعيد نفس أكواد صفحة 1 حرفياً (قياس
 *    مضاعف) — فالموقع كلهوت سيما: بلا ترقيم
 *  - الفئات الفعلية المعمورة: arabic-series وanime-series فقط — بقية
 *    الفئات (movies/arabic-movies/english-movies/cartoon/anime-movies…)
 *    كلها تُسقط إلى تغذية «آخر الفيديوهات» نفسها (40× كونان) فلا
 *    نعرضها تبويبات مضللة؛ التبويب الثالث = الرئيسية نفسها (أحدث
 *    الإضافات الحقيقية)
 *  - الحماية: يعمل مباشرة من مركز البيانات (200 بلا تحدي) — وهبوط
 *    المتصفح الخفي جاهز في القالب عند أي تحدٍّ إقليمي
 *
 * الكود القديم الخاص بقالب my-cimacc (mycimafsd/azrak/secure_stream/
 * SeasonsList الأجاكس) مات مع الدومين — حُذف كاملاً واستُبدل بهذا
 * الوراث من CimaTemplateSite (نفس مسار هوت سيما المُختبر).
 */
object MyCimaSite : CimaTemplateSite(
    CimaConfig(
        id = "mycima",
        // ★ v54 — 19 بعد حذف سيما ناو (18 سابقاً) بطلب المستخدم
        title = "21 · وي سيما",
        // ★ v54 — الاسم أُخفي من التسمية بطلب المستخدم
        tagline = "أنمي ومسلسلات عربية",
        accentColor = 0xFF00A651,
        domain = "wecima.cc",
        // ★★★ V1.0.48 — الترقيم صار حقيقياً (قياس حي 2026-11-19:
        //   /page/N/ لكل تبويب يرد 40 عملاً فريداً لكل صفحة)
        paginated = true,
        // ★ v49 — قياس حي 2026-10-27: الفئتان المعمورتان فقط
        //   + الرئيسية (أحدث الإضافات) — كل الفئات الأخرى تسقط
        //   لنفس تغذية آخر الفيديوهات فلا معنى لتبويباتها
        tabs = listOf(
            Triple("arabic_series", "مسلسلات عربية", "/arabic-series/"),
            Triple("anime_series", "مسلسلات أنمي", "/anime-series/"),
            Triple("latest", "أحدث الإضافات", "/")
        )
    )
)
// ★★★ V1.0.48 — طلب المستخدم 2026-11-19: «الأعمال تظهر في سطر واحد
//   اجعلها تظهر في كامل الصفحة وعند الذهاب للأسفل تظهر باقي الأعمال
//   من صفحة لصفحة» — قياس حي جديد (صفحات 1-3 لـ/arabic-series/ كل
//   واحدة 40 عملاً فريداً بلا أي تداخل): الترقيم في وي سيما صار
//   حقيقياً عبر /page/N/ (القياس القديم «الترقيم وهمي» انتهى) —
//   paginated=true يفعل الترقيم التدريجي عند التمرير فيBrowseScreen
