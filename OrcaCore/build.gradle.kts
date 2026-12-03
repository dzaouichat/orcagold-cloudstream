// ★ نواة OrcaCore — طبقات OrcaGold الأصلية (مواقع/شبكة/فك تشفير)
// مكتبة أندرويد (نفس عالم الإضافات) تستهلكها كل وحدات المستودع
plugins {
    id("com.android.library")
    id("kotlin-android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.orcagold.core"
    compileSdk = 35

    defaultConfig {
        minSdk = 21
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
    }
}

dependencies {
    api("com.squareup.okhttp3:okhttp:4.12.0")
    api("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    api("org.jsoup:jsoup:1.18.1")
    api("org.json:json:20240303")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // compileOnly — متوفر دائماً داخل تطبيق كلاودستريم وقت التشغيل:
    // classes.jar الرسمي من إصدارات recloudstream (نفس ما تجلبه
    // إعدادات cloudstream() في إضافات القوالب)
    compileOnly(files("libs/cloudstream3-pre-release.jar"))
}
