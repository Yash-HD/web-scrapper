# Stage 1: Build
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
# Download dependencies first (cached layer — only rebuilds when pom.xml changes)
RUN mvn dependency:go-offline -q
COPY src ./src
RUN mvn package -q -DskipTests

# Stage 2: Runtime
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar

# Default to API profile; overridden per-service in docker-compose.yml
ENV SPRING_PROFILES_ACTIVE=api

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
