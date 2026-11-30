FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
COPY src src
RUN javac --release 17 -d classes src/*.java
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/classes classes
COPY web web
RUN chmod 0755 web && chmod 0644 web/*
USER 10001
ENV BIND_HOST=0.0.0.0
EXPOSE 8080
ENTRYPOINT ["java","-cp","classes","Gateway"]
