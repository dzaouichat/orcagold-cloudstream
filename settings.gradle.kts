rootProject.name = "OrcaGoldCloudstream"

// ★ نواة OrcaCore ليست مشروع Gradle — مجرد دليل مصادر مشترك تُضمَّن
//   مصادره داخل كل إضافة عبر java.srcDir في build.gradle.kts الجذر
//   (ملف cs3 يُحزم منه)، فلا تُبنى وحدها ولا تُسجَّل كوحدة هنا.
//
// ★ كل دليل جذر فيه build.gradle.kts = وحدة إضافة مستقلة (نهج re-3arabi)
File(rootDir, ".").eachDir { dir ->
    if (dir.name != "OrcaCore" && File(dir, "build.gradle.kts").exists()) {
        include(dir.name)
    }
}

fun File.eachDir(block: (File) -> Unit) {
    listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach { block(it) }
}
