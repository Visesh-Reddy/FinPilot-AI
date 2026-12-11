FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY src/ .
RUN javac -encoding UTF-8 -d /classes JsonString.java FinPilot.java

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /classes/ ./build/
COPY web/ ./web/
RUN groupadd --system finpilot && useradd --system --gid finpilot finpilot \
    && mkdir /app/data && chown finpilot:finpilot /app/data
USER finpilot
ENV FINPILOT_HOST=0.0.0.0
EXPOSE 8080
CMD ["java", "-cp", "build", "FinPilot"]

