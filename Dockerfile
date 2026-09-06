FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY src ./src
RUN mkdir -p build/classes \
    && find src/main/java -name '*.java' -print > build/sources.txt \
    && javac --release 21 --add-modules jdk.httpserver -Xlint:all -Werror \
         -d build/classes @build/sources.txt \
    && cp -R src/main/resources/. build/classes/ \
    && jar --create --file build/campusindex.jar \
         --main-class edu.illinois.campusindex.Main -C build/classes .

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/build/campusindex.jar /app/campusindex.jar
COPY benchmarks/latest.json /app/benchmarks/latest.json
COPY LICENSE /app/LICENSE
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "--add-modules", "jdk.httpserver", "-jar", "/app/campusindex.jar"]
CMD ["serve", "--bind", "0.0.0.0", "--port", "8080", "--benchmark", "/app/benchmarks/latest.json"]
