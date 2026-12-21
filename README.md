<div align="center">

<img src="./design/brand/logo-candidates-2026-10-30/png/rukksh-graphite-macos-white-1024.png" alt="Rukksh" width="96" height="96">

# Rukksh

**Another Personal AI Assistant**

A self-hosted workspace for AI conversations, personal knowledge, and project work.

[![Docker build and verify](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml)
[![Docker AMD64 / ARM64](https://img.shields.io/badge/Docker-AMD64%20%2F%20ARM64-2496ED?logo=docker&logoColor=white)](#prebuilt)

**English** · [简体中文](./README-zh-CN.md)

[Preview](#preview) · [Features](#features) · [Quick start](#quick-start) · [Prebuilt images](#prebuilt) · [Documentation](#documentation)

</div>

<a id="preview"></a>

![Rukksh conversation home with the assistant sidebar and message composer](./docs/assets/readme-home.png)

## Features

| Use | What you can do |
| --- | --- |
| **Chat and agents** | Configure OpenAI Chat Completions or Anthropic Messages endpoints, switch models, and give agents their own prompts, tools, and memory. |
| **Personal knowledge** | Import and organize documents, save web snapshots, and explore your collection through search and a knowledge graph. |
| **Projects and coding** | Keep project context across sessions, browse workspace files, and review changes proposed by a coding agent. |
| **Multi-agent work** | Assign roles, follow task activity, and review what agents produce in a shared workspace. |

## Quick start

With Docker installed, start Rukksh in one container. The `rukksh-data` volume keeps SQLite and application files across upgrades. Sign in to `ghcr.io` first if the image requires authentication.

```sh
docker run -d --name rukksh --init --restart unless-stopped --shm-size 256m \
  -p 127.0.0.1:18081:18081 -v rukksh-data:/data ghcr.io/ginpika/rukksh:latest
```

Open [http://localhost:18081](http://localhost:18081). In **设置 → 大模型** (Settings → Models), add an endpoint with its API format, base URL, model ID, and API key if required. Test the connection and set the model as the default for new conversations.

Start without an `.env` file. Use the Deployment, Coding Agent, Context, and Memory settings tabs to save application options, then run `docker restart rukksh` to apply them. Browser executable paths, file directories, and host execution settings require an SSO administrator or local access. Configure SSO in a trusted environment before publishing the instance. Manage the listening port, database path, and Docker port mapping at startup. Existing `--env-file` or `-e` overrides still take precedence. If a HostID setting prevents login, start the same data volume with `-e SSO_SERVER_URL=`, reset the saved setting in the Deployment tab, then remove the temporary override.

For the sandboxed Chromium features, pass `--security-opt seccomp=./backend/browser-seccomp.json` from a checkout, or use the single-container source deployment below, which loads that profile automatically.

### Build from source

Install **Git, Docker, and Docker Compose 2.24.0 or later**. The root Dockerfile builds one image in which Spring Boot serves both the web app and the API.

```sh
git clone https://github.com/ginpika/rukksh.git
cd rukksh
docker compose up -d --build
```

Set `RUKKSH_HOST_PORT` to change the web port. Save application options in Settings and run `docker compose restart rukksh` to apply them. See [the backend environment example](./backend/.env.example) for optional launch overrides.

<a id="prebuilt"></a>

## Prebuilt images

GitHub Actions builds and smoke-tests the all-in-one image on Linux AMD64 and ARM64. Pull requests only run checks. Pushes to `main` or `master`, `v*` tags, and manual runs publish `ghcr.io/ginpika/rukksh:sha-<full commit SHA>` to GitHub Container Registry. The current default-branch revision also receives `latest`, and version releases receive a tag such as `v1.2.3`.

To pin a version, replace `latest` in the quick start command with the published SHA or release tag. For Compose, copy `RUKKSH_IMAGE_TAG` from the publication job summary and run these commands from the repository checkout for that revision.

```sh
export RUKKSH_IMAGE_TAG='sha-<full commit SHA>'
docker compose -f docker-compose.yml -f docker-compose.ghcr.yml pull
docker compose -f docker-compose.yml -f docker-compose.ghcr.yml up -d
```

The [GHCR Compose override](./docker-compose.ghcr.yml) uses the same port and data volume as a source build. For packages published by a fork, set `RUKKSH_IMAGE_NAMESPACE` to `ghcr.io/<owner>/<repo>`.

## Backups and upgrades

**The two-container deployment has been retired.** Before updating the checkout, run `docker compose down` with the old configuration (omit `-v`) and back up the volume. Keep the same Compose project name and volume settings to reuse the data. The default volume is `rukksh-data`. If you already used the single-container override, switch directly to the commands above.

Stop the app and back up the entire `/data` volume before upgrading or switching deployment methods. Keep the same volume when restarting. For `docker run`, pull the new image, remove the stopped container with `docker rm rukksh`, and repeat the quick start command with the existing volume. For Compose, rerun the build command or update `RUKKSH_IMAGE_TAG` and repeat the prebuilt deployment commands. See the [migration notes](./BRANDING.md#5-已有安装升级到-rukksh) if you are upgrading an installation under the former Minis name.

## Local development

The web app uses React, TypeScript, and Vite. The backend uses Java 21, Spring Boot, and SQLite. The desktop app uses Tauri.

```sh
# Backend, from the repository root with JDK 21
cd backend
sh ./mvnw spring-boot:run
```

```sh
# Frontend, in a separate terminal from the repository root with Node.js 22.12+
cd frontend
npm ci
npm run dev
```

Open [http://localhost:5173](http://localhost:5173). Vite proxies API requests to the backend on port `18081`.

## Documentation

Most guides are in Simplified Chinese.

| Topic | Guide |
| --- | --- |
| Backend structure | [Backend architecture](./backend/ARCHITECTURE.md) |
| Memory and knowledge | [Memory design](./docs/memory/memory-v6.md) |
| Projects and coding | [Workspaces and projects](./docs/ai-coding/AI-Coding工作空间与项目入口-2026-10-14.md) |
| Multi-agent work | [Collaboration workspace](./docs/design/collaboration-workspace.md) |
| Desktop app | [Desktop setup and packaging](./desktop/README.md) |
| Branding and upgrades | [Branding and data migration](./BRANDING.md) |

