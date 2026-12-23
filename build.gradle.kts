// ======================================================================
// 总入口：一个 Gradle 驱动五个目标版本（公开版，产物不混淆）
//
//   gradlew dist12111   仅 1.21.11
//   gradlew dist261     仅 26.1
//   gradlew dist262     仅 26.2
//   gradlew dist263     仅 26.3
//   gradlew dist264     仅 26.4
//   gradlew distAll     全部版本
//   gradlew versions    查看版本与命令对照
//
// 每个版本内部的流水线：
//   生成/复用 HMAC 密钥 → native 编译 → 复制 DLL → 模组编译 → 模组 jar 到 dist/ → 插件编译并放到根 plugin/
// 公开版不做 jar / native 混淆。
// ======================================================================

val targets = mapOf(
    "v12111" to "1.21.11",
    "v261" to "26.1",
    "v262" to "26.2",
    "v263" to "26.3",
    "v264" to "26.4",
)

/** 每个版本一个任务：dist + 去掉点的版本号，例如 dist263 */
val perVersion = targets.map { (buildName, label) ->
    val taskName = "dist" + label.replace(".", "")
    tasks.register(taskName) {
        group = "distribution"
        description = "编译 $label 的四个模组产物到 dist/，并把插件放到根 plugin/（不混淆）"
        dependsOn(gradle.includedBuild(buildName).task(":distAll"))
    }
}

tasks.register("distAll") {
    group = "distribution"
    description = "一次性编译全部版本"
    dependsOn(perVersion)
}

tasks.register("versions") {
    group = "help"
    description = "列出可用版本与对应命令"
    doLast {
        println("可用版本：")
        targets.forEach { (_, label) -> println("  $label  ->  gradlew dist" + label.replace(".", "")) }
        println("  全部   ->  gradlew distAll")
    }
}
