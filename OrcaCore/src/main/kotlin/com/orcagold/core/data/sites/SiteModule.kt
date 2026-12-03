package com.orcagold.core.data.sites

import com.orcagold.core.data.BrowseTab
import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.DetailInfo
import com.orcagold.core.data.ResolvedLink
import com.orcagold.core.data.VideoSource

/**
 * ★★★ V1.0.1 — فئة المصدر (طلب المستخدم: ترتيب المصادر بالفئات —
 * أفلام/مسلسلات أولاً ← VF/VOSTFR قبل الأخير ← أنمي أخيراً):
 * تُستخدم في شاشة المصادر لتجميع القائمة وترتيبها، وفي سجل
 * المصادر لضمان التسلسل الصحيح عند الإضافة مستقبلاً.
 */
enum class SiteCategory(val displayLabel: String) {
    /** أفلام ومسلسلات عامة (الكتلة الأولى في القائمة) */
    GENERAL("أفلام ومسلسلات"),
    /** مصادر فرنسية VF/VOSTFR (قبل الأخيرة) */
    FRENCH("فرنسية VF/VOSTFR"),
    /** أنمي وكرتون (الأخيرة) */
    ANIME("أنمي")
}

/**
 * واجهة وحدة موقع — كل موقع ينفّذ هذه الواجهة الموحدة،
 * والباقي في التطبيق (واجهة/مشغل/عداد صلاحية) يتعامل معها بشكل مجرد.
 */
interface SiteModule {
    /** معرف فريد (نفس المفتاح في rules.json) */
    val id: String

    /** الاسم العربي المعروض */
    val title: String

    /** وصف قصير يظهر في بطاقة الموقع */
    val tagline: String

    /** لون التمييز (ARGB hex) */
    val accentColor: Long

    /**
     * ★★★ V1.0.1 — فئة المصدر لترتيب شاشة المصادر: الافتراضي
     * أفلام/مسلسلات؛ المواقع الفرنسية (VF/VOSTFR) والأنمي تُعلن
     * فئتها صراحة (انظر SiteCategory).
     */
    val category: SiteCategory get() = SiteCategory.GENERAL

    /** تبويبات التصفح داخل الموقع */
    val browseTabs: List<BrowseTab>

    /** قائمة عناصر لتبويب معين */
    suspend fun list(tabId: String, page: Int): List<CatalogItem>

    /** البحث */
    suspend fun search(query: String, page: Int): List<CatalogItem>

    /** تفاصيل عنصر: حلقات + سيرفرات */
    suspend fun detail(item: CatalogItem): DetailInfo

    /** حل السيرفر إلى رابط نهائي قابل للتشغيل */
    suspend fun resolve(source: VideoSource): ResolvedLink
}
