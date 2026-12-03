package com.orcagold.core.data.sites.witanime

import com.orcagold.core.shim.AppContext
import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.EpisodeRef
import com.orcagold.core.data.ItemType
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.data.SourceKind
import com.orcagold.core.data.VideoSource
import com.orcagold.core.data.sites.EmbedResolver
import com.orcagold.core.data.sites.SiteModule
import com.orcagold.core.data.sites.SiteCategory
import com.orcagold.core.diag.Diag
import com.orcagold.core.extract.JwPlayerExtractor
import com.orcagold.core.extract.WebViewFetch
import com.orcagold.core.net.Http
import com.orcagold.core.net.FetchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ★★★ v80 — المصدر 35: ويت أنمي witanime.site (طلب المستخدم:
 * «ضف لي مصدر https://witanime.site/ … ارشدك ان تعمل اللازم حتى
 * يشتغل في تطبيقي» مع إشارة إلى امتداد CloudStream المرجعي
 * ahmedessameldeen-code/witanime-cloudstream-repo).
 *
 * الموقع الحي (قياس عبر الامتداد المرجعي + فحوص مباشرة 2026-11-08):
 *  - موقع أنمي عربي حديث (ليس ووردبريس): مسارات /anime/{slug} و
 *    /movie/{slug} و /watch/{slug}/{N} و /watch/movie/{slug}.
 *  - محمي بـCloudflare «Just a moment» (تحدي JS/Turnstile) على كل
 *    المسارات من مراكز البيانات — أجهزة المستخدمين الحقيقية تعبر
 *    غالباً بلا تحدي أصلاً، والمتبقية يعبرها المتصفح الخفي (نفس
 *    آلية CloudStream التي أكّدها المستخدم «شغال بهذه الطريقة»):
 *    أول جلب ناجح يثبّت cf_clearance + هوية WebView في طبقة Http
 *    فيمر الباقي مباشرة بلا متصفح.
 *
 * البنية المُقاسة بالكامل (من الامتداد المرجعي المُحدَّث):
 *  - أحدث الحلقات: GET /new-episodes?page=N → JSON
 *    {page, html, hasOlder} — html قfragment ببطاقات a[href*='/watch/'].
 *  - الموسم الحالي: /seasonal (صفحة واحدة).
 *  - الدلائل: /browse/page/N?sort=…&status=…&genres[0]=… و
 *    /movies/page/N?sort=… — hasNext = رابط page/N+1 موجود.
 *  - البطاقات: a[href*='/anime/|/movie/|/watch/'] بداخلها img[src]
 *    والعنوان h3 (أو alt الصورة) + تقييم span:has(svg.ic).
 *  - البحث: صفحة /search?q= + اقتراح JSON /search/suggest?q=
 *    {results:[{title,slug,type,year,rating,poster,url}]} — تُدمجان.
 *  - صفحة الأنمي /anime/{slug}: h1 + h1+p (الاسم الإنجليزي)، بوستر
 *    img.rounded-xl.shadow-2xl أو og:image، قصة p.leading-relaxed،
 *    شارات النوع/الحالة، شبكة div.grid.grid-cols-2 (سنة/مدة/استوديو)،
 *    وسوم span.rounded-full، وحلقات: [data-episode-list] a أو
 *    ul.episodes-list-content li a أو div.episodes-card-container a
 *    أو ul#ULEpisodesList li a — وأحياناً onclick=openEpisode('b64')
 *    أو متغيرات سكربت processedEpisodeData/encodedEpisodeData/
 *    episodesData بـBase64 تحمل روابط الحلقات.
 *  - صفحة المشاهدة /watch/{slug}/{N}: meta[name=csrf-token] +
 *    sourcesUrl:'…' في JS (أو الافتراضي {watchUrl}/sources) →
 *    POST برؤوس AJAX (X-CSRF-TOKEN + X-Requested-With) → JSON
 *    {players/qualities:{4K|FHD|HD|SD:[{label,name,token}]},downloads}.
 *    ⚠ الموقع يحدّ /watch/stream-gate بـ5 طلبات/دقيقة — نحل 3
 *    توكنات كحد أقصى للحلقة (يفضَّل يونابلاي أولاً: توكن واحد يفتح
 *    كل الجودات).
 *  - حل التوكِن: POST /watch/stream-source/{t} ثم GET
 *    /watch/stream-gate/{t} (تحويل 302/JS) → رابط المضيف النهائي.
 *  - طبقة قديمة احتياطية: iframes + XOR (var _d/_s) + متغيرات
 *    Base64 + a[data-url] + جداول التحميل.
 *
 * المضيفون (خارج عائلات الموزّع الموحد المدعومة أصلاً — أبعدناها
 * بفاكات خاصة داخل الوحدة، مطابقة للامتداد المرجعي حرفياً):
 *  1) mid.yonaplay.net: POST api/init-session.php → {c,k} ثم
 *     api/sources.php {code} → qualities{4k/fhd/hd/sd:{servers:[{name,
 *     token}]}} ثم api/api.php {code,token,key} → {d} = AES-256-GCM
 *     (مفتاح = SHA-256(pageKey)، IV 12B، وسم 16B) → رابط مباشر
 *     (أو dotplay يُفك بدوره).
 *  2) dotplay.net: GET api.php?code={code} → {video_url|file}=Base64
 *     → MP4 مباشر.
 *  3) app.videas.fr: script#videas-embed-config {apiBaseUrl,embedId,
 *     opening} → GET api/visitor/embed/{id} برأس X-Embed-Opening →
 *     {playback_token,session_id,items[0].asset.uid} → POST
 *     api/visitor/playback/info/ → {hls_url:{url}} → m3u8.
 *  4) hgcloud.to/hglink.to/dhcplay: واجهات StreamHG (خلفيات packer)
 *     — مدعومة أصلاً في الموزّع الموحد (STREAMHG).
 *  5) البقية (ok.ru/mp4upload/dood/streamwish/uqload/voe/vidhide/
 *     vidbom/dailymotion/yourupload/mail.ru/soraplay…): تُصنَّف
 *     بـEmbedResolver.kindOf وتُفك بالموزّع الموحد.
 *  6) خزائن التحميل (mega/mediafire/4shared/workupload/wtsrv/gofile)
 *     تُستثنى — ليست مشاهدة.
 *
 * ★★★ v81 (2026-11-08 — قياس سجل تشخيص المستخدم «كل الأعمال لا
 * تشتغل»): الجذر — بعد حل تحدي CF بالمتصفح الخفي تُثبَّت هوية
 * WebView الأندرويد (UA جوال) لطلبات witanime.site المباشرة، بينما
 * صفحة المشاهدة تُبنى بـJS (أزرار الجودة FHD/HD/SD + أزرار
 * السيرفرات + المشغل عبر sourcesUrl AJAX) ولا تظهر في الخام إلا
 * لنسخة سطح المكتب (هوية الامتداد المرجعي الذي يعمل لدى المستخدم).
 * النتيجة السابقة: خام بلا أي سيرفر — التُقط إعلان a-ads كسيرفر
 * «Player [FHD]» وفشل فك حزمته بعد 24 ثانية. الإصلاح ثلاث طبقات:
 *   1) جلب صفحة المشاهدة مباشراً بهوية سطح مكتب صريحة (UA + لغة
 *      + Client Hints مطابقة للامتداد) — الترويسات الإضافية تتجاوز
 *      تثبيت هوية المضيف؛ الطلبات التابعة (sources/بوابة) بنفس هوية
 *      الصفحة التي نجحت.
 *   2) إن لم يحمل الخام علامات مشغل → عرض حقيقي بالمتصفح الخفي
 *      بمرساة «إطار مشغل غير إعلاني» (PLAYER_PROBE).
 *   3) حصاد المتصفح (HARVEST_PROBE): ضغط أزرار السيرفرات المعروفة
 *      نصاً (videas/yonaplay/hgcloud/mega…) واحداً تلو الآخر والتقاط
 *      كل إطار مشغل ظهر — تُجمع في سمة data-wt-found على وسم <html>.
 *  + مضيفو الإعلانات (a-ads وأشباهها) مرفوضون كسيرفرات نهائياً،
 *  + regex أوسع لـsourcesUrl، وبصمة تشخيصية عند خلو الصفحة من
 *    السيرفرات (تُظهر في سجل التشخيص ما تحتويه الصفحة فعلاً).
 *
 * ★★★ v82 (2026-11-08 — سجل تشخيص المستخدم «كل الأعمال لا تشتغل»
 * للمرة الثانية، الإصدار 81): الجذر الحقيقي قُطع بمقارنة ثلاثة
 * implementations عاملة اليوم على الموقع نفسه (امتداد المستخدم
 * المرجعي + امتداد Aniyomi‏ (salmanbappi، إصلاح 2026-10-17) +
 * امتداد mehdigm-stream):
 *   1) قيمة sourcesUrl داخل صفحة المشاهدة مُرمّزة بكيانات HTML
 *      (&quot;…&quot; / &#39;…&#39;) أو مضمّنة في كتلة JSON — فالـregex القديم
 *      (اقتباس مباشر فقط) لم يطابقها قط وسقط إلى {watchUrl}/sources
 *      وهو مسار غير موجود أصلاً ← Laravel‏ 404‏ (24 بايت
 *      {"message":"Not Found"}) ← صفر سيرفرات في كل عمل (قياس
 *      بلاك كلوفر/وان بيس/هنتر/الفيلم). الإصلاح: استخراج بخمس صيغ
 *      (مفرد/مزدوج/&quot;/&#39;/&#x27;) + كتلة JSON "sourcesUrl":"…" +
 *      سمة data-watch-config، مع فك الكيانات و\/.
 *   2) بوابة التحويل: الردّ على POST‏ stream-source يحمِل بنفسه
 *      {gateUrl, referrerPolicy} — والبوابة ترد 404 إذا أُرسل معها
 *      Referer (توثيق امتداد Aniyomi: «WitAnime gate returns 404
 *      when Referer is sent») — كنا نرسل Referer دائماً. الآن:
 *      بلا Referer إلا إذا referrerPolicy=origin، وفتح iframe
 *      صفحة البوابة نفسها عند 200، وتتبع finalUrl عند التحويل.
 *   3) مخطط بيان موسّع: players/downloads بمستوى أعلى + مخطط قديم
 *      متداخل versions.<sub|dub>.{players,downloads}، مع إعادة
 *      محاولة واحدة على 429، وبث تدريجي للسيرفرات عبر sourcesLoader
 *      (كل توكن يُحل ← يظهر فوراً في الشاشة بدل انتظار الكل).
 *
 * ★★★ v86 (2026-11-09 — سجل تشخيص v85 «مزال لم يشتغل ولا عمل»):
 * سجل v85 أثبت تقدماً حاسماً وسطاً واحداً مكسوراً: بيان /sources
 * عاد 200 أخيراً (طبقة «جسد الموقع») فظهرت 11+11 توكناً لبلاك
 * كلوفر و4+5 لوان بيس — ثم ردّ POST‏ /watch/stream-source/{token}
 * بـ404 لكل توكن ← صفر سيرفرات. المقارنة الحرفية مع امتداد
 * Aniyomi العامِل (ar.witanime — salmanbappi 2026-10-17) كشفت
 * الفارق الجوهري: الامتداد يلتقط رؤوس Set-Cookie من ردّ صفحة
 * المشاهدة ومن ردّ بيان sources **يدوياً** ويمررها لكل طلب بوابة
 * (جلسة Laravel = هوية البوابة) بينما كنا نركن للكوكيز الضمنية.
 * إعادة البناء الكاملة لمسار المشاهدة على ثلاث طبقات:
 *   1) المسار A (مباشر، Aniyomi حرفياً): التقاط Set-Cookie لكل ردّ
 *      (Http.fetchWithSetCookies/postWithSetCookies تثبّتها في
 *      المخزن فوراً) + ثلاثة أشكال طلب لبيان sources بالترتيب:
 *      القياسي (رؤوس AJAX + X-CSRF-TOKEN) ثم X-XSRF-TOKEN من
 *      كوكي XSRF ثم نموذج _token — والشكل الفائز يُستخدم لترخيص
 *      stream-source نفسه، مع إعادة محاولة على 429.
 *   2) المسار C (الطبقات القديمة الفورية على الخام) كما هو.
 *   3) المسار B (مضمون — سياق الصفحة الحية): تحميل صفحة المشاهدة
 *      في المتصفح الخفي ثم تنفيذ سلسلة البوابة كلها **داخل الصفحة**
 *      (fetch بجلسة المتصفح الكاملة: بيان sources + ترخيص حتى 4
 *      توكنات) ثم تحويل البوابة عبر تنقّل مستوى أعلى بلا Referer
 *      (WebViewFetch.evaluateInPage + navigateCapture) — الخادم
 *      يرى طلبات الصفحة نفسها فلا 404. حصاد النقرات القديم
 *      (HARVEST_PROBE — 42-58 ثانية بلا نجاح قط) حُذف.
 *   + بصمة تشخيصية v86 تعرض المستخرج الفعلي وحالة كل شكل/بوابة.
 *
 * ★★★ v90 (2026-11-09 — سجل تشخيص المستخدم 771 حدثاً، الإصدار 89/94):
 * البوابة الحية بمبدأ «الموقع يعمل ونحن نسجّل»: القياس المتعاقب أثبت
 * أن كل أشكال «نطلب نحن» (المسار المباشر بأشكاله الثلاثة، ثم fetch
 * داخل الصفحة بجلسة المتصفح نفسها) تُردّ 404/429 — بينما بوابة v87
 * التي «سجّلت الشبكة ونقرت أزرار الموقع» استخرجت 5 سيرفرات حية
 * (mp4upload×2 + wingsmob×3) في 21 ثانية. المسار B أُعيد بناؤه
 * بالكامل حول ذلك الدرس (WebViewFetch.harvestInPage):
 *   1) خطاف fetch/XHR يسجّل أجسام ردود /sources وstream-source
 *      التي يصدرها الموقع نفسه (بروتوكوله الصحيح دائماً).
 *   2) نقر أزرار الموقع تباعاً (سيرفر/جودة/تسمية) — عنصر واحد كل
 *      ~1.4ث، معلَّم بسمة كي لا يتكرر، ولا يُلمس أي عنصر داخل رابط
 *      حقيقي كي لا يُختطف المستند.
 *   3) الحصاد من أربع قنوات: وسائط <video> المباشرة، إطارات المشغل
 *      (خاصية src = الوجه النهائي بعد تحويل البوابة)، عناوين خارجية
 *      من سجل شبكة المتصفح (وسائط <video> لا تمرّ عبر fetch!)،
 *      وأجسام الترخيص المسجلة (gateUrl) أو بوابات التنقل المحجوبة.
 *   4) الجولة الثانية للمسار المباشر: شكل _token وحده (توفير حصة
 *      429) · ومنارة التتبع الشبه فارغة (wingsmob/23?uuid برد 1B)
 *      تُرفض عند الهبوط بدل حرق ربع دقيقة في فك حزمة وهمية.
 *  + إصلاح مضيف mp4upload في الموزّع الموحد (صيغة embed-{id}.html
 *    تعطي صفحة مشغل videojs بالرابط المباشر — انظر EmbedResolver v90).
 *
 * ★★★ v91 (2026-11-09 — سجل تشخيص المستخدم 927 حدثاً، الإصدار 90/95):
 * القياس الحاسم من جلسة 16:42+: كل حصادات v90 عرضت «3 سيرفرات» كلها
 * wingsmob وهمية (وفي بناءات سابقة حتى fonts.googleapis!) وصفر نجاح —
 * قياس مباشر من المختبر حسم هوية الثلاثية:
 *   • wingsmob.com/20 يرد Content-Type: application/javascript — سكربت
 *     بصمة FingerprintJS (39KB) يبني منارة //wingsmob.com/23 بنفسه
 *     (He="//wingsmob.com/23" في الكود) ويقرأ حاجب الإعلانات بعناصر
 *     قياس offsetWidth — بنية تتبع/إعلانات كاملة لا سيرفرات فيديو.
 *   • wingsmob.com/1/{pk}‏ 84.7KB جسد جافاسكربت خام بلا أي علامة مشغل.
 * الإصلاحات الأربعة:
 *   1) تصفية حاسمة للسيرفرات الوهمية: wingsmob وعائلة البصمة في
 *      WEB_JUNK + wingsmob محذوف من regex نقر السيرفرات + روابط
 *      سجل الشبكة لا تُقبل كسيرفرات إلا بمضيف فيديو معروف أو امتداد
 *      وسائط (الإطارات تبقى متساهلة — إنها تضمينات وضعها الموقع).
 *   2) كاشف السكربت الخام في الموزّع (EmbedResolver v91): جسد بلا أي
 *      وسم HTML يبدأ بـ(function/!function/var → فشل فوري صادق (~ثانية)
 *      بدل 24-30 ثانية «فشل فك حزمة المشغل» المضللة.
 *   3) بروتوكول البوابات الكامل (بروتوكول الامتداد العامِل CloudStream):
 *      كل بوابة محصودة تُرخَّص أولاً (POST stream-source/download-source
 *      بجسد فارغ + X-CSRF-TOKEN + هوية سطح المكتب) ثم تُفتح بمرجع جذر
 *      الموقع + Sec-Fetch-Dest: iframe — الجلب الأعزل كان يرد 404 دائماً
 *      (بوابات=0/3 في كل جلسات v90). والبوابة المزدوجة (مرجع الجذر ثم
 *      بلا مرجع) في حل التوكنات أيضاً.
 *   4) حمية الطلبات + ذاكرة البيان: بيان sources بطلبين اثنين لا 6-9
 *      (404 يوقف السلسلة — لا جولة تجديد جلسة)، بيان ناجح يُخزَّن عشر
 *      دقائق، توكنات 3 بتباعد 1.2ث، نقرات الحصاد 6 لا 12 — حدّ الموقع
 *      5/دقيقة كان يُستنزف في ثوانٍ فتتحول كل الطلبات 404/429 (قياس:
 *      أول جلسات اليوم نجحت ثم كل ما بعدها فشل).
 *   5) تشخيص صادق: الحصاد يسجّل حالات طلبات البيان المسجلة («بيان-
 *      مسجّل=404» أم «لا طلب») والبصمة تعرض خامة sourcesUrl حرفياً —
 *      السجل القادم يجيب حاسمياً هل الصفحة نفسها تطلب بيانها وبأي رمز.
 *
 * ★★★ v123 (2026-11-29 — سجل تشخيص المستخدم s2d2i41، V1.0.122،
 * «لا سيرفرات» على بيرس وبليتش مع بيان مسجّل 200 و11/10 توكِنات):
 * القياس المنطقي للسجل حسم ثلاث علل مركّبة لا تحتاج تغيّر الموقع
 * لتُفسَّر (واحدة قاتلة في v122 نفسها):
 *   1) خطأ CORS القاتل في ترخيص v122 داخل الصفحة: جلب البوابة كان
 *      fetch(redirect:'follow', credentials:'include') — حين تردّ
 *      البوابة بتحويل 302 إلى المشغل الخارجي (mp4upload/…) يصبح
 *      الطلب عابراً للنطاقات مع اعتمادات فيرفضه المتصفح بـCORS
 *      صامتاً (المعالج الفارغ يبتلعه) — فالوجه النهائي لا يُلتقط
 *      بهذه القناة أبداً مهما نجح الترخيص («محصودة=0» رغم
 *      ترخيص-داخلي=7/8). القناة الصحيحة كانت دوماً الإطار المخفي
 *      (لا CORS عليه) الذي يهبط تحويله في سجل شبكة WebView
 *      (netUrls) — وهي تعمل أصلاً، لكن جوائز البوابات كانت
 *      تُحرق قبل وصولها إليها (البند 2).
 *   2) استنزاف حدّ الموقع (5/دقيقة على مسارات ‹watch…-source› و‹watch…-gate› —
 *      سجل بليتش: 429 على أفضل توكنين): كل محاولة حلقة واحدة كانت
 *      تطلق ~17-20 طلباً في نصف دقيقة (2 بيان sources خارجي مقيس
 *      404 دائماً منذ v90 + 8 ترخيصات داخلية + 8 بوابات افتراضية
 *      تُفتح حتى بلا gateUrl + أفضل-توكنين خارجي مقيس 404 منذ
 *      v120 + إعادة محاولة 429) — كلها ضد حدّ 5/دقيقة، فتفشل
 *      الطلبات الأولى الصالحة أيضاً وتُجوَّع سلسلة الموقع نفسه
 *      (نقرات أزراره كانت تُردّ 429 فلا يبني مشغّله: خارجية=0).
 *   3) لا رؤية للبروتوكول الحالي: إن غيّر الموقع نقاطه بعد
 *      2026-11-09 فالبصمات الحالية لا تُظهر ذلك (عدّاد ترخيص-داخلي
 *      بلا رموز ولا أجساد).
 * الإصلاح (مسار v90 «الموقع يعمل ونحن نسجّل» مقوّياً):
 *   • داخل الصفحة: ترخيص توكِنين اثنين فقط (أولوية مضيفي فيديو
 *     معروفين) بتباعد 2.5ث + توكِن تحميل عند فراغ القائمة — والبوابة
 *     تُفتح إطاراً مخفياً حصراً (قناة netUrls الصحيحة) ولا تُطلب
 *     fetch إطلاقاً (موته بـCORS) ولا تُفتح المسارات الافتراضية
 *     إلا إذا عاد الترخيص بgateUrl فعلي.
 *   • إسقاط كل الترخيص خارج الصفحة (كل قياسات v85→v122: OkHttp
 *     يردّ 404 دائماً — الجلسة مربوطة بالمتصفح): مسار A يكتفي
 *     بطلبي بيان (بلا إعادة 429) + استخراج أي روابط مباشرة من
 *     البيان (تأمين بروتوكول متغير) — وبوابات OkHttp (④/⑤ القديمة)
 *     أُسقطت بالكامل.
 *   • تشخيص البروتوكول الحاسم: الخطاف يسجّل رموز ردود الترخيص
 *     (licLog) وجسد أول ردّ (licBody) وكل POST على مسارات ‹watch› من
 *     الموقع نفسه أو منّا (netLog مع جسدي الردّين الأولين) + مصدر
 *     دالة watchPlayer الحية (wpSrc — البروتوكول الفعلي للموقع
 *     حرفياً) وقائمة سكربتاته — السجل القادم يكشف أي تغيّر موقع
 *     في نقاط النهاية فوراً.
 *   • دوال الترخيص الخارجية (resolveWatchToken/resolveDownloadToken/
 *     resolveGateToken/openGateUrl…) أُبقيت بلا استدعاء لسهولة
 *     إعادة وصلها إن عاد الموقع لسياسة جلسات متساهلة (نمط امتداد
 *     CloudStream المرجعي الذي يعمل كله بOkHttp بجلسة واحدة).
 *
 * ★★★ v124 (2026-11-30 — سجل تشخيص المستخدم s2xzp3c على V1.0.123 +
 * مستودع re-3arabi المرجعي «يتانمي تعمل فيه» المُحدَّث اليوم نفسه):
 * السجل حسم التشخيص نهائياً: طلب الصفحة نفسِها لبيان sources رجع 200
 * بثمانية توكنات (بيان-مسجّل=200 · بيان=8 توكن) بينما كل طلباتنا —
 * الأصيلة والداخلية معاً — رُدّت 404 مزيفة ({"message":"Not Found."})
 * والقاسم المشترك الوحيد: ترويسة X-Requested-With يحملها كودنا حصراً
 * (المتصفح الحقيقي لا يرسلها في fetch قط — إشارة كشط كلاسيكية تردّها
 * حماية الموقع بـ404). الامتداد المرجعي المرافق (WitanimeProvider،
 * CloudStream) ينجح اليوم كله بOkHttp أصيل **بلا** هذه الترويسة —
 * فأُعيد وصل المسار الأصيل ببروتوكوله الحرفي:
 *   • شكل طلب بيان جديد «re3arabi» أولاً (بلا X-Requested-With،
 *     Accept: application/json فقط، سطح مكتب + client hints دائماً،
 *     تأخير 300ms بعد جلب الصفحة) ثم القديمان «قياسي» و«_token»
 *     احتياطاً.
 *   • الترخيص الأصيل يعود (أُسقط في v123): توكِن مُرمَّز URLEncoder،
 *     بوابة بلا اتباع التوجيه (هدف Location) مع احترام referrerPolicy
 *     (المرجع فقط عند policy=origin وإلا فلا مرجع أصلاً)، بتباعد 2ث
 *     بين السيرفرات (حدّ الموقع 5/دقيقة) + ذاكرة بوابات 10 دقائق.
 *   • إيقاف مبكر لتوفير الحصة: 429 أو ثلاثة توكنات متتالية 404/403
 *     توقف السلسلة — والبقية للحصاد الحي (المسار B).
 *   • الحصاد الحي أُصلح هو الآخر: ترخيصه الداخلي أسقط X-Requested-With
 *     ورقّم التوكِن بencodeURIComponent (وطلبة الرفس كذلك).
 */
