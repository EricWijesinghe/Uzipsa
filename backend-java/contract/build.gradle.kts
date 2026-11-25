// Black-box HTTP contract suite. Knows nothing about either implementation: it only takes base URLs.
//   CONTRACT_BASE_URL       server under test (Rust or Java), e.g. http://127.0.0.1:8080
//   CONTRACT_REFERENCE_URL  optional second server; ParityTest then diffs the two response by response
//   CONTRACT_ALLOWED_ORIGIN optional origin that is in the server's ALLOWED_ORIGINS
//   CONTRACT_ADMIN_TOKEN    optional staff-admin bearer valid on both servers (adds the admin-only cases)
dependencies {
    testImplementation(platform(libs.spring.boot.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.jackson.databind)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    val base = System.getenv("CONTRACT_BASE_URL")
    onlyIf("CONTRACT_BASE_URL is set") { !base.isNullOrBlank() }
    listOf("CONTRACT_BASE_URL", "CONTRACT_REFERENCE_URL", "CONTRACT_ALLOWED_ORIGIN", "CONTRACT_ADMIN_TOKEN").forEach { k ->
        System.getenv(k)?.let { environment(k, it) }
    }
    // The former-domain cases send their own Host header, which the JDK client refuses by default.
    systemProperty("jdk.httpclient.allowRestrictedHeaders", "host")
    // A server is external state: never serve a cached result.
    outputs.upToDateWhen { false }
}
