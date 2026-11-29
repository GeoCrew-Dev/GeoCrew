# The web console, built into the program (ADR 0023).
FROM node:24-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY web/ ./
RUN npm run build

FROM golang:1.24-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
COPY --from=web /src/internal/webui/dist ./internal/webui/dist
ARG VERSION=dev
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w -X main.version=${VERSION}" -o /out/geocrew-server ./cmd/geocrew-server \
 && mkdir -p /out/data

FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/geocrew-server /geocrew-server
COPY --from=build --chown=65532:65532 /out/data /data
ENV GEOCREW_DATA_DIR=/data \
    GEOCREW_IN_DOCKER=1
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s CMD ["/geocrew-server", "-healthcheck", "localhost:8080"]
ENTRYPOINT ["/geocrew-server"]
