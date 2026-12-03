rootProject.name = "OrcaGoldCloudstream"

// ★ نواة OrcaCore المشتركة أولاً (كود مستهلك لا إضافة)
include(":OrcaCore")

// ★ كل دليل جذر فيه build.gradle.kts = وحدة إضافة مستقلة (نهج re-3arabi)
File(rootDir, ".").eachDir { dir ->
    if (dir.name != "OrcaCore" && File(dir, "build.gradle.kts").exists()) {
        include(dir.name)
    }
}

fun File.eachDir(block: (File) -> Unit) {
    listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach { block(it) }
}
