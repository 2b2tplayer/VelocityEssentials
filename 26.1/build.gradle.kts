// ======================================================================
// 一体化构建：密钥 → native → 模组 → 插件，模组输出到 dist/，插件输出到根 plugin/
//
// 公开版说明：产物原样打包（jar 与 native DLL 直接输出）。
//
// 用法：在总目录执行
//   gradlew dist12111 / dist261 / dist262 / dist263 / dist264
//   gradlew distAll
// ======================================================================

allprojects {
    group = providers.gradleProperty("maven_group").get()
    version = providers.gradleProperty("mod_version").get()

    repositories.clear()

    repositories {
        // 【核心强制拦截】只允许去 ForgeCDN 下载 NeoForge 相关的文件
        exclusiveContent {
            forRepository {
                maven { url = uri("https://neoforged.forgecdn.net/releases") }
            }
            forRepository {
                maven { url = uri("https://neoforged.forgecdn.net/mojang-meta") }
            }
            filter {
                includeGroupByRegex("net\\.neoforged.*")
            }
        }

        // 其他必要源
        maven { url = uri("https://libraries.minecraft.net/") }
        maven {
            url = uri("https://maven.fabricmc.net/")
            content { includeGroupByRegex("net\\.fabricmc.*") }
        }
        maven { url = uri("https://repo.spongepowered.org/repository/maven-public/") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        mavenCentral()
    }
}

val modVersion: String = providers.gradleProperty("mod_version").get()
val mavenHome: File = rootDir.resolve(providers.gradleProperty("lanyu.maven").get())
val jdk25Home: File = rootDir.resolve(providers.gradleProperty("lanyu.jdk25").get())

val distDir = layout.projectDirectory.dir("dist")
val nativeDir = layout.projectDirectory.dir("../native")
val nativeDll = nativeDir.file("build/wutil_x64.dll")

/** 首次构建生成 keys/auth.key，之后每次复用；同时生成 native 头文件与 Java 密钥类 */
val genAuthKey by tasks.registering(Exec::class) {
    group = "distribution"
    description = "生成/复用 HMAC 密钥，并写入 native 与 Java 源码"
    workingDir = rootDir
    commandLine("python", "../native/build/gen_auth_key.py", rootDir.absolutePath)
}

/** 编译 native 反作弊核心（MSVC） */
val buildNative by tasks.registering(Exec::class) {
    group = "distribution"
    description = "编译 native 反作弊核心 wutil_x64.dll"
    dependsOn(genAuthKey)
    workingDir = nativeDir.asFile
    commandLine("cmd", "/c", "build_native.cmd")
}

/** 把刚编译好的 native DLL 原样复制到模组资源 */
val copyNative by tasks.registering(Copy::class) {
    group = "distribution"
    description = "复制 DLL 到 common 资源（公开版不加密）"
    dependsOn(buildNative)
    from(nativeDll)
    into(layout.projectDirectory.dir("common/src/main/resources/assets/velocityessentials/native"))
    rename { "wutil_x64.dll" }
}

// 一旦 native 重新编译，模组打包必须使用最新 DLL
// （Loom 的 processResources 是延迟创建的，不能用 named 立即取）
project(":common").tasks.configureEach {
    if (name == "compileJava") {
        dependsOn(genAuthKey)
    }
    if (name == "processResources") {
        dependsOn(copyNative)
    }
}

/** 纯 Java 版（不含 native 核心）需要用独立一次 Gradle 调用构建 */
val buildModsPureJava by tasks.registering(GradleBuild::class) {
    group = "distribution"
    description = "编译纯 Java 版模组（fabric / neoforge）"
    tasks = listOf(":fabric:buildPureJava", ":neoforge:buildPureJava")
    // 与 native 版共用 build 目录，必须串行，避免互相覆盖
    mustRunAfter(":fabric:build", ":neoforge:build")
}

/** 收集四个模组 jar 到 dist/（直接复制构建产物） */
val collectMods by tasks.registering(Copy::class) {
    group = "distribution"
    description = "复制模组 jar 到 dist/"
    dependsOn(":fabric:build", ":neoforge:build", buildModsPureJava)
    into(distDir)
    from(layout.projectDirectory.dir("fabric/build/libs")) {
        include("fabric-$modVersion-native.jar")
        include("fabric-$modVersion-purejava.jar")
    }
    from(layout.projectDirectory.dir("neoforge/build/libs")) {
        include("neoforge-$modVersion-native.jar")
        include("neoforge-$modVersion-purejava.jar")
    }
    rename { name ->
        val base = name.removeSuffix(".jar")
        "velocityessentials-$base-${rootDir.name}.jar"
    }
}

/** 编译代理主插件 + Paper 桥接插件（Maven） */
val buildPlugin by tasks.registering(Exec::class) {
    group = "distribution"
    description = "编译 Velocity 主插件与 Paper 桥接插件"
    dependsOn(genAuthKey)
    workingDir = rootDir.resolve("../plugin")
    doFirst {
        // Maven fork 出来的 javac 会在 TMP 下建临时文件，默认 TMP 路径在部分机器上会 ACCESS DENIED
        val tmp = layout.buildDirectory.dir("mvn-tmp").get().asFile
        tmp.mkdirs()
        environment("JAVA_HOME", jdk25Home.absolutePath)
        environment("TMP", tmp.absolutePath)
        environment("TEMP", tmp.absolutePath)
        commandLine(
            "cmd", "/c", mavenHome.resolve("bin/mvn.cmd").absolutePath,
            "-o", "-f", "pom.xml", "-pl", "velocity,paper", "-am",
            "clean", "package", "-DskipTests", "-ntp"
        )
    }
}

/** 把插件产物复制到根目录 plugin/（不放进各版本 dist/） */
val collectPlugin by tasks.registering(Copy::class) {
    group = "distribution"
    description = "复制插件 jar 到根目录 plugin/"
    dependsOn(buildPlugin)
    into(rootDir.resolve("../plugin"))
    from(rootDir.resolve("../plugin/velocity/target")) {
        include("VelocityEssentials-*.jar")
        exclude("original-*")
    }
    from(rootDir.resolve("../plugin/paper/target")) {
        include("VelocityEssentialsBridge-*.jar")
        exclude("original-*")
    }
}

tasks.register("distAll") {
    group = "distribution"
    description = "一键编译 native + 模组 + 插件，模组输出到 dist/，插件输出到根 plugin/"
    dependsOn(collectMods, collectPlugin)
}
