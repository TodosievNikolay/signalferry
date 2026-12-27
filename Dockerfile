# The program is the same for every processor, so the CI builds it once for x86 and ARM
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN sh scripts/fetch-maven.sh && sh mvnw -B -ntp -q package -pl server -am -DskipTests -DskipITs \
    && java -Djarmode=tools -jar server/target/signalferry-server-*-exec.jar extract --destination /app --application-filename app.jar

# Runs the program once, and Java writes down what it has learned about it. That only helps the same kind of processor, so an
# image for another one starts without it and takes twice as long.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jre AS java
FROM --platform=$BUILDPLATFORM postgres:18 AS training
ARG BUILDARCH TARGETARCH
COPY --from=java /opt/java/openjdk /opt/java/openjdk
COPY --from=build /app /app
COPY scripts/train.sh /
RUN mkdir /trained && cd /trained && echo "-XX:MaxRAMPercentage=75 -XX:+UseCompactObjectHeaders" > java.options \
    && if [ "$BUILDARCH" = "$TARGETARCH" ]; then \
        bash /train.sh /trained/app.aot \
        && echo "-XX:AOTCache=app.aot -XX:+UnlockDiagnosticVMOptions -XX:ArchiveRelocationMode=0" >> java.options; \
    fi

# Nothing is run from here on, because that would need a computer with the processor of the image. So the user has no name.
FROM eclipse-temurin:25-jre
LABEL org.opencontainers.image.source=https://github.com/TodosievNikolay/signalferry
WORKDIR /app
COPY --from=build /app .
COPY --from=training /trained .
USER 10001:10001
EXPOSE 8086
ENTRYPOINT ["java", "@java.options", "-jar", "app.jar"]
