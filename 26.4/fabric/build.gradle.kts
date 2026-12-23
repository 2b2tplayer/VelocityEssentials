plugins {
    id("net.fabricmc.fabric-loom")
}

dependencies {
    minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
    implementation("net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")
    implementation("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabric_api_version").get()}")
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
    options.release = 25
    options.encoding = "UTF-8"
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
    withSourcesJar()
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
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
    // common 的 native/exe 资源由 processResources 生成（含加密），必须先完成再打包
    dependsOn(project(":common").tasks.named("processResources"))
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
    // 26.x 原版直接使用官方名称，Loom 不再产出 remapJar，直接给 jar 设置分类名
    archiveClassifier.set(if (pureJavaBuild) "purejava" else "native")
}
