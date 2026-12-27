# The program is the same for every processor, so the CI builds it once for x86 and ARM
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN sh scripts/fetch-maven.sh && sh mvnw -B -ntp -q package -pl server -am -DskipTests -DskipITs

# Nothing is run from here on, because that would need a computer with the processor of the image. So the user has no name.
FROM eclipse-temurin:25-jre
LABEL org.opencontainers.image.source=https://github.com/TodosievNikolay/signalferry
WORKDIR /app
COPY --from=build /src/server/target/signalferry-server-*-exec.jar app.jar
USER 10001:10001
EXPOSE 8086
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
