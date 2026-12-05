# ---- build stage: compile and package the jar (tests run earlier in the pipeline) ----
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B -DskipTests package

# ---- run stage: small Java 21 runtime image ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system app && useradd --system --gid app app
COPY --from=build /app/target/*.jar app.jar
USER app
EXPOSE 8082 9090
ENTRYPOINT ["java", "-jar", "app.jar"]
