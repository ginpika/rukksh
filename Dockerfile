# All-in-one 镜像，从仓库根目录构建。Spring Boot 同时提供网页和 API。
FROM node:22-alpine AS frontend
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN set -eux; \
    for attempt in 1 2 3; do \
      npm ci --no-audit --no-fund --fetch-retries=5 --fetch-retry-mintimeout=10000 --fetch-retry-maxtimeout=60000 && break; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep $((attempt * 10)); \
    done
COPY frontend/ ./
COPY branding.json /build/branding.json
RUN npm run build

FROM eclipse-temurin:21-jre-noble AS sandbox-build
WORKDIR /build
COPY backend/native/local-sandbox.c ./local-sandbox.c
RUN set -eux; \
    apt-get -o Acquire::Retries=5 -o Acquire::http::Timeout=30 update; \
    DEBIAN_FRONTEND=noninteractive apt-get -o Acquire::Retries=5 -o Acquire::http::Timeout=30 install -y --no-install-recommends \
      gcc libc6-dev linux-libc-dev libseccomp-dev; \
    cc -O2 -Wall -Wextra /build/local-sandbox.c -o /build/rukksh-local-sandbox -lseccomp; \
    rm -rf /var/lib/apt/lists/*

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# branding.json 放在 /build，pom 的 resources 会以 ${project.basedir}/.. 引用到它
COPY branding.json ./
COPY backend/pom.xml ./backend/
WORKDIR /build/backend
RUN set -eux; \
    for attempt in 1 2 3; do \
      mvn -B -q -Daether.connector.http.retryHandler.count=5 -Daether.connector.http.connectionMaxTtl=120 dependency:go-offline \
        && mvn -B -q -Daether.connector.http.retryHandler.count=5 -Daether.connector.http.connectionMaxTtl=120 dependency:copy-dependencies \
          -DincludeGroupIds=com.microsoft.playwright,com.google.code.gson \
          -DoutputDirectory=/build/browser-runtime \
        && break; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep $((attempt * 10)); \
    done
COPY desktop/chrome-extension /build/desktop/chrome-extension
COPY backend/src ./src
RUN mvn -B -q -Daether.connector.http.retryHandler.count=5 -DskipTests package

# 运行：仅需 JRE（glibc 基础镜像，兼容 sqlite-jdbc 原生库）
FROM eclipse-temurin:21-jre-noble
WORKDIR /app
RUN set -eux; \
    printf 'Acquire::Retries "5";\nAcquire::http::Timeout "30";\nAcquire::https::Timeout "30";\n' > /etc/apt/apt.conf.d/80-retries; \
    apt-get update; \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends git ca-certificates libseccomp2; \
    rm -rf /var/lib/apt/lists/*
COPY --from=build /build/browser-runtime/ /tmp/playwright/
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright
RUN set -eux; \
    for attempt in 1 2 3; do \
      DEBIAN_FRONTEND=noninteractive java -cp "/tmp/playwright/*" com.microsoft.playwright.CLI install --with-deps chromium && break; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep $((attempt * 10)); \
    done; \
    rm -rf /tmp/playwright /var/lib/apt/lists/*; \
    useradd --create-home --uid 10001 rukksh; \
    mkdir -p /data; \
    chown -R rukksh:rukksh /app /data /ms-playwright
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
