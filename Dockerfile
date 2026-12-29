# Stage 1: build the JAR
# The image brings its own Maven, so the build does not depend on the developer's machine
FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /app
COPY pom.xml .
COPY src ./src
# Tests run in CI, not in the image build
RUN mvn clean package -DskipTests

# Stage 2: run it with only a JRE
# Alpine keeps the image small and leaves less to attack
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Do not run as root
RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring

# Copy only the JAR from stage 1
COPY --from=builder /app/target/*.jar app.jar

# Respect the container's memory limit
ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-jar", "app.jar"]