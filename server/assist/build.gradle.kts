plugins {
    id("brdzai.kotlin")
}

dependencies {
    api(project(":wire"))
    api(project(":core"))
    api(project(":search"))
    api(project(":sources"))
    testImplementation(libs.h2)
}
