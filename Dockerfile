# syntax=docker/dockerfile:1
# One artifact, two roles (09 §5): the same image runs the API, the workers and the
# --ledger.command=migrate job; SPRING_PROFILES_ACTIVE picks the role.

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon :ledger-app:bootJar -x test

FROM eclipse-temurin:25-jre
RUN groupadd --system ledger && useradd --system --gid ledger --home /app ledger
WORKDIR /app
COPY --from=build /src/ledger-app/build/libs/ledger.jar /app/ledger.jar
USER ledger
EXPOSE 5001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/ledger.jar"]
