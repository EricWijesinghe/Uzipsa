# Java API image. Build context = repository root (the build reads backend/migrations, the breached-password list, the spec and Cargo.toml read-only):
#   docker build -f backend-java/docker/Dockerfile --build-arg APP_VERSION=1.2.3 -t malkkeum-api-java:dev .
# Same runtime contract as backend/Dockerfile: Debian trixie-slim, uid 10001 `app`, /usr/local/bin/api, /data/uploads,
# sh/tar/du present (install.sh overrides the entrypoint with them), same healthcheck, port and env defaults.
FROM eclipse-temurin:21.0.13.1_2-jdk-noble@sha256:4dea56dcfa1a89832caf1ffe082c49b3878388df3ce97b7f0a49f9c4372b718c AS build
WORKDIR /src
COPY backend/migrations backend/migrations
COPY backend/crates/api/src/data/breached_passwords.txt backend/crates/api/src/data/breached_passwords.txt
COPY backend/crates/api/openapi.json backend/crates/api/openapi.json
COPY backend/Cargo.toml backend/Cargo.toml
COPY backend-java backend-java
ARG APP_VERSION=dev
RUN cd backend-java && ./gradlew --no-daemon -q -PappVersion="$APP_VERSION" :api:bootJar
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
COPY --from=build /jre /opt/java
COPY --from=build /src/backend-java/api/build/libs/api.jar /opt/api/api.jar
COPY --chmod=0755 backend-java/docker/api /usr/local/bin/api
ARG APP_VERSION=dev
LABEL org.opencontainers.image.source=https://github.com/EricWijesinghe/Dahae-install org.opencontainers.image.version=$APP_VERSION
USER app
# 00-plan.md §9.1 starting budget for the unchanged 512 MB mem_limit; -XX:-UsePerfData because the root FS is read-only.
# ParallelGC, not §9.1's SerialGC: same RSS in the soak, but its full GCs stay under 100 ms (SerialGC's took 100-150 ms
# at ~100 MiB live with 1,000 sockets); on one CPU it runs one GC thread, like SerialGC.
# -Xms = -Xmx: the heap is fully used within minutes anyway, and growing it caused promotion-failure full GCs at startup.
# SweeperThreshold 50 (JDK default 15, % of the code cache): compiled code is unloaded only in a full GC, and with the
# default every 7 MiB of new JIT code forced one. docs/soak-and-performance.md.
# ExitOnOutOfMemoryError: an out-of-memory error can hit any thread (a payment, the ledger, a job), so the process exits
# and the container restarts instead of running on half-broken.
ENV BIND_ADDR=0.0.0.0:8080 UPLOAD_DIR=/data/uploads MALLOC_ARENA_MAX=2 \
    JVM_OPTS="-XX:+UseParallelGC -Xms208m -Xmx208m -XX:SweeperThreshold=50 -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:MaxDirectMemorySize=32m -Xss512k -XX:+ExitOnOutOfMemoryError -XX:-UsePerfData -Duser.timezone=UTC"
EXPOSE 8080
HEALTHCHECK --interval=15s --retries=10 --start-period=20s CMD ["api", "--ready"]
CMD ["api"]
