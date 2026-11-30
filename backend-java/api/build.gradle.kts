plugins {
    alias(libs.plugins.spring.boot)
}

val appVersion = (findProperty("appVersion") as String?) ?: System.getenv("APP_VERSION") ?: "dev"
// The Rust tree this build reads (password list, API spec); -PrustBackend=<dir> points a parity build at
// another checkout of the same commit's working tree.
val rustBackend = rootProject.file((findProperty("rustBackend") as String?) ?: "../backend")
// Migrations are this repo's own (the Java server owns the schema; Rust is files only): a pull request's new migration
// must reach its Java build even when the parity reference is master's tree.
val migrationsDir = rootProject.file("../backend/migrations")
val breachedPasswords = rustBackend.resolve("crates/api/src/data/breached_passwords.txt")
val openapiSpec = rustBackend.resolve("crates/api/openapi.json")
val cargoToml = rustBackend.resolve("Cargo.toml")

// The embedded Tomcat comes from the Spring Boot BOM; every org.apache.tomcat.embed module is lifted to the pinned version.
configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.apache.tomcat.embed") useVersion(libs.versions.tomcat.get())
    }
}

dependencies {
    implementation(project(":domain"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.jackson.databind)
    implementation(libs.bcprov)
    runtimeOnly(libs.postgresql)
    compileOnly(libs.postgresql)
    runtimeOnly(libs.mariadb)

    testImplementation(platform(libs.spring.boot.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.postgresql)
    testImplementation(libs.spring.test)
    testRuntimeOnly(libs.junit.launcher)
}

// The SQL files ship byte-for-byte (no filtering) plus an index, since a jar cannot list a classpath directory.
val migrationIndex = tasks.register("migrationIndex") {
    val out = layout.buildDirectory.dir("generated/migration-index")
    inputs.dir(migrationsDir)
    outputs.dir(out)
    doLast {
        val names = migrationsDir.listFiles { f -> f.isFile && f.name.endsWith(".sql") }!!.map { it.name }.sorted()
        val file = out.get().file("db/migrations/index.txt").asFile
        file.parentFile.mkdirs()
        file.writeText(names.joinToString("\n", postfix = "\n"))
    }
}

// The Rust workspace version (rust: env!("CARGO_PKG_VERSION")), which the ops status page reports as the release.
val pkgVersion = tasks.register("pkgVersion") {
    val out = layout.buildDirectory.dir("generated/pkg-version")
    inputs.file(cargoToml)
    outputs.dir(out)
    doLast {
        val text = cargoToml.readText()
        val section = text.substringAfter("[workspace.package]", "").substringBefore("\n[")
        val version = Regex("""(?m)^version\s*=\s*"([^"]+)"""").find(section)?.groupValues?.get(1)
            ?: throw GradleException("no [workspace.package] version in $cargoToml")
        val file = out.get().file("data/pkg-version.txt").asFile
        file.parentFile.mkdirs()
        file.writeText(version)
    }
}

tasks.processResources {
    from(migrationsDir) {
        include("*.sql")
        into("db/migrations")
    }
    from(migrationIndex)
    from(breachedPasswords) { into("data") }
    from(openapiSpec) { into("data") }
    from(pkgVersion)
}

tasks.test {
    // Unit tests compare the packaged copies with the source files.
    systemProperty("migrations.source", migrationsDir.absolutePath)
    systemProperty("openapi.source", openapiSpec.absolutePath)
    systemProperty("cargo.toml", cargoToml.absolutePath)
    // The route table test reads the Rust router source itself.
    systemProperty("rust.backend", rustBackend.absolutePath)
    inputs.dir(rustBackend.resolve("crates/api/src")).withPropertyName("rustApiSrc").optional()
    environment("TEST_DATABASE_URL", System.getenv("TEST_DATABASE_URL") ?: "")
}

tasks.bootJar {
    archiveFileName.set("api.jar")
    manifest { attributes("Implementation-Version" to appVersion) }
}

tasks.jar { enabled = false }
