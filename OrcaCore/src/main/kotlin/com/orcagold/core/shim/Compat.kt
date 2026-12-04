package com.orcagold.core.shim

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * ★ طبقة التوافق بين نواة OrcaGold وبيئة إضافات Cloudstream.
 *
 * النواة أصلاً تطبيق أندرويد كامل (OrcaGold Connect) يعتمد:
 *   - AppContext (سياق التطبيق) لملف القواعد والهويات وكاش الملفات
 *   - Diag (السجل التشخيصي) في كل طبقة
 *   - SharedPreferences لتخزين هوية المضيفين بين الجلسات
 *
 * داخل إضافة Cloudstream نوفر نفس الواجهات بأقل تعديل:
 *   - AppContext يحمل سياق تطبيق Cloudstream الحقيقي (يُضبط عند
 *     تحميل كل إضافة قبل أي نداء شبكة — لا يمكن أن يكون null وقتها)
 *   - Diag نسخة صامتة تحتفظ بخريطة النطاقات (تحتاجها الشبكة للإسناد)
 *     وتهمل كل التسجيل — سجل Cloudstream نفسه هو وجه التشخيص هنا
 */

/** سياق التطبيق — يضبطه OrcaBootstrap عند إقلاع كل إضافة */
object AppContext {
    /** سياق Cloudstream الحقيقي — يُضبط قبل أي استخدام (نفس عقد الأصل) */
    @Volatile
    lateinit var instance: Context

    /** هل ضُبط السياق؟ (تشخيص الإقلاع فقط) */
    val ready: Boolean get() = this::instance.isInitialized
}

/** شعار بديل لـ android.util.Log — نفس توقيع الوسين (tag, msg) */
object Log {
    fun i(tag: String, msg: String) = println("OrcaCore/I: $msg")
    fun w(tag: String, msg: String) = println("OrcaCore/W: $msg")
    fun e(tag: String, msg: String) = println("OrcaCore/E: $msg")
    fun d(tag: String, msg: String) {}
    fun wtf(tag: String, msg: String) = println("OrcaCore/W: $msg")
}

/**
 * شريط رقيق للموارد المدمجة (rules.json + جذور SSL) — تُضمَّن كثوابت
 * نصية في BundledData لأن ملف cs3 لا يحزم موارد java، مع سقوط احتياطي
 * إلى classpath إن وُجد المورد هناك.
 */
object BundledAssets {
    /** ★ الموارد المدمجة كثوابت (ملف cs3 لا يحزم java resources) */
    fun stream(path: String): java.io.InputStream? = when (path) {
        "rules.json" -> BundledData.RULES_JSON.byteInputStream(Charsets.UTF_8)
        "extra_roots.pem" -> BundledData.EXTRA_ROOTS_PEM.byteInputStream(Charsets.UTF_8)
        else -> runCatching {
            BundledAssets::class.java.classLoader
                ?.getResourceAsStream(path)
        }.getOrNull()
    }

    fun readText(path: String): String? =
        stream(path)?.bufferedReader()?.use { it.readText() }
}
