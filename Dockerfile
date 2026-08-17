# Multi-stage so the JDK and the Maven cache stay out of the shipped image.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /app

# POM first, so dependency download is cached separately from source changes.
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 \
    (command -v mvn >/dev/null || (apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/*)) \
    && mvn -q -B dependency:go-offline

COPY src/ src/
COPY config.properties ./
RUN --mount=type=cache,target=/root/.m2 mvn -q -B clean package -DskipTests

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/serp-miner.jar app.jar
COPY config.properties ./

# Render and Railway inject PORT; Main falls back to 8080 when it is unset.
ENV PORT=8080
EXPOSE 8080

# Free tiers are usually 512MB. The JVM's default heap sizing assumes it owns
# the machine, so cap it or the container gets OOM-killed mid-run.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70"
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
