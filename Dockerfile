FROM eclipse-temurin:17-jdk
WORKDIR /app
COPY . .
RUN javac KineticEngine.java
CMD ["java", "-cp", ".:*", "KineticEngine"]