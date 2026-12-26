plugins {
    id("brdzai.kotlin")
    application
}

dependencies {
    implementation(project(":wire"))
    implementation(libs.jline)
}

application {
    mainClass = "brdzai.cli.MainKt"
    applicationName = "brdzai"
}
