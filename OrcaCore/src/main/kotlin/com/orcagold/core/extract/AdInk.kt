package com.orcagold.core.extract

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * ★★★ V1.0.13 — حبر الإعلانات: ذاكرة بصمات دائمة للإعلانات التمهيدية
 *
 * قياس سجل جهاز المستخدم 2026-11-13 00:41-00:44 (V1.0.12): أفلام فجر شو
 * ما زالت تُسلَّم بملفات الإعلان (Siniora.mp4 · CFI26.mp4) عند حدود المهلة
 * لأن صفحة العمل تُركن إعلانين متتاليين فيفوز «الأحدث» وهو إعلان أيضاً.
 *
 * الحقيقة المقيسة التي يستثمرها هذا الحبر:
 *   · الإعلان ملف واحد من مخزون صغير يُدار على أعمال كثيرة:
 *     Mercedes25-8 · BareeqSmart · CFI26 · Shadad_Ai · Arar26 · Siniora
 *     ظهرت متكررة عبر أفلام ومسلسلات مختلفة (CFI26 ظهر لـ«خلي بالك من
 *     نفسك» ولـ«حياة الآخرين» معاً!)
 *   · البث الحقيقي ملف فريد لكل عمل — لا يتكرر أبداً عبر الصفحات
 *
 * القاعدة: ملف mp4 من مضيف الصفحة رُكن (اُشتبه إعلانياً) على صفحتي عمل
 * مختلفتين = إعلان مؤكد إلى الأبد — يُستبعد من أي تسليم لاحق فوراً.
 * البصمة = الرابط بلا استعلام (يُحذف ?v= لأن المشغل يلصق طابع زمن متغير).
 *
 * التخزين: SharedPreferences (JSON) — يبقى بعد إغلاق التطبيق وإعادة تشغيله.
 */
object AdInk {

    private const val PREFS = "og_ad_ink"
    private const val KEY_KNOWN = "known_ads"
    private const val KEY_SEEN = "seen_pages"

    /** أقصى عدد صفحات تُحفظ للبصمة الواحدة (يكفي التمييز) */
    private const val MAX_PAGES = 6

    /** أقصى عدد بصمات مرصودة (حماية من النمو بلا حدود) */
    private const val MAX_TRACKED = 240

    private fun prefs() = runCatching {
        com.orcagold.core.shim.AppContext.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }.getOrNull()

    /** بصمة الرابط: بلا استعلام ولا شظية — صغيرة قابلة للمقارنة */
    fun fingerprint(url: String): String =
        url.substringBefore("#").substringBefore('?').trim().lowercase()

    /** مفتاح صفحة العمل: الرابط بلا استعلام (يميز الأعمال عن بعضها) */
    private fun pageKey(pageUrl: String?): String =
        pageUrl?.substringBefore("#")?.substringBefore('?')?.trim()?.lowercase()
            ?.ifBlank { null } ?: "?"

    /** هل هذه البصمة إعلان مؤكد؟ */
    @Synchronized
    fun isKnownAd(url: String): Boolean {
        val fp = fingerprint(url)
        val p = prefs() ?: return false
        return runCatching {
            JSONArray(p.getString(KEY_KNOWN, "[]") ?: "[]").let { arr ->
                (0 until arr.length()).any { arr.getString(it) == fp }
            }
        }.getOrDefault(false)
    }

    /**
     * رصد ركن مرشح إعلاني على صفحة عمل:
     * يسجّل الصفحة في سجل البصمة — إن بلغت صفحتين مختلفتين
     * تُرقَّى البصمة إعلاناً مؤكداً دائماً.
     * @return true إن كانت هذه الرؤية نفسها هي التي رقّتها إعلاناً مؤكداً
     */
    @Synchronized
    fun noteParked(url: String, pageUrl: String?): Boolean {
        val fp = fingerprint(url)
        val pk = pageKey(pageUrl)
        runCatching {
            val p = prefs() ?: return false
            // مؤكد أصلاً؟ لا شيء جديد
            val known = JSONArray(p.getString(KEY_KNOWN, "[]") ?: "[]")
            for (i in 0 until known.length()) {
                if (known.getString(i) == fp) return false
            }
            // سجل الصفحات المرصودة لهذه البصمة
            val seen = JSONObject(p.getString(KEY_SEEN, "{}") ?: "{}")
            val pagesArr = runCatching {
                seen.optJSONArray(fp) ?: JSONArray()
            }.getOrDefault(JSONArray())
            val pages = ArrayList<String>()
            for (i in 0 until pagesArr.length()) pages.add(pagesArr.getString(i))
            if (pk !in pages) pages.add(pk)
            // صفحتان مختلفتان = إعلان مؤكد (المخزون يُدار عبر الأعمال)
            if (pages.distinct().size >= 2) {
                known.put(fp)
                seen.remove(fp)
                p.edit()
                    .putString(KEY_KNOWN, known.toString())
                    .putString(KEY_SEEN, seen.toString())
                    .apply()
                return true
            }
            // ما زال مشتبهاً وحيد الصفحة — حدّث سجله
            val capped = pages.takeLast(MAX_PAGES)
            val newArr = JSONArray()
            capped.forEach { newArr.put(it) }
            seen.put(fp, newArr)
            // حماية الحجم: أزل أقدم بصمة إن تجاوزنا السقف
            if (seen.length() > MAX_TRACKED) {
                val keys = ArrayList<String>()
                seen.keys().forEach { k -> keys.add(k) }
                // مفتاحا JSONObject غير مرتبين زمنياً — أي واحد زائد يُحذف
                seen.remove(keys.first())
            }
            p.edit().putString(KEY_SEEN, seen.toString()).apply()
        }
        return false
    }

    /**
     * ★★★ V1.0.14 — ترقية مباشرة بإثبات المدة: مرشح ثبت بالقياس أن مدته
     * أقصر من أي عمل حقيقي (قراءة moov/mvhd عبر Range) = إعلان قاطع —
     * يُرقّى فوراً بلا انتظار ظهوره على عملين (قياس جلسة 01:21: أول ظهور
     * لكل إعلان كان يُسلَّم لأن الحبر لا يعرفه بعد)
     */
    @Synchronized
    fun promoteKnownAd(url: String) {
        val fp = fingerprint(url)
        runCatching {
            val p = prefs() ?: return
            val known = JSONArray(p.getString(KEY_KNOWN, "[]") ?: "[]")
            for (i in 0 until known.length()) {
                if (known.getString(i) == fp) return
            }
            known.put(fp)
            val seen = JSONObject(p.getString(KEY_SEEN, "{}") ?: "{}")
            seen.remove(fp)
            p.edit()
                .putString(KEY_KNOWN, known.toString())
                .putString(KEY_SEEN, seen.toString())
                .apply()
        }
    }

    /** اسم الملف من الرابط (للعرض في السجل فقط) */
    fun shortName(url: String): String =
        url.substringBefore('?').substringAfterLast('/').ifBlank { url }
}
