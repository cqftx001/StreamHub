# Build the executable jar first: mvn -B -pl streamhub-transcoder -am package
FROM mwader/static-ffmpeg:7.1.1 AS ffmpeg
FROM eclipse-temurin:21-jre
COPY --from=ffmpeg /ffmpeg /usr/local/bin/ffmpeg
COPY --from=ffmpeg /ffprobe /usr/local/bin/ffprobe
WORKDIR /app
COPY target/streamhub-transcoder-*.jar app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "app.jar"]
