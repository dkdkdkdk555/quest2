# 멀티 스테이지 빌드 (PRD 9.1). 같은 이미지로 알림 서버(app1·app2)와 가짜 업체(fake-vendor 프로필)를 띄운다.

FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
# 의존성 레이어를 소스보다 먼저 받아 캐시한다
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew dependencies --no-daemon -q > /dev/null
COPY src src
RUN ./gradlew bootJar --no-daemon -x test

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/build/libs/notification-0.0.1-SNAPSHOT.jar app.jar
# exec 형식: java가 PID 1로 SIGTERM을 직접 받아 종료 처리(집기 중단 → 진행 중 발송 대기)를 한다 (Q7)
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
