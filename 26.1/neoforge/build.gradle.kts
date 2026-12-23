plugins {
    id("net.neoforged.moddev")
}

neoForge {
    version = providers.gradleProperty("neoforge_version").get()
}

dependencies {
    // 共享核心只用于编译：运行时类会被打进同一个 jar
    compileOnly(project(":common"))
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
    filesMatching("META-INF/neoforge.mods.toml") {
        expand("version" to version)
    }
}

val pureJavaBuild = gradle.startParameter.taskNames.any {
    it.substringAfterLast(":").equals("buildPureJava", ignoreCase = true)
} || providers.gradleProperty("lanyu.pureJava").orNull?.toBoolean() == true

tasks.register("buildPureJava") {
    group = "build"
    description = "编译不含 native 核心 DLL 的纯 Java 版本"
    dependsOn("build")
}

tasks.jar {
    // common 的 native/exe 资源由 processResources 生成（含加密），必须先完成再打包
    dependsOn(project(":common").tasks.named("processResources"))
    inputs.property("pureJava", pureJavaBuild)
    from(project(":common").sourceSets["main"].output) {
        // native 版：验证密钥只存在于 DLL，Java 侧的密钥类整个不打包
        if (!pureJavaBuild) {
            exclude("suiyuan/lanyu/mod/net/JavaAuthKey*.class")
        }
    }
    if (pureJavaBuild) {
        exclude("assets/velocityessentials/native/**")
        archiveClassifier.set("purejava")
    } else {
        archiveClassifier.set("native")
    }
}
