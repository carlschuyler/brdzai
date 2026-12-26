plugins {
    id("brdzai.kotlin")
}

dependencies {
    api(project(":core"))
    implementation(libs.serialization.json)
    testImplementation(libs.h2)
}
