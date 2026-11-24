// Java 21 port of backend/crates/api. Reads backend/migrations read-only at build time; nothing under backend/ changes.
rootProject.name = "backend-java"

include("domain", "api", "contract")

// Build output off the source drive when BACKEND_JAVA_BUILD_DIR is set (G:/build/backend-java here); default build/.
System.getenv("BACKEND_JAVA_BUILD_DIR")?.takeIf { it.isNotBlank() }?.let { root ->
    gradle.beforeProject {
        layout.buildDirectory.set(file("$root/${if (path == ":") "root" else name}"))
    }
}
