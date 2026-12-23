# base images pinned by digest; Dependabot (.github/dependabot.yml) opens PRs that bump them
FROM maven:3.9-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS builder
WORKDIR /build
COPY . .
RUN mvn -B -q clean package -DskipTests=true

FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
# the base image lags behind Ubuntu's updates (security and bug fixes), so install them here; docker.yml
# starts the image before it pushes it. pebble, a service manager that comes with the Ubuntu image, is not used
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get -y upgrade \
    && rm -rf /var/lib/apt/lists/* /usr/bin/pebble
WORKDIR /app
COPY --from=builder /build/engine/target/open-fhir-engine-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
