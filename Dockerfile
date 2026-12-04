# Build stage
FROM maven:3.9-eclipse-temurin-21 AS build
RUN useradd -m myuser
WORKDIR /usr/src/app/
RUN chown myuser:myuser /usr/src/app/
USER myuser

# The directory backend is not in any public repository: install it into
# myuser's local Maven repository before resolving the rest.
COPY --chown=myuser directory-backend-0.1.0-SNAPSHOT.pom directory-backend-0.1.0-SNAPSHOT.jar /tmp/
RUN mvn -q install:install-file \
      -Dfile=/tmp/directory-backend-0.1.0-SNAPSHOT.jar \
      -DpomFile=/tmp/directory-backend-0.1.0-SNAPSHOT.pom

# Cache dependencies; this layer is reused until pom.xml changes
COPY --chown=myuser pom.xml ./
RUN mvn dependency:go-offline -Pproduction

COPY --chown=myuser:myuser src src
COPY --chown=myuser:myuser frontend frontend
COPY --chown=myuser package.json ./
RUN mvn clean package -DskipTests -Pproduction

# Run stage
FROM eclipse-temurin:21-jre-alpine
RUN adduser -D myuser
COPY --from=build /usr/src/app/target/*.jar /usr/app/app.jar
USER myuser
EXPOSE 8080
CMD ["java", "-jar", "/usr/app/app.jar"]
