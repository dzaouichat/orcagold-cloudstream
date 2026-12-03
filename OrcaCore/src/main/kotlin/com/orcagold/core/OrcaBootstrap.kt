package com.orcagold.core

import android.content.Context
import com.orcagold.core.data.RulesRepository
import com.orcagold.core.net.Http
import com.orcagold.core.shim.AppContext

/**
 * ★ إقلاع النواة داخل إضافة كلاودستريم — يُستدعى من Plugin.load()
 * لكل إضافة قبل تسجيل موفريها:
 *
 *   1) يضبط سياق Cloudstream الحقيقي في AppContext (عقد النواة الأصلي)
 *   2) يهيئ القواعد (rules.json المدمج في الجرة) وطبقة الشبكة بها
 *   3) يعلن نطاق هذا المصدر للإسناد التشخيصي (خريطة نطاق→مصدر)
 *
 * آمن للتكرار (كل إضافة تحمّل النواة) — عمل فعلي واحد لكل عملية.
 */
object OrcaBootstrap {

    @Volatile
    private var booted = false

    fun boot(context: Context) {
        // السياق يُحدَّث دائماً — أول إضافة تضبطه والبقية لا تعيد التهيئة
        AppContext.instance = context.applicationContext
        if (booted) return
        synchronized(this) {
            if (booted) return
            val rules = RulesRepository.current(context.applicationContext)
            Http.configure(rules)
            booted = true
        }
    }
}
