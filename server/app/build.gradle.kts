plugins {
    id("brdzai.kotlin")
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":assist"))
    implementation(project(":sources"))
    implementation(project(":importer")) // a demo imports its catalog at startup
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.partial.content)
    implementation(libs.ktor.server.conditional.headers)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.json)
    runtimeOnly(libs.logback)
    runtimeOnly(libs.h2) // a demo's in-memory database
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.h2)
}

application {
    mainClass = "brdzai.app.MainKt"
    applicationName = "brdzai-server"
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true") // image scaling only; no GUI
}
