# syntax=docker/dockerfile:1
# 机器 A：预约服务容器镜像（多阶段构建；构建上下文必须是仓库根目录）。
# 构建：docker compose --env-file .env -f deploy/compose.yml up -d --build
# 只构建镜像：docker build -f deploy/service.Dockerfile -t seatkeeper-service:local .

FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY . .
# 只构建 seatkeeper-service 及其依赖 seatkeeper-common，跳过测试。
RUN mvn -B -ntp -pl seatkeeper-service -am -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
ENV TZ=Asia/Shanghai
COPY --from=build /build/seatkeeper-service/target/seatkeeper-service-1.0.0-SNAPSHOT.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
