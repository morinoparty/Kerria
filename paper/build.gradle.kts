import xyz.jpenilla.resourcefactory.bukkit.Permission
import xyz.jpenilla.resourcefactory.paper.PaperPluginYaml
import java.time.Duration

plugins {
    java
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.shadow)
    alias(libs.plugins.run.paper)
    alias(libs.plugins.resource.factory)
}

group = "party.morino"
version = project.version.toString()

dependencies {
    implementation(project(":api"))
    implementation(project(":common"))
    compileOnly(libs.paper.api)

    implementation(libs.arrow.core)
    implementation(libs.arrow.fx.coroutines)

    implementation(libs.bundles.commands.paper)
    // cloud-kotlin-coroutines が推移的に持ち込む kotlin-reflect は古い版になるため、stdlib と同じ版にそろえる
    implementation(libs.kotlin.reflect)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bundles.coroutines.bukkit)

    // i18n（翻訳）: Adventure の MiniMessageTranslationStore を利用する（実行時は Paper が提供）
    compileOnly(libs.adventure.text.minimessage)
    testImplementation(libs.adventure.text.minimessage)

    implementation(libs.bundles.database)

    // JARにバンドル
    implementation(libs.koin.core)

    compileOnly(libs.vault.api)
    // MiniPlaceholders 連携（存在する場合のみ利用する任意依存）
    compileOnly(libs.miniplaceholders.api)

    // テスト依存関係
    // MockBukkit が 26.3 に未対応のため、テストは MockBukkit と同じ 26.2 の API で実行する
    testImplementation(libs.paper.api.test)
    testImplementation(libs.vault.api)
    testImplementation(libs.miniplaceholders.api)
    testImplementation(libs.bundles.junit.jupiter)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.mockk)
    testImplementation(libs.mock.bukkit)
    testImplementation(libs.allure.junit5)
}

// JAR に同梱する依存。これ以外の runtimeClasspath の外部依存は KerriaLoader が実行時に Paper に取得させる
fun isBundled(
    group: String,
    version: String,
): Boolean =
    // common / api モジュール
    group == "party.morino" ||
        // スナップショット版は Paper が参照する Maven Central のミラーにない
        version.endsWith("-SNAPSHOT")

// runtimeClasspath のうち同梱しない外部依存（KMP は解決済みの -jvm アーティファクトになる）
val runtimeLibraries =
    configurations.runtimeClasspath.map { configuration ->
        configuration.incoming.artifacts.artifacts
            .mapNotNull { it.id.componentIdentifier as? ModuleComponentIdentifier }
            .filterNot { isBundled(it.group, it.version) }
            .map { "${it.group}:${it.module}:${it.version}" }
            .distinct()
    }

// KerriaLoader が読み込むライブラリ一覧をリソースとして生成する
val generatePaperLibraries by tasks.registering {
    val libraries = runtimeLibraries
    val outputDirectory = layout.buildDirectory.dir("generated/paper-libraries")
    // 依存が変わったときだけ再生成されるようにする
    inputs.property("libraries", libraries)
    outputs.dir(outputDirectory)
    doLast {
        outputDirectory
            .get()
            .file("paper-libraries.txt")
            .asFile
            .writeText(libraries.get().joinToString("\n"))
    }
}

sourceSets.main {
    resources.srcDir(generatePaperLibraries)
}

