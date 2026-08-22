# Multi-stage build (Phase P4, prod-readiness-plan.md): Maven build in a container, slim JRE
# runtime. The app image is built by CI or on the VM; datastores come from deploy/docker-compose.prod.yml.

FROM maven:3.9-eclipse-temurin-26 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:26-jre
# Non-root: the app needs no privileges, only its port.
RUN useradd --system --create-home meridian
USER meridian
WORKDIR /app
COPY --from=build /build/target/meridian-0.0.1-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
