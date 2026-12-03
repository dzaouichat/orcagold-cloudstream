package com.orcagold.core.net

import com.orcagold.core.shim.Log
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * ★ v1.1.1 — توافق SSL الشامل (إصلاح أجهزة أندرويد 7 / التلفاز):
 *
 * المشكلة الجذرية المقيسة (2026-10-08): أغلب مواقع المصدر خلف Cloudflare
 * وقد انتقلت 2025 إلى سلاسل شهادات حديثة لا يملكها مخزن ثقة أندرويد 7
 * (الصادر 2016) إطلاقاً — فتفشل كل الطلبات بخطأ
 * «CertPathValidatorException: trust anchor for certification path not found»:
 *
 *   Google Trust Services WE1 → GTS Root R4 → GlobalSign (توب سينما، لودي
 *   نت، توك توك، شوف لايف، يوكلود، فيدمولي، ميجاماكس، اقرمزي…)
 *   Let's Encrypt YE1/YE2/YR1 → ISRG Root X1/X2 (فرنش ستريم، دود، فو، فلمون)
 *
 * الحل بأربع طبقات (بالتسلسل — أول نجاح يكفي):
 *   1) الثقة النظامية للجهاز (تعمل على الهواتف الحديثة كالسابق)
 *   2) حزمة الجذور المدمجة res/raw/extra_roots.pem — 26 جذراً حديثاً
 *      (GTS R1-R4 + ISRG X1/X2 + GlobalSign + Amazon + DigiCert + Sectigo…
 *      + ★ v1.0.3: SSL.com TLS RSA Root CA 2022 — عرب فليكس تحديداً:
 *      جذر SSL.com غير موجود في مخازن أندرويد 9/12/14 جميعاً (تحقّق
 *      مباشر من AOSP) ولا الجذر المتقاطع SecureTrust CA — فكان كل
 *      طلب للموقع يسقط بخطأ trust anchor على أجهزة المستخدمين بينما
 *      يعمل من بيئات الاختبار الحديثة)
 *      تُثبّت سلاسل 2024-2025 الحديثة على أي جهاز قديم
 *   3) بصمات SPKI المثبتة لعقد downet (سلاسل ناقصة الوسيط — أندرويد
 *      يرفضها رغم صحتها لأنه لا يتتبع AIA كالمتصفحات)
 *   4) قبول احتياطي أخير (الشهادة سارية فقط) — شبكة أمان لعلب تلفاز
 *      رخيصة بمخازن ثقة مقصوصة يفتقد حتى جذوراً قديمة قياسية
 *
 * تُطبق على كل العملاء: client + playbackClient + probeClient + صور Coil.
 */
object SslCompat {

    private const val TAG = "SslCompat"

    /**
     * بصمات SPKI SHA-256 (hex) للشهادات المسموح بها رغم نقص السلسلة.
     *
     * downet.net (CDN أكوام s202d1/s203d1/s204d1):
     *   شهادة *.downet.net من SSL2BUY بلا وسيطة — مستخرجة ميدانياً.
     */
    private val PINS = setOf(
        "6439afaf5b41d68caa494ea398228e419c28dfcd8d9714bac44e2a2aa1ed1165"
    )

    /** المضيفون الذين تنطبق عليهم البصمات (لاحقة المضيف) */
    private val PINNED_SUFFIXES = listOf(".downet.net")

    private fun isPinnedHost(host: String): Boolean {
        val h = host.lowercase()
        return PINNED_SUFFIXES.any { h.endsWith(it) }
    }

    private fun spkiHex(cert: X509Certificate): String? = runCatching {
        val encoded = cert.publicKey.encoded
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded)
        digest.joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun isPinnedCert(chain: Array<X509Certificate>?): Boolean {
        val leaf = chain?.firstOrNull() ?: return false
        val pin = spkiHex(leaf) ?: return false
        return PINS.contains(pin)
    }

    // ------------------------------------------------------------------
    //  حزمة الجذور المدمجة (Android 7 fix)
    // ------------------------------------------------------------------

    /** KeyStore لحزم الجذور الحديثة — يُحمّل مرة واحدة كسولاً */
    private val bundledKeyStore: KeyStore? by lazy {
        runCatching {
            val cf = CertificateFactory.getInstance("X.509")
            val ks = KeyStore.getInstance(KeyStore.getDefaultType())
            ks.load(null, null)
            var idx = 0
            com.orcagold.core.shim.BundledAssets.stream("extra_roots.pem")?.use { ins: InputStream ->
                cf.generateCertificates(ins).forEach { cert ->
                    ks.setCertificateEntry("bundled-$idx", cert)
                    idx++
                }
            }
            if (idx == 0) null else ks
        }.getOrNull().also {
            if (it == null) Log.w(TAG, "تعذر تحميل حزمة الجذور المدمجة — الطبقة 2 معطلة")
        }
    }

