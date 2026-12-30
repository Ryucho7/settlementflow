# 잠금 파일로 프런트엔드를 빌드한다. Gradle 단계에는 컴파일 결과만 전달한다.
FROM node:24-alpine AS ui
WORKDIR /console
COPY ui/package*.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY ui/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew build.gradle settings.gradle ./
COPY gradle/ gradle/
RUN chmod +x gradlew
COPY src/main/ src/main/
COPY --from=ui /console/dist ui/dist
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon bootJar -x buildUi

# DB 암호를 이미지에 넣지 않고 일반 사용자로 실행한다.
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
# 엑셀 생성 시 글꼴 정보 캐시는 컨테이너의 임시 쓰기 경로만 사용한다.
ENV XDG_CACHE_HOME=/tmp/font-cache
COPY --from=build /src/build/libs/settlementflow-*.jar app.jar
USER 10001:10001
ENTRYPOINT ["java","-Xmx512m","-jar","app.jar"]
