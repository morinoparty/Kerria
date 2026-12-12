import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    java
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

val version: String by project
group = "party.morino"

// バージョンカタログで管理する Java バージョン（toolchain / jvmTarget で共有）
val javaVersion = libs.versions.java.get()

buildscript {
    repositories {
        mavenCentral()
    }
}

allprojects {

    apply(plugin = "java")
    apply(plugin = "org.jetbrains.dokka")
    apply(plugin = "org.jetbrains.kotlin.jvm")

    repositories {
        // fukurou は JitPack にしかない。Maven Central に問い合わせると 429 (Too Many Requests) で解決が止まることがあるため外す
        mavenCentral { content { excludeModule("com.github.morinoparty", "fukurou") } }
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://oss.sonatype.org/content/groups/public/")
        maven("https://oss.sonatype.org/content/repositories/snapshots/")
        maven("https://jitpack.io")
        maven("https://plugins.gradle.org/m2/")
        maven("https://repo.codemc.io/repository/maven-public/")
    }

    dependencies {
        compileOnly(kotlin("stdlib"))
        compileOnly("org.jetbrains:annotations:26.1.0")
    }

    kotlin {
        jvmToolchain {
            (this).languageVersion.set(JavaLanguageVersion.of(javaVersion.toInt()))
        }
        jvmToolchain(javaVersion.toInt())
    }

    tasks {
        register("hello") {
            doLast {
                println("I'm ${this.project.name}")
            }
        }
        test {
            useJUnitPlatform()
            testLogging {
                showStandardStreams = true
                events("passed", "skipped", "failed")
                exceptionFormat = TestExceptionFormat.FULL
            }
        }
        compileKotlin {
            compilerOptions.jvmTarget.set(JvmTarget.fromTarget(javaVersion))
            compilerOptions.javaParameters = true
            compilerOptions.languageVersion.set(KotlinVersion.KOTLIN_2_2)
        }
        compileTestKotlin {
            compilerOptions.jvmTarget.set(JvmTarget.fromTarget(javaVersion))
        }

        withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
        }
    }
}

dependencies {
    implementation(kotlin("stdlib-jdk8"))
}
repositories {
    mavenCentral()
}
kotlin {
    jvmToolchain(javaVersion.toInt())
}

dependencies {
    dokka(project(":paper"))
    dokka(project(":api"))
}

dokka {
    pluginsConfiguration.html {
        footerMessage.set("No right reserved. This docs under CC0 1.0.")
    }
    dokkaPublications.html {
        outputDirectory.set(file("${project.rootDir}/docs/public/dokka"))
    }
}
detekt {
    toolVersion = libs.versions.detekt.get()
    source.setFrom(
        "api/src/main/java",
        "api/src/main/kotlin",
        "paper/src/main/java",
        "paper/src/main/kotlin",
    )
    parallel = true
    buildUponDefaultConfig = true
    allRules = true
    baseline = file("./detekt-baseline.xml")
    disableDefaultRuleSets = false
    debug = false
    ignoreFailures = true
}
