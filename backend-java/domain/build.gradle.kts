// Pure business rules, mirrors backend/crates/domain. No Spring, no I/O; Jackson only for the serde-shaped JSON annotations.
// -PrustBackend=<dir> reads the goldens from the reference tree, as the api build does.
val rustDomain = rootProject.file(((findProperty("rustBackend") as String?) ?: "../backend") + "/crates/domain")

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.jackson.databind)

    testImplementation(platform(libs.spring.boot.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    // The tax CSV goldens are read in place from the Rust crate.
    systemProperty("domain.golden", rustDomain.resolve("tests/golden").absolutePath)
    // The vendored cancel_policy_default.json is checked byte-for-byte against the Rust crate's copy.
    systemProperty("domain.rustSrc", rustDomain.resolve("src").absolutePath)
}
