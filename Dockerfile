# syntax=docker/dockerfile:1
# One artifact, two roles (09 §5): the same image runs the API, the workers and the
# --ledger.command=migrate job; SPRING_PROFILES_ACTIVE picks the role.

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon :ledger-app:bootJar -x test

FROM eclipse-temurin:25-jre
# pg_dump 18 for GET /backup and /backup-s3 (08 §9), from the PostgreSQL (PGDG) apt repository.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl \
    && install -d /usr/share/postgresql-common/pgdg \
    && curl -fsSL -o /usr/share/postgresql-common/pgdg/apt.postgresql.org.asc \
        https://www.postgresql.org/media/keys/ACCC4CF8.asc \
    && . /etc/os-release \
    && echo "deb [signed-by=/usr/share/postgresql-common/pgdg/apt.postgresql.org.asc] https://apt.postgresql.org/pub/repos/apt ${VERSION_CODENAME}-pgdg main" \
        > /etc/apt/sources.list.d/pgdg.list \
    && apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client-18 \
    && apt-get purge -y curl && apt-get autoremove -y \
    && rm -rf /var/lib/apt/lists/* \
    && ln -sf /usr/lib/postgresql/18/bin/pg_dump /usr/local/bin/pg_dump \
    && pg_dump --version | grep -q ' 18\.'
RUN groupadd --system ledger && useradd --system --gid ledger --home /app ledger \
    && install -d -m 700 -o ledger -g ledger /var/lib/ledger/backups
WORKDIR /app
COPY --from=build /src/ledger-app/build/libs/ledger.jar /app/ledger.jar
USER ledger
EXPOSE 5001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/ledger.jar"]
