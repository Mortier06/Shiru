# Build context: shiru_web_react/ (set in compose.yaml)

# ---- build ----
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

# ---- serve ----
# The official non-root nginx: runs as uid 101 on port 8080, so the container can be
# read-only with every capability dropped.
FROM nginxinc/nginx-unprivileged:1-alpine
COPY --from=nginx-config nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 8080
