plugins {
    id("brdzai.kotlin")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(libs.serialization.json)
}
