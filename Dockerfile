# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM node:20-alpine AS frontend-builder
WORKDIR /frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-21-alpine AS backend-builder
WORKDIR /build
COPY pom.xml ./
COPY src/main ./src/main
COPY --from=frontend-builder /frontend/dist ./src/main/resources/static
RUN mvn -B -Dmaven.test.skip=true -Dskip.frontend=true -Dassembly.skipAssembly=true package \
    && cp target/freeswitch-console-*.jar /build/app.jar

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN apk add --no-cache tzdata \
    && mkdir -p /app/data /app/logs /app/config
COPY --from=backend-builder /build/app.jar /app/app.jar

ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms256m -Xmx512m -Dfile.encoding=UTF-8"

EXPOSE 9031

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD wget -qO- "http://127.0.0.1:${SERVER_PORT:-9031}/api/auth/csrf" >/dev/null 2>&1 || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar \"$@\"", "--"]
