# Build context: the FX3_PHOTO_STUDIO project root (the backend shares the :ai-core module).
#   docker build -f backend/Dockerfile -t fx3-ai-backend .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY ai-core ./ai-core
COPY backend ./backend
# Only the JVM modules are needed; stub the Android modules out of the settings file.
RUN printf 'pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\ndependencyResolutionManagement { repositories { google(); mavenCentral() } }\nrootProject.name = "FX3PhotoStudio"\ninclude(":ai-core", ":backend")\n' > settings.gradle.kts \
 && ./gradlew --no-daemon :backend:installDist -x test

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 fx3 && mkdir -p /data && chown fx3 /data
COPY --from=build /src/backend/build/install/fx3-ai-backend /opt/fx3-ai-backend
USER fx3
ENV FX3_PORT=8080 FX3_USAGE_FILE=/data/usage.jsonl
EXPOSE 8080
HEALTHCHECK CMD ["sh", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 || exit 1"]
ENTRYPOINT ["/opt/fx3-ai-backend/bin/fx3-ai-backend"]
