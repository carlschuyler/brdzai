rootProject.name = "brdzai"

dependencyResolutionManagement {
    repositories { mavenCentral() }
}

include("wire", "core", "search", "sources", "assist", "app", "importer", "cli")
