FROM node:24-bookworm-slim
# before 24.24.0 fetch can crash the whole process (undici < 7.30.4, "assert(!this.paused)")
RUN node -e 'const [a, b] = process.versions.node.split(".").map(Number); if (a < 24 || (a === 24 && b < 24)) { console.error("Node " + process.version + " is too old, 24.24.0 or newer needed: docker pull node:24-bookworm-slim"); process.exit(1) }'
RUN apt-get update && apt-get install -y --no-install-recommends unzip zip osmium-tool ca-certificates tzdata \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY server/package.json server/package-lock.json ./
RUN npm ci --omit=dev && npm cache clean --force
COPY server/src ./src
ENV DATA_DIR=/data TZ=Europe/Berlin NODE_ENV=production NODE_OPTIONS=--max-old-space-size=3072
EXPOSE 8080
CMD ["node", "src/main.ts"]
