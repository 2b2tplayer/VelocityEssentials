plugins {
    id("net.fabricmc.fabric-loom-remap")
}

dependencies {
    minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
    add("mappings", loom.officialMojangMappings())
    add("modImplementation", "net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")
    add("modImplementation", "net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabric_api_version").get()}")
    // 共享核心只用于编译：运行时类会被合并进同一个 jar
    compileOnly(project(":common"))
}

loom {
    mods {
        register("velocityessentials") {
            sourceSet(sourceSets.main.get())
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.encoding = "UTF-8"
}

java {
    withSourcesJar()
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.processResources {
    val version = version
    inputs.property("version", version)
    filesMatching("fabric.mod.json") {
        expand("version" to version)
    }
}

// 纯 Java 版本：gradlew :fabric:buildPureJava，产物为 *-purejava.jar（不含 native 核心 DLL）
val pureJavaBuild = gradle.startParameter.taskNames.any {
    it.substringAfterLast(":").equals("buildPureJava", ignoreCase = true)
} || providers.gradleProperty("lanyu.pureJava").orNull?.toBoolean() == true

tasks.register("buildPureJava") {
    group = "build"
    description = "编译不含 native 核心 DLL 的纯 Java 版本"
    dependsOn("build")
}

tasks.named<Jar>("jar") {
    inputs.property("pureJava", pureJavaBuild)
    // 共享核心（common 模块）的类与资源一并打进加载器 jar
    from(project(":common").sourceSets["main"].output) {
        // native 版：验证密钥只存在于 DLL，Java 侧的密钥类整个不打包
        if (!pureJavaBuild) {
            exclude("suiyuan/lanyu/mod/net/JavaAuthKey*.class")
        }
    }
    if (pureJavaBuild) {
        exclude("assets/velocityessentials/native/**")
    }
}

// 最终可安装的 jar 由 remapJar 产出（mojmap -> intermediary）
tasks.named<org.gradle.api.tasks.bundling.AbstractArchiveTask>("remapJar") {
    archiveClassifier.set(if (pureJavaBuild) "purejava" else "native")
}

