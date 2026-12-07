FROM bellsoft/liberica-openjre-alpine:27-36
WORKDIR /app
COPY build/libs/ubelluris-*-all.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]