object WitanimeSite : SiteModule {

    override val id = "witanime2" // «witanime» محجوز للمصدر 6 (ريتو)
    override val title = "ويتا أنمي"
    override val tagline = "ويت أنمي — أنمي مترجم وأفلام الأنمي"
    override val accentColor = 0xFF8E2DE2
    // ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر
    override val category = SiteCategory.ANIME

    override val browseTabs = listOf(
        BrowseTab("new_eps", "أحدث الحلقات"),
        BrowseTab("seasonal", "أنميات الموسم"),
        BrowseTab("ongoing", "أنميات مستمرة"),
        BrowseTab("views", "الأكثر مشاهدة"),
        BrowseTab("rated", "الأعلى تقييماً"),
        BrowseTab("movies", "أفلام الأنمي"),
        BrowseTab("action", "أكشن"),
        BrowseTab("shounen", "شونين"),
        BrowseTab("romance", "رومانسية"),
    )

    /** مسار كل تبويب (نوع | استعلام) */
    private val tabs = mapOf(
        "new_eps" to ("ajax" to ""),
        "seasonal" to ("page" to "/seasonal"),
        "ongoing" to ("browse" to "sort=Most+Viewed&status=ongoing"),
        "views" to ("browse" to "sort=Most+Viewed"),
        "rated" to ("browse" to "sort=Top+Rated"),
        "movies" to ("movies" to "sort=Most+Viewed"),
        "action" to ("browse" to "genres%5B0%5D=action&sort=Most+Viewed"),
        "shounen" to ("browse" to "genres%5B0%5D=shounen&sort=Most+Viewed"),
        "romance" to ("browse" to "genres%5B0%5D=romance&sort=Most+Viewed"),
    )

    /** سقف السيرفرات المعروضة للحلقة */
    private const val SOURCES_CAP = 12

    /** ★★★ v91 — ذاكرة بيان sources (عشر دقائق): توفيراً لحدّ المعدل —
     *  دخول متكرر لنفس الحلقة يعيد استخدام البيان بلا أي طلب شبكة */
    private val manifestCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

    /** ★★★ v124 — ذاكرة بوابات التوكنات (توكن → رابط تضمين، عشر دقائق):
     *  إعادة فتح نفس الحلقة تعيد السيرفرات المحلولة بلا أي ترخيص —
     *  حدّ الترخيص 5/دقيقة أثمن من أن يُحرق على حلقة شوهدت للتو */
    private val gateCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

    /**
     * ★★★ v90 — خطاف الحصاد الحي: يُحقن في أطوار الصفحة كلها (بدء/
     * اقتران/اكتمال — مُفرَد بعلامة __wtHooked) ويلفّ fetch و
     * XMLHttpRequest ليسجّل أجسام ردود نقاط بيانات witanime
     * (/sources وstream-source وdownload-source) داخل
     * window.__wtHarvest — الموقع نفسه يطلب ببروتوكوله الصحيح فلا
     * 404 (قياس سجل الجهاز: كل أشكال «نطلب نحن» رُدّت 404/429،
     * بينما بوابة v87 «مسجّل شبكة + نقر أزرار الموقع» نجحت).
     */
    private const val WT_HARVEST_HOOK =
        "(function(){try{" +
            "if(window.__wtHooked)return;window.__wtHooked=true;" +
            "if(!window.__wtHarvest)window.__wtHarvest={sources:[],gates:[],iframes:[],media:[],clicks:0,done:false,licensed:0,gateFaces:[],faces:[],tokens:0,licLog:[],licBody:'',netLog:[],netBodies:0,wpSrc:'',scripts:[]};" +
            "function rec(a,u,s,b){try{a.push({u:String(u).slice(0,200),s:(s|0),b:String(b||'').slice(0,8000)})}catch(e){}}" +
            "function imp(u){return typeof u==='string'&&(u.indexOf('/sources')>=0||u.indexOf('stream-source')>=0||u.indexOf('download-source')>=0)}" +
            // ★★★ v120 — الترخيص داخل الصفحة: سجل الجهاز s1mvrdx أثبت أن
            //   بيان sources يُستخرج داخل الصفحة (200، 9 توكنات) بينما
            //   ترخيص stream-source خارجها (OkHttp) يرد 404 دائماً —
            //   الموقع يربط الترخيص بجلسة المتصفح نفسها. فور وصول البيان
            //   نستخرج التوكنات ونرخّص كل توكن بfetch من داخل الصفحة
            //   (بكوكيز الصفحة وجلستها كاملة) ثم نفتح البوابة التي يردّها
            //   الترخيص (window.open في إطار مخفي لا يُختطف المستند) —
            //   الإطارات الناتجة يحصدها الاستقصاء (WT_HARVEST_POLL).
            "function wtLicenseTokens(manifestText){" +
            "try{" +
            // ★ v121 — درع الترخيص المزدوج: البيان قد يصل مرتين (طلب
            //   الموقع + ركلتنا الاضطرارية) — الترخيص يبدأ مرة واحدة فقط
            //   وإلا تُحرق توكنات مضاعفة على حدّ الموقع 5/دقيقة
            "var H0=window.__wtHarvest;if(H0.licStarted)return;H0.licStarted=true;" +
            "var j;try{j=JSON.parse(manifestText)}catch(e){return}" +
            "var toks=[];var dlT='';" +
            "function pushTok(o,qk){try{if(o&&o.token&&String(o.token).length>7&&toks.length<12){var t=String(o.token);var ex=false;for(var i=0;i<toks.length;i++){if(toks[i].t===t)ex=true}if(!ex)toks.push({t:t,n:String(o.label||o.name||''),q:qk||''})}}catch(e){}}" +
            // ★★★ v123 — تأمين بروتوكول متغير: أي مدخل بيان يحمل رابط
            //   http مباشاً (url/link/file/embed/…) يُسجَّل وجهاً فوراً
            //   بلا ترخيص — إن تحوّل الموقع للروابط المباشرة ظهرت
            //   السيرفرات من البيان نفسه
            "function pushDirect(o){try{if(!o)return;var ks=['url','link','file','embed','video_url','src','player_url'];for(var c=0;c<ks.length;c++){var v=o[ks[c]];if(typeof v==='string'&&v.indexOf('http')===0&&H0.faces.indexOf(v)<0)H0.faces.push(v)}}catch(e){}}" +
            "function scanPlayers(pm,qk){if(!pm)return;for(var k in pm){var a=pm[k];if(a&&a.length){for(var i=0;i<a.length;i++){pushTok(a[i],k);pushDirect(a[i])}}}}" +
            "function scanDownloads(dm){if(!dm)return;for(var k in dm){var a=dm[k];if(a&&a.length){for(var i=0;i<a.length;i++){try{if(a[i]&&a[i].token&&!dlT)dlT=String(a[i].token);pushDirect(a[i])}catch(e){}}}}}" +
            "scanPlayers(j.players,'');scanDownloads(j.downloads);" +
            "if(j.versions){for(var v in j.versions){var vo=j.versions[v];if(!vo)continue;scanPlayers(vo.players,v);scanDownloads(vo.downloads)}}" +
            // ★★★ v123 — حمية حدّ الموقع (5/دقيقة): توكِنان اثنان فقط
            //   بتباعد 2.5ث (كانت 8 ترخيصات×1.4ث + 8 بوابات افتراضية =
            //   استنزاف الحدّ فتُردّ الطلبات كلها 404/429 — سجل s2d2i41:
            //   بليتش كله 429) — الأولوية لمضيفي فيديو معروفين
            "var PRIO=/yonaplay|videas|hgcloud|hglink|mp4upload|ok|dailymotion|videa|streamwish|wishembed|filelions|vidhide|voe|dood|uqload|soraplay|yourupload|mail/i;" +
            "var pick=[];var used={};" +
            "for(var z=0;z<toks.length&&pick.length<2;z++){if(PRIO.test(toks[z].n)&&!used[toks[z].t]){pick.push(toks[z]);used[toks[z].t]=1}}" +
            "for(var z2=0;z2<toks.length&&pick.length<2;z2++){if(!used[toks[z2].t]){pick.push(toks[z2]);used[toks[z2].t]=1}}" +
            "if(pick.length===0&&dlT)pick.push({t:dlT,n:'download',q:'',dl:1});" +
            "window.__wtHarvest.tokens=pick.length;" +
            "var ctk='';try{var mt=document.querySelector('meta[name=csrf-token]');if(mt)ctk=(mt.content||'').trim()}catch(e){}" +
            "var H=window.__wtHarvest;" +
            "function licOne(tk,isDl){" +
            "try{" +
            // ★★★ v124 — التوكِن يُرمَّز encodeURIComponent والترويسة القاتلة
            //   X-Requested-With تُحذف نهائياً: قياس s2xzp3c حسم أن كل
            //   طلب يحملها يُردّ 404 مزيفاً وطلب الصفحة نفسها بلاها = 200
            "var path=(isDl?'/watch/download-source/':'/watch/stream-source/')+encodeURIComponent(tk);" +
            "fetch(location.origin+path,{method:'POST',credentials:'include'," +
            "headers:{'X-CSRF-TOKEN':ctk,'Accept':'application/json'}})" +
            ".then(function(r){return r.text().then(function(t){" +
            // ★★★ v123 — رمز كل ردّ ترخيص + جسد أول ردّ يُصدَّران
            //   (تشخيص حاسم: هل 404/429/200؟ وماذا يعيد الموقع فعلاً؟)
            "H.licLog.push(String(r.status));" +
            "if(!H.licBody&&t)H.licBody=String(t).slice(0,300);" +
            "H.licensed++;" +
            // ★★★ v123 — تأمين بروتوكول متغير في ردّ الترخيص: أي رابط
            //   http خارجي مباشر يُسجَّل وجهاً فوراً — إن أصبح الترخيص
            //   يعيد الرابط النهائي مباشرة التقطناه هنا
            "var gu='';try{var j2=JSON.parse(t);if(j2.gateUrl)gu=String(j2.gateUrl);" +
            "var dks=['url','link','file','embed','video_url','player_url','src'];" +
            "for(var c=0;c<dks.length;c++){var vv=j2[dks[c]];" +
            "if(typeof vv==='string'&&vv.indexOf('http')===0&&vv.indexOf(location.origin)<0&&H.faces.indexOf(vv)<0)H.faces.push(vv)}}catch(e){}" +
            // ★★★ v123 — الإطار المخفي هو القناة الوحيدة الصحيحة لفتح
            //   البوابة: جلب fetch مع credentials يُرفض بـCORS لحظة
            //   تحويل 302 للمضيف الخارجي (خطأ v122 القاتل: محصودة=0
            //   مهما نجح الترخيص) — الإطار يتبع التحويل طبيعياً وهبوطه
            //   يُسجَّل في شبكة WebView (netUrls) — ولا تُفتح بوابة إلا
            //   إذا عاد الترخيص بgateUrl فعلي (لا مسارات افتراضية عمياء
            //   كانت تحرق حدّ الموقع على بوابات غير مرخّصة)
            "if(gu){" +
            "var full=(gu.indexOf('http')===0)?gu:(location.origin+gu);" +
            "var fr=document.createElement('iframe');fr.style.width='1px';fr.style.height='1px';fr.style.position='fixed';fr.style.left='-9999px';" +
            "fr.style.opacity='0';fr.setAttribute('tabindex','-1');fr.setAttribute('referrerpolicy','no-referrer');fr.src=full;fr.dataset.wtGate='1';" +
            "try{document.body.appendChild(fr)}catch(e1){}" +
            "H.gateFaces.push(full);" +
            "setTimeout(function(){try{if(fr.parentNode)fr.parentNode.removeChild(fr)}catch(e2){}},14000);" +
            "}" +
            "})},function(){try{window.__wtHarvest.licLog.push('ERR')}catch(e3){}})" +
            "}catch(e){}}" +
            "for(var q=0;q<pick.length;q++){(function(item,ix){setTimeout(function(){licOne(item.t,!!item.dl)},ix*2500)})(pick[q],q)}" +
            "}catch(e){}}" +
            "try{var of=window.fetch;if(of&&!of.__wth){var wf=function(){" +
            "var a0=arguments[0];var u=(typeof a0==='string')?a0:((a0&&a0.url)||'');" +
            "var md=String((arguments[1]&&arguments[1].method)||(a0&&a0.method)||'GET').toUpperCase();" +
            "var pr;try{pr=of.apply(this,arguments)}catch(e0){throw e0}" +
            "try{var HN=window.__wtHarvest;" +
            // ★★★ v123 — سجل بروتوكول الموقع نفسه: كل طلب على /watch/*
            //   (من الموقع أو منّا) يُسجَّل بمنهجه ورمز ردّه، وجسد أول
            //   ردَّين يُصدَّر — إن غيّر الموقع نقاطه ظهرت هنا فوراً
            "if(HN&&typeof u==='string'&&u.indexOf('/watch/')>=0&&" +
            "(u.indexOf(location.origin)===0||u.charAt(0)==='/')&&HN.netLog.length<24){" +
            "var en={m:md,u:u.slice(0,140)};HN.netLog.push(en);" +
            "pr.then(function(r){try{en.s=r.status}catch(eA){}" +
            "try{if((HN.netBodies|0)<2){r.clone().text().then(function(t){try{en.body=String(t).slice(0,400);HN.netBodies=(HN.netBodies|0)+1}catch(eB){}})}}catch(eC){}},function(){})}" +
            "if(imp(u)){pr.then(function(r){try{r.clone().text().then(function(t){" +
            "if(u.indexOf('/sources')>=0){rec(window.__wtHarvest.sources,u,r.status,t);wtLicenseTokens(t)}" +
            "else rec(window.__wtHarvest.gates,u,r.status,t)})}catch(e1){}},function(){})}}catch(e2){}" +
            "return pr};" +
            "try{for(var k in of)wf[k]=of[k]}catch(e3){}try{wf.__wth=true}catch(e4){}window.fetch=wf}}catch(e){}" +
            "try{var oo=XMLHttpRequest.prototype.open;if(oo&&!oo.__wth){var wo=function(m,u){" +
            "try{var x=this;var mu=String(m||'GET').toUpperCase();var uu=String(u||'');" +
            "var HN2=window.__wtHarvest;" +
            "if(HN2&&uu.indexOf('/watch/')>=0&&(uu.indexOf(location.origin)===0||uu.charAt(0)==='/')&&HN2.netLog.length<24){" +
            "var en2={m:mu,u:uu.slice(0,140)};HN2.netLog.push(en2);" +
            "x.addEventListener('load',function(){try{en2.s=x.status;" +
            "if((HN2.netBodies|0)<2&&String(x.responseText||'').length){en2.body=String(x.responseText).slice(0,400);HN2.netBodies=(HN2.netBodies|0)+1}}catch(e2b){}})}" +
            "if(imp(uu)){x.addEventListener('load',function(){try{" +
            "var wu=x.__wu||uu;" +
            "if(wu.indexOf('/sources')>=0){rec(window.__wtHarvest.sources,wu,x.status,x.responseText);wtLicenseTokens(x.responseText)}" +
            "else rec(window.__wtHarvest.gates,wu,x.status,x.responseText)}catch(e1){}})}x.__wu=uu}catch(e2){}" +
            "return oo.apply(this,arguments)};wo.__wth=true;XMLHttpRequest.prototype.open=wo}}catch(e3){}" +
            "}catch(e){}})()"

