FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN sh mvnw -B -ntp -q package -pl signature,server -DskipTests -DskipITs

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 signalferry
WORKDIR /app
COPY --from=build /src/server/target/signalferry-server-*-exec.jar app.jar
USER signalferry
EXPOSE 8086
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
