package com.orcagold.core.shim

import java.util.Base64

/**
 * ★ بديل android.util.Base64 داخل نواة الإضافة — نفس دلالات الاستعمالات
 * الأصلية (NO_WRAP = بلا أسطر جديدة، URL_SAFE = أبجدية -_ بدل +/).
 */
object Base64Shim {

    fun decode(text: String): ByteArray =
        Base64.getDecoder().decode(text)

    fun decodeUrlSafe(text: String): ByteArray =
        Base64.getUrlDecoder().decode(text)

    fun encodeNoWrap(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    fun encodeUrlSafe(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
