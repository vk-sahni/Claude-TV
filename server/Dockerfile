FROM node:24-slim
WORKDIR /app
ENV NODE_ENV=production
COPY package.json package-lock.json ./
RUN npm ci --omit=dev
COPY src ./src
COPY web ./web
RUN mkdir /data && chown node:node /data
USER node
EXPOSE 8080
CMD ["node", "src/main.ts"]
