// Black-box HTTP contract suite. Knows nothing about either implementation: it only takes base URLs.
//   CONTRACT_BASE_URL       server under test (Rust or Java), e.g. http://127.0.0.1:8080
//   CONTRACT_REFERENCE_URL  optional second server; ParityTest then diffs the two response by response
//   CONTRACT_ALLOWED_ORIGIN optional origin that is in the server's ALLOWED_ORIGINS
//   CONTRACT_ADMIN_TOKEN    optional staff-admin bearer valid on both servers (adds the admin-only cases)
//   CONTRACT_DATABASE_URL   optional postgres:// URL of the server's database (both servers' when diffing). Adds the
//                           auth suites (the Rust integration tests, ported); they WIPE the account tables before
//                           each test, so point it only at a scratch database.
//   CONTRACT_JWT_SECRET     the servers' JWT_SECRET (the auth suites mint tokens as the Rust tests do)
//   CONTRACT_DATA_KEY       the servers\' DATA_KEY as hex (the booking suites seal dev cards; the uploads suite signs a file link)
//   CONTRACT_UPLOAD_DIR     optional, the servers' UPLOAD_DIR when readable here (compares stored and served files)
//   CONTRACT_PARITY_DUMP    optional path prefix: PartnerParityTest writes both transcripts there (<prefix>.reference.txt, .under-test.txt)
//   CONTRACT_HOST_JOBS_DIR  the server's HOST_JOBS_DIR (the host-jobs suite reads and empties its inbox, status, out)
//   CONTRACT_ANDROID_CERT / CONTRACT_APPLE_TEAM  the server's ANDROID_CERT_SHA256 and APPLE_TEAM_ID (app-links suite)
//   CONTRACT_SOAK           1 adds ExportSoakTest (200k payments, two concurrent 799-day exports; run the jar at -Xmx208m)
//   REPLAY_CORPUS, REPLAY_OVERRIDES, REPLAY_REPORT  the differential replay (ReplayTest; parity/replay/run.sh sets them)
//   STOP_IMAGES             rust=<image>,java=<image>: StopDrainTest runs docker stop against each (needs docker and CONTRACT_JWT_SECRET)
dependencies {
    testImplementation(platform(libs.spring.boot.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.jackson.databind)
    testImplementation(libs.postgresql)
    testImplementation(libs.bcprov)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    val base = System.getenv("CONTRACT_BASE_URL")
    val stopImages = System.getenv("STOP_IMAGES")
    onlyIf("CONTRACT_BASE_URL or STOP_IMAGES is set") { !base.isNullOrBlank() || !stopImages.isNullOrBlank() }
    listOf("CONTRACT_BASE_URL", "CONTRACT_REFERENCE_URL", "CONTRACT_ALLOWED_ORIGIN", "CONTRACT_ADMIN_TOKEN", "CONTRACT_DATABASE_URL", "CONTRACT_JWT_SECRET",
        "CONTRACT_DATA_KEY", "CONTRACT_UPLOAD_DIR", "CONTRACT_PARITY_DUMP", "CONTRACT_HOST_JOBS_DIR", "CONTRACT_ANDROID_CERT", "CONTRACT_APPLE_TEAM",
        "CONTRACT_INGEST_BUDGET", "CONTRACT_SOAK", "REPLAY_CORPUS", "REPLAY_OVERRIDES", "REPLAY_REPORT", "STOP_IMAGES").forEach { k ->
        System.getenv(k)?.let { environment(k, it) }
    }
    // The former-domain cases send their own Host header, which the JDK client refuses by default.
    systemProperty("jdk.httpclient.allowRestrictedHeaders", "host")
    // A server may close an idle keep-alive connection just as the client reuses it from the pool; the JDK then gets EOF
    // before any byte and retries GET on a fresh connection but fails a POST ("header parser received no bytes"). The
    // request never reached the server (nothing came back on that connection), so retrying any method is safe here.
    systemProperty("jdk.httpclient.enableAllMethodRetry", "true")
    // A server is external state: never serve a cached result.
    outputs.upToDateWhen { false }
}
