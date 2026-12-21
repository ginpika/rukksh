# All-in-one 镜像，从仓库根目录构建。Spring Boot 同时提供网页和 API。
FROM node:22-alpine AS frontend
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
COPY branding.json /build/branding.json
RUN npm run build

FROM eclipse-temurin:21-jre-noble AS sandbox-build
WORKDIR /build
COPY backend/native/local-sandbox.c ./local-sandbox.c
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev linux-libc-dev libseccomp-dev \
    && cc -O2 -Wall -Wextra /build/local-sandbox.c -o /build/rukksh-local-sandbox -lseccomp \
    && rm -rf /var/lib/apt/lists/*

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# branding.json 放在 /build，pom 的 resources 会以 ${project.basedir}/.. 引用到它
COPY branding.json ./
COPY backend/pom.xml ./backend/
WORKDIR /build/backend
RUN mvn -B -q dependency:go-offline
COPY desktop/chrome-extension /build/desktop/chrome-extension
COPY backend/src ./src
RUN mvn -B -q -DskipTests package
RUN mvn -B -q dependency:copy-dependencies -DincludeGroupIds=com.microsoft.playwright,com.google.code.gson -DoutputDirectory=target/browser-runtime

# 运行：仅需 JRE（glibc 基础镜像，兼容 sqlite-jdbc 原生库）
FROM eclipse-temurin:21-jre-noble
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends git ca-certificates libseccomp2 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /build/backend/target/browser-runtime/ /tmp/playwright/
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright
RUN java -cp "/tmp/playwright/*" com.microsoft.playwright.CLI install --with-deps chromium \
    && rm -rf /tmp/playwright \
    && useradd --create-home --uid 10001 rukksh \
    && mkdir -p /data \
    && chown -R rukksh:rukksh /app /data /ms-playwright
COPY --from=build --chown=rukksh:rukksh /build/backend/target/*.jar app.jar
COPY --from=sandbox-build /build/rukksh-local-sandbox /usr/local/bin/rukksh-local-sandbox
COPY --from=frontend /build/frontend/dist/ /app/web/
USER rukksh

# 数据统一落盘到 /data（SQLite 库 + markdown 文章目录），由 compose 卷挂载持久化
ENV SPRING_WEB_RESOURCES_STATIC_LOCATIONS=file:/app/web/ \
    RUKKSH_DB_PATH=/data/rukksh.db \
    RUKKSH_DEFAULT_DATA_DIR=/data

EXPOSE 18081
VOLUME ["/data"]
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
