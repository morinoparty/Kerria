rootProject.name = "Kerria"

pluginManagement {
    repositories {
        // Maven Central の Google Cloud Storage ミラー。GitHub Actions から Maven Central に直接問い合わせると
        // 429 (Too Many Requests) で解決が止まることがあるため、先にミラーを見る（Paper のライブラリローダーと同じミラー）
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
        maven("https://papermc.io/repo/repository/maven-public/")
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

buildCache {
    local {
        isEnabled = true
        directory = file("$rootDir/.gradle/build-cache")
    }
}
include("api")
include("common")
include("paper")
include("velocity")
// 外部プラグイン連携のアドオン（それぞれ独立したプラグイン JAR になる）
include("addons:quickshop-hikari")
