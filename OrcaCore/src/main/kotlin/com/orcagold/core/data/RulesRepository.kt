package com.orcagold.core.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * قواعد قابلة للتحديث عن بُعد — عندما تغيّر المواقع حمايتها
 * (دومينات جديدة، مفاتيح، مستضيفات ميتة) نعدّل ملف JSON
 * بدلاً من إصدار APK جديد.
 */
@Serializable
data class SiteRules(
    val enabled: Boolean = true,
    val domain: String = "",
    val referer: String? = null,
    val searchPath: String? = null,
    val qualityBySubdomain: Map<String, String> = emptyMap(),
    val deadHosts: List<String> = emptyList(),
    /** مفتاح API المشفر (كراتين AES) — قابل للتحديث عن بعد عند تغييره */
    val apiKey: String? = null,
    /** نطاق موقع الشقيق الثاني (frenchstream ← french-manga للأنمي) */
    val domain2: String? = null
)

@Serializable
data class RemoteRules(
    val version: Int = 1,
    val updatedAt: String = "",
    val headers: Map<String, String> = emptyMap(),
    val ttlRefreshMarginSeconds: Int = 30,
    val requestTimeoutSeconds: Int = 20,
    val sites: Map<String, SiteRules> = emptyMap()
) {
    fun site(id: String): SiteRules =
        sites[id] ?: SiteRules()
}

object RulesRepository {

    private const val PREFS = "orcagold_prefs"
    private const val KEY_RULES = "rules_json"
    private const val KEY_URL = "rules_url"

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Volatile
    private var cached: RemoteRules? = null

    fun current(context: Context): RemoteRules {
        cached?.let { return it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_RULES, null)
            ?.let { runCatching { json.decodeFromString<RemoteRules>(it) }.getOrNull() }
        val bundled = loadBundled(context)
        // القواعد المحزّمة الأحدث تتفوق على المخزّنة القديمة —
        // يضمن فعالية إعدادات السيرفرات الجديدة بعد الترقية
        val rules = if ((stored?.version ?: 0) >= bundled.version) stored!! else bundled
        cached = rules
        return rules
    }

    fun rulesUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, "") ?: ""

    fun saveRulesUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_URL, url).apply()
    }

    /** يجلب القواعد من الرابط البعيد ويعيد رسالة الحالة */
    fun refreshFromRemote(context: Context, url: String): String {
        if (url.isBlank()) return "لا يوجد رابط قواعد محفوظ"
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url(url.trim())
            .header("User-Agent", "OrcaGoldConnect/1.0 (rules-update)")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return "فشل الجلب: HTTP ${resp.code}"
            val body = resp.body?.string() ?: return "استجابة فارغة"
            val parsed = runCatching { json.decodeFromString<RemoteRules>(body) }
                .getOrElse { return "ملف قواعد غير صالح: ${it.message}" }
            persist(context, parsed)
            "تم التحديث ✅ (نسخة ${parsed.version} — ${parsed.updatedAt})"
        }
    }

    fun resetToBundled(context: Context): String {
        val bundled = loadBundled(context)
        persist(context, bundled)
        return "تمت استعادة القواعد الافتراضية"
    }

    private fun persist(context: Context, rules: RemoteRules) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_RULES, json.encodeToString(RemoteRules.serializer(), rules))
            .apply()
        cached = rules
        // إعادة تهيئة طبقة الشبكة بالقواعد الجديدة
        com.orcagold.core.net.Http.configure(rules)
    }

    private fun loadBundled(context: Context): RemoteRules =
        runCatching {
            (com.orcagold.core.shim.BundledAssets.readText("rules.json")
                ?: context.assets.open("rules.json").bufferedReader().use { it.readText() })
                .let { json.decodeFromString<RemoteRules>(it) }
        }.getOrElse { RemoteRules() }
}
