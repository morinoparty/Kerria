plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)

    `maven-publish`
}

group = "party.morino"
version = project.version.toString()

publishing {
    publications {
        create<MavenPublication>("maven") {
            groupId = group.toString()
            artifactId = "kerria.api"
            version = version
            from(components["kotlin"])
        }
    }
}

dependencies {
    // 公開 API の戻り値（Either）に使うため、利用側のコンパイルクラスパスにも載せる
    api(libs.arrow.core)
    implementation(libs.arrow.fx.coroutines)

    implementation(kotlin("stdlib-jdk8"))
    implementation(libs.kotlinx.serialization.json)

    // メッセージ API で Adventure の Component を公開するため（実行時は Paper 等が提供）
    compileOnly(libs.adventure.api)
}
