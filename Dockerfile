FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY lib ./lib
COPY src ./src
RUN mkdir bin && javac -encoding UTF-8 -cp "lib/*" -d bin src/MumoServer.java

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/bin ./bin
COPY --from=build /app/lib ./lib
COPY public ./public
ENV JAVA_TOOL_OPTIONS="-Xmx300m -XX:+UseSerialGC -Dfile.encoding=UTF-8"
CMD ["java", "-cp", "bin:lib/*", "MumoServer"]