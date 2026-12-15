# One runtime image per TruckETA service. Build the jars first (the build also copies the OpenTelemetry agent to
# target/otel/), then let Compose build the images:
#   ./mvnw -B -ntp package -DskipTests
#   docker compose --profile apps up -d --build --wait
# MODULE is the service's folder: ingest-api, tracking-streams, notifier, tracking-api, history, travel-times
# or fleet-simulator.

FROM eclipse-temurin:25-jre AS extract
ARG MODULE
WORKDIR /build
COPY ${MODULE}/target/trucketa-${MODULE}-*.jar app.jar
# Dependencies, the loader and the application go into separate layers, so a code change rebuilds only the last.
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home trucketa
WORKDIR /app
# The OpenTelemetry agent and its settings (ADR 0019): the same layer in every service's image.
COPY target/otel/opentelemetry-javaagent.jar observability/otel-agent.properties otel/
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
USER 10001
ENV OTEL_JAVAAGENT_CONFIGURATION_FILE=/app/otel/otel-agent.properties
# Size the heap from the container's memory limit, leaving room for metaspace, threads, RocksDB and the agent.
ENV JAVA_TOOL_OPTIONS="-javaagent:/app/otel/opentelemetry-javaagent.jar -XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
