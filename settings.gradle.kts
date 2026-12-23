rootProject.name = "velocityessentials-mods"

// 一个 Gradle、一个目录，五个目标版本各自是一个独立构建（依赖的 Minecraft /
// NeoForge / Fabric API 完全不同，不能放进同一个多项目构建里）。
// 命令统一从本目录发出：
//   gradlew dist12111 / dist261 / dist262 / dist263 / dist264
//   gradlew distAll          一次性跑全部版本
includeBuild("1.21.11") { name = "v12111" }
includeBuild("26.1") { name = "v261" }
includeBuild("26.2") { name = "v262" }
includeBuild("26.3") { name = "v263" }
includeBuild("26.4") { name = "v264" }
