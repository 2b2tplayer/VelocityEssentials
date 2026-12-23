pluginManagement {
    repositories {
        gradlePluginPortal()
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://maven.fabricmc.net/") }
        // 使用 ForgeCDN 镜像下载 MDG 插件
        maven { url = uri("https://neoforged.forgecdn.net/releases") }
        mavenCentral()
    }
    plugins {
        id("net.fabricmc.fabric-loom-remap") version providers.gradleProperty("loom_version")
        id("net.neoforged.moddev") version providers.gradleProperty("mdg_version")
    }
}

rootProject.name = "velocityessentials-mod-1.21.11"
include("common")
include("neoforge")
include("fabric")