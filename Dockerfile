FROM eclipse-temurin:17-jdk
WORKDIR /app
COPY . .
RUN rm -f *.jar
RUN sh -c 'URL="https://maven.org"; curl -fSL "$URL" -o sqlite.jar'
RUN javac KineticEngine.java
CMD ["java", "-cp", ".:sqlite.jar", "KineticEngine"]
