plugins {
    id("brdzai.kotlin")
    `java-test-fixtures`
}

dependencies {
    implementation(libs.lucene.core)
    implementation(libs.lucene.analysis.common)
    // SearchIndexContract: shared test suite every SearchIndex implementation must pass.
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(kotlin("test-junit5"))
}