    /**
     * ★★★ v90 — استقصاء الحصاد الحي (كل ~1.4ث داخل الصفحة):
     *  ① يجمع إطارات المشغل الحالية (خاصية src تعكس الرابط النهائي
     *     بعد تحويل البوابة) ووسائط <video> الظاهرة.
     *  ② ينقر زراً واحداً كل دورة بترتيب: زر سيرفر باسم مضيف معروف →
     *     زر جودة (FHD/HD/SD) → تسمية عربية (مشاهدة/سيرفر…) — عناصر
     *     داخل روابط حقيقية لا تُلمس أبداً كي لا يُختطف المستند،
     *     والنقر يعلَّم بسمة data-wt-c فلا يتكرر.
     *  ③ يرفع done عند: وسائط مباشرة ظهرت، أو بيان + إطاران خارجيان،
     *     أو 3 إطارات، أو نفاد النقرات.
     *  ④ يعيد JSON الحالة (مع csrf الصفحة الحية) للمستدعي.
     */
    private const val WT_HARVEST_POLL =
        "(function(){try{" +
            "var H=window.__wtHarvest;if(!H)H=window.__wtHarvest={sources:[],gates:[],iframes:[],media:[],clicks:0,done:false,polls:0,kicked:false};" +
            "try{H.polls=(H.polls|0)+1}catch(e0){}" +
            "var AD=/a-ads\\.com|googlesyndication|doubleclick|popads|adcash|propellerads|monetag|adsterra|exoclick|juicyads|mgid|taboola|outbrain|cloudflareinsights|wingsmob/i;" +
            "var HOME=location.origin||'';" +
            "try{document.querySelectorAll('iframe').forEach(function(f){" +
            "var sp='';try{sp=f.src||''}catch(e0){}" +
            "var sa=f.getAttribute('src')||f.getAttribute('data-src')||'';" +
            "[sp,sa].forEach(function(s){if(s&&s.length>10&&/^(https?:)?\\/\\//.test(s)&&!AD.test(s)&&H.iframes.indexOf(s)<0&&s.indexOf('about:')<0)H.iframes.push(s)})})}catch(e1){}" +
            "try{document.querySelectorAll('video source[src],video[src]').forEach(function(v){" +
            "var s='';try{s=v.src||v.getAttribute('src')||v.currentSrc||''}catch(e2){}" +
            "if(s&&s.length>10&&H.media.indexOf(s)<0)H.media.push(s)})}catch(e3){}" +
            "try{" +
            "var SRV=/mega|yonaplay|mp4upload|videas|hgcloud|hglink|uqload|dood|ok\\.?ru|okvideo|streamwish|wishembed|sfastwish|filelions|vidhide|voe|soraplay|yourupload|mail\\.?ru|dailymotion|videa|sibnet|vidbom|dotplay|4shared|turboup/i;" +
            "var QRE=/^(4K|FHD|HD|SD|1080p?|720p?|480p?|UHD)\$/i;" +
            "var ARB=/مشاهدة|تشغيل|سيرفر|مترجم|مدبلج|فوري/;" +
            "function navParent(el){try{var p=el.closest('a[href]');if(p){var h=p.getAttribute('href')||'';" +
            "if(h&&h!=='#'&&h.indexOf('javascript:')!==0)return true}}catch(e){}return false}" +
            "var list=document.querySelectorAll('button,[role=button],li,span[onclick],div[onclick],a[href=\"#\"],a[href=\"\"]');" +
            "var pick=null,i;" +
            "for(i=0;i<list.length&&!pick;i++){var el=list[i];var t=(el.textContent||'').trim();" +
            "if(!t||t.length>30)continue;if(el.hasAttribute('data-wt-c'))continue;if(navParent(el))continue;" +
            "if(SRV.test(t))pick=el}" +
            "if(!pick)for(i=0;i<list.length&&!pick;i++){var el2=list[i];var t2=(el2.textContent||'').trim();" +
            "if(!t2||t2.length>12)continue;if(el2.hasAttribute('data-wt-c'))continue;if(navParent(el2))continue;" +
            "if(QRE.test(t2))pick=el2}" +
            "if(!pick)for(i=0;i<list.length&&!pick;i++){var el3=list[i];var t3=(el3.textContent||'').trim();" +
            "if(!t3||t3.length>20)continue;if(el3.hasAttribute('data-wt-c'))continue;if(navParent(el3))continue;" +
            "if(ARB.test(t3))pick=el3}" +
            "if(pick&&H.clicks<6){try{pick.setAttribute('data-wt-c','1');pick.click();H.clicks++}catch(e4){}}" +
            "}catch(e5){}" +
            "try{" +
            "if(!H.kicked&&H.polls>=4&&H.sources.length===0){" +
            "H.kicked=true;" +
            "var su='';" +
            "try{var whtml=String(document.documentElement.innerHTML);" +
            "var wm=whtml.match(/sourcesUrl['\"]?\\s*[:=]\\s*['\"]([^'\"]+)['\"]/);" +
            "if(wm)su=wm[1].replace(/&quot;/g,'\"').replace(/&#0*39;/g,\"'\").replace(/&amp;/g,'&');" +
            "if(su.indexOf('/')===0)su=location.origin+su;" +
            "else if(su.indexOf('http')!==0&&su.length>1)su=location.href.replace(/[^/]*$/,'')+su}" +
            "catch(e6){}" +
            "var ctk='';try{var mt=document.querySelector('meta[name=csrf-token]');if(mt)ctk=(mt.content||'').trim()}catch(e7){}" +
            "if(su&&su.indexOf(HOME)>=0&&ctk)" +
            // ★★★ v124 — الرفس بلا X-Requested-With وبترميز re-3arabi
            "try{fetch(su,{method:'POST',credentials:'include'," +
            "headers:{'X-CSRF-TOKEN':ctk,'Accept':'application/json'}}).catch(function(){})}catch(e8){}" +
            "}" +
            "}catch(e9){}" +
            "try{" +
            "var haveM=false;for(var q=0;q<H.sources.length;q++){var x=H.sources[q];" +
            "if(x.s>=200&&x.s<300&&(x.b||'').indexOf('\"token\"')>=0){haveM=true;break}}" +
            "var emb=0;for(var w=0;w<H.iframes.length;w++){var u2=H.iframes[w];if(!AD.test(u2)&&u2.indexOf(HOME)<0)emb++}" +
            // ★★★ v120 — بوابات الترخيص الداخلي: الترخيص يستغرق توكنات
            //   متتابعة (1.4ث لكل توكن) — لا تُنهِ الحصاد قبل اكتمالها
            "var lic=(H.licensed|0),toks=(H.tokens|0);" +
            // ★★★ v123 — مهلة إتمام الإطارات: بعد اكتمال الترخيصات
            //   ننتظر استقصاءين إضافيين (~2.8ث) قبل إنهاء الحصاد كي
            //   يكتمل هبوط إطارات البوابات في سجل شبكة WebView
            "if(toks>0&&lic>=toks&&!H.licDonePoll)H.licDonePoll=H.polls;" +
            "if(H.media.length>=1)H.done=true;" +
            "if(haveM&&emb>=1)H.done=true;" +
            "if(emb>=3)H.done=true;" +
            "if(H.clicks>=6&&lic>=Math.min(toks,2)&&(!H.licDonePoll||((H.polls|0)-H.licDonePoll)>=2))H.done=true;" +
            "if(H.done&&toks>0&&lic<Math.min(toks,2))H.done=false;" +
            "}catch(e6){}" +
            "var csrf='';try{var m=document.querySelector('meta[name=csrf-token]');if(m)csrf=m.content||''}catch(e7){}" +
            // ★★★ v123 — مصدر دالة watchPlayer الحية + سكربتات الصفحة:
            //   البروتوكول الفعلي للموقع حرفياً (نقاط النهاية التي
            //   يستدعيها المشغّل) — حاسم إن غيّر الموقع بروتوكوله
            "try{if(!H.wpSrc&&typeof watchPlayer==='function'){H.wpSrc=Function.prototype.toString.call(watchPlayer).slice(0,1600)}}catch(e8){}" +
            "try{if(!H.scripts||!H.scripts.length){var ss=document.querySelectorAll('script[src]');H.scripts=H.scripts||[];for(var k3=0;k3<ss.length&&k3<8;k3++){H.scripts.push(ss[k3].getAttribute('src')||'')}}}catch(e9){}" +
            // ★★★ v120 — عدّاد الترخيص الداخلي ووجوه البوابات يُصدَّران
            //   للمستدعي (تُعرض في التشخيص: licensed/tokens/faces)
            // ★★★ v123 — رموز الترخيص وجسد أول ردّ وسجل طلبات /watch/*
            //   ومصدر watchPlayer يُصدَّران معها (تشخيص البروتوكول كاملاً)
            "return JSON.stringify({sources:H.sources,gates:H.gates,iframes:H.iframes,media:H.media,clicks:H.clicks,done:H.done,csrf:csrf,url:location.href,licensed:(H.licensed|0),tokens:(H.tokens|0),faces:(H.gateFaces||[]).slice(0,6),resolved:(H.faces||[]).slice(0,8),licLog:(H.licLog||[]).slice(0,4),licBody:(H.licBody||'').slice(0,300),netLog:(H.netLog||[]).slice(0,24),wpSrc:(H.wpSrc||'').slice(0,1600),scripts:(H.scripts||[]).slice(0,8)})" +
            "}catch(e12){return '{\"err\":\"'+String(e12).slice(0,80)+'\",\"done\":false}'}})()"

    private val rules get() = RulesRepository.current(AppContext.instance).site(id)
    private fun base(): String =
        "https://" + (rules.domain.ifBlank { "witanime.site" }).trimEnd('/')

    // =====================================================================
    //  طبقة الجلب — مباشرة أولاً ثم المتصفح الخفي لتحدي Cloudflare
    // =====================================================================

