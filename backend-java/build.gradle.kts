subprojects {
    apply(plugin = "java")

    extensions.configure<JavaPluginExtension> {
        toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(21)
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror", "-parameters"))
    }

    repositories { mavenCentral() }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // The test JVMs share the 32 GB box with builds and two servers: a fixed cap, not Gradle's default (1/4 of RAM).
        maxHeapSize = "768m"
        systemProperty("user.timezone", "UTC")
        testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }
}
