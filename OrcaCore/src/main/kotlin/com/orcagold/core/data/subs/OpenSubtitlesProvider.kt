package com.orcagold.core.data.subs

import com.orcagold.core.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ★★★ V1.0.117/V1.0.118 — مزوّد OpenSubtitles للترجمة العربية
 *   المتزامنة (طلب المستخدم 2026-11-28: «تأكد من أن الترجمة تكون
 *   متزامنة في المصدرين» دونكي وYTS): صفحة YTS نفسها ترشد لمفتاح
 *   imdbid في مشغلها (زر CC Subtitles المقيس: rest.opensubtitles.org/
 *   search/imdbid-0371746) — نفس المسار هنا.
 *
 * المسار المُقاس حياً (2026-11-28):
 *   1) GET rest.opensubtitles.org/search/imdbid-{imdbId}/sublanguageid-ara
 *      (302 → إزالة «tt» في المسار النهائي تلقائياً) — رد JSON
 *      مصفوفة عناصر {SubDownloadsCnt, SubRating, SubFileName,
 *      SubFormat, SubHD, IDSubtitleFile, …}.
 *   2) الترتيب: الأكثر تحميلاً أولاً ثم الأعلى تقييماً — ويفضَّل
 *      العنصر الذي اسم ملفه يشبه «yify/yts» لملفات الموقع (نفس
 *      الإصدار = توقيت متطابق).
 *   3) التحميل: POST opensubtitles.org/api/v1/download برؤوس JSON
 *      والجسد {sub_id} — أو المسار الكلاسيكي المباشر
 *      dl.opensubtitles.org/{id}/{filename} بالضغط (gzip) — يرد
 *      SRT خاماً.
 *   4) التحويل SRT→VTT بنفس التوقيت الأصلي دون أي تعديل —
 *      المشغّل (ExoPlayer) يقرأ VTT محلياً.
 *   الفشل الصامت مقصود من المستدعي (الترجمة إثراء لا عائق).
 */
object OpenSubtitlesProvider {

    private const val REST = "https://rest.opensubtitles.org"
    private const val UA = "OrcaGold V1.0.119"

    /**
     * جلب أفضل ترجمة عربية لعمل (فيلم) بمفتاح imdbid — ترجع VTT
     * أو null. الفشل يعود null بأمان (الترجمة إثراء لا عائق).
     */
    suspend fun fetchArabicVtt(
        imdbId: String,
        season: Int? = null,
        episode: Int? = null
    ): String? = withContext(Dispatchers.IO) {
        runCatching {
            val key = imdbId.removePrefix("tt")
            // ★★★ V1.0.129 — إصلاح مقيس (سجل المستخدم s3wghng على دونكي:
            //   «الترجمة لم تجلب»): صيغة الموسم/الحلقة داخل مسار البحث
            //   («search/imdbid-xxx-season-1-episode-3/sublanguageid-ara»)
            //   تُرد 400 «no valid parameters specified» (قياس حي
            //   2026-12-01). الصيغة العاملة: بحث مستوى العمل المجرد — 200
            //   يرد كل الترجمات (للمسلسل: كل حلقاته معاً — قياس
            //   imdbid-7631058 → 59 نتيجة عربية منها
            //   S01E03.Adar.WEBRip.Amazon.ar.srt). الحلقة تُرشَّح هنا من
            //   اسم الملف SxxExx — شرطاً لا تفضيلاً (ترجمة حلقة أخرى
            //   بغير توقيتها أسوأ من لا ترجمة).
            val path = "$REST/search/imdbid-$key/sublanguageid-ara"
            val r = Http.fetch(path, extraHeaders = mapOf("User-Agent" to UA))
            if (!r.isOk) return@withContext null
            val arr = org.json.JSONArray(r.body)
            if (arr.length() == 0) return@withContext null
            val epTag = if (season != null && episode != null)
                "S%02dE%02d".format(season, episode) else null
            // الترتيب: الأكثر تحميلاً ثم الأعلى تقييماً — مع تفضيل
            // إصدارات yify/yts (نفس ملفات الموقع = توقيت متطابق)
            val ranked = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val fname = o.optString("SubFileName", "")
                if (epTag != null &&
                    !fname.replace(".", "").uppercase().contains(epTag)
                ) return@mapNotNull null
                val downloads = o.optInt("SubDownloadsCnt", 0)
                val rating = o.optDouble("SubRating", 0.0)
                var score = downloads * 1.0 + rating * 100.0
                if (fname.contains("yify", true) || fname.contains("yts", true)) score += 500.0
                // الرابط الموقّع من نتيجة البحث نفسها (SubDownloadLink
                // يمر بلا فحص إضافي — المقياس الحي 2026-11-28)
                val link = o.optString("SubDownloadLink").takeIf { it.startsWith("http") }
                    ?: return@mapNotNull null
                score to link
            }.sortedByDescending { it.first }
            if (ranked.isEmpty()) return@withContext null
            val dl = ranked.first().second
            // التحميل: الرابط الموقّع (.gz) — Http يفك gzip تلقائياً
            val d = Http.fetch(dl, extraHeaders = mapOf(
                "User-Agent" to UA,
                "Accept" to "*/*",
                "Accept-Encoding" to "gzip"
            ))
            if (!d.isOk || d.body.isBlank()) return@withContext null
            val srt = d.body
            if (!srt.contains("-->")) return@withContext null
            srtToVtt(srt)
        }.getOrNull()
    }

    /** SRT → VTT بنفس التوقيت (تعويض الفاصلة بالتوقيت فقط) */
    private fun srtToVtt(srt: String): String {
        // ★ V1.0.129 — إسقاط إعلانات المزوّد: أول قطعة في ملفات
        //   OpenSubtitles إعلان مقيس («اضغط تشغيل… تطبيق واحد:
        //   tryray.app» — قياس حي 2026-12-01 في S01E03 لخواتم السلطة)
        //   كانت تظهر للمشاهد كترجمة افتتاحية
        val cleaned = srt.replace("\r\n", "\n").replace("\r", "\n")
            .split(Regex("""\s*\n\s*\n"""))
            .filterNot { blk ->
                val b = blk.lowercase()
                "tryray" in b || "opensubtitles" in b
            }.joinToString("\n\n")
        val body = cleaned
            .replace(Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})"""), "$1.$2")
        return "WEBVTT\n\n" + body.trim() + "\n"
    }
}
