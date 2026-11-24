// Pure business rules, mirrors backend/crates/domain. No Spring, no I/O; Jackson only for the serde-shaped JSON annotations.
val rustDomain = rootProject.file("../backend/crates/domain")

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.jackson.databind)

    testImplementation(platform(libs.spring.boot.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

// The built-in cancel policy ships byte-for-byte from the Rust crate (scripts/build_legal.py reads the same file).
tasks.processResources {
    from(rustDomain.resolve("src")) {
        include("cancel_policy_default.json")
        into("malkkeum/domain/cancelpolicy")
    }
}

tasks.test {
    // The tax CSV goldens are read in place from the Rust crate.
    systemProperty("domain.golden", rustDomain.resolve("tests/golden").absolutePath)
}
