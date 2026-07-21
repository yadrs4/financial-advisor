FROM eclipse-temurin:21-jdk-alpine

WORKDIR /app

COPY . .

RUN chmod +x gradlew
RUN ./gradlew clean bootJar -x test --no-daemon

RUN JAR_FILE=$(find build/libs -type f -name "*.jar" ! -name "*plain.jar" | head -n 1) && \
    echo "Using JAR: $JAR_FILE" && \
    cp "$JAR_FILE" app.jar

EXPOSE 8080

CMD ["java", "-jar", "app.jar"]