tasks {
    build {
        dependsOn("shadowJar")
    }
    shadowJar {
        // Paper が実行時に取得するので同梱しない
        dependencies {
            exclude { !isBundled(it.moduleGroup, it.moduleVersion) }
        }
    }
    test {
        useJUnitPlatform()
        // Allure結果の出力先を指定
        systemProperty("allure.results.directory", "${project.layout.buildDirectory.get().asFile}/allure-results")
        testLogging {
            showStandardStreams = true
            events("passed", "skipped", "failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
    runServer {
        minecraftVersion("26.3")
        val plugins =
            runPaper.downloadPluginsSpec {
                url("https://github.com/MilkBowl/Vault/releases/download/1.7.3/Vault.jar")
            }
        downloadPlugins {
            downloadPlugins.from(plugins)
        }
    }
}

testing {
    suites {
        // ゲーム内テスト（fukurou）は Minecraft のクライアントと Xvfb が要るため、既定の test（./gradlew build が実行する）とは分ける。
        // 独自の JvmTestSuite は check に含まれないので、build では実行されない
        register<JvmTestSuite>("gameTest") {
            // fukurou v3 は JUnit 6 を前提にしている
            useJUnitJupiter(libs.versions.junit)
            dependencies {
                implementation(libs.fukurou)
                // JUnit 6 が suspend のテストメソッドを呼ぶには kotlinx-coroutines-core が要る
                implementation(libs.kotlinx.coroutines.core)
                runtimeOnly(libs.junit.platform.launcher)
            }
            targets.configureEach {
                testTask.configure {
                    description = "Runs the in-game tests with fukurou (needs Xvfb, xdotool, xmodmap and Mesa; CI only)"
                    // CI は build ジョブの JAR を -Pfukurou.plugin.kerria で渡す。無ければここで shadowJar を作る
                    val prebuilt = providers.gradleProperty("fukurou.plugin.kerria")
                    if (!prebuilt.isPresent) dependsOn(tasks.shadowJar)
                    val pluginJar =
                        prebuilt.orElse(tasks.shadowJar.flatMap { it.archiveFile }.map { it.asFile.absolutePath })
                    // -Pfukurou.* をすべてシステムプロパティとして渡す（minecraftVersion, paperChannel, acceptEula, outDir …）
                    val forwarded = providers.gradlePropertiesPrefixedBy("fukurou.")
                    jvmArgumentProviders.add(
                        CommandLineArgumentProvider {
                            forwarded.get().filterKeys { it != "fukurou.plugin.kerria" }.map { (k, v) -> "-D$k=$v" } +
                                "-Dfukurou.plugin.kerria=${pluginJar.get()}"
                        },
                    )
                    // 出力先と作業ディレクトリの既定値（-Pfukurou.outDir / FUKUROU_OUT_DIR があればそちらが優先される）
                    systemProperty(
                        "fukurou.outDir.default",
                        layout.buildDirectory
                            .dir("fukurou/out")
                            .get()
                            .asFile.absolutePath,
                    )
                    systemProperty(
                        "fukurou.workDir.default",
                        layout.buildDirectory
                            .dir("fukurou/work")
                            .get()
                            .asFile.absolutePath,
                    )
                    // サーバーのリースとメモリ予算は 1 つの JVM を前提にしている
                    maxParallelForks = 1
                    forkEvery = 0
                    maxHeapSize = "512m"
                    // 実機テストは入力が同じでも結果が変わり、バージョンなどは環境変数で渡るので、
                    // UP-TO-DATE にもビルドキャッシュ（gradle.properties で有効）からの復元にもしない
                    outputs.upToDateWhen { false }
                    outputs.cacheIf { false }
                    // CI の timeout-minutes（30）より短くし、強制終了の前に JUnit の XML と result.json を書き終える
                    timeout.set(Duration.ofMinutes(25))
                    testLogging {
                        showStandardStreams = true
                        events("passed", "skipped", "failed")
                        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                    }
                }
            }
        }
    }
}

sourceSets.main {
    resourceFactory {
        paperPluginYaml {
            name = rootProject.name
            version = project.version.toString()
            website = "https://github.com/morinoparty/Kerria"
            main = "$group.kerria.paper.Kerria"
            bootstrapper = "$group.kerria.paper.KerriaBootstrap"
            loader = "$group.kerria.paper.KerriaLoader"
            apiVersion = "26.1"
            // コマンドのパーミッション。宣言しないと既定で OP のみになるため、プレイヤー向けは全員に許可する
            permissions {
                mapOf(
                    "kerria.balance" to "自分の残高を確認する",
                    "kerria.pay" to "他のプレイヤーに送金する",
                    "kerria.log" to "自分の取引履歴を表示する",
                    "kerria.convert" to "通貨を変換する",
                ).forEach { (name, text) ->
                    register(name) {
                        description = text
                        default = Permission.Default.TRUE
                    }
                }
                mapOf(
                    // ランキングは他のプレイヤーの残高が見えるため、OP のみに許可する
                    "kerria.top" to "残高ランキング（他のプレイヤーの残高）を表示する",
                    "kerria.admin.economy" to "残高の設定・付与・徴収",
                    "kerria.admin.currency" to "通貨と為替レートの管理",
                    "kerria.admin.log" to "他のプレイヤーの取引履歴を表示する",
                    "kerria.admin.log.clear" to "古い取引ログを削除する",
                    "kerria.admin.reload" to "設定ファイルとメッセージファイルを再読み込みする",
                ).forEach { (name, text) ->
                    register(name) {
                        description = text
                        default = Permission.Default.OP
                    }
                }
                // 役割ごとのグループ。パーミッション管理プラグインでグループ単位にまとめて付与できるようにする
                register("kerria.player") {
                    description = "プレイヤー向けの全コマンド（残高確認・送金・取引履歴・通貨変換）"
                    default = Permission.Default.TRUE
                    children("kerria.balance", "kerria.pay", "kerria.log", "kerria.convert")
                }
                register("kerria.staff") {
                    description = "スタッフ向けの権限（kerria.player と、他のプレイヤーの取引履歴の表示）"
                    default = Permission.Default.OP
                    children("kerria.player", "kerria.admin.log")
                }
                register("kerria.admin") {
                    description = "管理者向けの全権限（kerria.staff と、ランキング・残高操作・通貨管理・取引ログの削除・再読み込み）"
                    default = Permission.Default.OP
                    children(
                        "kerria.staff",
                        "kerria.top",
                        "kerria.admin.economy",
                        "kerria.admin.currency",
                        "kerria.admin.log.clear",
                        "kerria.admin.reload",
                    )
                }
            }
            dependencies {
                // MiniPlaceholders は任意依存（存在すれば連携する）。API のクラスを参照するためクラスパスを共有する
                server("MiniPlaceholders", PaperPluginYaml.Load.BEFORE, required = false, joinClasspath = true)
                // Vault は任意依存（存在すれば Economy を登録する）。Vault のクラスを参照するためクラスパスを共有する
                server("Vault", PaperPluginYaml.Load.BEFORE, required = false, joinClasspath = true)
            }
        }
    }
}
