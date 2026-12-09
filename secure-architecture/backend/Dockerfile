# Stage 1: Build Ktor distribution using pinned Gradle wrapper on JDK 17
FROM gradle:8.12-jdk17 AS builder
WORKDIR /workspace

COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew

# db/ is included in sourceSets.main.resources so schema.sql is packaged into the JAR
COPY db ./db
COPY src ./src

RUN ./gradlew installDist --no-daemon

# Stage 2: Minimal non-root JRE 17 runtime
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# Install curl for container healthcheck and create non-root system user `qlpt`
RUN apk add --no-cache curl \
    && addgroup -S qlpt \
    && adduser -S -G qlpt qlpt

COPY --from=builder --chown=qlpt:qlpt /workspace/build/install/qlpt-backend /app

USER qlpt
EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=6 \
    CMD curl -fsS http://127.0.0.1:8080/health | grep -q '"UP"' || exit 1

ENTRYPOINT ["/app/bin/qlpt-backend"]
