package com.orcagold.core.data.sites

import com.orcagold.core.data.CatalogItem
import com.orcagold.core.net.Http
import com.orcagold.core.data.sites.egibest.EgibestSite
import com.orcagold.core.data.sites.akwam.AkwamSite
import com.orcagold.core.data.sites.alooytv.AlooySite
import com.orcagold.core.data.sites.topcinema.TopCinemaSite
import com.orcagold.core.data.sites.frenchstream.FrenchStreamSite
import com.orcagold.core.data.sites.carateen.CarateenSite
import com.orcagold.core.data.sites.risto.RistoAnimeSite
import com.orcagold.core.data.sites.phoenix.PhoenixSite
import com.orcagold.core.data.sites.witanime.WitanimeSite
import com.orcagold.core.data.sites.anime3rb.Anime3rbSite
import com.orcagold.core.data.sites.youtube.YoutubeSite
import com.orcagold.core.data.sites.viu.ViuSite
import com.orcagold.core.data.sites.lodynet.LodyNetSite
import com.orcagold.core.data.sites.tuktuk.TukTukSite
import com.orcagold.core.data.sites.alba.QrmziSite
import com.orcagold.core.data.sites.alba.ShoofLiveSite
import com.orcagold.core.data.sites.laroza.LarozaSite
import com.orcagold.core.data.sites.fivetv.FiveTvSite
import com.orcagold.core.data.sites.myseed.MySeedSite
import com.orcagold.core.data.sites.almstba.AlmstbaSite
import com.orcagold.core.data.sites.almstba.QfilmSite
import com.orcagold.core.data.sites.hotcima.HotcimaSite
import com.orcagold.core.data.sites.shahid4u.Shahid4uSite
import com.orcagold.core.data.sites.wecima.MyCimaSite
import com.orcagold.core.data.sites.gate.AflamTopSite
import com.orcagold.core.data.sites.moviz.MovizLandSite
import com.orcagold.core.data.sites.taxinema.TaxiCimaSite
import com.orcagold.core.data.sites.faselhd.FaselhdSite
import com.orcagold.core.data.sites.zarflux.ZarfluxSite
import com.orcagold.core.data.sites.flemmix.FlemmixSite
import com.orcagold.core.data.sites.karadov.KaradovSite
import com.orcagold.core.data.sites.oha.OhaToSite
import com.orcagold.core.data.sites.shoofmax.ShoofMaxSite
import com.orcagold.core.data.sites.frembed.FrembedSite
import com.orcagold.core.data.sites.cimacub.CimaCubSite
import com.orcagold.core.data.sites.arabfleex.ArabfleexSite
import com.orcagold.core.data.sites.mtdb.EgyDeadSite
import com.orcagold.core.data.sites.shahiid.ShahiidAnimeSite
import com.orcagold.core.data.sites.arabictoons.ArabicToonsSite
import com.orcagold.core.data.sites.blkom.BlkomSite
import com.orcagold.core.data.sites.spacepowerfans.SpacepowerfansSite
import com.orcagold.core.data.sites.cartoony.CartoonySite
import com.orcagold.core.data.sites.krmalk.KrmalkSite
import com.orcagold.core.data.sites.esheeq.EsheeqSite
import com.orcagold.core.data.sites.fajer.FajerSite
import com.orcagold.core.data.sites.animedar.AnimedarSite
import com.orcagold.core.data.sites.brstej.BrstejSite
// ★★★ V1.0.53 — طلب المستخدم 2026-11-20: ثلاثة مصادر جديدة
import com.orcagold.core.data.sites.ourdrama.OurDramaSite
import com.orcagold.core.data.sites.cima4ua.Cima4uaSite
import com.orcagold.core.data.sites.filmcity12.FilmCity12Site
import com.orcagold.core.data.sites.yadlov.YadlovSite
import com.orcagold.core.data.sites.sweetfox.SweetFoxSite
// ★★★ V1.0.64 — طلب المستخدم 2026-11-21: أربعة مصادر جديدة
//   (myfluneo.eu · streaming-integrale.com · french-anime.com ·
//   dulourd.cash) — عائلة DLE فرنسية واحدة خلف تحدي Cloudflare صارم
//   (قياس الرمل 2026-11-21 مفصل في FluneoSites.kt) — بنيت على قالب
//   العائلة المقيس مع محلل متعدد القوالب وبوابة متصفح خفي
import com.orcagold.core.data.sites.fluneo.MyFluneoSite
import com.orcagold.core.data.sites.fluneo.StreamingIntegraleSite
import com.orcagold.core.data.sites.fluneo.DulourdSite
import com.orcagold.core.data.sites.fluneo.FrenchAnimeSite
import com.orcagold.core.data.sites.fosta.FostaSite
// ★★★ V1.0.76 — طلب المستخدم 2026-11-22: «ضف لي هذا المصدر
//   الجديد https://www.alarabyplus.com/ar» — العربي بلس (57):
//   منصة عربية فصحى للفيديو عند الطلب (فهرسة JSON-LD الكاملة
//   من الرئيسية + بحث محلي + تشغيل عبر مشغّل المنصة)
import com.orcagold.core.data.sites.alarabyplus.AlarabyPlusSite
import com.orcagold.core.data.sites.cimaalarab.CimaAlArabSite
// ★★★ V1.0.94 — طلب المستخدم 2026-11-24: «ضف لي هذا المصدر
//   https://vidi-play1.pages.dev/home» — فيدي بلاي (55): SPA خفيف
//   ببيانات JSON ساكنة على 12 مضيف pages.dev (أفلام 9 أقسام +
//   مسلسلات 8 أقسام بفهارس وأجزاء — قياس فك index JS كامل)
import com.orcagold.core.data.sites.vidiplay.VidiPlaySite
// ★★★ V1.0.95 — طلب المستخدم 2026-11-24: «ضف مصدر
//   https://premium.dawwirli.watch/ مع كل اقسامه وبالخصوص اجعل
//   اول قسم افضل 500 فلم» — دورلي (56): Xtream داخلي + /vod MP4
//   تدريجي + /hlsvod fMP4 — كل شيء مقيس بلا توثيق
import com.orcagold.core.data.sites.dawwirli.DawwirliSite
// ★★★ V1.0.109 — طلب المستخدم 2026-11-26: «ضف هذا المصدر كاملاً
//   https://kanasastream.online/ ولا تخلط بينه وبين موقع آخر ولا مصدر
//   آخر ولا سيرفرات أخرى. أريده أن يشغل كل الأعمال الموجودة فيه.
//   اجلب كل الأقسام الموجودة في هذا الموقع كما هي» — كناسة ستريم (58):
//   فهرس TMDb كامل بكل أقسامه + واجهة كتالوج سيرفرات خاصة به +
//   حل مباشر mp4/hls بترويسات مضيفه (قياس حي كامل 2026-11-26)
import com.orcagold.core.data.sites.kanasa.KanasaSite
// ★★★ V1.0.110 — طلب المستخدم 2026-11-26: «ضف هذا المصدر كاملاً
//   https://jet.animerco.org/ ولا تخلط بينه وبين موقع آخر ولا مصدر
//   آخر ولا سيرفرات أخرى. أريده أن يشغل كل الأعمال الموجودة فيه.
//   اجلب كل الأقسام الموجودة في هذا الموقع كما هي» — جيت أنيمرکو (59):
//   قالب MiraiThemes نفس عائلة إيفا لكن بلا كلاودفلير — كل الأقسام
//   كما في شريط الموقع + سيرفرات من صفحة الحلقة حصراً (أزرار
//   data-embed-url → صفحة /player/ الوسيطة → المضيف الحقيقي: drive/
//   yourupload/mega/mp4upload/sibnet — كلها مقيسة حياً)
import com.orcagold.core.data.sites.jetanimerco.JetAnimercoSite
import com.orcagold.core.data.sites.egydead.EgyDeadSite as EgyDeadTvSite
// ★★★ V1.0.114 — طلب المستخدم 2026-11-27: «ضف لي هذاين المصدرين
//   https://en.yts.lu/ و https://donkey.to/» — مصدران جديدان:
//   YTS (60): فهرس أفلام/مسلسلات بمغناطيس BitTorrent وسيرفرات
//   تضمين من واجهة الموقع نفسها (srvMixin — قياس حي كامل) ·
//   Donkey (61): فهرس TMDb مباشر بمشغلاته الثلاثة كما في صفحة
//   watch-now (vidstuck/vidy/vidsrc.sh — قياس حي كامل)
import com.orcagold.core.data.sites.yts.YtsSite
import com.orcagold.core.data.sites.donkey.DonkeySite

