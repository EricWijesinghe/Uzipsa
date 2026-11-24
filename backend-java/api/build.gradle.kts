plugins {
    alias(libs.plugins.spring.boot)
}

val appVersion = (findProperty("appVersion") as String?) ?: System.getenv("APP_VERSION") ?: "dev"
val migrationsDir = rootProject.file("../backend/migrations")

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.jackson.databind)
    runtimeOnly(libs.postgresql)
    compileOnly(libs.postgresql)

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

tasks.processResources {
    from(migrationsDir) {
        include("*.sql")
        into("db/migrations")
    }
    from(migrationIndex)
}

tasks.test {
    // Unit tests compare the packaged copies with the source files.
    systemProperty("migrations.source", migrationsDir.absolutePath)
    environment("TEST_DATABASE_URL", System.getenv("TEST_DATABASE_URL") ?: "")
}

tasks.bootJar {
    archiveFileName.set("api.jar")
    manifest { attributes("Implementation-Version" to appVersion) }
}

tasks.jar { enabled = false }
