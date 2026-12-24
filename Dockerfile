# All images of this project. compose.yaml builds them; one alone: docker build --target ad-server .
# The tests do not run here but in "make check", which the pipeline runs before it builds the images. The images of
# others are named by their digest, too, so a build next year starts from the same ones. Dependabot proposes newer ones.

# The C++ parts. The same Ubuntu as below, so that the libraries they need are the same.
FROM ubuntu:26.04@sha256:a8417def3fc37c2d8cf513fe69ef871d415a45a27847779fae461c5047710edd AS native
RUN apt-get update \
    && apt-get install --yes --no-install-recommends cmake g++ ninja-build \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY native .
RUN cmake --preset release -G Ninja -DADNET_TESTS=OFF \
    && cmake --build --preset release \
    && install -D --strip --target-directory=/out \
        build/release/libadscore.so build/release/adtrain build/release/adstorm

FROM eclipse-temurin:25-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1 AS java
WORKDIR /build
COPY . .
RUN --mount=type=cache,id=adnet-maven,target=/root/.m2 \
    ./mvnw --batch-mode --no-transfer-progress package -Dmaven.test.skip=true \
        --projects ad-server,event-writer,campaign-service,visitor-sim --also-make
# Every program becomes a folder with its jar and lib/ next to it. Spring Boot packs its libraries into the jar.
RUN set -eu; \
    for program in ad-server event-writer visitor-sim; do \
        install -D --mode=644 $program/target/$program-*.jar /out/$program/$program.jar; \
        cp -r $program/target/lib /out/$program/lib; \
    done; \
    cp campaign-service/target/campaign-service-*.jar /tmp/campaign-service.jar; \
    java -Djarmode=tools -jar /tmp/campaign-service.jar extract --destination /out/campaign-service

FROM eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb AS runtime
# By this label scripts/cleanup.sh knows the images of this project.
LABEL dev.tkachuk.project=ad-network
# The owner of /models becomes the owner of the volume that is mounted there.
RUN useradd --uid 10001 --user-group --no-create-home adnet \
    && install --directory --owner=adnet --group=adnet /models
COPY --chmod=755 deploy/healthcheck.sh /usr/local/bin/healthcheck
WORKDIR /app
USER 10001:10001

FROM runtime AS ad-server
COPY --from=native /out/libadscore.so /app/
COPY --from=java /out/ad-server /app/
ENV ADSERVER_SCORER_LIBRARY=/app/libadscore.so
# The JVM's own choice of a garbage collector is good enough: with ZGC no page waited less, and it took 200 MB more.
# Kafka's compression uses Unsafe, and Java 25 would complain about that in the log.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=40", "-XX:+ExitOnOutOfMemoryError", \
    "--sun-misc-unsafe-memory-access=allow", "-jar", "ad-server.jar"]

FROM runtime AS event-writer
COPY --from=java /out/event-writer /app/
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", \
    "--sun-misc-unsafe-memory-access=allow", "-jar", "event-writer.jar"]

FROM runtime AS campaign-service
COPY --from=java /out/campaign-service /app/
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-jar", "campaign-service.jar"]

FROM runtime AS visitor-sim
COPY --from=java /out/visitor-sim /app/
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-jar", "visitor-sim.jar"]

# The programs in C++ that somebody starts by hand: adtrain and adstorm.
FROM runtime AS tools
COPY --from=native /out/adtrain /out/adstorm /usr/local/bin/