    /** رؤوس تنقل مستندي كاملة (تحب رغبات Cloudflare للفحص الساكن) */
    private fun docHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Upgrade-Insecure-Requests" to "1",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "same-origin",
        "Sec-Fetch-User" to "?1"
    )

    /** ★ v81 — رؤوس AJAX (X-CSRF-TOKEN اختياري؛ سطح المكتب لبوابة المشاهدة) */
    private fun ajaxHeaders(
        referer: String,
        csrf: String? = null,
        desktop: Boolean = false
    ): Map<String, String> {
        val h = mutableMapOf(
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
            "X-Requested-With" to "XMLHttpRequest",
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin"
        )
        if (desktop) {
            h["User-Agent"] = DESKTOP_UA
            h["Sec-Ch-Ua"] = "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\""
            h["Sec-Ch-Ua-Mobile"] = "?0"
            h["Sec-Ch-Ua-Platform"] = "\"Windows\""
        }
        if (!csrf.isNullOrBlank()) h["X-CSRF-TOKEN"] = csrf
        return h
    }

    /** هل الصفحة رد تحدي Cloudflare؟ */
    private fun isChallengePage(body: String): Boolean =
        Http.isChallenge(body) ||
            body.contains("Just a moment", ignoreCase = true) ||
            body.contains("challenges.cloudflare.com") ||
            body.contains("cf-chl-widget")

    /** مرساة انتظار بطاقات المحتوى داخل المتصفح الخفي */
    private const val CARDS_PROBE =
        "document.querySelectorAll(\"a[href*='/anime/'],a[href*='/movie/']," +
            "a[href*='/watch/']\").length>3"

    /**
     * ★★★ v81 — هوية سطح المكتب المطابقة حرفياً للامتداد المرجعي
     * (CloudStream) الذي يعمل لدى المستخدم: صفحة المشاهدة تُقدَّم
     * ببياناتها الكاملة لنسخة سطح المكتب، وهوية WebView الأندرويد
     * (المثبتة بعد حل التحدي) كانت تجلب خاماً بلا أي سيرفر.
     */
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** ★ v81 — مضيفو إعلانات: تُرفض كسيرفرات مشاهدة مهما ظهرت (قياس a-ads) */
    private val AD_HOSTS = listOf(
        "a-ads.com", "googlesyndication", "doubleclick", "adsense", "popads",
        "adcash", "propellerads", "monetag", "adsterra", "exoclick",
        "juicyads", "clickadu", "hilltopads", "taboola", "outbrain", "mgid"
    )

    /**
     * ★ v81 — مرساة انتظار «المشغل الحقيقي»: إطار بعنوان مطلق غير
     * إعلاني (إعلان a-ads كان يُشبع مرساة iframe القديمة فوراً قبل
     * بناء المشغل الحقيقي بـJS).
     */
    private const val PLAYER_PROBE =
        "(function(){try{var fr=document.querySelectorAll('iframe');" +
            "for(var i=0;i<fr.length;i++){" +
            "var s=fr[i].getAttribute('src')||fr[i].getAttribute('data-src')||'';" +
            "if(s.length>10&&/^(https?:)?\\/\\//.test(s)&&" +
            "!/a-ads\\.com|googlesyndication|doubleclick|popads|adcash|propellerads|monetag|adsterra|exoclick|juicyads|mgid/i.test(s))" +
            "return true;}}catch(e){}return false})()"

    /**
     * ★ v81 — مرساة «حصاد السيرفرات»: كل استقصاء (~1.2ث) يسجّل عنوان
     * إطار المشغل الحالي في سمة data-wt-found على وسم <html> ثم يضغط
     * زر السيرفر التالي (نصه مطابق لأسماء معروفة فقط — لا يُلمس أي زر
     * آخر: لا أزرار الحوار ولا ترقيم الحلقات)؛ تنتهي عند استيفاء
     * الأزرار وظهور إطار واحد على الأقل. كل الروابط الملتقطة تصلك مع
     * outerHTML النهائي فتُفك بالموزّع الموحد.
     */
    private const val HARVEST_PROBE =
        "(function(){try{" +
            "var de=document.documentElement;" +
            "var found=(de.getAttribute('data-wt-found')||'').split('|')" +
            ".filter(function(x){return x.length>10;});" +
            "var clicks=parseInt(de.getAttribute('data-wt-clicks')||'0',10)||0;" +
            "var fr=document.querySelectorAll('iframe');" +
            "for(var i=0;i<fr.length;i++){" +
            "var s=fr[i].getAttribute('src')||fr[i].getAttribute('data-src')||'';" +
            "if(s.length>10&&/^(https?:)?\\/\\//.test(s)&&" +
            "!/a-ads\\.com|googlesyndication|doubleclick|popads|adcash|propellerads|monetag|adsterra|exoclick|juicyads|mgid/i.test(s)" +
            "&&found.indexOf(s)<0){found.push(s);}}" +
            "de.setAttribute('data-wt-found',found.join('|'));" +
            "var RE=/^(FHD|HD|SD|4K)$/i;" +
            "var WORDS=/mega|yonaplay|4shared|videas|hgcloud|hglink|ok\\.?ru|mp4upload|streamwish|wishembed|sfastwish|uqload|voe|vidhide|filelions|dood|dailymotion|yourupload|mail\\.?ru|soraplay|dotplay|vidbom|videa/i;" +
            "var cand=document.querySelectorAll('ul#episode-servers li,div.server-list li,div.server-list a,[data-server-id],[data-server-index],[data-url],[data-embed],[onclick*=selectServer],[class*=server] button,[class*=server] li,[class*=server] a');" +
            "var matched=0,remaining=0,next=null;" +
            "for(var j=0;j<cand.length;j++){var el=cand[j];var t=(el.textContent||'').trim();" +
            "if(!t||t.length>24)continue;" +
            "if(!RE.test(t)&&!WORDS.test(t))continue;" +
            "matched++;" +
            "if(el.getAttribute('data-wt-done'))continue;" +
            "remaining++;" +
            "if(!next)next=el;}" +
            "if(next&&clicks<14){next.setAttribute('data-wt-done','1');clicks++;" +
            "try{next.click();}catch(e){}" +
            "de.setAttribute('data-wt-clicks',''+clicks);return false;}" +
            "return found.length>0&&matched>0&&remaining===0&&clicks>0;" +
            "}catch(e){return false;}})()"

    /**
     * جلب صفحة HTML: مباشر أولاً؛ التحدي → المتصفح الخفي (يحل
     * Turnstile فعلياً بمحرك WebView الحقيقي ويثبّت cf_clearance
     * في طبقة Http فيمر كل ما بعده مباشراً).
     */
    private suspend fun fetchPage(url: String, waitForJs: String? = CARDS_PROBE): String {
        val direct = runCatching {
            Http.fetchWithRetry(url, base() + "/", extraHeaders = docHeaders())
        }.getOrNull()
        if (direct != null && direct.isOk && !isChallengePage(direct.body)) {
            return direct.body
        }
        Diag.w(Diag.Cat.NET, id,
            "تحدي Cloudflare في ويت أنمي — عبور المتصفح الخفي (نفس آلية كلاود ستريم)",
            "الرابط: ${Http.short(url)}")
        val html = runCatching {
            WebViewFetch.fetch(
                AppContext.instance, url,
                timeoutMs = 48_000L,
                waitForJs = waitForJs ?: CARDS_PROBE
            )
        }.getOrNull()
        if (!html.isNullOrBlank() && !isChallengePage(html)) return html
        // عودة الجسد المباشر كآخر ملاذ (قد يكون صفحة خطأ مفيدة للتشخيص)
        return direct?.body.takeIf { !it.isNullOrBlank() && !isChallengePage(it) } ?: ""
    }

    /**
     * نداء AJAX GET يرد JSON: مباشر أولاً؛ التحدي → المتصفح الخفي
     * بنص خام (يعرض المتصفح الـJSON داخل pre فيُقرأ innerText).
     */
    private suspend fun fetchAjaxJson(url: String): String {
        val direct = runCatching {
            Http.fetchWithRetry(
                url, base() + "/",
                extraHeaders = ajaxHeaders(base() + "/")
            )
        }.getOrNull()
        if (direct != null && direct.isOk && !isChallengePage(direct.body)) {
            return direct.body
        }
        Diag.w(Diag.Cat.NET, id,
            "تحدي Cloudflare على واجهة JSON في ويت أنمي — عبور المتصفح الخفي",
            "الرابط: ${Http.short(url)}")
        val raw = runCatching {
            WebViewFetch.fetch(AppContext.instance, url, timeoutMs = 42_000L, rawText = true)
        }.getOrNull()
        return raw?.takeIf { it.isNotBlank() && !isChallengePage(it) } ?: ""
    }

    // =====================================================================
    //  ★★★ v81 — جلب صفحة المشاهدة (هوية سطح المكتب ← عرض JS حقيقي)
    // =====================================================================

    /** ★ v81 — رؤوس مستند بهوية سطح المكتب (نفس هوية الامتداد المرجعي) */
    private fun desktopDocHeaders(): Map<String, String> = mapOf(
        "User-Agent" to DESKTOP_UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Sec-Ch-Ua" to "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
        "Sec-Ch-Ua-Mobile" to "?0",
        "Sec-Ch-Ua-Platform" to "\"Windows\"",
        "Upgrade-Insecure-Requests" to "1",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "same-origin",
        "Sec-Fetch-User" to "?1"
    )

    /** ★★★ v86 — حصيلة جلب صفحة المشاهدة: الخام + الهوية + كوكيز الردّ */
    private class WatchFetch(
        val html: String,
        val viaDesktop: Boolean,
        /** رؤوس Set-Cookie الخام من ردّ الجلب المباشر (جلسة Laravel) */
        val pageCookies: String = ""
    )

    /**
     * ★★★ v81/v86 — جلب صفحة المشاهدة على طبقتين:
     *  ① مباشر بهوية سطح المكتب (نفس هوية الامتداد المرجعي العامِل) —
     *    v86: عبر fetchWithSetCookies فيُلتقط رؤوس Set-Cookie (جلسة
     *    Laravel) وتُثبَّت في مخزن Http فوراً — عمود البروتوكول.
     *  ② المتصفح الخفي — يشغّل JS الموقع نفسه فيبني المشغل وأزرار
     *    السيرفرات (كوكيزه تُزامن عبر setHostIdentity).
     * يعيد (الـHTML، هل جُلب بهوية سطح المكتب، كوكيز الردّ). الطلبات
     * التابعة (sources/بوابة) تستخدم هوية الصفحة التي نجحت.
     */
    private suspend fun fetchWatchPage(watchUrl: String): WatchFetch {
        var pageCookies = ""
        val direct = runCatching {
            val (r, cookies) = Http.fetchWithSetCookies(
                watchUrl, base() + "/", extraHeaders = desktopDocHeaders()
            )
            pageCookies = cookies
            r
        }.getOrNull()
        if (direct != null && direct.isOk && !isChallengePage(direct.body) &&
            hasWatchMarkers(direct.body)
        ) {
            return WatchFetch(direct.body, true, pageCookies)
        }
        Diag.w(Diag.Cat.NET, id,
            "صفحة المشاهدة لا تُجلب خاماً كاملاً — عرضها فعلياً بالمتصفح الخفي",
            "الرابط: ${Http.short(watchUrl)}")
        val rendered = runCatching {
            WebViewFetch.fetch(
                AppContext.instance, watchUrl,
                timeoutMs = 58_000L, waitForJs = PLAYER_PROBE
            )
        }.getOrNull()
        if (!rendered.isNullOrBlank() && !isChallengePage(rendered)) {
            return WatchFetch(rendered, false)
        }
        // آخر ملاذ: الخام المباشر كما هو (قد يحمل شيئاً مفيداً للتشخيص)
        val raw = direct?.body?.takeIf { it.isNotBlank() && !isChallengePage(it) } ?: ""
        return WatchFetch(raw, false, pageCookies)
    }

    /** هل يحمل الخام نذر بيانات المشغل؟ (صفحة سطح مكتب سليمة) */
    private fun hasWatchMarkers(html: String): Boolean {
        if (html.length < 500) return false
        if (Regex("""sourcesUrl\s*[:=]""").containsMatchIn(html)) return true
        // ★ v82 — مفتاح JSON "sourcesUrl": (كتلة JSON أو سمة data-watch-config)
        if (html.contains("\"sourcesUrl\"")) return true
        if (html.contains("data-watch-config")) return true
        if (html.contains("episode-servers")) return true
        if (html.contains("stream-gate") || html.contains("stream-source")) return true
        if (html.contains("data-episode-list")) return true
        return Regex(
            """iframe[^>]+src=["'][^"']*(yonaplay|videas|dotplay|hgcloud|hanerix|vibuxer|audinifer|ok\\.ru|mp4upload|streamwish|uqload|filelions|vidhide|dood|dailymotion|soraplay)""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(html)
    }

    // =====================================================================
    //  القوائم
    // =====================================================================

    override suspend fun list(tabId: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            val (type, query) = tabs[tabId] ?: return@withContext emptyList()
            when (type) {
                "ajax" -> { // أحدث الحلقات — JSON مقسم صفحات
                    if (page < 1) return@withContext emptyList()
                    val json = fetchAjaxJson(base() + "/new-episodes?page=$page")
                    val html = runCatching {
                        JSONObject(json).optString("html", "")
                    }.getOrDefault("")
                    parseCards(html)
                }
                "page" -> { // الموسم الحالي — صفحة واحدة
                    if (page > 1) return@withContext emptyList()
                    val html = fetchPage(base() + query)
                    parseCards(html)
                }
                else -> { // browse / movies — ترقيم /page/N + استعلام
                    if (page < 1) return@withContext emptyList()
                    val path = if (page == 1) "/$type" else "/$type/page/$page"
                    val url = base() + path + if (query.isNotBlank()) "?$query" else ""
                    val html = fetchPage(url)
                    parseCards(html)
                }
            }
        }

    /** فك البطاقات من أي صفحة/قfragment */
    private fun parseCards(html: String): List<CatalogItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, base())
        val out = LinkedHashMap<String, CatalogItem>()
        for (a in doc.select("a[href]")) {
            val href = a.attr("abs:href").trim()
            if (href.isEmpty()) continue
            if (!href.contains("/anime/") && !href.contains("/movie/") &&
                !href.contains("/watch/")
            ) continue
            val card = parseCard(a, href) ?: continue
            out.putIfAbsent(card.url, card)
        }
        return out.values.toList()
    }

    /** بطاقة واحدة: بوستر + عنوان + رقم حلقة إن وُجد */
    private fun parseCard(a: Element, href: String): CatalogItem? {
        val img = a.selectFirst("img[src]") ?: return null
        val poster = img.attr("abs:src").takeIf { it.isNotBlank() }
        val title = clean(a.selectFirst("h3")?.text())
            .ifBlank { clean(img.attr("alt")) }
        if (title.isBlank()) return null
        val normalized = normalizeContentUrl(href)
        // رقم الحلقة من شارة «الحلقة N» أو من الرابط
        val epBadge = a.selectFirst("div:containsOwn(الحلقة), span:containsOwn(الحلقة)")
            ?.text()?.let { Regex("""(\d+)""").find(it)?.groupValues?.getOrNull(1) }
        val epUrl = Regex("""/watch/(?:movie/)?[^/?#]+/(\d+)""")
            .find(href)?.groupValues?.getOrNull(1)
        val epNum = epBadge?.toIntOrNull() ?: epUrl?.toIntOrNull()
        val type = if (normalized.contains("/movie/")) ItemType.MOVIE else ItemType.SERIES
        return CatalogItem(
            siteId = id,
            title = title,
            url = normalized,
            posterUrl = poster,
            type = type,
            note = if (epNum != null && epNum > 0) "الحلقة $epNum" else null
        )
    }

    /** توحيد روابط المحتوى: /watch/{slug}/{N} → /anime/{slug} (توفير حصة /watch) */
    private fun normalizeContentUrl(url: String): String {
        val cleanUrl = url.substringBefore("#").substringBefore("?").trimEnd('/')
        Regex("""^(https?://[^/]+)/watch/movie/([^/?#]+)$""").find(cleanUrl)?.let {
            return "${it.groupValues[1]}/movie/${it.groupValues[2]}"
        }
        Regex("""^(https?://[^/]+)/watch/([^/?#]+)/\d+$""").find(cleanUrl)?.let {
            return "${it.groupValues[1]}/anime/${it.groupValues[2]}"
        }
        return cleanUrl
    }

    // =====================================================================
    //  البحث — صفحة HTML + اقتراح JSON مدموجان (+ مرادفات عربية)
    // =====================================================================

    /** مرادفات عربية→إنجليزية (الموقع يفهرس أسماء كثيرة بالروماji) */
    private val arabicAliases = listOf(
        "ون بيس" to "One Piece", "ناروتو" to "Naruto", "بليتش" to "Bleach",
        "هنتر" to "Hunter x Hunter", "القناص" to "Hunter x Hunter",
        "هجوم العمالقة" to "Shingeki no Kyojin", "العمالقة" to "Shingeki no Kyojin",
        "بلاك كلوفر" to "Black Clover", "قاتل الشياطين" to "Kimetsu no Yaiba",
        "كيميتسو" to "Kimetsu no Yaiba", "جوجوتسو" to "Jujutsu Kaisen",
        "سولو ليفلينج" to "Solo Leveling", "دراجون بول" to "Dragon Ball",
        "دراغون بول" to "Dragon Ball", "كونان" to "Detective Conan",
        "المحق كونان" to "Detective Conan", "طوكيو غول" to "Tokyo Ghoul",
        "طوكيو ريفنجرز" to "Tokyo Revengers", "مذكرة الموت" to "Death Note",
        "ديث نوت" to "Death Note", "ون بنش مان" to "One Punch Man",
        "الكيميائي المعدني" to "Fullmetal Alchemist", "فول ميتال" to "Fullmetal Alchemist",
        "ماي هيرو" to "Boku no Hero Academia", "أكاديمية بطلي" to "Boku no Hero Academia",
        "بوكونو هيرو" to "Boku no Hero Academia", "بلو لوك" to "Blue Lock",
        "هايكيو" to "Haikyuu", "تشانسو مان" to "Chainsaw Man",
        "رجل المنشار" to "Chainsaw Man", "فينلاند ساغا" to "Vinland Saga",
        "بيرسيرك" to "Berserk", "مونستر" to "Monster", "فريرن" to "Sousou no Frieren",
        "مشرحة" to "Kusuriya no Hitorigoto",
        "يوميات الصيدلانية" to "Kusuriya no Hitorigoto",
        "أوفرلورد" to "Overlord", "ري زيرو" to "Re:Zero",
        "شتاينز غيت" to "Steins;Gate", "كود غياس" to "Code Geass",
        "فيري تيل" to "Fairy Tail", "جينتاما" to "Gintama", "غينتاما" to "Gintama",
        "موب سايكو" to "Mob Psycho", "دكتور ستون" to "Dr. Stone",
        "سباي اكس فاميلي" to "Spy x Family", "خطايا" to "Nanatsu no Taizai",
        "الخطايا السبع" to "Nanatsu no Taizai", "سورد آرت" to "Sword Art Online",
        "باراسايت" to "Kiseijuu", "الطفيليات" to "Kiseijuu",
        "نيفرلاند" to "Yakusoku no Neverland", "جوجو" to "JoJo",
        "كينغدوم" to "Kingdom", "سلام دانك" to "Slam Dunk",
        "كابتن ماجد" to "Captain Tsubasa", "انويشا" to "InuYasha",
        "إينوياشا" to "InuYasha", "يوغي" to "Yu-Gi-Oh", "بوكيمون" to "Pokemon",
        "أبطال الديجيتال" to "Digimon", "ديجيمون" to "Digimon"
    )

    override suspend fun search(query: String, page: Int): List<CatalogItem> =
        withContext(Dispatchers.IO) {
            if (page > 1) return@withContext emptyList()
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            // صيغ البحث: الأصل + المرادف الإنجليزي إن وُجد
            val queries = mutableListOf(q)
            for ((ar, en) in arabicAliases) {
                if (q.contains(ar, ignoreCase = true)) queries.add(en)
            }
            val merged = LinkedHashMap<String, CatalogItem>()
            for (qq in queries.distinct()) {
                // ① صفحة البحث HTML
                runCatching {
                    val html = fetchPage(
                        base() + "/search?q=" + URLEncoder.encode(qq, "UTF-8")
                    )
                    parseCards(html).forEach { merged.putIfAbsent(it.url, it) }
                }
                // ② اقتراح JSON
                runCatching {
                    val json = fetchAjaxJson(
                        base() + "/search/suggest?q=" + URLEncoder.encode(qq, "UTF-8")
                    )
                    if (json.isNotBlank() && json.trimStart().startsWith("{")) {
                        val results = JSONObject(json).optJSONArray("results")
                            ?: return@runCatching
                        for (i in 0 until results.length()) {
                            val o = results.optJSONObject(i) ?: continue
                            val t = clean(o.optString("title"))
                            val u = o.optString("url").trim()
                            if (t.isBlank() || u.isBlank()) continue
                            val full = normalizeContentUrl(
                                if (u.startsWith("http")) u else base() + "/" + u.trimStart('/')
                            )
                            // يجب أن يكون على نطاق الموقع (أو مرآته من القواعد)
                            val siteHost = runCatching { URI(base()).host?.lowercase() }
                                .getOrNull().orEmpty()
                            val fullHost = runCatching { URI(full).host?.lowercase() }
                                .getOrNull().orEmpty()
                            if (siteHost.isNotEmpty() &&
                                !fullHost.endsWith(siteHost.removePrefix("www."))
                            ) continue
                            merged.putIfAbsent(
                                full,
                                CatalogItem(
                                    siteId = id,
                                    title = t,
                                    url = full,
                                    posterUrl = o.optString("poster").takeIf { it.isNotBlank() },
                                    type = if (full.contains("/movie/")) ItemType.MOVIE
                                    else ItemType.SERIES
                                )
                            )
                        }
                    }
                }
                if (merged.isNotEmpty()) break
            }
            merged.values.toList()
        }

    // =====================================================================
    //  التفاصيل
    // =====================================================================

    override suspend fun detail(item: CatalogItem): DetailInfo =
        withContext(Dispatchers.IO) {
            when {
                item.url.contains("/watch/") -> watchDetail(item)
                item.url.contains("/movie/") -> movieDetail(item)
                else -> animeDetail(item)
            }
        }

    /** بيانات وصفية مشتركة من صفحة العمل */
    private data class Meta(
        val title: String,
        val altTitle: String?,
        val poster: String?,
        val banner: String?,
        val plot: String?,
        val typeBadge: String?,
        val statusBadge: String?,
        val year: Int?,
        val duration: Int?,
        val extraInfo: List<String>,
        val tags: List<String>
    )

    private fun readMeta(doc: org.jsoup.nodes.Document): Meta {
        val title = clean(doc.selectFirst("h1")?.text())
            .ifBlank {
                clean(doc.selectFirst("meta[property=og:title]")?.attr("content"))
                    .substringBefore(" - ")
            }
        val altTitle = clean(doc.selectFirst("h1 + p")?.text()).takeIf { it.isNotEmpty() }
        val poster = doc.selectFirst("img.rounded-xl.shadow-2xl[src]")?.attr("abs:src")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }
        val banner = doc.selectFirst("section.relative.pt-16 div.absolute.inset-0 img[src]")
            ?.attr("abs:src")?.takeIf { it.isNotBlank() } ?: poster
        val plot = clean(doc.selectFirst("p.leading-relaxed")?.text())
            .ifBlank { clean(doc.selectFirst("meta[name=description]")?.attr("content")) }
            .takeIf { it.isNotEmpty() }
        val typeBadge = clean(doc.selectFirst("span.bg-white.text-black")?.text()).takeIf { it.isNotEmpty() }
        val statusBadge = clean(doc.selectFirst("span.bg-neutral-800")?.text()).takeIf { it.isNotEmpty() }

        var year: Int? = null
        var duration: Int? = null
        val extraInfo = mutableListOf<String>()
        for (box in doc.select("div.grid.grid-cols-2 > div")) {
            val label = clean(box.selectFirst("span")?.text())
            val value = clean(box.selectFirst("p")?.text())
            if (label.isEmpty() || value.isEmpty()) continue
            when {
                label.contains("السنة") || label.contains("بداية العرض") ->
                    year = Regex("""(\d{4})""").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
                label.contains("المدة") ->
                    duration = Regex("""(\d+)""").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
                label.contains("الموسم") || label.contains("الاستوديو") ||
                    label.contains("التصنيف العمري") || label.contains("المصدر") ->
                    extraInfo += "$label: $value"
            }
        }
        val tags = doc.select("div.flex.flex-wrap.gap-2 span.rounded-full")
            .map { clean(it.text()) }.filter { it.isNotEmpty() }.distinct()
        return Meta(
            title, altTitle, poster, banner, plot, typeBadge, statusBadge,
            year, duration, extraInfo, tags
        )
    }

    /** قصة مركّبة: الاسم الإنجليزي + القصة + معلومات الشبكة + التصنيفات */
    private fun buildPlot(m: Meta): String? = buildString {
        if (!m.altTitle.isNullOrBlank() && !m.altTitle.equals(m.title, ignoreCase = true)) {
            append("الاسم الإنجليزي: ${m.altTitle}\n\n")
        }
        m.plot?.let { append(it) }
        if (m.extraInfo.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            append(m.extraInfo.joinToString(" • "))
        }
        if (m.tags.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            append("التصنيفات: ${m.tags.joinToString("، ")}")
        }
    }.trim().takeIf { it.isNotEmpty() }

    /** صفحة أنمي /anime/{slug} — حلقاتها */
    private suspend fun animeDetail(item: CatalogItem): DetailInfo {
        val html = fetchPage(item.url)
        if (html.isBlank()) return DetailInfo(item = item, isSeries = true)
        val doc = Jsoup.parse(html, item.url)
        val m = readMeta(doc)
        val episodes = extractEpisodes(doc, html)
        return DetailInfo(
            item = item.copy(
                title = m.title.ifBlank { item.title },
                posterUrl = m.poster ?: item.posterUrl
            ),
            plot = buildPlot(m),
            posterUrl = m.poster ?: item.posterUrl,
            episodes = episodes,
            sources = emptyList(),
            isSeries = true
        )
    }

    /** صفحة فيلم /movie/{slug} — سيرفرات مشاهدته من /watch/movie/{slug} */
    private suspend fun movieDetail(item: CatalogItem): DetailInfo {
        val html = fetchPage(item.url)
        if (html.isBlank()) return DetailInfo(item = item)
        val doc = Jsoup.parse(html, item.url)
        val m = readMeta(doc)
        // حلقات الفيلم إن وُجدت (أفلام قصيرة متعددة الأجزاء أحياناً)
        val episodes = extractEpisodes(doc, html)
        if (episodes.isNotEmpty()) {
            return DetailInfo(
                item = item.copy(
                    title = m.title.ifBlank { item.title },
                    posterUrl = m.poster ?: item.posterUrl
                ),
                plot = buildPlot(m),
                posterUrl = m.poster ?: item.posterUrl,
                episodes = episodes,
                sources = emptyList(),
                isSeries = true
            )
        }
        // فيلم مفرد → صفحة المشاهدة (زر /watch/movie/ أولاً ثم أي /watch/)
        val watchUrl = doc.selectFirst("a[href*='/watch/movie/']")
            ?.attr("abs:href")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("a[href*='/watch/']")
                ?.attr("abs:href")?.takeIf { it.contains("/watch/") }
            ?: item.url.replace("/movie/", "/watch/movie/")
        val info = watchDetail(
            item.copy(url = watchUrl, type = ItemType.MOVIE),
            metaOverride = m
        )
        return info.copy(
            item = info.item.copy(url = item.url, type = ItemType.MOVIE),
            plot = buildPlot(m) ?: info.plot
        )
    }

    /** صفحة مشاهدة /watch/{slug}/{N} أو /watch/movie/{slug} — السيرفرات */
    private suspend fun watchDetail(
        item: CatalogItem,
        metaOverride: Meta? = null
    ): DetailInfo {
        val fetched = fetchWatchPage(item.url)
        val (html, viaDesktop, pageCookies) = Triple(fetched.html, fetched.viaDesktop, fetched.pageCookies)
        if (html.isBlank()) return DetailInfo(item = item)
        val doc = Jsoup.parse(html, item.url)
        val m = metaOverride ?: readMeta(doc)
        // عنوان احتياطي من og إن غاب h1
        val metaTitle = m.title.ifBlank {
            clean(doc.selectFirst("meta[property=og:title]")?.attr("content"))
                .substringBefore(" - ")
        }
        // ★ v82 — بث تدريجي: التفاصيل تظهر فوراً والسيرفرات تتدفق
        // لحظة حلّ كل توكن بوابة (يحد 5/دقيقة يعني 4-10 ثوانٍ للكل)
        return DetailInfo(
            item = item.copy(
                title = metaTitle.ifBlank { item.title },
                posterUrl = m.poster ?: item.posterUrl
            ),
            plot = buildPlot(m),
            posterUrl = m.poster ?: item.posterUrl,
            episodes = emptyList(),
            sources = emptyList(),
            isSeries = false,
            sourcesNote = NO_SERVERS_NOTE,
            sourcesLoader = { emit ->
                watchServers(item.url, html, doc, viaDesktop, pageCookies, emit)
            }
        )
    }

    private const val NO_SERVERS_NOTE =
        "لا تتوفر سيرفرات مشاهدة لهذه الحلقة في هذا المصدر حالياً — " +
            "جرّب سيرفراً آخر أو مصدراً مختلفاً."

    // =====================================================================
    //  حلقات الأنمي — ثلاث طبقات (قوائم + onclick + متغيرات مشفرة)
    // =====================================================================

    private fun extractEpisodes(
        doc: org.jsoup.nodes.Document,
        rawHtml: String
    ): List<EpisodeRef> {
        val byUrl = LinkedHashMap<String, Pair<Int?, String>>() // url → (رقم، عنوان)

        fun addEp(rawUrl: String, rawTitle: String?, epHint: Int?) {
            var u = rawUrl.trim()
            if (u.isEmpty() || u == "#" || u.startsWith("javascript:", true)) return
            // onclick openEpisode('b64') يمرر base64 خام
            if (!u.startsWith("http", true) && !u.startsWith("//") && !u.startsWith("/")) {
                val decoded = decodeBase64(u)
                if (decoded != null && (
                        decoded.startsWith("http") || decoded.startsWith("//") ||
                            decoded.startsWith("/")
                        )
                ) {
                    u = decoded
                } else return
            }
            if (u.startsWith("//")) u = "https:$u"
            else if (u.startsWith("/")) u = base() + u
            if (!u.contains("/watch/")) return
            if (!isSafePublicUrl(u)) return
            val num = epHint
                ?: Regex("""/watch/(?:movie/)?[^/?#]+/(\d+)""")
                    .find(u)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("""(\d+)""").find(rawTitle ?: "")?.groupValues?.getOrNull(1)?.toIntOrNull()
            val label = if (num != null && num > 0) "الحلقة $num"
            else clean(rawTitle).takeIf { it.isNotEmpty() } ?: "حلقة"
            byUrl.putIfAbsent(u, num to label)
        }

        // ① القوائم الحديثة والقديمة
        val selectors = listOf(
            "[data-episode-list] a[href*='/watch/']",
            "ul.episodes-list-content li a",
            "div.episodes-card-container a",
            "div.episodes-card a",
            "ul#ULEpisodesList li a"
        ).joinToString(", ")
        for (el in doc.select(selectors)) {
            val onclick = el.attr("onclick").trim()
            val b64 = Regex("""openEpisode\(\s*['"]([^'"]+)['"]\s*\)""")
                .find(onclick)?.groupValues?.getOrNull(1)
            val href = b64?.let { decodeBase64(it) ?: it }?.takeIf { it.isNotBlank() }
                ?: el.attr("href").trim()
            val epNum = el.attr("data-episode-number").trim().toIntOrNull()
                ?: el.selectFirst("span[dir=ltr]")?.text()?.trim()?.toIntOrNull()
            addEp(href, el.text(), epNum)
        }

        // ② عناصر onclick=openEpisode ليست روابط
        for (el in doc.select("[onclick*='openEpisode']")) {
            val b64 = Regex("""openEpisode\(\s*['"]([^'"]+)['"]\s*\)""")
                .find(el.attr("onclick"))?.groupValues?.getOrNull(1) ?: continue
            addEp(b64, el.text(), null)
        }

        // ③ متغيرات سكربت Base64
        val varRegex = Regex(
            """(?:processedEpisodeData|encodedEpisodeData|episodesData)\s*=\s*['"]([^'"]+)['"]"""
        )
        varRegex.findAll(rawHtml).forEach { match ->
            val decoded = decodeBase64(match.groupValues[1]) ?: match.groupValues[1]
            Regex("""https?://[^\s"'<>\\]+""").findAll(decoded.replace("\\/", "/")).forEach {
                addEp(it.value, null, null)
            }
        }

        return byUrl.entries
            .map { (url, pair) ->
                EpisodeRef(
                    number = pair.first ?: 0,
                    label = pair.second,
                    url = url,
                    season = null
                )
            }
            .sortedWith(compareBy({ it.number <= 0 }, { it.number }))
    }

    // =====================================================================
    //  سيرفرات المشاهدة — المسار A (بوابة التوكِنات) + المسار B (قديم)
    // =====================================================================

    /** ★★★ v86 — شكل طلب بوابة التوكِنات (الرؤوس + جسد النموذج إن وجد) */
    private class GatewayShape(
        val name: String,
        val headers: Map<String, String>,
        val formBody: String? = null
    ) {
        val contentType: String
            get() = if (formBody != null) "application/x-www-form-urlencoded" else ""
        val body: String get() = formBody ?: ""
    }

    /** ★★★ v86 — حصيلة المسار المباشر (للبصمة التشخيصية) */
    private class GatewayOutcome(
        val sourcesUrl: String,
        val summary: String,
        val anyResolved: Boolean
    )

    /** ★★★ v86 — حصيلة حل توكِن بوابة واحدة (للتشخيص) */
    private class GateResolution(
        val url: String?,
        val srcCode: Int,
        val gateCode: Int? = null
    ) {
        val ok: Boolean get() = !url.isNullOrBlank()
    }

    private suspend fun watchServers(
        watchUrl: String,
        html: String,
        doc: org.jsoup.nodes.Document,
        viaDesktop: Boolean = false,
        pageCookies: String = "",
        emit: ((List<VideoSource>) -> Unit)? = null
    ): List<VideoSource> {
        val out = LinkedHashMap<String, VideoSource>()

        /** ★ v82 — بث تدريجي: كل سيرفر يُحل يظهر فوراً في الشاشة */
        fun publish() {
            emit?.let { it(out.values.toList()) }
        }

        fun addServer(rawUrl: String?, tabLabel: String, qualityBadge: String) {
            var u = rawUrl?.trim()?.replace("\\/", "/") ?: return
            if (u.isEmpty() || u == "#") return
            if (!u.startsWith("http", true) && !u.startsWith("//") && !u.startsWith("/")) {
                val decoded = decodeBase64(u)
                if (decoded != null && (decoded.startsWith("http") || decoded.startsWith("//"))) u = decoded
                else return
            }
            if (u.startsWith("//")) u = "https:$u"
            else if (u.startsWith("/")) u = base() + u
            if (!isSafePublicUrl(u)) return
            val lower = u.lowercase()
            // خزائن تحميل ومواقع اجتماعية — ليست مشاهدة
            if (listOf(
                    "mega.nz", "mediafire", "4shared", "workupload", "wtsrv", "gofile",
                    "youtube.com", "youtu.be", "facebook.com", "twitter.com",
                    "instagram.com", "t.me/"
                ).any { lower.contains(it) }
            ) return
            // ★ v81 — مضيفو الإعلانات ليست سيرفرات مشاهدة (قياس 2026-11-08:
            // إعلان acceptable.a-ads.com ظهر باسم «Player [FHD]» وأحرق
            // 24 ثانية في فك حزمة وهمية قبل الفشل)
            if (AD_HOSTS.any { lower.contains(it) }) return
            val badge = normalizeQualityBadge(qualityBadge.ifBlank { tabLabel })
            val label = serverLabel(tabLabel, u, badge)
            val key = u.removeSuffix("/")
            out.putIfAbsent(
                key,
                VideoSource(
                    id = "wt-${out.size}",
                    label = label,
                    quality = badge,
                    url = u,
                    kind = classifyUrl(u),
                    note = base() + "/"
                )
            )
        }

        /** كل سيرفر محلول يُضاف ويُبَث فوراً (بث تدريجي) */
        val onResolved: (String, String, String) -> Unit = { u, l, b ->
            addServer(u, l, b)
            publish()
        }

        // ══ المسار A (v86): بوابة التوكِنات المباشرة — بروتوكول امتداد
        // Aniyomi حرفياً (حصاد كوكيز كل ردّ + ثلاثة أشكال طلب) ══
        val direct = tokenGatewayDirect(
            watchUrl, html, doc, viaDesktop, pageCookies, onResolved
        )

        // ══ المسار C: الطبقات القديمة الفورية (بلا توكنات — مجانية) ══
        val before = out.size
        legacyLayers(doc, html) { u, l, b -> addServer(u, l, b) }
        if (out.size > before) publish()

        // ══ المسار B (v90): الحصاد الحي — الموقع نفسه يعمل ببروتوكوله
        // الصحيح ونحن نسجّل الشبكة وننقر أزراره (سجل الجهاز 2026-11-08/09:
        // كل أشكال «نطلب نحن» رُدّت 404/429، وبوابة v87 بالنقر والتسجيل
        // استخرجت 5 سيرفرات في 21 ثانية) ══
        var liveLog = "لم يُجرَّب (كفى المسار المباشر)"
        if (out.size < 2) {
            liveLog = tokenGatewayLive(watchUrl, onResolved)
        }

        if (out.isEmpty()) {
            // ★★★ v91 — خامة sourcesUrl كما وردت حرفياً في الصفحة (120 حرفاً
            //   حول أول ظهور): يكشف فوراً هل استخرجنا القيمة الصحيحة أم
            //   سقطنا إلى المسار الافتراضي الغير موجود
            val rawCtx = Regex("sourcesUrl", RegexOption.LITERAL).find(html)
                ?.let { html.substring(maxOf(0, it.range.first - 40), minOf(html.length, it.range.first + 90)) }
                ?.replace("\n", " ") ?: "لا يوجد"
            Diag.w(Diag.Cat.PARSE, id,
                "لا سيرفرات في صفحة المشاهدة — بصمة تشخيصية v91",
                "الحجم: ${html.length} · csrf: ${html.contains("csrf-token")} · " +
                    "sourcesUrl: ${Regex("sourcesUrl").containsMatchIn(html)} · " +
                    "المستخرج: ${direct.sourcesUrl} · " +
                    "خامته: $rawCtx · " +
                    "كوكيز صفحة: ${pageCookies.split(";").count { it.contains("=") }} · " +
                    "بوابة-مباشر: ${direct.summary} · الحصاد-الحي: $liveLog · " +
                    "stream-gate: ${html.contains("stream-gate")} · " +
                    "iframes: ${doc.select("iframe").size} · " +
                    "مرشحو الأزرار: ${doc.select("[data-url],[data-embed],[data-server-id],ul#episode-servers li,div.server-list li").size}"
            )
        }

        return out.values.toList().take(SOURCES_CAP)
    }

    /**
     * ★★★ v82 — استخراج رابط بيان سيرفرات المشاهدة من صفحة المشاهدة.
     * القياس الحي (سجل v81 «كل الأعمال لا تشتغل»): القيمة مضمّنة في
     * الصفحة بترميز كيانات HTML (&quot;…&quot; أو &#39;…&#39;) أو داخل كتلة
     * JSON — لا صيغة من صيغ الاقتباس المباشر كانت تمر، فسقطنا دائماً
     * إلى {watchUrl}/sources وهو مسار غير موجود أصلاً ← 404 ← صفر
     * سيرفرات في كل عمل. الصيغ الخمس + كتلة JSON + سمة data-watch-config
     * مطابقة لامتدادي Aniyomi‏ (salmanbappi، إصلاح 2026-10-17) و
     * mehdigm-stream العامِلين اليوم على الموقع نفسه.
     */
    private fun extractSourcesUrl(
        html: String,
        doc: org.jsoup.nodes.Document,
        watchUrl: String
    ): String {
        val found = mutableListOf<String>()
        // ① علامات اقتباس مباشرة أو مرمّزة بكيانات HTML (كسولة الكيان:
        // القيمة قد تحوي &amp; لمعاملي استعلام فلا نستخدم [^&]+)
        Regex(
            """sourcesUrl\s*[:=]\s*(?:'([^']+)'|"([^"]+)"|&quot;(.+?)&quot;|&#0*39;(.+?)&#0*39;|&#x27;(.+?)&#x27;)"""
        ).find(html)?.let { m ->
            (1..5).firstNotNullOfOrNull { m.groups[it]?.value }?.let { found += it }
        }
        // ② كتلة JSON: "sourcesUrl":"…" (قد تكون مضمّنة داخل سكربت/سمة)
        Regex(""""sourcesUrl"\s*:\s*"([^"]+)"""").find(html)?.let {
            found += it.groupValues[1]
        }
        // ③ سمة data-watch-config (امتداد mehdigm — احتياط أخير)
        doc.selectFirst("[data-watch-config]")?.attr("data-watch-config")?.let { cfg ->
            runCatching { JSONObject(cfg).optString("sourcesUrl") }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { found += it }
        }
        val cleaned = found.firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.replace("\\/", "/")
            ?.replace("&quot;", "\"")
            ?.replace("&#39;", "'")
            ?.replace("&#x27;", "'")
            ?.replace("&amp;", "&")
            ?.trim()
        return when {
            cleaned.isNullOrEmpty() -> watchUrl.trimEnd('/') + "/sources"
            cleaned.startsWith("http") -> cleaned
            else -> base() + "/" + cleaned.trimStart('/')
        }
    }

    /**
     * ★★★ v86 → v91 — المسار A: بوابة التوكِنات المباشرة. بروتوكول
     * الامتداد العامِل حرفياً: POST بيان sources بجسد فارغ + X-CSRF-TOKEN
     * + رؤوس AJAX، وجلسة صفحة المشاهدة (كوكيز الردّ ثُبّتت في مخزن
     * Http لحظة الجلب) تُحمل ضمنياً على كل طلب.
     * ★★★ v91 — حمية الطلبات (حد الموقع 5/دقيقة كان يُستنزف فتتحول
     * الطلبات كلها 404/429): بيان مخزّن (عشر دقائق) يُعاد بلا طلب،
     * وطلبان فقط عند الحاجة (قياسي ثم _token عند 404/419)، بلا جولة
     * تجديد جلسة — مسؤولية الحصاد الحي بعدها.
     */
    private suspend fun tokenGatewayDirect(
        watchUrl: String,
        html: String,
        doc: org.jsoup.nodes.Document,
        viaDesktop: Boolean,
        pageCookies: String,
        onServer: (String, String, String) -> Unit
    ): GatewayOutcome {
        var csrf = doc.selectFirst("meta[name=csrf-token]")?.attr("content")?.trim() ?: ""
        if (csrf.isBlank()) {
            return GatewayOutcome("", "لا رمز csrf في الصفحة", false)
        }
        var sourcesUrl = extractSourcesUrl(html, doc, watchUrl)
        // ★★★ v91 — ذاكرة البيان: حدّ موقع البوابات (5/دقيقة) لا يتحمل
        //   إعادة طلب بيان نفس الحلقة عند كل دخول — بيان ناجح يُخزّن
        //   عشر دقائق ويُعاد استخدامه فوراً (بلا أي طلب شبكة)
        val cached = manifestCache.get(sourcesUrl)
        if (cached != null && System.currentTimeMillis() - cached.first < 10 * 60_000L) {
            val (streamAll, downloadAll) = parseManifestTokens(cached.second)
            if (streamAll.isNotEmpty() || downloadAll.isNotEmpty()) {
                // ★★★ v124 — البيان المخزّن يرخص أصيلاً الآن (بروتوكول
                //   re-3arabi) — كان يُعرض بلا سيرفرات مشاهدة إطلاقاً
                val direct = extractManifestDirectUrls(cached.second, onServer)
                val licensed = licenseTokensRe3(streamAll, watchUrl, csrf, onServer)
                Diag.i(Diag.Cat.VIDEO, id,
                    "بيان سيرفرات ويت أنمي من الذاكرة (v124): ${streamAll.size} توكن مشاهدة + ${downloadAll.size} تحميل + $direct رابطاً مباشراً + $licensed مرخّصاً أصيلاً",
                    "sourcesUrl: $sourcesUrl (بيان مخزّن — بلا طلب بيان)\n" +
                        "الترخيص الأصيل ببروتوكول re-3arabi (توكن مُرمّز بلا X-Requested-With)")
                return GatewayOutcome(sourcesUrl, "بيان مخزّن (مباشرة=$direct · مرخّص=$licensed)", direct + licensed > 0)
            }
        }
        // ★★★ v91 — حمية الطلبات: طلبان فقط لبيان sources (كانت 6-9!):
        //   ⓪ re-3arabi (v124 — الشكل المُثبت اليوم: بلا X-Requested-With
        //      نهائياً + Accept: application/json فقط + سطح مكتب وclient
        //      hints دائماً — قياس s2xzp3c: كل شكل يحمل X-Requested-With
        //      يُردّ 404 مزيفاً وطلب الصفحة نفسها بلاها رجع 200)
        //   ① القياسي (رؤوس AJAX + X-CSRF-TOKEN — بروتوكول الامتداد
        //      العامِل CloudStream حرفياً، بجسد فارغ)
        //   ② فإن رُدّ 404/419: شكل _token (الفائز التاريخي المقيس
        //      في سجل v85 — «طبقة جسد الموقع»)
        //   • 429 → لا إعادة: مهلة تُحرق الحصة وتؤخر المسار الحي الأهم
        //   • لا جولة تجديد جلسة بعد فشل الأشكال (كانت تحرق 4 طلبات
        //     إضافية وتفاقم حدّ المعدل — مسؤولية الحصاد الحي بعدها)
        val baseAjax = ajaxHeaders(watchUrl, csrf, viaDesktop)
        val dietShapes = buildList {
            add(GatewayShape("re3arabi", re3arabiAjaxHeaders(csrf)))
            add(GatewayShape("قياسي", baseAjax))
            add(GatewayShape("_token", baseAjax, "_token=" + URLEncoder.encode(csrf, "UTF-8")))
        }
        var manifest: FetchResult? = null
        var winShape: GatewayShape? = null
        val tries = mutableListOf<String>()
        // ★★★ v124 — تأخير 300ms بعد جلب الصفحة (بروتوكول re-3arabi
        //   حرفياً: المتصفح الحقيقي لا يطلب البيان قبل أن يستقر المستند)
        runCatching { delay(300L) }
        for (shape in dietShapes) {
            if (winShape != null) break
            val resp = runCatching {
                Http.postWithSetCookies(
                    sourcesUrl, shape.body,
                    referer = watchUrl, origin = base(),
                    contentType = shape.contentType,
                    extraHeaders = shape.headers
                ).first
            }.getOrNull()
            // ★★★ v123 — لا إعادة محاولة على 429 (كانت 5ث + طلب إضافي):
            //   كل إعادة تحرق حصة حدّ الموقع 5/دقيقة وتؤخر المسار الحي
            //   الأهم — سجل s2d2i41 أثبت أن الاستنزاف هو ما حوّل طلبات
            //   الحلقة التالية كلها 429 (بليتش بعد بيرس)
            if (resp != null && resp.code == 429) {
                Diag.w(Diag.Cat.NET, id,
                    "حد معدل بيان السيرفرات (429) — لا إعادة (توفير الحصة للمسار الحي)",
                    "الرابط: ${Http.short(sourcesUrl)}")
            }
            if (resp != null && resp.isOk && !isChallengePage(resp.body)) {
                manifest = resp
                winShape = shape
            } else {
                tries += "${shape.name}=${resp?.code ?: "خطأ"}"
                // ★★★ v91 — 404/419 يسمحان بشكل واحد أخير فقط (_token:
                //   الفائز التاريخي — يضع رمز csrf في جسد النموذج)؛ أي
                //   خطأ آخر يوقف السلسلة فوراً: المزيد يفاقم حدّ المعدل
                if (resp?.code == 404 || resp?.code == 419) continue else break
            }
        }
        if (manifest == null) {
            return GatewayOutcome(sourcesUrl, "sources: ${tries.joinToString(" · ")}", false)
        }
        // ★★★ v91 — تخزين البيان الناجح للذاكرة (عشر دقائق)
        manifestCache.put(sourcesUrl, System.currentTimeMillis() to manifest.body)

        // ★ v82/v86 — المخططان: الأعلى {players,downloads} + المتداخل
        // القديم versions.<sub|dub>.{players,downloads} (mehdigm)
        // ★ v90 — التحليل مُستخرج لمساعد مشترك (تستخدمه البوابة الحية أيضاً)
        val (streamAll, downloadAll) = parseManifestTokens(manifest.body)
        if (streamAll.isEmpty() && downloadAll.isEmpty()) {
            return GatewayOutcome(
                sourcesUrl,
                "sources=200(«${winShape?.name}») بلا توكنات — الجسد: ${manifest.body.take(80)}",
                false
            )
        }
        // ★★★ v123 — الروابط المباشرة من البيان (تأمين بروتوكول متغير)
        //   تُقدَّم فوراً بلا أي ترخيص
        val directCount = extractManifestDirectUrls(manifest.body, onServer)
        // ★★★ v124 — الترخيص الأصيل يعود ببروتوكول re-3arabi المُثبت
        //   (المستودع المرجعي المُحدَّث 2026-11-30 ويعمل كله بOkHttp):
        //   v85→v123 كانت كل أشكالنا تحمل X-Requested-With فتُردّ 404
        //   مزيفة — لا «جلسة مربوطة بالمتصفح» قط: الامتداد المرجعي
        //   يرخّص أصيلاً بترويسات نظيفة وينجح
        val licensedCount = licenseTokensRe3(streamAll, watchUrl, csrf, onServer)
        Diag.i(Diag.Cat.VIDEO, id,
            "بيان سيرفرات ويت أنمي (v124): ${streamAll.size} توكن مشاهدة + ${downloadAll.size} تحميل + $directCount رابطاً مباشراً + $licensedCount مرخّصاً أصيلاً — الشكل «${winShape?.name}»",
            "sourcesUrl: $sourcesUrl\nالجودات: " +
                streamAll.groupBy { it.first }.entries
                    .joinToString(" · ") { "${it.key}×${it.value.size}" } +
                "\nالترخيص الأصيل ببروتوكول re-3arabi: توكن مُرمّز + بلا X-Requested-With + بوابة بلا اتباع توجيه")
        val summary = "sources=200(«${winShape?.name}») · توكنات=${streamAll.size}+${downloadAll.size}" +
            " · مباشرة=$directCount · مرخّص=$licensedCount"
        return GatewayOutcome(sourcesUrl, summary, directCount + licensedCount > 0)
    }

    /**
     * ★★★ v123 — استخراج الروابط المباشرة من بيان sources (تأمين
     * بروتوكول متغير): يمشي كل قيم JSON النصية ويقبل الروابط الخارجية
     * لمضيفي فيديو معروفين أو ذات امتداد وسائط — تُقدَّم سيرفرات فورية
     * بلا أي ترخيص. يحل محل resolveManifestServers القديم الذي كان
     * يرخّص التوكنات بOkHttp خارج الصفحة (مقيس 404 دائماً v85→v122)
     * ويحرق حصة حدّ الموقع 5/دقيقة على طلبات محكومة بالفشل.
     */
    private fun extractManifestDirectUrls(
        body: String,
        onServer: (String, String, String) -> Unit
    ): Int {
        val host = base().removePrefix("https://").removePrefix("http://").trimEnd('/')
        val found = LinkedHashSet<String>()
        fun walk(o: Any?) {
            when (o) {
                is JSONObject -> for (k in o.keys()) runCatching { walk(o.get(k)) }
                is org.json.JSONArray -> for (i in 0 until o.length()) runCatching { walk(o.get(i)) }
                is String -> if (o.startsWith("http") &&
                    isExternalEmbedCandidate(o, host, fromNetwork = true)
                ) found += o
            }
        }
        runCatching { walk(JSONObject(body)) }
        for ((i, u) in found.withIndex()) {
            onServer(u, "رابط مباشر ${i + 1}", "FHD")
        }
        return found.size
    }

    /**
     * ★★★ v90 → v123 — المسار B الحي: بوابة التوكِنات عبر سياق صفحة الموقع
     * نفسها بمبدأ «الموقع يعمل ونحن نسجّل» (سجل الجهاز 2026-11-08/09:
     * v86 داخل-الصفحة بfetch رُدّ 404/429 دائماً، بينما v87 «مسجّل شبكة
     * + نقر أزرار الموقع» استخرجت 5 سيرفرات في 21 ثانية):
     *  ① تحميل صفحة المشاهدة في المتصفح الخفي مع خطاف يسجّل أجسام
     *     ردود /sources وstream-source التي يصدرها الموقع بنفسه.
     *  ② نقر أزرار الموقع تباعاً (سيرفر/جودة/تسمية) فيطلب الموقع
     *     البيانات ببروتوكوله الصحيح ويبني مشغّله.
     *  ③ الحصاد من قنوات: وسائط <video> المباشرة، إطارات المشغل،
     *     العناوين الخارجية من سجل شبكة المتصفح (قناة هبوط إطارات
     *     البوابات الصحيحة — v123)، وروابط مباشرة من البيان/الترخيص.
     *  ④′ (v123) تحليل أجسام ردود مسارات ‹watch› المسجلة داخل الصفحة +
     *     تشخيص البروتوكول الكامل (رموز الترخيص وجسده ومصدر watchPlayer
     *     وسجل طلبات الموقع نفسه) — بوابات OkHttp القديمة (④/⑤)
     *     أُسقطت: الترخيص خارج الصفحة مقيس 404 دائماً ويحرق الحصة.
     */
    private suspend fun tokenGatewayLive(
        watchUrl: String,
        onServer: (String, String, String) -> Unit
    ): String {
        Diag.i(Diag.Cat.VIDEO, id,
            "بوابة التوكِنات عبر سياق صفحة الموقع (v91) — مسجّل شبكة + نقر أزرار + طلب البيان من داخل الصفحة",
            "الرابط: ${Http.short(watchUrl)}")
        val host = base().removePrefix("https://").removePrefix("http://").trimEnd('/')
        val harvest = runCatching {
            WebViewFetch.harvestInPage(
                watchUrl, WT_HARVEST_HOOK, WT_HARVEST_POLL,
                timeoutMs = 30_000L, // ★ v121 — البيان ~14ث + ترخيص 8 توكنات×1.4ث
                keepNav = { u ->
                    // اسمح فقط لتنقلات داخل الموقع نفسه وليست بواباته —
                    // البوابات والخارج تُمنع وتُسجَّل فتبقى الصفحة حية
                    u.contains(host) && !u.contains("/stream-gate/") && !u.contains("/download-gate/")
                }
            )
        }.getOrElse { e ->
            Diag.w(Diag.Cat.NET, id,
                "تعذّر حصاد سيرفرات المشاهدة عبر المتصفح الخفي",
                "الرابط: ${Http.short(watchUrl)}\nالخطأ: ${e.message}")
            return "فشل تحميل الصفحة (${e.message?.take(60)})"
        }

        // ══ ① الاتحاد عبر كل اللقطات المتعاقبة ══
        val manifestBodies = mutableListOf<String>()
        val gateLandingBodies = mutableListOf<JSONObject>()
        val iframes = LinkedHashSet<String>()
        val media = LinkedHashSet<String>()
        var clicks = 0
        var liveCsrf = ""
        // ★★★ v91 — حالات طلبات البيان المسجلة (تشخيص صادق: هل طلبت
        //   الصفحة بيانها أصلاً؟ وبأي رمز رُد؟ — كان «بلا بيان» يخفي هذا)
        val sourcesStatuses = mutableListOf<String>()
        // ★★★ v120 — عدّاد الترخيص الداخلي ووجوه البوابات المفتوحة داخل
        //   الصفحة (الخطاف يرخّص التوكنات بجلسة المتصفح نفسها — الدرس
        //   الحاسم من سجل s1mvrdx: بيان 200 داخل الصفحة وترخيص OkHttp
        //   خارجها 404 دائماً)
        var licensedInPage = 0
        var tokensInPage = 0
        val inPageFaces = LinkedHashSet<String>()
        // ★★★ v122 — الوجوه النهائية للبوابات المحلولة داخل الصفحة
        //   (v123: روابط مباشرة من البيان/ردّ الترخيص + أوجه مرصودة)
        val inPageResolved = LinkedHashSet<String>()
        // ★★★ v123 — تشخيص البروتوكول الحاسم من اللقطات: رموز ردود
        //   الترخيص (licLog) وجسد أول ردّ (licBody) وسجل طلبات /watch/*
        //   (netLog بمنهج كل طلب ورمز ردّه وجسد أول ردَّين) ومصدر دالة
        //   watchPlayer الحية (wpSrc — البروتوكول الفعلي للموقع حرفياً)
        //   وقائمة سكربتات الصفحة — السجل القادم يكشف أي تغيّر موقع
        val licStatuses = mutableListOf<String>()
        var licBody = ""
        val netLogEntries = mutableListOf<JSONObject>()
        var wpSrc = ""
        val siteScripts = mutableListOf<String>()
        for (snap in harvest.snapshots) {
            val o = runCatching { JSONObject(snap) }.getOrNull() ?: continue
            clicks = maxOf(clicks, o.optInt("clicks", 0))
            if (liveCsrf.isBlank()) liveCsrf = o.optString("csrf", "")
            licensedInPage = maxOf(licensedInPage, o.optInt("licensed", 0))
            tokensInPage = maxOf(tokensInPage, o.optInt("tokens", 0))
            o.optJSONArray("licLog")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank() && v !in licStatuses) licStatuses += v
                }
            }
            if (licBody.isBlank()) licBody = o.optString("licBody", "")
            if (wpSrc.isBlank()) wpSrc = o.optString("wpSrc", "")
            o.optJSONArray("netLog")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    if (netLogEntries.size < 24 &&
                        netLogEntries.none { it.optString("u") == e.optString("u") && it.optString("m") == e.optString("m") }
                    ) netLogEntries += e
                }
            }
            o.optJSONArray("scripts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    if (siteScripts.size < 8) siteScripts += arr.optString(i)
                }
            }
            o.optJSONArray("faces")?.let { arr ->
                for (i in 0 until arr.length()) inPageFaces += arr.optString(i)
            }
            o.optJSONArray("resolved")?.let { arr ->
                for (i in 0 until arr.length()) inPageResolved += arr.optString(i)
            }
            o.optJSONArray("sources")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    val b = s.optString("b", "")
                    val st = s.optInt("s", 0)
                    if ("${st}" !in sourcesStatuses) sourcesStatuses += st.toString()
                    if (st in 200..299 && b.contains("\"token\"") &&
                        manifestBodies.size < 2
                    ) manifestBodies += b
                }
            }
            o.optJSONArray("gates")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val g = arr.optJSONObject(i) ?: continue
                    val b = g.optString("b", "")
                    if (g.optInt("s", 0) in 200..299 && b.contains("gateUrl")) {
                        runCatching { JSONObject(b) }.getOrNull()?.let { gateLandingBodies += it }
                    }
                }
            }
            o.optJSONArray("iframes")?.let { arr ->
                for (i in 0 until arr.length()) iframes += arr.optString(i)
            }
            o.optJSONArray("media")?.let { arr ->
                for (i in 0 until arr.length()) media += arr.optString(i)
            }
        }

        var offered = 0
        // ═★ v123 — الوجوه المباشرة (أولوية قصوى): روابط جاهزة من
        //   البيان أو من ردودّ الترخيص (تأمين بروتوكول متغير) — تُصفّى
        //   كمضيفات فيديو حقيقية قبل عرضها
        for ((i, u) in inPageResolved.withIndex()) {
            if (u.isNotBlank() && isExternalEmbedCandidate(u, host, fromNetwork = true) &&
                offered < SOURCES_CAP
            ) {
                onServer(u, "سيرفر ${i + 1}", "FHD")
                offered++
            }
        }
        // ══ ② الوسائط المباشرة — أفضل نتيجة (مشغّل الموقع بدأ البث) ══
        for (u in media) {
            onServer(u, "مباشر", "FHD")
            offered++
        }
        // ══ ③ الإطارات + الروابط الخارجية من سجل الشبكة ══
        // ★★★ v91 — روابط الشبكة العارية بمضيف مجهول لم تعد سيرفرات
        //   (قياس wingsmob: ثلاث روابط تتبع كانت تُعرض «Server [FHD]»)
        val embedCandidates = LinkedHashSet<String>()
        for (u in iframes) if (isExternalEmbedCandidate(u, host)) embedCandidates += u
        for (u in harvest.netUrls) if (isExternalEmbedCandidate(u, host, fromNetwork = true)) embedCandidates += u
        for (u in embedCandidates) {
            onServer(u, "Server", "FHD")
            offered++
        }
        // ═★ v120 — وجوه البوابات المُرخّصة داخل الصفحة نفسها ═
        //   إطارات البوابات التي فتحها الخطاف داخل الصفحة إما أن تظهر
        //   كإطارات DOM (التقطها ③ أعلاه) أو هنا — نضمن تمريرها كلها
        for (u in inPageFaces) {
            if (isExternalEmbedCandidate(u, host) || Regex("""\.(m3u8|mp4)([?#]|$)""").containsMatchIn(u)) {
                onServer(u, "Server", "FHD")
                offered++
            }
        }
        // ══ ④′ (v123) أجساد بروتوكول الموقع المسجلة + عدّ توكنات البيان ══
        // ★★★ v123 — إسقاط بوابتَي OkHttp القديمتين كلياً (④ و ⑤):
        //   كل قياسات v85→v122 أثبتت أن الترخيص خارج الصفحة يردّ 404
        //   دائماً (الموقع يربط الجلسة بالمتصفح نفسه — درس s1mvrdx)،
        //   وكل محاولة هنا كانت تحرق حصة حدّ الموقع 5/دقيقة فتُجوّع
        //   سلسلة الصفحة الحية نفسها (سجل s2d2i41: بيرس حرق الحصة
        //   فجاء بليتش كله 429). بدلاً منهما: تحليل أجساد الردود
        //   المسجلة داخل الصفحة — أي رابط مشغل خارجي في ردود الموقع
        //   نفسه (أو ردود ترخيصنا إن غيّر الموقع شكل الردّ) يُقدَّم
        //   سيرفراً فورياً
        var tokenNote = "بلا بيان"
        if (manifestBodies.isNotEmpty()) {
            val (streamAll, _) = parseManifestTokens(manifestBodies.first())
            tokenNote = "بيان=${streamAll.size} توكن · حُلّ داخل الصفحة"
        }
        var bodyServers = 0
        for (e in netLogEntries) {
            val b = e.optString("body").takeIf { it.isNotBlank() } ?: continue
            for (m in Regex("""https?://[^\s"'<>\\]+""").findAll(b)) {
                val v = m.value.trimEnd(')', ']', ',', '.', ';')
                if (isExternalEmbedCandidate(v, host, fromNetwork = true) && offered < SOURCES_CAP) {
                    onServer(v, "سيرفر (ردّ الموقع)", "FHD")
                    offered++
                    bodyServers++
                }
            }
        }
        val netPostLog = netLogEntries.joinToString(" · ") { e ->
            "${e.optString("m")} ${e.optString("u").substringAfterLast('/').take(24)}" +
                "=${e.optString("s").ifBlank { "؟" }}"
        }.take(240)
        val summary = "إطارات=${iframes.size} · وسائط=${media.size} · خارجية=${embedCandidates.size}" +
            " · نقرات=$clicks · شبكة=${harvest.netUrls.size}" +
            " · بيان-مسجّل=${if (sourcesStatuses.isEmpty()) "لا طلب" else sourcesStatuses.joinToString("/")}" +
            " · ترخيص-داخلي=${licensedInPage}/${tokensInPage} توكن" +
            " (رموز=${if (licStatuses.isEmpty()) "لا ردّ" else licStatuses.joinToString("/")})" +
            " · أوجه=${inPageResolved.size} · أجساد=$bodyServers · $tokenNote" +
            " · سكربتات=${siteScripts.size} · watchPlayer=${if (wpSrc.isBlank()) "غير معرّف" else "مصدره ملتقط"}"
        Diag.i(Diag.Cat.VIDEO, id,
            "حصاد صفحة المشاهدة الحية (v123): $offered سيرفراً معروضاً",
            summary + "\nاللقطات: ${harvest.snapshots.size}" +
                "\nبروتوكول /watch/*: $netPostLog" +
                (if (licBody.isNotBlank()) "\nجسد أول ترخيص: ${licBody.take(160)}" else "") +
                (if (wpSrc.isNotBlank()) "\nمصدر watchPlayer (أول 400 حرف):\n${wpSrc.take(400)}" else "") +
                (if (siteScripts.isNotEmpty()) "\nسكربتات: ${siteScripts.take(3).joinToString(" · ")}" else ""))
        return "حي: $summary"
    }

    /** ★★★ v90 — تحليل بيان sources المشترك (المساران المباشر والحي) */
    private fun parseManifestTokens(
        body: String
    ): Pair<List<Triple<String, String, JSONObject>>, List<Pair<String, JSONObject>>> {
        val streamAll = mutableListOf<Triple<String, String, JSONObject>>() // (جودة، إصدار، سيرفر)
        val downloadAll = mutableListOf<Pair<String, JSONObject>>() // (جودة، سيرفر)
        runCatching {
            val root = JSONObject(body)
            fun collectPlayers(playersObj: JSONObject?, defaultVer: String) {
                val pm = playersObj ?: return
                val priorityKeys = listOf("4K", "FHD", "HD", "SD", "4k", "fhd", "hd", "sd")
                val keys = priorityKeys.filter { pm.has(it) } +
                    pm.keys().asSequence().filter { it !in priorityKeys }.toList()
                for (qKey in keys) {
                    val arr = pm.optJSONArray(qKey) ?: continue
                    for (i in 0 until arr.length()) {
                        val srv = arr.optJSONObject(i) ?: continue
                        if (!srv.optString("token").isNullOrBlank()) {
                            streamAll += Triple(qKey, srv.optString("version", defaultVer), srv)
                        }
                    }
                }
            }
            fun collectDownloads(downloadsObj: JSONObject?) {
                val dm = downloadsObj ?: return
                dm.keys().asSequence().forEach { q ->
                    val arr = dm.optJSONArray(q) ?: return@forEach
                    for (i in 0 until arr.length()) {
                        val srv = arr.optJSONObject(i) ?: continue
                        if (!srv.optString("token").isNullOrBlank()) downloadAll += q to srv
                    }
                }
            }
            collectPlayers(root.optJSONObject("players") ?: root.optJSONObject("qualities"), "sub")
            collectDownloads(root.optJSONObject("downloads"))
            root.optJSONObject("versions")?.let { versions ->
                versions.keys().asSequence().forEach { ver ->
                    val vObj = versions.optJSONObject(ver) ?: return@forEach
                    collectPlayers(vObj.optJSONObject("players"), ver)
                    collectDownloads(vObj.optJSONObject("downloads"))
                }
            }
        }
        return streamAll.toList() to downloadAll.toList()
    }

    /**
     * ★★★ v124 — رؤوس POST بروتوكول re-3arabi حرفياً (المستودع المرجعي
     * «يتانمي تعمل فيه» المُحدَّث 2026-11-30): سطح مكتب دائماً + client
     * hints + Accept: application/json فقط — **وبلا X-Requested-With
     * إطلاقاً**: المتصفح الحقيقي لا يرسلها في fetch قط، وكل طلباتنا التي
     * حملتها رُدّت 404 مزيفة (قياس s2xzp3c: جلب الصفحة نفسِها بلاها
     * رجع 200 بثمانية توكنات) — فحماية الموقع تعاقبها صامتة.
     * الأصل لا يرسل Accept-Language ولا X-Requested-With على POST.
     */
    private fun re3arabiAjaxHeaders(csrf: String): Map<String, String> = mapOf(
        "User-Agent" to DESKTOP_UA,
        "Accept" to "application/json",
        "X-CSRF-TOKEN" to csrf,
        "Sec-Fetch-Site" to "same-origin",
        "Sec-Fetch-Mode" to "cors",
        "Sec-Fetch-Dest" to "empty",
        "Sec-Ch-Ua" to "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
        "Sec-Ch-Ua-Mobile" to "?0",
        "Sec-Ch-Ua-Platform" to "\"Windows\""
    )

    /** ★★★ v124 — رؤوس فتح بوابة re-3arabi (تنقل مستندي + client hints) */
    private fun re3arabiGateHeaders(dest: String): Map<String, String> = mapOf(
        "User-Agent" to DESKTOP_UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Sec-Fetch-Site" to "same-origin",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Dest" to dest,
        "Upgrade-Insecure-Requests" to "1",
        "Sec-Ch-Ua" to "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
        "Sec-Ch-Ua-Mobile" to "?0",
        "Sec-Ch-Ua-Platform" to "\"Windows\""
    )

    /** ★★★ v124 — نتيجة حلّ بوابة توكِن واحدة (الوجه + رمز الترخيص) */
    private class Re3Gate(val embed: String?, val code: Int)

    /**
     * ★★★ v124 — حلّ توكِن بوابة واحدة ببروتوكول re-3arabi حرفياً:
     *  ① POST /watch/{stream|download}-source/{توكن مُرمَّز URLEncoder}
     *     بجسد فارغ بلا Content-Type، برؤوس re3arabiAjaxHeaders النظيفة
     *     → JSON {gateUrl, referrerPolicy}
     *  ② GET البوابة **بلا اتباع التوجيه** (العميل noRedirect عند الأصل):
     *     هدف رأس Location هو رابط المضيف النهائي مباشرة — وإن ردّت 200
     *     بصفحة فإطارها الداخلي أو وجه هبوطها. المرجع يُرسل فقط عند
     *     referrerPolicy=origin (وإلا فلا مرجع أصلاً — لا «مرجع جذر
     *     قسري» كبروتوكول v91 القديم الذي خالف الأصل).
     */
    private suspend fun resolveGateTokenRe3(
        token: String,
        isDownload: Boolean,
        watchUrl: String,
        csrf: String
    ): Re3Gate {
        val enc = URLEncoder.encode(token, "UTF-8")
        val activate = runCatching {
            Http.postWithSetCookies(
                base() + (if (isDownload) "/watch/download-source/" else "/watch/stream-source/") + enc,
                "",
                referer = watchUrl,
                origin = base(),
                contentType = "",
                extraHeaders = re3arabiAjaxHeaders(csrf)
            ).first
        }.getOrNull() ?: return Re3Gate(null, -1)
        if (!activate.isOk) return Re3Gate(null, activate.code)
        var gatePath =
            (if (isDownload) "/watch/download-gate/" else "/watch/stream-gate/") + enc
        var refPolicy = "no-referrer"
        runCatching { JSONObject(activate.body) }.getOrNull()?.let { j ->
            j.optString("gateUrl").takeIf { it.isNotBlank() }?.let { gatePath = it }
            j.optString("referrerPolicy").takeIf { it.isNotBlank() }?.let { refPolicy = it }
        }
        val gateUrl = if (gatePath.startsWith("http")) gatePath
        else base() + "/" + gatePath.trimStart('/')
        val gateReferer = if (refPolicy.equals("origin", ignoreCase = true)) base() + "/" else null
        val gateHdr = re3arabiGateHeaders(if (isDownload) "document" else "iframe")
        // ① بلا اتباع التوجيه — هدف Location هو رابط المضيف النهائي
        runCatching { Http.locationOf(gateUrl, gateReferer, gateHdr) }.getOrNull()
            ?.takeIf { it.startsWith("http") }
            ?.let { return Re3Gate(it, 200) }
        // ② ردّ 200 بصفحة بوابة — إطارها الداخلي أو وجه هبوطها
        val page = runCatching {
            Http.fetch(gateUrl, referer = gateReferer, extraHeaders = gateHdr)
        }.getOrNull() ?: return Re3Gate(null, 200)
        if (!page.isOk) return Re3Gate(null, page.code)
        return Re3Gate(iframeFromHtml(page.body, gateUrl) ?: resolveGateLanding(page.finalUrl, page.body), 200)
    }

    /**
     * ★★★ v124 — الترخيص الأصيل لتوكنات المشاهدة ببروتوكول re-3arabi
     * المُثبت (يعمل لدى المستخدمين كله بOkHttp — لا «جلسة مربوطة
     * بالمتصفح» قط): يرخّص حتى 10 سيرفرات مشاهدة بتوكنات مُرمّزة
     * وترويسات نظيفة، بتباعد 2ث بين السيرفرات (حدّ الموقع 5/دقيقة
     * يلتزم به الأصل)، مع ذاكرة بوابات عشر دقائق وإيقاف مبكر لتوفير
     * الحصة: 429 أو ثلاثة توكنات متتالية 404/403 توقف السلسلة (الشكل
     * مرفوض كلياً — لا حرق للحصة) والبقية للحصاد الحي (المسار B).
     * كل سيرفر يُحل يُبَث فوراً عبر onServer (بث تدريجي v82).
     */
    private suspend fun licenseTokensRe3(
        streams: List<Triple<String, String, JSONObject>>,
        watchUrl: String,
        csrf: String,
        onServer: (String, String, String) -> Unit
    ): Int {
        var licensed = 0
        var rejectedShape = 0
        val list = streams.take(10)
        for ((idx, triple) in list.withIndex()) {
            val (quality, version, srv) = triple
            val token = srv.optString("token")
            if (token.isBlank()) continue
            val cachedFace = gateCache[token]
                ?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000L }?.second
            val gate = if (cachedFace != null) Re3Gate(cachedFace, 200)
            else resolveGateTokenRe3(token, isDownload = false, watchUrl = watchUrl, csrf = csrf)
            val embed = gate.embed
            if (!embed.isNullOrBlank()) {
                if (cachedFace == null) gateCache[token] = System.currentTimeMillis() to embed
                licensed++
                rejectedShape = 0
                val label = serverNameOf(srv)
                val ver = if (version.isBlank()) "" else " [$version]"
                onServer(embed, "$label$ver", quality)
            } else if (gate.code == 404 || gate.code == 403) {
                rejectedShape++
            }
            // ★ حدّ الموقع أو رفض كامل للشكل: أوقف فوراً — لا حرق للحصة
            if (gate.code == 429 || rejectedShape >= 3) break
            if (idx < list.size - 1) delay(2000L)
        }
        return licensed
    }

    // ★★★ v123 — prioritizeTokens وGATE_TOKENS_CAP حُذفا: أولوية
    //   التوكنات صارت داخل الخطاف الحي (PRIO) والتوثيق الخارجي سقط

    /** ★ v90 — شبكات بنية تحتية عامة ليست سيرفرات مشاهدة
     *  ★★★ v91 (قياس مباشر 2026-11-09): wingsmob.com أُضيبت بيقين —
     *  الثلاثية التي حصدها المتصفح (‎/1/{hash}‏ 84.7KB و‎/20‏ 39.2KB
     *  و‎/23?uuid=…‏ 1B) ليست سيرفرات فيديو أصلاً:
     *   • ‎/20 يرد Content-Type: application/javascript — سكربت بصمة
     *     FingerprintJS (fingerprint.com/openfpcdn.io) يبني منارة ‎/23
     *     بنفسه (‎He="//wingsmob.com/23" داخل الكود) ويقرأ حاجب
     *     الإعلانات بعناصر قياس offsetWidth — إنها بنية تتبع/إعلانات
     *     كاملة، و«سيرفراتها» كانت تحرق 30 ثانية لكل واحدة ثم تفشل.
     */
    private val WEB_JUNK = listOf(
        "cdnjs.cloudflare.com", "jsdelivr.net", "googleapis.com", "gstatic.com",
        "google-analytics.com", "googletagmanager.com", "googlesyndication",
        "facebook.net", "facebook.com", "twitter.com", "unpkg.com", "polyfill.io",
        "fontawesome", "cloudflare.com", "cloudflareinsights", "sharethis",
        "addtoany", "disqus", "recaptcha", "doubleclick", "youtube.com", "youtu.be",
        "gravatar", "w3.org", "schema.org", "jquery.com", "bootstrap",
        // ★★★ v91 — بنية التتبع/البصمة (wingsmob وعائلتها)
        "wingsmob", "openfpcdn", "fingerprintjs", "fingerprint.com",
        "invasion", "permutive", "crwdcntrl", "adsrvr", "criteo", "amplitude",
        "segment.io", "branch.io", "appsflyer", "adjust.com", "kochava"
    )

    /** ★★★ v91 — عائلات مضيفي الفيديو المعروفة: رابط شبكة لا يحمل
     *  امتداد وسائط ولا ينتمي لهذه العائلات ليس سيرفر مشاهدة
     *  (قياس wingsmob/fonts.googleapis كسيرفرات وهمية «Server [FHD]»)
     */
    private val VIDEO_HOST_FAMILIES = listOf(
        "mega", "yonaplay", "mp4upload", "videas", "hgcloud", "hglink",
        "uqload", "dood", "ok.ru", "okvideo", "streamwish", "wishembed",
        "sfastwish", "filelions", "vidhide", "voe", "soraplay", "yourupload",
        "mail.ru", "dailymotion", "videa", "sibnet", "vidbom", "dotplay",
        "4shared", "turboup", "vidmoly", "mixdrop", "updown", "streamtape",
        "filemoon", "megamax", "mp4upload", "streamplay", "embtaku",
        "morencius", "vidlo", "vinovo", "strm8", "vidtube", "earnvids",
        "lulustream", "luluvdo", "mxdrop", "uqload", "firestream", "trakx",
        "byse", "savefiles", "rpmplay", "kokoflix", "strp2p", "streamp2p",
        "vk.com", "vk.ru", "vkvideo", "netu", "divxplayer", "cvary"
    )

    /** هل يحمل الرابط امتداد ملف وسائط؟ */
    private fun hasMediaExtension(u: String): Boolean =
        Regex("""\.(m3u8|mp4|mkv|webm|mpd|m3u)([?#]|$)""").containsMatchIn(u)

    /**
     * ★ v90 — هل الرابط (إطار أو شبكة) مرشح سيرفر مشاهدة خارجي؟
     * يستثني: الموقع نفسه، الإعلانات، شبكات البنية التحتية، والأصول
     * الساكنة (صور/أنماط/سكربتات) — المنارات الشبه فارغة تمر ثم
     * يقتلها كشف الجسد الفارغ في الموزّع خلال ثانية.
     *
     * ★★★ v91 — قناة الشبكة (fromNetwork) صارت صارمة: لا يُقبل
     * إلا مضيف فيديو معروف أو امتداد وسائط. الإطارات تبقى متساهلة
     * (الإطار فعلاً تضمين وضعه الموقع) — قياس wingsmob: روابط
     * الشبكة العارية كانت تُعرض «Server [FHD]» ثلاث مرات لكل حلقة
     * وكل واحدة تحرق 30 ثانية في فشل مضلل.
     */
    private fun isExternalEmbedCandidate(u: String, host: String, fromNetwork: Boolean = false): Boolean {
        if (!u.startsWith("http")) return false
        if (u.contains(host)) return false
        if (AD_HOSTS.any { u.contains(it, true) }) return false
        if (WEB_JUNK.any { u.contains(it, true) }) return false
        if (Regex("""\.(css|png|jpe?g|svg|gif|webp|woff2?|ttf|otf|ico|txt|js|json)([?#]|$)""")
                .containsMatchIn(u)
        ) return false
        // ★★★ v91 — من قناة سجل الشبكة: مضيف فيديو معروف أو وسائط صريحة فقط
        if (fromNetwork) {
            return hasMediaExtension(u) || VIDEO_HOST_FAMILIES.any { u.contains(it, true) }
        }
        return true
    }

    /**
     * ★★★ v86 — هبوط البوابة: رابط نهائي خارجي، أو وجه داخلي على
     * الموقع يُفتح إطاره الداخلي، أو صفحة البوابة نفسها (200) يُفتح
     * إطارها أو تحويلها بجافاسكربت (url=… / window.location.replace).
     */
    private fun resolveGateLanding(finalUrl: String, html: String): String? {
        // ★ v90 — وسائط مباشرة (تحويل البوابة إلى ملف تشغيل مباشر)
        if (Regex("""\.(m3u8|mp4|mkv)([?#]|$)""").containsMatchIn(finalUrl)) {
            return finalUrl.trim().takeIf { it.startsWith("http") }
        }
        // وجه داخلي على الموقع نفسه → افتح إطاره الداخلي
        if (finalUrl.contains("/watch/") && !finalUrl.contains("/stream-gate/") &&
            !finalUrl.contains("/download-gate/")
        ) {
            return iframeFromHtml(html, finalUrl) ?: finalUrl
        }
        // رابط خارجي نهائي (تحويل البوابة الحقيقي)
        if (!finalUrl.contains("/stream-gate/") && !finalUrl.contains("/download-gate/")) {
            // ★ v90 — منارة تتبع شبه فارغة (قياس wingsmob.com/23?uuid=… برد 1B)
            // ليست سيرفراً — رفض بدل حرق ربع دقيقة في فك حزمة وهمية
            if (html.length < 200) return null
            return finalUrl.trim().takeIf { it.startsWith("http") }
        }
        // ما زلنا على رابط البوابة نفسه (200 بصفحة/تحويل JS) → إطارها أو تحويلها
        iframeFromHtml(html, finalUrl)?.let { return it }
        Regex("""url=['"]?([^'">\s]+)""").find(html)?.groupValues?.getOrNull(1)?.let {
            val u = it.trim()
            return when {
                u.startsWith("http") -> u
                u.startsWith("//") -> "https:$u"
                else -> null
            }
        }
        Regex("""window\.location\.replace\(['"]([^'"]+)['"]\)""")
            .find(html)?.groupValues?.getOrNull(1)?.let {
                return it.trim().takeIf { u -> u.startsWith("http") }
            }
        return null
    }

    /** الطبقات القديمة على أي DOM (خام أو مصيّر بـJS): iframes + XOR + Base64 + تبويبات */
    private fun legacyLayers(
        doc: org.jsoup.nodes.Document,
        html: String,
        addServer: (String?, String, String) -> Unit
    ) {
        // iframes المشغل
        for (frame in doc.select(
            "#episode-watch-container iframe, .player-container iframe, " +
                "div.iter-embed iframe, iframe[src], iframe[data-src]"
        )) {
            val src = frame.attr("src").trim().ifEmpty { frame.attr("data-src").trim() }
            addServer(src, "Player", "FHD")
        }
        // XOR: var _s = 'key'; var _d = ['b64', …]
        runCatching {
            val key = Regex("""var\s+_s\s*=\s*['"]([^'"]+)['"]""").find(html)?.groupValues?.getOrNull(1)
            val arr = Regex("""var\s+_d\s*=\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1)
            if (key != null && arr != null) {
                Regex("""['"]([^'"]+)['"]""").findAll(arr).forEach { m ->
                    val decoded = decodeXor(m.groupValues[1], key)?.replace("\\/", "/")
                        ?: return@forEach
                    val u = Regex("""https?://[^\s"'<>\\]+|//[^\s"'<>\\]+""")
                        .find(decoded)?.value ?: return@forEach
                    addServer(u, "Server", "FHD")
                }
            }
        }
        // متغيرات Base64
        runCatching {
            Regex("""(?:processedEpisodeData|encodedEpisodeData|resourceData)\s*=\s*['"]([^'"]+)['"]""")
                .findAll(html).forEach { m ->
                    val decoded = decodeBase64(m.groupValues[1])?.replace("\\/", "/")
                        ?: return@forEach
                    Regex("""https?://[^\s"'<>\\]+""").findAll(decoded).forEach {
                        addServer(it.value, "Server", "FHD")
                    }
                }
        }
        // روابط base64 ساكنة داخل سكربتات
        runCatching {
            val scripts = doc.select("script").joinToString("\n") { it.data() }
            Regex("""['"](aHR0c[A-Za-z0-9+/=]{12,})['"]""").findAll(scripts).forEach { m ->
                decodeBase64(m.groupValues[1])?.let { addServer(it, "Server", "FHD") }
            }
        }
        // تبويبات/أزرار السيرفرات — خام أو مصيّر بـJS (v81: أوسع تشكيلة
        // تشمل الأزرار وعناصر li بلا روابط وقوائم السيرفرات المصيّرة)
        for (el in doc.select(
            "ul#episode-servers li a, ul#episode-servers li:not(:has(a)), " +
                "div.server-list a, div.server-list li, a[data-url], a[data-embed], " +
                "button[data-url], button[data-embed], li.linkserver, " +
                "[onclick*='selectServer'], [data-server-id], [data-server-index]"
        )) {
            if (el.parents().any {
                    it.hasClass("quality-list") || it.hasClass("download-list") ||
                        it.hasClass("episode-download-container")
                }
            ) continue
            val label = el.text().trim().ifEmpty { el.attr("title").trim() }.ifEmpty { "Server" }
            val dataUrl = el.attr("data-url").trim()
                .ifEmpty { el.attr("data-embed").trim() }
                .ifEmpty { el.attr("data-src").trim() }
                .ifEmpty { el.attr("data-link").trim() }
            if (dataUrl.isNotEmpty()) {
                addServer(dataUrl, label, label)
                continue
            }
            val href = el.attr("href").trim()
            if (href.isNotEmpty() && href != "#") addServer(href, label, label)
        }
    }


    /** اسم السيرفر من كائن JSON (label أو name) */
    private fun serverNameOf(srv: JSONObject): String =
        srv.optString("label").ifBlank { srv.optString("name") }.ifBlank { "Server" }

    /** ★ v81 — رؤوس بوابة التحويل — بهوية الصفحة التي جلبت التوكِن */
    private fun gateHeaders(desktop: Boolean, dest: String = "iframe"): Map<String, String> {
        val h = mutableMapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
            "Sec-Fetch-Dest" to dest,
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "same-origin",
            "Upgrade-Insecure-Requests" to "1"
        )
        if (desktop) {
            h["User-Agent"] = DESKTOP_UA
            h["Sec-Ch-Ua"] = "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\""
            h["Sec-Ch-Ua-Mobile"] = "?0"
            h["Sec-Ch-Ua-Platform"] = "\"Windows\""
        }
        return h
    }

    /**
     * ★★★ v91 — فتح بوابة توكِن بالبروتوكول المزدوج المقيس:
     *  ① بمرجع جذر الموقع + Sec-Fetch-Dest: iframe (بروتوكول الامتداد
     *     العامِل CloudStream حرفياً — الرد 302 يتبعه OkHttp فيصل
     *     finalUrl للمضيف النهائي)،
     *  ② فإن رُدّ خطأ: بلا مرجع إطلاقاً (نمط Aniyomi القديم —
     *     توثيقه: البوابة ترد 404 مع المرجع في بعض التوليفات).
     * يعيد وجه الهبوط (رابط المضيف النهائي أو إطار صفحة البوابة).
     */
    private suspend fun openGateUrl(gateUrl: String, desktop: Boolean): String? {
        val withRoot = gateHeaders(desktop).toMutableMap()
        withRoot["Referer"] = base() + "/"
        val g1 = runCatching {
            Http.fetch(gateUrl, referer = null, extraHeaders = withRoot)
        }.getOrNull()
        if (g1 != null && g1.isOk) return resolveGateLanding(g1.finalUrl, g1.body)
        val g2 = runCatching {
            Http.fetch(gateUrl, referer = null, extraHeaders = gateHeaders(desktop))
        }.getOrNull()
        if (g2 != null && g2.isOk) return resolveGateLanding(g2.finalUrl, g2.body)
        return null
    }

    /**
     * ★★★ v91 — حل بوابة من توكِن مجرد بروتوكول الامتداد العامِل كاملاً:
     * ترخيص أولاً (POST stream-source أو download-source بجسد فارغ +
     * رؤوس AJAX بهوية سطح المكتب + X-CSRF-TOKEN) ثم فتح البوابة
     * ببروتوكول openGateUrl المزدوج. الجلب الأعزل للبوابة يرد 404
     * دائماً (قياس v90: بوابات=0/3 في كل الجلسات).
     */
    private suspend fun resolveGateToken(
        token: String,
        isDownload: Boolean,
        watchUrl: String,
        csrf: String
    ): String? {
        val activatePath =
            if (isDownload) "/watch/download-source/" else "/watch/stream-source/"
        val hdr = ajaxHeaders(watchUrl, csrf.takeIf { it.isNotBlank() }, desktop = true)
            .toMutableMap()
        if (csrf.isNotBlank() && !hdr.containsKey("X-CSRF-TOKEN")) hdr["X-CSRF-TOKEN"] = csrf
        val activation = runCatching {
            Http.postWithSetCookies(
                base() + activatePath + token, "",
                referer = watchUrl, origin = base(),
                contentType = "", extraHeaders = hdr
            ).first
        }.getOrNull() ?: return null
        if (!activation.isOk) return null
        val gateUrl = base() +
            (if (isDownload) "/watch/download-gate/" else "/watch/stream-gate/") + token
        return openGateUrl(gateUrl, desktop = true)
    }

    /**
     * ★★★ v86 → v91 — حل توكِن بوابة المشاهدة: POST‏ stream-source
     * بجسد فارغ دائماً (v91: جسد النموذج كان يُرسل مع الشكل الفائز
     * أحياناً — الامتداد العامِل لا يرسل جسداً قط) + رؤوس AJAX +
     * X-CSRF-TOKEN، مع إعادة محاولة واحدة على 429 — يرد JSON يحمِل
     * بنفسه {gateUrl, referrerPolicy} — ثم فتح البوابة ببروتوكول
     * openGateUrl المزدوج (v91): مرجع الجذر أولاً (CloudStream) فإن
     * فشل فبلا مرجع (Aniyomi) — بدل «بلا مرجع دائماً».
     * التحويل يتبعه OkHttp فيعطينا finalUrl (رابط المضيف النهائي)،
     * وإن ردّت البوابة 200 بصفحة HTML يُفتح إطارها الداخلي أو تحويلها
     * بجافاسكربت.
     */
    private suspend fun resolveWatchToken(
        token: String,
        watchUrl: String,
        csrf: String,
        desktop: Boolean = false,
        @Suppress("UNUSED_PARAMETER") shape: GatewayShape? = null
    ): GateResolution {
        val hdr = ajaxHeaders(watchUrl, csrf, desktop).toMutableMap()
        if (!hdr.containsKey("X-CSRF-TOKEN") && csrf.isNotBlank()) hdr["X-CSRF-TOKEN"] = csrf
        var src = runCatching {
            Http.postWithSetCookies(
                base() + "/watch/stream-source/$token", "",
                referer = watchUrl, origin = base(),
                contentType = "", extraHeaders = hdr
            ).first
        }.getOrNull() ?: return GateResolution(null, -1)
        // ★ v86 — 429: مهلة قصيرة ومحاولة واحدة إضافية
        if (src.code == 429) {
            runCatching { delay(2500L) }
            src = runCatching {
                Http.postWithSetCookies(
                    base() + "/watch/stream-source/$token", "",
                    referer = watchUrl, origin = base(),
                    contentType = "", extraHeaders = hdr
                ).first
            }.getOrNull() ?: return GateResolution(null, 429)
        }
        if (!src.isOk) return GateResolution(null, src.code)
        // ★ v82 — البوابة تأتي في ردّ الترخيص نفسه (مع سياسة الإحالة)
        var gatePath = "/watch/stream-gate/$token"
        runCatching { JSONObject(src.body) }.getOrNull()?.let { j ->
            j.optString("gateUrl").takeIf { it.isNotBlank() }?.let { gatePath = it }
        }
        val gateUrl = if (gatePath.startsWith("http")) gatePath
        else base() + "/" + gatePath.trimStart('/')
        // ★★★ v91 — البروتوكول المزدوج (مرجع الجذر ثم بلا مرجع)
        val face = openGateUrl(gateUrl, desktop)
        return GateResolution(face, src.code)
    }

    /** ★ v82 — إطار/وسائط التضمين من صفحة HTML (بوابة 200 أو وجه داخلي) */
    private fun iframeFromHtml(body: String, pageUrl: String): String? {
        if (body.isBlank()) return null
        val doc = runCatching { Jsoup.parse(body, pageUrl) }.getOrNull() ?: return null
        val frame = doc.selectFirst("iframe[src]")
            ?: doc.selectFirst("iframe[data-src]")
            ?: doc.selectFirst("video[src]")
            ?: doc.selectFirst("source[src]") ?: return null
        val src = frame.attr("src").trim().ifEmpty { frame.attr("data-src").trim() }
        if (src.isEmpty()) return null
        return when {
            src.startsWith("http") -> src
            src.startsWith("//") -> "https:$src"
            src.startsWith("/") -> runCatching { URI(pageUrl).let { "${it.scheme}://${it.host}$src" } }.getOrNull()
            else -> null
        }
    }

    /**
     * ★★★ v86 → v91 — حل توكِن بوابة التحميل: نفس بروتوكول المشاهدة
     * بمسارات download (ترخيص بجسد فارغ ثم البوابة المزدوجة) مع بث
     * تدريجي وتشخيص كل بوابة.
     */
    private suspend fun resolveDownloadToken(
        token: String,
        watchUrl: String,
        csrf: String,
        desktop: Boolean = false,
        @Suppress("UNUSED_PARAMETER") shape: GatewayShape? = null
    ): GateResolution {
        val hdr = ajaxHeaders(watchUrl, csrf, desktop).toMutableMap()
        if (!hdr.containsKey("X-CSRF-TOKEN") && csrf.isNotBlank()) hdr["X-CSRF-TOKEN"] = csrf
        var src = runCatching {
            Http.postWithSetCookies(
                base() + "/watch/download-source/$token", "",
                referer = watchUrl, origin = base(),
                contentType = "", extraHeaders = hdr
            ).first
        }.getOrNull() ?: return GateResolution(null, -1)
        if (src.code == 429) {
            runCatching { delay(2500L) }
            src = runCatching {
                Http.postWithSetCookies(
                    base() + "/watch/download-source/$token", "",
                    referer = watchUrl, origin = base(),
                    contentType = "", extraHeaders = hdr
                ).first
            }.getOrNull() ?: return GateResolution(null, 429)
        }
        if (!src.isOk) return GateResolution(null, src.code)
        var gatePath = "/watch/download-gate/$token"
        runCatching { JSONObject(src.body) }.getOrNull()?.let { j ->
            j.optString("gateUrl").takeIf { it.isNotBlank() }?.let { gatePath = it }
        }
        val gateUrl = if (gatePath.startsWith("http")) gatePath
        else base() + "/" + gatePath.trimStart('/')
        // ★★★ v91 — البروتوكول المزدوج نفسه (مرجع الجذر ثم بلا مرجع)
        val face = openGateUrl(gateUrl, desktop)
        return GateResolution(face, src.code)
    }

    // =====================================================================
    //  تصنيف روابط المضيفين + تسميات
    // =====================================================================

    /** تصنيف رابط سيرفر إلى النوع الذي يعرفه الموزّع الموحد */
    private fun classifyUrl(url: String): SourceKind {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        val lower = url.lowercase()
        return when {
            // الثلاثة تُفك داخل الوحدة (resolve يعترضها قبل الموزّع)
            host.contains("yonaplay") -> SourceKind.DIRECT
            host.contains("dotplay") -> SourceKind.DIRECT
            host.contains("videas.fr") -> SourceKind.DIRECT
            lower.endsWith(".mp4") || lower.contains(".mp4?") -> SourceKind.DIRECT
            lower.contains(".m3u8") -> SourceKind.HLS
            // مشغلات JS تُلتقط وسائطها من حركة الشبكة
            host.contains("dailymotion") || host.contains("mail.ru") || host.contains("mailru") ->
                SourceKind.WEBVIEW
            else -> EmbedResolver.kindOf(url)
        }
    }

    /** شارة الجودة الموحدة */
    private fun normalizeQualityBadge(raw: String?): String {
        val upper = raw?.trim()?.uppercase() ?: ""
        return when {
            upper.contains("4K") || upper.contains("2160") -> "4K"
            upper.contains("FHD") || upper.contains("1080") -> "FHD"
            upper.contains("HD") || upper.contains("720") -> "HD"
            upper.contains("SD") || upper.contains("480") || upper.contains("360") -> "SD"
            else -> "FHD"
        }
    }

    /** تسمية عرضية موحدة للسيرفر (مطابقة لاصطلاح الامتداد المرجعي) */
    private fun serverLabel(tabLabel: String, url: String, badge: String): String {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        val combined = "$tabLabel $host".lowercase()
        val cleanTab = tabLabel
            .replace(Regex("""\bDL\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\[.*?]|\(.*?\)"""), "")
            .trim()
        return when {
            combined.contains("yonaplay") -> "YonaPlay (جودات متعددة)"
            combined.contains("soraplay") -> "SoraPlay [$badge]"
            combined.contains("ok.ru") || combined.contains("odnoklassniki") ||
                Regex("""\bok\b""").containsMatchIn(combined) -> "OK [$badge]"
            combined.contains("videas") -> "Videas [$badge]"
            combined.contains("videa") -> "Videa [$badge]"
            combined.contains("mp4upload") -> "Mp4Upload [$badge]"
            combined.contains("streamwish") || combined.contains("wishembed") ||
                combined.contains("sfastwish") -> "StreamWish [$badge]"
            combined.contains("dood") || combined.contains("d000") -> "DoodStream [$badge]"
            combined.contains("uqload") -> "Uqload [$badge]"
            combined.contains("voe") -> "VoeSX [$badge]"
            combined.contains("vidbom") || combined.contains("vadbam") -> "VidBom [$badge]"
            combined.contains("filelions") || combined.contains("vidhide") ||
                combined.contains("hgcloud") || combined.contains("hglink") ||
                combined.contains("hanerix") || combined.contains("dhcplay") ||
                combined.contains("audinifer") || combined.contains("vibuxer") -> "VidHide [$badge]"
            combined.contains("dailymotion") -> "Dailymotion [$badge]"
            combined.contains("yourupload") -> "YourUpload [$badge]"
            combined.contains("mail.ru") || Regex("""\bmail\b""").containsMatchIn(combined) -> "MailRu [$badge]"
            combined.contains("dotplay") -> "DotPlay [$badge]"
            combined.contains(".mp4") || combined.contains(".m3u8") -> "رابط مباشر [$badge]"
            else -> {
                val baseName = cleanTab.ifBlank { host.substringBeforeLast(".") }
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                "$baseName [$badge]"
            }
        }
    }

    // =====================================================================
    //  الحل النهائي — فاكات خاصة + الموزّع الموحد
    // =====================================================================

    override suspend fun resolve(source: VideoSource): ResolvedLink =
        withContext(Dispatchers.IO) {
            val url = source.url
            when {
                url.contains("yonaplay", true) -> resolveYona(url)
                url.contains("dotplay", true) -> resolveDotPlay(url)
                url.contains("videas.fr", true) -> resolveVideas(url)
                else -> EmbedResolver.resolve(source, base() + "/")
            }
        }

    // ─────────────────────────────────────────────────────────────
    //  mid.yonaplay.net — AES-256-GCM (بروتوكول الامتداد المرجعي)
    // ─────────────────────────────────────────────────────────────

    private fun yonaApiHeaders(embedUrl: String, hostBase: String): Map<String, String> = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Content-Type" to "application/json",
        "X-Requested-With" to "XMLHttpRequest",
        "Origin" to hostBase,
        "Referer" to embedUrl,
        "Sec-Fetch-Dest" to "empty",
        "Sec-Fetch-Mode" to "cors",
        "Sec-Fetch-Site" to "same-origin"
    )

    private suspend fun resolveYona(embedUrl: String): ResolvedLink {
        val hostBase = Regex("""^(https?://[^/]+)""").find(embedUrl)?.groupValues?.getOrNull(1)
            ?: "https://mid.yonaplay.net"
        // صفحة التضمين (تثبّت كوكيز الجلسة)
        runCatching {
            Http.fetch(
                embedUrl, referer = base() + "/",
                extraHeaders = mapOf(
                    "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
                    "Sec-Fetch-Dest" to "iframe",
                    "Sec-Fetch-Mode" to "navigate",
                    "Sec-Fetch-Site" to "cross-site"
                )
            )
        }
        val headers = yonaApiHeaders(embedUrl, hostBase)
        // ① جلسة
        val init = runCatching {
            Http.post("$hostBase/api/init-session.php", "{}", referer = embedUrl,
                origin = hostBase, contentType = "application/json", extraHeaders = headers)
        }.getOrNull() ?: throw fail("YonaPlay")
        val initJson = runCatching { JSONObject(init.body) }.getOrNull()
            ?: throw fail("YonaPlay")
        val code = initJson.optString("c").takeIf { it.isNotBlank() } ?: throw fail("YonaPlay")
        val pageKey = initJson.optString("k").takeIf { it.isNotBlank() } ?: throw fail("YonaPlay")
        // ② خريطة الجودات والسيرفرات
        val sources = runCatching {
            Http.post("$hostBase/api/sources.php", """{"code":"$code"}""",
                referer = embedUrl, origin = hostBase, contentType = "application/json",
                extraHeaders = headers)
        }.getOrNull() ?: throw fail("YonaPlay")
        val qualities = runCatching { JSONObject(sources.body).optJSONObject("qualities") }
            .getOrNull() ?: throw fail("YonaPlay")
        // ③ حل أفضل جودة/سيرفر (سقف 6 محاولات)
        val baseOrder = listOf("4k", "fhd", "hd", "sd")
        val order = baseOrder + qualities.keys().asSequence()
            .filter { it !in baseOrder }.toList()
        var attempts = 0
        for (qKey in order) {
            val servers = qualities.optJSONArray(qKey) ?: continue
            val list = (0 until servers.length()).mapNotNull { servers.optJSONObject(it) }
            // يفضَّل السيرفر المباشر على dotplay الداخلي
            val sorted = list.sortedBy {
                if (it.optString("name").lowercase().contains("dotplay")) 1 else 0
            }
            for (srv in sorted.take(2)) {
                val token = srv.optString("token").takeIf { it.isNotBlank() } ?: continue
                if (attempts >= 6) break
                attempts++
                val done: ResolvedLink? = runCatching {
                    val api = Http.post(
                        "$hostBase/api/api.php",
                        """{"code":"$code","token":"$token","key":"$pageKey"}""",
                        referer = embedUrl, origin = hostBase, contentType = "application/json",
                        extraHeaders = headers
                    )
                    if (!api.isOk) return@runCatching null
                    val d = JSONObject(api.body).optString("d").takeIf { it.isNotBlank() }
                        ?: return@runCatching null
                    val decrypted = decryptYona(d, pageKey)?.trim() ?: return@runCatching null
                    if (!isSafePublicUrl(decrypted)) return@runCatching null
                    if (decrypted.contains("dotplay", true)) {
                        // dotplay داخلي — يُفك بدوره
                        return@runCatching runCatching { resolveDotPlay(decrypted) }.getOrNull()
                    }
                    JwPlayerExtractor.toLink(
                        decrypted,
                        referer = "$hostBase/",
                        extraHeaders = mapOf("Origin" to hostBase)
                    )
                }.getOrNull()
                if (done != null) return done
            }
        }
        throw fail("YonaPlay")
    }

    /** فك حمولة AES-256-GCM: IV 12B + وسم 16B + نص + مفتاح SHA-256(pageKey) */
    private fun decryptYona(encryptedB64: String, pageKey: String): String? =
        runCatching {
            val raw = decodeBase64Bytes(encryptedB64) ?: return null
            if (raw.size <= 28) return null
            val iv = raw.copyOfRange(0, 12)
            val tag = raw.copyOfRange(12, 28)
            val ciphertext = raw.copyOfRange(28, raw.size)
            val keyBytes = MessageDigest.getInstance("SHA-256")
                .digest(pageKey.toByteArray(Charsets.UTF_8))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext + tag), Charsets.UTF_8)
        }.getOrNull()

    // ─────────────────────────────────────────────────────────────
    //  dotplay.net — MP4 مباشر عبر api.php
    // ─────────────────────────────────────────────────────────────

    private suspend fun resolveDotPlay(dotPlayUrl: String): ResolvedLink {
        val code = Regex("""/(?:embed|player\d*)/([^/?&#]+)""")
            .find(dotPlayUrl)?.groupValues?.getOrNull(1)
            ?: throw fail("DotPlay")
        val hostBase = Regex("""^(https?://[^/]+)""").find(dotPlayUrl)?.groupValues?.getOrNull(1)
            ?: "https://dotplay.net"
        // صفحة التضمين لكوكيز الجلسة
        runCatching { Http.fetch(dotPlayUrl, referer = base() + "/") }
        val api = runCatching {
            Http.fetch(
                "$hostBase/api.php?code=$code",
                referer = dotPlayUrl,
                extraHeaders = mapOf("Accept" to "application/json")
            )
        }.getOrNull() ?: throw fail("DotPlay")
        val json = runCatching { JSONObject(api.body) }.getOrNull() ?: throw fail("DotPlay")
        val encoded = json.optString("video_url").ifBlank { json.optString("file") }
            .takeIf { it.isNotBlank() } ?: throw fail("DotPlay")
        val decoded = decodeBase64(encoded)?.substringBefore("|")?.trim()
            ?.takeIf { isSafePublicUrl(it) } ?: throw fail("DotPlay")
        return JwPlayerExtractor.toLink(
            decoded,
            referer = "$hostBase/",
            extraHeaders = mapOf("User-Agent" to Http.userAgent)
        )
    }

    // ─────────────────────────────────────────────────────────────
    //  app.videas.fr — HLS عبر واجهة الزائر
    // ─────────────────────────────────────────────────────────────

    private suspend fun resolveVideas(embedUrl: String): ResolvedLink {
        val hostBase = Regex("""^(https?://[^/]+)""").find(embedUrl)?.groupValues?.getOrNull(1)
            ?: "https://app.videas.fr"
        val page = runCatching {
            Http.fetch(
                embedUrl, referer = base() + "/",
                extraHeaders = mapOf(
                    "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
                    "Sec-Fetch-Dest" to "iframe",
                    "Sec-Fetch-Mode" to "navigate",
                    "Sec-Fetch-Site" to "cross-site"
                )
            )
        }.getOrNull() ?: throw fail("Videas")
        val configJson = Jsoup.parse(page.body, embedUrl)
            .selectFirst("script#videas-embed-config")?.data()?.trim()
            ?: throw fail("Videas")
        val config = runCatching { JSONObject(configJson) }.getOrNull() ?: throw fail("Videas")
        val embedId = config.optString("embedId").takeIf { it.isNotBlank() }
            ?: throw fail("Videas")
        val opening = config.optString("opening").takeIf { it.isNotBlank() }
            ?: throw fail("Videas")
        // ① جلسة الزائر
        val visitor = runCatching {
            Http.fetch(
                "$hostBase/api/visitor/embed/$embedId/",
                referer = embedUrl,
                extraHeaders = mapOf(
                    "Accept" to "application/json",
                    "X-Embed-Opening" to opening
                )
            )
        }.getOrNull() ?: throw fail("Videas")
        val vJson = runCatching { JSONObject(visitor.body) }.getOrNull() ?: throw fail("Videas")
        val playbackToken = vJson.optString("playback_token").takeIf { it.isNotBlank() }
            ?: throw fail("Videas")
        val assetId = vJson.optJSONArray("items")?.optJSONObject(0)
            ?.optJSONObject("asset")?.optString("uid")?.takeIf { it.isNotBlank() }
            ?: vJson.optString("uid").takeIf { it.isNotBlank() }
            ?: embedId
        val sessionId = vJson.optString("session_id")
        // ② معلومات التشغيل
        val info = runCatching {
            Http.post(
                "$hostBase/api/visitor/playback/info/",
                """{"asset_id":"$assetId","playback_token":"$playbackToken","session_id":"$sessionId"}""",
                referer = embedUrl, origin = hostBase,
                contentType = "application/json",
                extraHeaders = mapOf("Accept" to "application/json")
            )
        }.getOrNull() ?: throw fail("Videas")
        val rawHls = runCatching { JSONObject(info.body) }
            .getOrNull()?.optJSONObject("hls_url")?.optString("url")?.trim()
            ?.takeIf { it.isNotBlank() } ?: throw fail("Videas")
        val hls = if (rawHls.startsWith("http")) rawHls else "$hostBase$rawHls"
        return JwPlayerExtractor.toLink(
            hls,
            referer = "$hostBase/",
            extraHeaders = mapOf("Origin" to hostBase)
        )
    }

    /** رسالة فشل عربية موحدة */
    private fun fail(server: String) = IllegalStateException(
        "تعذر حل سيرفر $server — جرّب سيرفراً آخر"
    )

    // =====================================================================
    //  أدوات فك الترميز
    // =====================================================================

    private fun decodeBase64Bytes(encoded: String): ByteArray? = runCatching {
        java.util.Base64.getMimeDecoder().decode(encoded.trim())
    }.getOrNull()

    private fun decodeBase64(encoded: String): String? {
        val bytes = decodeBase64Bytes(encoded) ?: return null
        return runCatching { String(bytes, Charsets.UTF_8).trim() }.getOrNull()
    }

    /** XOR بمفتاح متكرر ثم Base64 */
    private fun decodeXor(encodedB64: String, key: String): String? {
        if (key.isEmpty()) return null
        val bytes = decodeBase64Bytes(encodedB64) ?: return null
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        val out = ByteArray(bytes.size)
        for (i in bytes.indices) {
            out[i] = (bytes[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
        }
        return runCatching { String(out, Charsets.UTF_8).trim() }.getOrNull()
    }

    /** حارس الروابط الخاصة (لا عنوان داخلي بعد فك الترميز) */
    private val privateHostRegex = Regex(
        """^(?:localhost|0\.0\.0\.0|127\.\d+\.\d+\.\d+|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(?:1[6-9]|2\d|3[0-1])\.\d+\.\d+|169\.254\.\d+\.\d+|\[?::1\]?|\[?fe80:.*|\[?fc00:.*|\[?fd00:.*)$""",
        RegexOption.IGNORE_CASE
    )

    private fun isSafePublicUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        return runCatching {
            val uri = URI(normalized)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host?.trim()?.lowercase()?.trim('[', ']') ?: return false
            if (host.isEmpty() || !host.contains('.')) return false
            if (privateHostRegex.matches(host) || host.endsWith(".local") ||
                host.endsWith(".internal")
            ) return false
            true
        }.getOrDefault(false)
    }

    private fun clean(s: String?): String =
        (s ?: "").replace("\uFEFF", "").replace(Regex("\\s+"), " ").trim()
}
