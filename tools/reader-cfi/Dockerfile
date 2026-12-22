# Chromium, and Playwright to drive it, for capture.mjs. The two versions have to match.
FROM mcr.microsoft.com/playwright:v1.65.2-noble
WORKDIR /capture
RUN npm init -y >/dev/null && npm install --no-audit --no-fund playwright-core@1.65.2
COPY capture.mjs ./
ENTRYPOINT ["node", "capture.mjs", "/foliate", "/books", "/out"]
