# =============================================================================
# Stage 1: Build Spring Boot Fat JAR with JDK 21
# =============================================================================
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw dependency:go-offline -B

COPY src src
RUN ./mvnw package -DskipTests -B

# =============================================================================
# Stage 2: Minimal Non-Root JRE 21 Runtime
# =============================================================================
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache curl \
    && addgroup -S tomato \
    && adduser -S tomato -G tomato

WORKDIR /app

COPY --from=builder /workspace/target/tomato-live-*.jar /app/app.jar
RUN chown tomato:tomato /app/app.jar

USER tomato

EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=45s --retries=5 \
    CMD curl -fsS http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
