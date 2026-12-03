package com.orcagold.core.extract

import com.orcagold.core.net.Http
import org.jsoup.Jsoup

/**
 * فاكّ روابط Google Drive (لأفلام anime-phoenix القديمة):
 *
 * التدفق الموثّق مخبرياً:
 *   1) https://drive.google.com/uc?export=download&id={ID}
 *   2) صفحة "فحص الفيروسات" تحتوي نموذجاً مخفياً بنمط GET
 *      action = https://drive.usercontent.google.com/download
 *      حقول مخفية: id, export, confirm, uuid
 *   3) الرابط النهائي يخدم الملف مباشرة (تم التحقق: 206 Partial)
 */
object GDriveResolver {

    data class GDriveResult(
        val directUrl: String,
        val fileName: String?
    )

    fun resolve(fileId: String): GDriveResult {
        val startUrl = "https://drive.google.com/uc?export=download&id=$fileId"
        val resp = Http.fetch(startUrl)

        // أحياناً الملفات الصغيرة تُقدّم مباشرة بدون نموذج
        if (resp.isOk && !resp.body.contains("<form", ignoreCase = true)) {
            return GDriveResult(resp.finalUrl, null)
        }

        val doc = Jsoup.parse(resp.body, resp.finalUrl)
        val form = doc.selectFirst("form#ucform, form[action*=download]") ?: doc.selectFirst("form")
            ?: throw IllegalStateException("تعذّر تشغيل هذا السيرفر")

        val action = form.attr("abs:action").ifBlank { form.attr("action") }
        if (action.isBlank()) throw IllegalStateException("تعذّر تشغيل هذا السيرفر")

        val params = form.select("input[type=hidden]")
            .mapNotNull { el ->
                val name = el.attr("name")
                if (name.isBlank()) null else name to el.attr("value")
            }
            .toMap()

        // إجبار التأكيد (تم التحقق: القيمة الفعلية غير مفحوصة لكن الحقل يجب وجوده)
        val forced = params.toMutableMap()
        if (!forced.containsKey("confirm")) forced["confirm"] = "t"
        forced["id"] = fileId
        forced["export"] = "download"

        val query = forced.entries.joinToString("&") { (k, v) ->
            "${java.net.URLEncoder.encode(k, "UTF-8")}=${java.net.URLEncoder.encode(v, "UTF-8")}"
        }
        val url = if (action.contains('?')) "$action&$query" else "$action?$query"

        val fileName = doc.selectFirst("span.uc-name-size a, form a")?.text()
        return GDriveResult(url, fileName)
    }
}