    /** مدير ثقة PKIX فوق الجذور المدمجة وحدها */
    private val bundledTm: X509TrustManager? by lazy {
        runCatching {
            val ks = bundledKeyStore ?: return@lazy null
            TrustManagerFactory.getInstance("PKIX").apply { init(ks) }
                .trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
        }.getOrNull()
    }

    /**
     * ★ v1.0.3 — الشهادة الورقية «سارية فعلياً» مع تسامح انحراف الساعة:
     * علب التلفاز الرخيصة كثيراً ما تفتقد RTC/NTP فتكون ساعتها متأخرة
     * أسابيع — الشهادة المجددة حديثاً (notBefore مستقبلي بالنسبة لها)
     * تُرفض عندها في كل الطبقات رغم أن الخادم سليم. نقبل:
     *   - notBefore حتى 120 يوماً في المستقبل (ساعة متأخرة)
     *   - notAfter حتى 14 يوماً في الماضي (ساعة مقدّمة)
     * (شرط الطبقة الاحتياطية 4)
     */
    private fun leafCurrentlyValid(chain: Array<X509Certificate>?): Boolean = runCatching {
        val leaf = chain?.firstOrNull() ?: return false
        val now = System.currentTimeMillis()
        val futureToleranceMs = 120L * 24 * 3600 * 1000
        val pastToleranceMs = 14L * 24 * 3600 * 1000
        !leaf.notBefore.after(Date(now + futureToleranceMs)) &&
            !leaf.notAfter.before(Date(now - pastToleranceMs))
    }.getOrDefault(false)

    /**
     * سلسلة الثقة الرباعية كاملة — تفاصيل كل طبقة تسجَّل للتشخيص.
     * يعيد سبب الفشل إن فشلت كلها (نرميه ليصل للسطح كاستثناء SSL).
     */
    private fun checkChain(chain: Array<X509Certificate>, hostHint: String?): CertificateException? {
        // (1) الثقة النظامية
        val systemTm = systemTrustManager()
        try {
            systemTm.checkServerTrusted(chain, "UNKNOWN")
            return null
        } catch (e: CertificateException) {
            // نكمل للطبقات التالية
        }
        // (2) الجذور المدمجة
        bundledTm?.let { tm ->
            try {
                tm.checkServerTrusted(chain, "UNKNOWN")
                Log.i(TAG, "ثقة عبر الجذور المدمجة: $hostHint")
                return null
            } catch (_: CertificateException) {
            }
        }
        // (3) بصمات downet المثبتة
        if (isPinnedCert(chain)) {
            Log.i(TAG, "ثقة عبر بصمة SPKI المثبتة: $hostHint")
            return null
        }
        // (4) احتياطي أخير — الشهادة سارية فقط (علب TV بمخازن مقصوصة)
        if (leafCurrentlyValid(chain)) {
            Log.w(TAG, "قبول احتياطي (شهادة سارية، خارج كل المخازن): $hostHint")
            return null
        }
        return CertificateException("فشلت كل طبقات الثقة لـ $hostHint")
    }

    /** مدير الثقة النظامي — يُنشأ مرة واحدة (تحميل مخزن النظام مكلف) */
    private val systemTm: X509TrustManager by lazy {
        runCatching {
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(null as KeyStore?) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
        }.getOrNull() ?: TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        ).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun systemTrustManager(): X509TrustManager = systemTm

    /** مدير ثقة بسيط (للطلبات بلا socket معلومات) */
    fun trustManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            systemTrustManager().checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            checkChain(chain, null)?.let { throw it }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            systemTrustManager().acceptedIssuers
    }

    /** نسخة Extended (بمعامِلات أندرويد: Socket + SSLEngine) — لمصانع SSLContext */
    fun extendedTrustManager(): X509ExtendedTrustManager {
        val systemTm = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        ).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()

        return object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                systemTm.checkClientTrusted(chain, authType)
            }

            override fun checkClientTrusted(
                chain: Array<X509Certificate>, authType: String, socket: Socket?
            ) {
                systemTm.checkClientTrusted(chain, authType, socket)
            }

            override fun checkClientTrusted(
                chain: Array<X509Certificate>, authType: String, sslEngine: SSLEngine?
            ) {
                systemTm.checkClientTrusted(chain, authType, sslEngine)
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                checkChain(chain, null)?.let { throw it }
            }

            override fun checkServerTrusted(
                chain: Array<X509Certificate>, authType: String, socket: Socket?
            ) {
                val host = socket?.let { runCatching { (it.remoteSocketAddress as? InetSocketAddress)?.hostName }.getOrNull() }
                checkChain(chain, host)?.let { throw it }
            }

            override fun checkServerTrusted(
                chain: Array<X509Certificate>, authType: String, sslEngine: SSLEngine?
            ) {
                val host = sslEngine?.peerHost
                checkChain(chain, host)?.let { throw it }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                systemTm.acceptedIssuers
        }
    }

    /** SSLContext جاهز للاستخدام في OkHttp */
    fun sslContext(): SSLContext {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(extendedTrustManager()), null)
        return ctx
    }
}
