package com.orcagold.core.extract

import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.net.Http
import java.net.URI

/**
 * فاكّك StreamTape.
 *
 * ★★★ v13 — القياس الحي لصفحة التضمين كشف السكربت الفعلي الذي يشغّل
 * المتصفح الحقيقي:
 *   $(document).ready(function() {
 *       $(".play-overlay").hide();
 *       var srclink = $('#botlink').text() + '&stream=1';
 *       document.getElementById("mainvideo").src = srclink;
 *   });
 * أي أن رابط التشغيل الصحيح هو **botlink + معامل stream=1** — بدونه
 * يرد المزود جسم خطأ JSON (403/500) حتى من الشبكات المسموحة! كان
 * المحلّل يجرب التوكنات الثلاثة بلا هذا المعامل فتفشل كلها «رفض شبكة»
 * زوراً. الأولوية الآن: botlink+stream=1 (كالمتصفح حرفياً) ثم بقية
 * التوكنات معه ثم بدونها للمرايا القديمة (adblocktape وغيرها).
 *
 * ملاحظة: عقد المزود توزّع 403/500 عشوائياً (مقيس) لذا محاولتان في
 * الطبقة الأولى. التحقق دائماً بتحقق وسائط حقيقي (Http.probeIsMedia
 * يتبع التوجيهات ويرفض أجسام JSON/HTML) فلا يُقبل رابط ميت زوراً.
 */
object StreamtapeResolver {

    /** استخراج كل div على حدة — لنعرف من أين جاء كل رابط (أولوية botlink) */
    private val DIV_RES =
        Regex("""<(?:div|span)\s+id="(ideoolink|botlink|robotlink)"[^>]*>([^<]+)<""")

    /** الأنماط العامة القديمة — احتياط للمرايا مختلفة البنية */
    private val LINK_RES = listOf(
        Regex("""<(?:div|span)\s+id="(?:ideoolink|botlink|robotlink)"[^>]*>([^<]+)</"""),
        Regex("""(?:ideoolink|botlink|robotlink)[^>]*>\s*(\/\/[^\s<]+)""")
    )

    /** تطبيع صيغة الرابط الخام من داخل الـdiv */
    private fun normalizeRaw(raw: String): String? {
        val r = raw.trim()
        return when {
            r.startsWith("//") -> "https:$r"
            r.startsWith("https:") -> r
            r.startsWith("http:") -> r
            // ★ v1.0.0 — قياس adblocktape.wiki (لودي نت): يخدم الرابط
            //   بصيغة «/adblocktape.wiki/get_video?…» بشرطة واحدة تحمل
            //   المضيف — كان يُرفض صامتاً فتفشل كل مرايا tape بالموقع
            r.startsWith("/") && Regex("""^/[A-Za-z0-9.-]+\.[A-Za-z]{2,}/""").containsMatchIn(r) ->
                "https://" + r.trimStart('/')
            else -> null
        }
    }

    /** إلحاق معامل stream=1 (المطلوب من المزود للمتصفح — مقيس حياً) */
    private fun withStream(url: String): String =
        url + (if (url.contains('?')) "&" else "?") + "stream=1"

    suspend fun resolve(embedUrl: String, referer: String?): ResolvedLink {
        val page = Http.fetchWithRetry(embedUrl, referer)

        // (1) استخراج الروابط لكل div على حدة
        val byDiv = LinkedHashMap<String, String>()
        DIV_RES.findAll(page.body).forEach { m ->
            val key = m.groupValues[1]
            val norm = normalizeRaw(m.groupValues[2]) ?: return@forEach
            if (key !in byDiv) byDiv[key] = norm
        }

        // (2) بناء المرشحين بترتيب الأولوية المقيس:
        //     • الطبقة الأولى (كالمتصفح حرفياً): botlink + stream=1 —
        //       محاولتان × مرجعان لأن العقد توزّع 403/500 عشوائياً
        //     • الطبقة الثانية: بقية التوكنات مع stream=1 ثم botlink
        //       بدونه (مرايا قديمة) — محاولة واحدة × مرجعان لكل رابط
        val primary = ArrayList<String>(2)
        val secondary = ArrayList<String>(6)

        byDiv["botlink"]?.let {
            primary.add(withStream(it))
            secondary.add(it)
        }
        byDiv["robotlink"]?.let { secondary.add(withStream(it)) }
        byDiv["ideoolink"]?.let { secondary.add(withStream(it)) }

        // احتياط: أي روابط أخرى بالأنماط العامة لم تُلتقط أعلاه
        LINK_RES.flatMap { re ->
            re.findAll(page.body).mapNotNull { m -> normalizeRaw(m.groupValues[1]) }.toList()
        }.distinct().forEach { l ->
            if (l != byDiv["botlink"] && l != byDiv["robotlink"] && l != byDiv["ideoolink"]) {
                secondary.add(withStream(l))
            }
        }

        // مرجع التشغيل: صفحة التضمين نفسها (سلوك المتصفح) ثم أصل المضيف
        val embedOrigin = runCatching {
            "https://" + (URI(embedUrl).host ?: "streamtape.com") + "/"
        }.getOrDefault("https://streamtape.com/")
        val referers = listOf(embedUrl, embedOrigin)

        var chosenUrl: String? = null
        var chosenRef: String = embedOrigin

        // الطبقة الأولى — كالمتصفح تماماً
        for (l in primary) {
            for (ref in referers) {
                repeat(2) { // العقد توزّع 403/500 عشوائياً
                    if (chosenUrl != null) return@repeat
                    val final = runCatching { Http.probeIsMedia(l, ref) }.getOrNull()
                    if (final != null) {
                        chosenUrl = final
                        chosenRef = ref
                    } else {
                        Thread.sleep(350L)
                    }
                }
            }
            if (chosenUrl != null) break
        }

        // الطبقة الثانية — بقية التوكنات/المرايا
        if (chosenUrl == null) {
            for (l in secondary) {
                for (ref in referers) {
                    if (chosenUrl != null) break
                    val final = runCatching { Http.probeIsMedia(l, ref) }.getOrNull()
                    if (final != null) {
                        chosenUrl = final
                        chosenRef = ref
                    }
                }
                if (chosenUrl != null) break
            }
        }

        val url: String = chosenUrl
            ?: throw IllegalStateException(
                "سيرفر ستريم تيب يرفض شبكتك حالياً — جرّب سيرفراً آخر"
            )

        val ttl = Regex("""[?&]expires=(\d{10})""").find(url)?.groupValues?.get(1)
            ?.let { it.toLong() - System.currentTimeMillis() / 1000L }
            ?.coerceIn(60L, 24 * 3600L)

        return ResolvedLink(
            url = url,
            headers = mapOf(
                "User-Agent" to Http.userAgent,
                // مرجع التشغيل = ما نجح به التحقق (صفحة التضمين غالباً)
                "Referer" to chosenRef
            ),
            mediaKind = MediaKind.MP4,
            ttlSeconds = ttl,
            resolvedAtEpochMs = System.currentTimeMillis(),
            canSeek = true
        )
    }
}
