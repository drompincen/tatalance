# Cloud Run image for Tatalance (Objective 1 in drom-plans/tatalance-objectives.md).
# Build: docker build -t tatalance .
# Run locally against a real Mongo: docker run -p 8080:8080 -e SPRING_DATA_MONGODB_URI=... tatalance

FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY backend/pom.xml backend/pom.xml
# -P-dev drops the embedded Flapdoodle Mongo from the runtime JAR.
RUN mvn -f backend/pom.xml -B -q -P-dev dependency:go-offline
COPY backend/src backend/src
RUN mvn -f backend/pom.xml -B -q -P-dev -DskipTests package \
 && cp backend/target/tatalance-*.jar /app.jar

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
COPY --from=build /app.jar /app/app.jar
# Cloud Run injects PORT (application.yml reads ${PORT:8080}).
ENV SPRING_PROFILES_ACTIVE=prod \
    APP_DB_TYPE=atlas \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