/** سجل الوحدات — تُسجّل هنا أي وحدة موقع جديدة مستقبلاً */
object SiteRegistry {
    // ★ v44 — حُذف مصدر «فشار» (18 سابقاً) بطلب المستخدم وأُعيد الترقيم
    // ★ v54 — حُذف مصدر «سيما ناو» (18) بطلب المستخدم مع إعادة الترقيم
    //   التسلسلية بلا فجوة، وأُخفيت أسماء المواقع من التسميات بطلب
    //   المستخدم (المصطبة/كيو فيلم/هوت سيما/شاهد فور يو/وي سيما/بوابة
    //   الأفلام/موفيزلاند/تاكسي السيما/أفلام توب)، وأُضيف مصدران
    //   جديدان (فاصل هايدي + زرفلكس) — 25 مصدراً
    // ★ v56 — أُضيف مصدر «فليميكس» flemmix.studio (26) بطلب المستخدم
    //   (أفلام ومسلسلات فرنسية VF/VOSTFR — DLE) وأُعيد بناء فاصل هايدي
    //   كلياً على القالب الأصلي المقيس faselhd_2020 (الأصل فقط بلا
    //   مرايا — أمر المستخدم) — 26 مصدراً
    // ★ v58 — أُعيد إضافة مصدر «سيما ناو» cimanow.cc (27) بطلب
    //   المستخدم بعد «الوصول لرابط المشاهدة» فعلياً: فك كامل للسكريبت
    //   المشوش كشف بوابة السيرفرات core.php (action=switch&index&id
    //   بتوكِن اختياري) وأزرار #watch li[data-index][data-id]، واختبار
    //   معملي حي حل سلسلة Forafile المضمّنة (ffQualities) عبر API
    //   player.forafile.com/api/resolve إلى روابط CDN مباشرة 206
    //   (1080p/720p/480p/360p) — 27 مصدراً الآن:
    // ★ V1.0.35 — طلب المستخدم: «اجعل توب سيما الأول والثاني فاصل
    //   والثالث أكوام والرابع توك توك وبعده شوف لايف ثم الباقي كما هو»
    //   — أُعيد ترتيب كتلة «أفلام ومسلسلات» وإعادة الترقيم:
    //   توب سيما 1 · فاصل هايدي 2 · أكوام 3 · توك توك 4 · شوف لايف 5 ·
    //   أفلام توب 6 · المصطبة 7 · ألوي 8 · عرب فليكس 9 · سيما كوب 10 ·
    //   جيجي بست 11 · ايجي بست 12 · ايجي ديد 13 · ايجي ديد لايف 14 ·
    //   إشيق 15 · فايف تي في 16 · هوت سيما 17 · كرم الك 18 · لاروزا 19 ·
    //   لودي نت 20 · بوابة الأفلام 21 · موفيزلاند 22 · وي سيما 23 ·
    //   ماي سيد 24 · كيو فيلم 25 · قرمزي 26 · شاهد فور يو 27 ·
    //   تاكسي السيما 28 · زرفلكس 29 · برستيج 30 — ثم الفرنسية والأنمي
    //   كما هما بلا أي تغيير
    // (تاريخ قديم: v58 كان التسلسل: أكوام 1 · ألوي 2 · توب سيما 3 ·
    //   فرنش ستريم 4 · كراتين 5 · ريتو 6 · فينكس 7 · لودي نت 8 ·
    //   توك توك 9 · شوف لايف 10 · قرمزي 11 · لاروزا 12 · فايف تي في 13 ·
    //   ماي سيد 14 · المصطبة 15 · كيو فيلم 16 · هوت سيما 17 ·
    //   شاهد فور يو 18 · وي سيما 19 · بوابة الأفلام 20 · موفيزلاند 21 ·
    //   تاكسي السيما 22 · أفلام توب 23 · فاصل هايدي 24 · زرفلكس 25 ·
    //   فليميكس 26 · سيما ناو 27 — 27 مصدراً حينهاً؛ الآن 45 مصدراً)
    val modules: List<SiteModule> = listOf(
        // ★ V1.0.35 — الخمسة الأوائل بطلب المستخدم (توب سيما · فاصل ·
        //   أكوام · توك توك · شوف لايف) ثم الباقي كما كان بترتيبه
        TopCinemaSite,
        FaselhdSite,
        AkwamSite,
        TukTukSite,
        ShoofLiveSite,
        // ─── الباقي كما هو (بلا الخمسة أعلاه) ───
        AflamTopSite,
        AlmstbaSite,
        AlooySite,
        ArabfleexSite,
        CimaCubSite,
        EgibestSite,
        EgyDeadSite,
        // ★★★ V1.0.102 — طلب المستخدم 2026-11-25: «واريد اعادة مصدر
        //   فجر بالموقع الذي ارسلته لك لانه شغال» — عاد «فجر شو»
        //   مصدراً رقم 12 على أصله fajer.show حصراً (أمر المستخدم
        //   القديم قائم: أي نطاق آخر يُرفض) — 57 مصدراً بإعادة
        //   ترقيم متسلسل بلا فجوة
        FajerSite,
        // ★★★ V1.0.101 — طلب المستخدم 2026-11-25: «احذف ايجي ديد لايف و
        //   سيما ناو» — حُذف المصدر 13 «ايجي ديد لايف» (tv10.egydead.live)
        //   من السجل وdisplayUrls وrules.json ومزوّدي القصة العربية،
        //   وحُذف ملف «سيما ناو» الخامل (كان خارج السجل أصلاً) —
        //   56 مصدراً بإعادة ترقيم متسلسل بلا فجوة (13 ← إشيق … 56 ← دورلي)
        EsheeqSite,
        FiveTvSite,
        HotcimaSite,
        KrmalkSite,
        LarozaSite,
        LodyNetSite,
        // ★★★ V1.0.48 — طلب المستخدم 2026-11-19: حذف المصدر 12
        //   «ايجي بست» (egybest) والمصدر 21 «بوابة الأفلام» (moviegate)
        //   من قائمة المصادر نهائياً — 43 مصدراً
        MovizLandSite,
        MyCimaSite,
        MySeedSite,
        QfilmSite,
        QrmziSite,
        Shahid4uSite,
        // ★★★ V1.0.51 — طلب المستخدم 2026-11-19: «ضف هذا
        //   المصدر https://shoofmax.com/» — شوف ماكس (48):
        //   مسلسلات وأفلام عربية مجاناً — كتالوج AJAX
        //   /genre/filter (JSON 16/صفحة) + بحث /search + بث HLS
        //   مباشر من b-cdn بلا توكن/مرجع (قياس حي كامل) — 45 مصدراً
        ShoofMaxSite,
        TaxiCimaSite,
        ZarfluxSite,
        // ★ V1.0.30 — طلب المستخدم: برستيج brstej1.com/home03 (PHP
        //   Melody/قالب Prestige — قياس حي 2026-11-15) · وحُذف المصدر
        //   12 (فجر) بطلب المستخدم — 44 مصدراً
        BrstejSite,
        // ★ V1.0.46 — طلب المستخدم: إعادة تفعيل «سيما ناو» cimanow.cc —
        //   الوحدة v58 المعمّبية كاملة (بوابة core.php المفكوكة من
        //   السكربت المشوش + سلسلة Forafile حتى روابط CDN مباشرة +
        //   متصفح خفي يحصد cf_clearance ويضغط زر الإعادة تلقائياً) —
        //   45 مصدراً
        // ★★★ V1.0.53 — طلب المستخدم 2026-11-20: «ضف هذا المصدر
        //   https://www.b.ourdrama.me/ و https://www.cima4ua.top/?m=1
        //   و https://new.filmcity12.com/» — قياس حي كامل قبل التنفيذ
        OurDramaSite,
        Cima4uaSite,
        FilmCity12Site,
        // ★★★ V1.0.72 — طلب المستخدم 2026-11-22: «ضف لي هذا المصدر
        //   كاملاً https://ffosta-tv.lol/ ولا تخلط بينه وبين باقي
        //   المصادر ولا باقي السيرفرات» — فوستا TV (58): PHP Melody
        //   مستقل بذاته (قياس حي كامل — كل المسارات 200 من أي شبكة):
        //   moslslat.php/newvideos.php/topvideos.php/category.php قوائم
        //   + search.php?keywords= + view-serie.php حلقات watch.php —
        //   والقلب: play.php?vid قائمة pm-servers li[data-embed-url]
        //   بأسماء <strong> (14 سيرفراً مقيساً: 1vid/Vk/Ok/Vidmoly/
        //   Bysesukior/Voe/Okstream/Mp4plus/Vidoba/Uqload/Mp4upload/
        //   Mixdrop/Playmogo/Hgcloud) — 58 مصدراً
        FostaSite,
        // ★★★ V1.0.76/77/78 — العربي بلس (57) بطلب المستخدم 2026-11-22 —
        //   V78: حلقات حقيقية (TVSeries JSON-LD) + نقر ▶ في WebView
        AlarabyPlusSite,
        // ★★★ V1.0.78 — سيما العرب (58) بطلب المستخدم 2026-11-22
        //   («ضف هذا المصدر الجديد https://cima-alarab.pages.dev/»):
        //   17 قسماً من بيانات pages.dev JSON + حلقات بسيرفراتها
        //   + مستخرج jwplayer-pack m3u8 مباشر — ترقيم متسلسل بلا فجوة
        CimaAlArabSite,
        // ★★★ V1.0.94 — طلب المستخدم 2026-11-24: «ضف لي هذا المصدر
        //   https://vidi-play1.pages.dev/home» — فيدي بلاي (55):
        //   بيانات JSON مباشرة من مضيفي pages.dev (نفس عائلة بيانات
        //   سيما العرب المقيسة) — سيرفرات watch/download لكل عمل
        //   وحلقة من JSON + مستخرج jwplayer-pack السريع
        VidiPlaySite,
        // ★★★ V1.0.95 — دورلي (56): أول قسم «أفضل 500 فيلم عالمي»
        //   بطلب المستخدم + 66 قسماً كاملاً + تشغيل مباشر مقيس
        DawwirliSite,
        // ★★★ V1.0.109 — كناسة ستريم (58): كل أقسام الموقع كما هي
        //   (طلب المستخدم 2026-11-26) — كتالوج TMDb + سيرفرات من
        //   واجهته حصراً + بث مباشر مقيس — عزلة صارمة عن كل مصدر آخر
        KanasaSite,
        // ★★★ V1.0.110 — جيت أنيمرکو (59): كل أقسام jet.animerco.org
        //   كما هي (طلب المستخدم 2026-11-26) — أنميات/مواسم/حلقات/
        //   أفلام/صيف وخريف 2026/مواعيد الحلقات + سيرفرات صفحة
        //   الحلقة حصراً — عزلة صارمة عن كل مصدر آخر
        JetAnimercoSite,
        // ★★★ V1.0.112 — ايجي ديد (المستخدم 2026-11-27): «ضف هذا
        //   المصدر كاملاً https://tv11.egydead.live/ ولا تخلط بينه
        //   وبين موقع آخر... اجلب كل الأقسام كما هي» — ووردبريس قالب
        //   egydeadc-taq: 62 قسماً للأفلام + 50 للمسلسلات بأسمائها
        //   الحرفية + سيرفرات POST View=1 → API Inertia للجودات
        //   والمرايا (uqload/vidmoly/dood/mixdrop/streamwish/voe/)
        //   — عزلة صارمة عن كل مصدر آخر
        EgyDeadSite,
        // ★★★ V1.0.114 — طلب المستخدم 2026-11-27: «ضف لي هذاين
        //   المصدرين https://en.yts.lu/ و https://donkey.to/» —
        //   YTS (60) و Donkey (61) — 61 مصدراً بترقيم متسلسل
        YtsSite,
        DonkeySite,
        // ─── الفرنسية VF/VOSTFR ───
        FlemmixSite,
        FrembedSite,
        FrenchStreamSite,
        KaradovSite,
        // ★★★ V1.0.49 — طلب المستخدم 2026-11-19: «ضف هذا المصدر
        //   https://www.oha.to/ ليشغل فقط الدبلجة للفرنسية» — إضافة
        //   mHub/Stremio: فهارس TMDB الفرنسية + سيرفرات الدبلجة
        //   الفرنسية حصراً (languages ∋ "fr") + حل /vod/resolve إلى
        //   بث HLS مباشر — 44 مصدراً
        OhaToSite,
        DulourdSite,
        // ★★★ V1.0.55 — طلب المستخدم 2026-11-20: «ضف لي هذا المصدر
        //   https://sweetfox.st/#4 — القسم 4K فقط، والأولوية بالدبلجة
        //   الفرنسية ثم الإنجليزية أو لغة العمل» — قياس حي كامل
        //   قبل التنفيذ (feed/uhd + بروكسي TMDb للمواسم + مشغل
        //   VidQueen مع audio=fr/en/أصلي)
        SweetFoxSite,
        YadlovSite,
        StreamingIntegraleSite,
        // ★★★ V1.0.64 — طلب المستخدم 2026-11-21: «ضف هذه المصادر
        //   الجديدة https://myfluneo.eu/ و https://streaming-integrale.com/
        //   و https://french-anime.com/ و https://www.dulourd.cash/» —
        //   ★★★ V1.0.65 (سجل sqkhd8b): مسارات V64 كانت خاطئة (404/403)
        //   — أُعيد البناء على القوالب الحقيقية المكتشفة من فهرس جوجل:
        //   myfluneo=SPA أنمي (/catalog?genre= · /anime/{slug}/saison-N/
        //   episode-M) · integrale=Dooplay (/serie/ · /movie/ ·
        //   /episodes-animes/) · dulourd=DLE (/voir-series/{cat}/{id}-
        //   {slug}.html) — مع مكتشف مسارات ذاتي من قائمة التنقل —
        //   52 مصدراً (53-55 فرنسية + 56/57 أنمي)
        MyFluneoSite,
        // ─── الأنمي ───
        ArabicToonsSite,
        BlkomSite,
        CarateenSite,
        CartoonySite,
        PhoenixSite,
        RistoAnimeSite,
        ShahiidAnimeSite,
        SpacepowerfansSite,
        // ★ V1.0.25 — انمي دار web.animedar.net (طلب المستخدم — عزل
        //   صارم: لا خلط بمواقع/سيرفرات أخرى) — 45 مصدراً
        AnimedarSite,
        // ★★★ V1.0.119 — طلب المستخدم 2026-11-28: «من مستودع
        //   re-3arabi ضيف هاذين المصدرين witanime.site و
        //   anime3rb.com» — تفعيل «ويتا أنمي» witanime.site: الوحدة
        //   مكتملة (2407 أسطر، بنيت من الامتدادات المرجعية v80→v91)
        //   لكنها لم تكن مسجّلة في السجل قط — تُفعَّل الآن مع إضافة
        //   anime3rb الجديد كلياً (Anime3rbSite أدناه).
        WitanimeSite,
        // ★★★ V1.0.119 — «أنمي ثري أر بي» anime3rb.com (جديد كلياً —
        //   مبني من تنفيذ مستودع re-3arabi المرجعي: Livewire للبحث،
        //   vid3rb player video_sources لسيرفرات الحلقة)
        Anime3rbSite,
        // ★★★ V1.0.120 — طلب المستخدم 2026-11-29: «ضف لي مصدر
        //   اليوتيوب الموجود في نفس المستودع السابق» (re-3arabi) —
        //   «يوتيوب» www.youtube.com: اتجاهات/بحث/قنوات + ترجمات
        //   captionTracks (بنية YoutubeProvider المرجعية حرفياً)
        YoutubeSite,
        // ★★★ V1.0.65 — طلب المستخدم 2026-11-21: french-anime.com —
        //   أنمي DLE (/animes-vf/ · /animes-vostfr/ · /lastnews — مقيس
        //   من الفهرس) — 52 مصدراً
        FrenchAnimeSite,
        // ★★★ V1.0.131 — طلب المستخدم 2026-12-01: «ضف لي هذا المصدر
        //   https://www.viu.com/ott/dz» — فيو الجزائر (66): بوابة API
        //   رسمية واحدة (api-gateway-global.viu.com) بلا DRM —
        //   شبكات رئيسية وبحث وتفاصيل وتوزيع بث بأربع جودات وأربع
        //   شبكات CDN وترجمات SRT أصلية (انظر ViuSite.kt للقياس كاملاً)
        ViuSite,
    )

