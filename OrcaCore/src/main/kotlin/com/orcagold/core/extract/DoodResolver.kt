package com.orcagold.core.extract

import com.orcagold.core.data.MediaKind
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.net.Http
import java.net.URI
import kotlin.random.Random

/**
 * فاكّك عائلة Dood (d0o0d / Doodstream / playmogo / trakx.lol→doood …)
 *
 * البروتوكول المكتشف مختبرياً:
 *   1) صفحة التضمين تحمل $.get('…/pass_md5/{path}') و token=… داخل السكربت
 *   2) يُطلب مسار pass_md5 (بنفس مضيف الصفحة الفعلي بعد التحويلات)
 *      → يعيد جذر الرابط (MD5) نصاً — قد يعيد "RELOAD" فيعاد المحاولة
 *   3) الرابط النهائي = الجذر + 10 أحرف عشوائية + ?token={t}&expiry={now_ms}
 *      (الخادم يتجاهل الأحرف العشوائية لكن يتطلب وجود token)
 *
 * الصلاحية العملية للمقاطع الناتجة: ساعات — نضع 3 ساعات قابلة للضبط.
 */
object DoodResolver {

    private const val DEFAULT_TTL_SECONDS = 3 * 3600L

    private val ALPHANUM = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    private val PASS_MD5_RE = Regex(
        """\$\.get\((["'])([^"']*pass_md5/[^"']+)\1"""
    )
    private val TOKEN_RE = Regex("""token=([a-z0-9]{16,40})""")

    suspend fun resolve(
        embedUrl: String,
        referer: String?,
        ttlSeconds: Long = DEFAULT_TTL_SECONDS
    ): ResolvedLink {
        // ★ v1.0.0 — قياس 2026-10-14: dsvplay.com ميّت (IP موقوف 91.195.240.94
        //   يقطع مصافحة TLS من كل الشبكات — جهاز المستخدم ومختبرنا معاً، وhttp
        //   يرد 403 إداري) — بينما playmogo.com يحمل «نفس» الفيديوهات ببروتوكول
        //   Dood كاملاً (pass_md5 + token، مؤكد قياساً على فيديوهي ماي سيد
        //   وفايف تي في)، وds2play.com يوجّه إليه أصلاً. نعيد الكتابة قبل أي طلب
        val url = embedUrl.replace(
            Regex("^https?://(www\\.)?(dsvplay|ds2play)\\.com", RegexOption.IGNORE_CASE),
            "https://playmogo.com"
        )
        repeat(6) {
            val page = runCatching {
                Http.fetch(url, referer = referer)
            }.getOrNull() ?: return@repeat

            // ★ v53 — كشف المقطع المحذوف/غير المتوفر من المضيف نفسه (قياس
            //   مختبري 2026-10-28 على trakx.lol/doood لفيلم Nightborn:
            //   الرد 42 بايتاً بنص «Video unavailable» — كان يُبلَع بصمت
            //   فتظهر رسالة «جدار تحقق» المضللة)
            //   ★ v77 — «Video not found» كذلك (قياس فريمبد/playmogo
            //   2026-11-07: صفحة 3.7KB بعنوان «Video not found | DoodStream»
            //   كانت تُعاد 6 جولات ثم رسالة «تعذّر التشغيل» العامة المضللة
            //   — السريع الصادق يسرّع تجاوز المشغّل للسيرفر التالي)
            if (page.body.length < 5000 &&
                (page.body.contains("Video unavailable", true) ||
                    page.body.contains("was deleted", true) ||
                    page.body.contains("File not found", true) ||
                    page.body.contains("Video not found", true))
            ) {
                throw IllegalStateException(
                    "هذا المقطع غير متوفر على مضيف Dood حالياً — جرّب سيرفراً آخر"
                )
            }

            val pm = PASS_MD5_RE.find(page.body) ?: return@repeat
            val tok = TOKEN_RE.find(page.body) ?: return@repeat

            // المضيف الفعلي للصفحة بعد سلسلة التحويلات (playmogo …)
            val effHost = runCatching {
                URI(page.finalUrl).let { it.scheme + "://" + it.host }
            }.getOrNull() ?: "https://playmogo.com"

            val pmUrl = if (pm.groupValues[2].startsWith("http")) pm.groupValues[2]
            else "$effHost/${pm.groupValues[2].removePrefix("/")}"

            val base = runCatching {
                Http.fetch(
                    pmUrl,
                    referer = page.finalUrl,
                    extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest")
                )
            }.getOrNull() ?: return@repeat

            val root = base.body.trim()
            if (root.equals("RELOAD", true) || !root.startsWith("http")) return@repeat

            val rand10 = buildString {
                repeat(10) { append(ALPHANUM.random()) }
            }
            val finalUrl =
                "$root$rand10?token=${tok.groupValues[1]}&expiry=${System.currentTimeMillis()}"

            return ResolvedLink(
                url = finalUrl,
                headers = mapOf(
                    "User-Agent" to Http.userAgent,
                    "Referer" to page.finalUrl
                ),
                mediaKind = MediaKind.MP4,
                ttlSeconds = ttlSeconds,
                resolvedAtEpochMs = System.currentTimeMillis(),
                canSeek = true
            )
        }
        throw IllegalStateException("تعذّر تشغيل هذا السيرفر — جرّب آخر أو أعد المحاولة")
    }
}
