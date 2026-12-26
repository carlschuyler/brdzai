plugins {
    id("brdzai.kotlin")
    alias(libs.plugins.jooq.codegen)
}

val jooqOut = layout.buildDirectory.dir("generated-sources/jooq")

dependencies {
    api(project(":search"))
    api(libs.jooq)
    api(libs.jooq.kotlin)
    implementation(libs.flyway.core)
    api(libs.hikari)
    runtimeOnly(libs.flyway.postgres)
    runtimeOnly(libs.postgres)
    jooqCodegen(libs.jooq.meta.extensions)
    testImplementation(libs.h2)
}

// Generate jOOQ classes straight from the Flyway migration SQL: no DB needed.
jooq {
    configuration {
        generator {
            name = "org.jooq.codegen.KotlinGenerator"
            // Tables are named brdzai_* in the database (shared with other apps); in Kotlin, without the prefix.
            strategy {
                matchers {
                    tables {
                        table {
                            expression = "brdzai_(.*)"
                            tableClass { transform = org.jooq.meta.jaxb.MatcherTransformType.PASCAL; expression = "$1" }
                            tableIdentifier { transform = org.jooq.meta.jaxb.MatcherTransformType.UPPER; expression = "$1" }
                            recordClass { transform = org.jooq.meta.jaxb.MatcherTransformType.PASCAL; expression = "$1_Record" }
                            pathClass { transform = org.jooq.meta.jaxb.MatcherTransformType.PASCAL; expression = "$1_Path" }
                        }
                    }
                }
            }
            database {
                name = "org.jooq.meta.extensions.ddl.DDLDatabase"
                properties {
                    property { key = "scripts"; value = "src/main/resources/db/migration/*.sql" }
                    property { key = "sort"; value = "flyway" }
                    property { key = "defaultNameCase"; value = "lower" }
                }
            }
            target {
                packageName = "brdzai.db"
                directory = jooqOut.get().asFile.path
            }
        }
    }
}

tasks.named("jooqCodegen") {
    inputs.dir("src/main/resources/db/migration")
    outputs.dir(jooqOut)
}

kotlin.sourceSets.main { kotlin.srcDir(jooqOut) }
tasks.named("compileKotlin") { dependsOn("jooqCodegen") }
