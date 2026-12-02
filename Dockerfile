# One image for all three roles; the Spring profile picks the role at runtime.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/live-match-aggregator.jar app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
