# ── Stage 1: Build ─────────────────────────────────────
FROM eclipse-temurin:21-jdk-alpine AS build

WORKDIR /app

# Copy gradle wrapper first
COPY gradlew .
COPY gradle gradle
RUN chmod +x gradlew

# Copy dependency files — Docker caches this layer
# Only re-downloads dependencies when build.gradle changes
COPY build.gradle settings.gradle ./

RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew dependencies --no-daemon

# Copy source and build
COPY src ./src

RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew bootJar --no-daemon -x test


# ── Stage 2: Runtime ───────────────────────────────────
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

RUN addgroup -S appgroup && adduser -S appuser -G appgroup

# copies as root — always has permission
COPY --from=build /app/build/libs/*.jar app.jar

# explicitly hands ownership to appuser
RUN chown appuser:appgroup app.jar

# switch to unprivileged user last
USER appuser

EXPOSE 8080

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]