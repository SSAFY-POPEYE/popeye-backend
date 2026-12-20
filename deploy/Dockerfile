# syntax=docker/dockerfile:1
# One image definition for both runnable apps: build with --build-arg APP=core-app or APP=queue-app.

FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon --version
COPY auth-common auth-common
COPY core-app core-app
COPY queue-app queue-app
ARG APP
RUN test "$APP" = core-app -o "$APP" = queue-app \
    && ./gradlew --no-daemon ":${APP}:bootJar" \
    && cp "${APP}/build/libs/${APP}-0.0.1-SNAPSHOT.jar" /app.jar

FROM eclipse-temurin:21-jre
# Fixed IDs so key files on the host can be granted to this user only (chown 10001).
RUN groupadd --system --gid 10001 popeye \
    && useradd --system --uid 10001 --gid popeye --no-create-home --shell /usr/sbin/nologin popeye
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
