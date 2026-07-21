FROM eclipse-temurin:21-jdk-alpine AS build

WORKDIR /app

# Copy gradle wrapper first
COPY gradlew .
COPY gradle gradle
RUN chmod +x gradlew

# Copy dependency files — Docker caches this layer
# Only re-downloads dependencies when build.gradle changes
COPY build.gradle settings.gradle gradle.properties ./

RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew dependencies --no-daemon --quiet 2>/dev/null || true

# Copy source and build
COPY src ./src

RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew bootJar --no-daemon -x test

# ── Runtime stage — only the JAR, nothing else ───────────────────────
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

RUN addgroup -S appgroup && adduser -S appuser -G appgroup
USER appuser

COPY --from=build /app/build/libs/*.jar app.jar

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
  CMD wget -q --spider http://localhost:8081/actuator/health || exit 1

ENTRYPOINT ["java", \
  "-XX:+UseContainerSupport", \
  "-XX:MaxRAMPercentage=75.0", \
  "-Djava.security.egd=file:/dev/./urandom", \
  "-jar", "app.jar"]