    private val byIdMap: Map<String, SiteModule> = modules.associateBy { it.id }

    /**
     * ★★★ V1.0.29 — صيانة شاملة (أ→ي): جلب موحّد عبر حارس البطاقات.
     * كل نداءات list()/search() في التطبيق تمر هنا — بطاقات التنقّل
     * والحسابات («تسجيل الدخول»، «DMCA»…) تُرفض مركزياً مهما تساهل
     * فاكّ بطاقات أي مصدر (درس قياس إيفا V1.0.27 يُعمَّم عالمياً).
     * ★★★ V1.0.101 — أصل الموقع معطّل (كلاودفلير 521/522/523 مرتين
     * متتاليتان — سجل animedar: 34 خطأ 522)؟ يُعلَن السبب صريحاً: قبله
     * كي لا يبدأ أي طلب، وبعد نتيجة فارغة كي لا تظهر «لا توجد نتائج»
     * على موقع خادمه متوقف. كل النداءات (الرئيسية/القائمة/البحث
     * الشامل/القصة العربية) تلتقط الاستثناء أصلاً كما تلتقط أي فشل شبكة.
     */
    suspend fun listSafe(site: SiteModule, tabId: String, page: Int): List<CatalogItem> {
        Http.raiseIfOriginDown(site.id)
        val items = CardGuards.filter(site.list(tabId, page))
        if (items.isEmpty()) Http.raiseIfOriginDown(site.id)
        return items
    }

