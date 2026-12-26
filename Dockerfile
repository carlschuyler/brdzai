# The brdzai server and its web page. Build context: the repo root.
# Stage 1: the web page (on the build machine's own platform: the output is plain files)
FROM --platform=$BUILDPLATFORM node:26-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-fund --no-audit --loglevel=error
COPY web ./
RUN npm run build

# Stage 2: the server (on the build machine's own platform: the output is JVM bytecode, so no emulation needed)
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS builder
WORKDIR /src/server
COPY server/gradlew ./
COPY server/gradle gradle
COPY server/buildSrc buildSrc
COPY server/settings.gradle.kts ./
COPY server/wire wire
COPY server/core core
COPY server/search search
COPY server/sources sources
COPY server/assist assist
COPY server/app app
COPY server/importer importer
COPY server/cli cli
RUN ./gradlew --no-daemon -q :app:installDist -x test

# Stage 3: runtime
FROM eclipse-temurin:21-jre-alpine
ARG BRDZAI_VERSION=dev
ENV BRDZAI_VERSION=${BRDZAI_VERSION}
WORKDIR /app
RUN adduser -D -s /bin/sh appuser
COPY --from=builder /src/server/app/build/install/brdzai-server ./
COPY --from=web /src/web/dist ./web
ENV BRDZAI_WEB_ROOT=/app/web
# The search index is built in memory at startup; let the heap use most of the container.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
ENV BRDZAI_PORT=8080
USER appuser
EXPOSE 8080
ENTRYPOINT ["/app/bin/brdzai-server"]
