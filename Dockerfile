FROM eclipse-temurin:17-jdk
WORKDIR /app
COPY . .
RUN curl -L https://maven.org -o slf4j-api-2.0.12.jar
RUN curl -L https://maven.org -o slf4j-nop-2.0.12.jar
RUN javac KineticEngine.java
CMD ["java", "-cp", ".:*", "KineticEngine"]
