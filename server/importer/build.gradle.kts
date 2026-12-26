plugins {
    id("brdzai.kotlin")
    application
}

dependencies {
    implementation(project(":core"))
    implementation(libs.serialization.json)
    runtimeOnly(libs.logback)
    testImplementation(libs.h2)
}

application {
    mainClass = "brdzai.importer.MainKt"
    applicationName = "brdzai-import"
}
