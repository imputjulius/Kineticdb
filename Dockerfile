FROM eclipse-temurin:17-jdk
RUN apt-get update && apt-get install -y maven
WORKDIR /app
COPY . .
RUN mvn dependency:copy -Dartifact=org.xerial:sqlite-jdbc:3.36.0.3 -DoutputDirectory=.
RUN javac KineticEngine.java
CMD ["java", "-cp", ".:sqlite-jdbc-3.36.0.3.jar", "KineticEngine"]
