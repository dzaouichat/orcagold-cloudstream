package com.orcagold.core.data.sites

import com.orcagold.core.data.CatalogItem
import com.orcagold.core.data.TitleCleaner

/**
 * ★★★ V1.0.29 — صيانة شاملة لكل المصادر (أ→ي): حارس البطاقات المركزي.
 *
 * درس قياس إيفا أنيمرکو (سجل shhkj2e، V1.0.27): بطاقات القوائم والتنقّل
 * («تسجيل الدخول»، «إنشاء حساب»، «DMCA»، «الرئيسية»…) تسربت إلى صفوف
 * الصفحة الرئيسية لأن فاكّ بطاقات ذلك الموقع كان واسعاً. أُصلح المصدر
 * موضعياً حينها؛ هذا الحارس يطبّق الدرس عالمياً: أي بطاقة تمر عبر
 * list()/search() لأي مصدر تُفحص عنوانها ومسارها — فإن كانت عنصر
 * تنقّل/حساب/صفحة قانونية تُرفض مركزياً، مهما تساهل فاكّ البطاقات.
 *
 * التصميم متحفظ عمداً:
 *  - القائمة السوداء للعناوين مطابقة كاملة أو بادئة طويلة — لا مطابقة
 *    جزئية عرضية تبتلع عنوان عمل حقيقي («د nekst» لا يُشبه «next» لأن
 *    المقارنة تطابق كلمات القائمة كاملة).
 *  - روابط الحساب/القانون/الإدارية فقط تُرفض في المسار — لا /movies/
 *    أو /series/ أو /anime/ (مسارات محتوى أصيلة).
 *  - العناوين الشاذة الأطول من 90 حرفاً ليست أسماء أعمال (نص إعلاني
 *    أو فقرة) فتُرفض.
 */
object CardGuards {

    /** روابط الحسابات والصفحات الإدارية/القانونية — ليست صفحات محتوى */
    private val NAV_PATHS = listOf(
        "/my-account", "/login", "/login/", "/register", "/signup", "/signin",
        "/logout", "/dmca", "/contact", "/about", "/privacy", "/terms",
        "/disclaimer", "/cookie", "/feed", "/rss", "/wp-", "/author/",
        "/category/", "/tag/", "/sitemap", "/announcements", "/requests",
        "/report", "/faq", "/help", "/wp-login", "/profile", "/members",
        "/accounts/login", "/auth", "/signin/", "/page/dmca"
    )

    /** عناوين قوائم/تنقّل عامة لا تُعد أعمالاً في أي قالب */
    private val NAV_TITLES = listOf(
        "تسجيل الدخول", "إنشاء حساب", "انشاء حساب", "تسجيل", "دخول",
        "الرئيسية", "الرئيسة", "الصفحة الرئيسية", "الصفحة الرئيسيه",
        "قائمة الأنميات", "قائمة الانميات", "قائمة المواسم", "قائمة الحلقات",
        "قائمة الأفلام", "قائمة الافلام", "قائمة المسلسلات", "أحدث الحلقات",
        "أحدث الاضافات", "أحدث الإضافات", "الأقسام", "التصنيفات", "التصنيفات",
        "اتصل بنا", "اتصل", "من نحن", "سياسة الخصوصية", "شروط الاستخدام",
        "إخلاء المسؤولية", "اخلال المسؤوليه", "dmca", "privacy", "terms",
        "logout", "login", "register", "signup", "account", "home", "search",
        "watch online", "مشاهدة الآن", "شاهد الآن", "المزيد", "المتابعة",
        "اشترك", "مرحبا", "الملف الشخصي", "حسابي", "تسجيل الخروج",
        "جميع الحقوق", "جميع الحقوق محفوظة", "أعلى الصفحة", "الأرشيف",
        "السلة", "تنبيه", "إعلان", " advertisements", "إخلاء"
    )

    /** عنصر تنقّل؟ — عنوان مطابق/بادئة لعنوان قائمة عامة */
    fun isNavTitle(title: String): Boolean {
        val n = TitleCleaner.normalizeDigits(title).trim().lowercase()
        if (n.length < 2 || n.length > 90) return true
        return NAV_TITLES.any { n == it || (it.length > 3 && n.startsWith("$it ") || n == it) } ||
            NAV_TITLES.any { it.length > 5 && n.startsWith(it) }
    }

    /** رابط حساب/إدارة/قانوني؟ */
    fun isNavUrl(url: String): Boolean {
        val p = url.substringBefore("#").lowercase()
        if (p.contains("?s=") || p.contains("&s=") || p.contains("search?")) return true
        return NAV_PATHS.any { p.contains(it) }
    }

    /** البطاقة عملٌ حقيقي؟ عنوانها ليس تنقّلاً ورابطها ليس صفحة إدارة */
    fun isContentCard(item: CatalogItem): Boolean =
        !isNavTitle(item.title) && !isNavUrl(item.url)

    /** تنقية نتائج أي list()/search() — تُستدعى من SiteRegistry */
    fun filter(items: List<CatalogItem>): List<CatalogItem> =
        items.filter { isContentCard(it) }
}