    suspend fun searchSafe(site: SiteModule, query: String, page: Int): List<CatalogItem> {
        Http.raiseIfOriginDown(site.id)
        val items = CardGuards.filter(site.search(query, page))
        if (items.isEmpty()) Http.raiseIfOriginDown(site.id)
        return items
    }

    /** ★★★ V1.0.8 — روابط المواقع المعروضة في قائمة المصادر (طلب
     *  المستخدم: «اكتب روابط المواقع في المصادر حتى اعرف اي مصدر هو»):
     *  الرابط الحي الفعلي لكل مصدر (نطاق القواعد الحالي) يظهر تحت اسم
     *  المصدر في صفه — تعريف فوري بأي موقع هو دون فتحه. */
    val displayUrls: Map<String, String> = mapOf(
        "akwam" to "akwam.ss",
        "alooytv" to "alooytv16.com",
        "topcinema" to "topcinemaa.vip",
        "lodynet" to "lodynet.top",
        "tuktuk" to "tukcima.com",
        "shooflive" to "shooflive.watch",
        "qrmzi" to "www.qrmzi.tv",
        "laroza" to "laroza1.quest",
        "shoofmax" to "shoofmax.com",
        "fivetv" to "5tv.rest",
        "myseed" to "m.myseed.tv",
        "almstba" to "www.almstba.tv",
        "qfilm" to "movie.qfilm.tv",
        "hotcima" to "hotcima.com",
        "shahid4u" to "sh4u.buzz",
        "mycima" to "wecima.cc",
        "movizland" to "www.moviz.land",
        "taxinema" to "1xb.txcima.com",
        "aflamtop" to "aflam.top",
        "faselhd" to "www.fasel-hd.co",
        "zarflux" to "www.zarflux.com",
        "cimacub" to "w.cimacub.com",
        "arabfleex" to "arabfleex.live",
        "egydead" to "egydead.ca",
        "fajer" to "fajer.show",
        "egibest" to "egibest.vip",
        "krmalk" to "kirmalk.com",
        "esheeq" to "z.3isk.news/esheq-esh-qod1k",
        "frenchstream" to "french-stream.net",
        // ★★★ v125 — فليميكس: flemmix.uno يوجّه إلى بوابة neufneuf.space
        //   الفارغة — النطاق الحي قياساً على جهاز المستخدم هو flemmix.co
        "flemmix" to "flemmix.co",
        "frembed" to "frembed.uno",
        "karadov" to "bimdav.com",
        "oha" to "www.oha.to",
        "witanime" to "ristoanime.cc",
        // ★★★ V1.0.119 — المصدران الجديدان (witanime2 كان موجوداً بلا
        //   تسجيل في modules — الآن مفعّل فعلياً)
        "witanime2" to "witanime.site",
        "anime3rb" to "anime3rb.com",
        // ★★★ V1.0.120 — مصدر اليوتيوب (طلب المستخدم من المستودع
        //   re-3arabi)
        "youtube" to "www.youtube.com",
        "viu" to "www.viu.com/ott/dz",
        "phoenix" to "anime-phoenix.com",
        "carateen" to "carateen.tv",
        "shahiid" to "shahiid-anime.net",
        "arabictoons" to "www.arabic-toons.com",
        "blkom" to "www.blkom.com",
        "spacepowerfans" to "spacepowerfans.com",
        "cartoony" to "cartoony.net",
        "animedar" to "web.animedar.net",
        "brstej" to "brstejj.lol",
        // ★★★ V1.0.64 — روابط المصادر الجديدة الأربعة
        "myfluneo" to "myfluneo.eu",
        "streamingintegrale" to "streaming-integrale.com",
        "frenchanime" to "french-anime.com",
        "dulourd" to "www.dulourd.cash",
        "fosta" to "ffosta-tv.lol",
        "vidiplay" to "vidi-play1.pages.dev",
        "dawwirli" to "premium.dawwirli.watch",
        "kanasa" to "kanasastream.online",
        "jetanimerco" to "jet.animerco.org",
        "egydeadtv" to "tv11.egydead.live",
        // ★★★ V1.0.114 — روابط المصدرين الجديدين
        "yts" to "en.yts.lu",
        "donkey" to "donkey.to"
    )

    /** رابط موقع المصدر المعروض — فراغ إن لم يُعرَّف */
    fun urlOf(id: String): String = displayUrls[id] ?: ""

    fun byId(id: String): SiteModule =
        byIdMap[id] ?: throw IllegalArgumentException("موقع غير معروف: $id")
}
