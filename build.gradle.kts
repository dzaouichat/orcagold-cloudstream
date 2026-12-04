import com.android.build.gradle.BaseExtension
import com.lagradost.cloudstream3.gradle.CloudstreamExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

// ★ مستودع إضافات OrcaGold لـ Cloudstream — مبني على نفس بنية re-3arabi
//
// ★★★ إصلاح جوهري (كانت الإضافات لا تُحمَّل في التطبيق):
// مهمة compileDex في مكوّن كلاودستريم تحزم "فقط" مخرجات compileDebugKotlin
// للوحدة نفسها — أي أن implementation(project(":OrcaCore")) لم يكن يُضمَّن
// داخل ملف .cs3 إطلاقاً، فتفشل الإضافة عند التحميل بـ NoClassDefFoundError.
// الحل: تُضمَّن مصادر OrcaCore مباشرة في مصدر كل إضافة (java.srcDir)
// فتُترجَم وتُحزَّم النواة كاملة داخل كل ملف cs3 مستقل ذاتياً.
buildscript {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }

    configurations.all {
        resolutionStrategy {
            force("com.github.vidstige:jadb:v1.2.1")
        }
    }

    dependencies {
        classpath("com.android.tools.build:gradle:8.13.2")
        classpath("com.github.recloudstream:gradle:81b1d424d2")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.20")
        classpath("org.jetbrains.kotlin:kotlin-serialization:2.3.20")
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

fun Project.cloudstream(
    configuration: CloudstreamExtension.() -> Unit
) = extensions
    .getByName<CloudstreamExtension>("cloudstream")
    .configuration()

fun Project.android(
    configuration: BaseExtension.() -> Unit
) = extensions
    .getByName<BaseExtension>("android")
    .configuration()

subprojects {
    // ★ نواة OrcaCore مكتبة قائمة بذاتها — ليست إضافة ولا تُبنى هنا
    // (مصادرها تُضمَّن في كل إضافة عبر java.srcDir أدناه)
    if (name == "OrcaCore") {
        return@subprojects
    }

    // ★★★ فرض رقم الإصدار 4 على كل الإضافات — أعلى من كل نسخة قديمة
    // مثبتة لدى المستخدمين (كانت 1 أو 2) حتى يعرض التطبيق زر "تحديث"
    // ويستبدل ملفات cs3 المعطوبة القديمة بالنسخة المُصلَحة. مكوّن
    // كلاودستريم يقرأ الإصدار بشكل مؤجل (project.provider) أي وقت
    // تنفيذ المهمة، لذا يسري هذا التجاوز على manifest.json داخل كل
    // ملف cs3 وعلى plugins.json معاً.
    // عند تعديل مصادر الإضافات مستقبلاً: ارفع هذا الرقم بمقدار 1.
    afterEvaluate {
        version = 4
    }

    apply(plugin = "com.android.library")
    apply(plugin = "kotlin-android")
    apply(plugin = "org.jetbrains.kotlin.plugin.serialization")
    apply(plugin = "com.lagradost.cloudstream3.gradle")

    cloudstream {
        setRepo(
            System.getenv("GITHUB_REPOSITORY")
                ?: "https://github.com/dzaouichat/orcagold-cloudstream/"
        )
        authors = listOf("OrcaGold")
    }

    android {
        namespace = "com.orcagold"

        defaultConfig {
            minSdk = 21
            compileSdkVersion(35)
            targetSdk = 35
        }

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_11
            targetCompatibility = JavaVersion.VERSION_11
        }

        // ★★★ هنا الإصلاح: مصادر النواة تُترجَم داخل كل وحدة إضافة،
        // فتجد مهمة compileDex كلاسات OrcaCore في مخرجاتها وتحزمها في cs3.
        // (java.srcDir يشمل ملفات kotlin أيضاً في مشاريع kotlin-android)
        sourceSets {
            getByName("main") {
                java.srcDir(rootProject.projectDir.resolve("OrcaCore/src/main/kotlin"))
            }
        }
    }

    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)

            freeCompilerArgs.addAll(
                listOf(
                    "-Xno-call-assertions",
                    "-Xno-param-assertions",
                    "-Xno-receiver-assertions"
                )
            )
        }
    }

    dependencies {
        val implementation by configurations
        val cloudstream by configurations

        cloudstream("com.lagradost:cloudstream3:pre-release")

        implementation(kotlin("stdlib"))

        // ★ اعتماديات نواة OrcaCore — كلها متوفرة وقت التشغيل داخل تطبيق
        // Cloudstream نفسه (okhttp/jsoup/coroutines/serialization مضمّنة في
        // التطبيق، وorg.json من نظام أندرويد). تُستخدم للتجميع فقط؛ ملف cs3
        // لا يحزمها (يحزم كلاسات الوحدة والنواة فقط).
        // okhttp-dnsoverhttps غير متوفرة في التطبيق لكن استخدامها محمي
        // بـ lazy + runCatching فيسقط بأمان إلى DNS النظام عند غيابها.
        implementation("com.squareup.okhttp3:okhttp:4.12.0")
        implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
        implementation("org.jsoup:jsoup:1.18.1")
        implementation("org.json:json:20240303")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    }
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}
