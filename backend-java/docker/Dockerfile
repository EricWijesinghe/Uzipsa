# Java API image. Build context = repository root (the build reads backend/migrations, the breached-password list, the spec and Cargo.toml read-only):
#   docker build -f backend-java/docker/Dockerfile --build-arg APP_VERSION=1.2.3 -t malkkeum-api-java:dev .
# Same runtime contract as backend/Dockerfile: Debian trixie-slim, uid 10001 `app`, /usr/local/bin/api, /data/uploads,
# sh/tar/du present (install.sh overrides the entrypoint with them), same healthcheck, port and env defaults.
# The 21-jdk-noble index, not 21.0.13.1_2-jdk-noble: that hotfix tag has no linux/arm64 image (arm64 gets 21.0.13_9).
# The jar is the same on every CPU, so Gradle runs once on the builder's own platform (no QEMU in a multi-arch release
# build); only jlink runs per target platform, in the jre stage below.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble@sha256:dc333cdac241f073941f043792f2a2f9b790bfe7cd98ef2843c08880986708de AS build
WORKDIR /src
COPY backend/migrations backend/migrations
COPY backend/crates/api/src/data/breached_passwords.txt backend/crates/api/src/data/breached_passwords.txt
COPY backend/crates/api/openapi.json backend/crates/api/openapi.json
COPY backend/Cargo.toml backend/Cargo.toml
COPY backend-java backend-java
ARG APP_VERSION=dev
# Release images build with no cache, so every dependency is fetched again, and Maven Central answers shared CI
# addresses with 429 (Too Many Requests); five spaced attempts were not enough. The init script asks Google's Central
# mirror first (central-mirror.init.gradle.kts). Up to 5 attempts stay for other network errors: what an attempt
# downloaded stays in ~/.gradle, so each one fetches only what is still missing.
COPY backend-java/docker/central-mirror.init.gradle.kts /root/.gradle/init.d/central-mirror.init.gradle.kts
RUN cd backend-java && for i in 1 2 3 4 5; do \
      ./gradlew --no-daemon -q -PappVersion="$APP_VERSION" :api:bootJar && exit 0; \
      echo "gradle attempt $i failed; retrying in $((i * 30)) s"; sleep $((i * 30)); \
    done; exit 1

FROM eclipse-temurin:21-jdk-noble@sha256:dc333cdac241f073941f043792f2a2f9b790bfe7cd98ef2843c08880986708de AS jre
# A trimmed runtime: smaller scan surface than a full JRE. The module list is what Spring MVC, Tomcat, Hikari and pgjdbc load.
RUN jlink --add-modules java.base,java.compiler,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.security.jgss,java.sql,java.xml,jdk.crypto.ec,jdk.unsupported,jdk.zipfs \
      --strip-debug --no-man-pages --no-header-files --compress=zip-6 --output /jre

FROM debian:trixie-slim@sha256:a72b4433de1cf7d6bae0c4cee74d0547f58601a643b3375f070c51600d63b6b2
# Changes every CI run, so the upgrade below never comes from the layer cache (cached layers kept fixed CVEs).
ARG SECURITY_REFRESH
RUN apt-get update && apt-get upgrade -y && apt-get install -y --no-install-recommends ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --no-create-home --shell /usr/sbin/nologin --uid 10001 app \
 && mkdir -p /data/uploads && chown app /data/uploads
COPY --from=jre /jre /opt/java
COPY --from=build /src/backend-java/api/build/libs/api.jar /opt/api/api.jar
COPY --chmod=0755 backend-java/docker/api /usr/local/bin/api
ARG APP_VERSION=dev
LABEL org.opencontainers.image.source=https://github.com/EricWijesinghe/Uzipsa org.opencontainers.image.version=$APP_VERSION
USER app
# 00-plan.md §9.1 starting budget for the unchanged 512 MB mem_limit; -XX:-UsePerfData because the root FS is read-only.
# G1, not §9.1's SerialGC or the ParallelGC used before: same RSS in the soak (max 418-423 MiB), but the old generation
# is collected concurrently. With 1,000 sockets the live heap is ~100 MiB, so every full GC of the other two took
# 100-580 ms (ParallelGC: one every 5-7 minutes, on 2 CPUs and on 1). G1: no full GC in 2 h on 2 CPUs or 1 h on 1 vCPU,
# max pause 47 ms. MaxGCPauseMillis=50 keeps young pauses short; G1ReservePercent=20 (default 10) leaves room for the
# burst when 1,000 sockets expire together (at 10, one evacuation failure and a 145 ms full GC in 45 minutes).
# Heap = 40.625% of the container's memory limit, initial = maximum: 208 MiB under the 512 MB mem_limit (the soaked
# size), and it follows the limit when an owner raises it (1 GB: 416 MiB) without editing these flags. Initial = maximum
# because the heap is fully used within minutes anyway, and growing it caused promotion-failure full GCs at startup.
# Without a memory limit the JVM takes the percentage of the host's RAM, so always run it with one (compose sets 512m).
# SweeperThreshold 50 (JDK default 15, % of the code cache): with the default, every 7 MiB of new JIT code forced a
# collection to unload compiled code. docs/soak-and-performance.md.
# ExitOnOutOfMemoryError: an out-of-memory error can hit any thread (a payment, the ledger, a job), so the process exits
# and the container restarts instead of running on half-broken.
ENV BIND_ADDR=0.0.0.0:8080 UPLOAD_DIR=/data/uploads MALLOC_ARENA_MAX=2 \
    JVM_OPTS="-XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:G1ReservePercent=20 -XX:InitialRAMPercentage=40.625 -XX:MaxRAMPercentage=40.625 -XX:SweeperThreshold=50 -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:MaxDirectMemorySize=32m -Xss512k -XX:+ExitOnOutOfMemoryError -XX:-UsePerfData -Duser.timezone=UTC"
EXPOSE 8080
HEALTHCHECK --interval=15s --retries=10 --start-period=20s CMD ["api", "--ready"]
CMD ["api"]
