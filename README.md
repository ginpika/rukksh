<div align="center">

<img src="./design/brand/logo-candidates-2026-10-30/png/rukksh-graphite-macos-white-1024.png" alt="Rukksh" width="96" height="96">

# Rukksh

*An ongoing experiment in building an AI agent that learns, remembers, and works alongside me.*

[![Release Clients](https://github.com/ginpika/rukksh/actions/workflows/release.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/release.yml)
[![Docker build and verify](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml)
[![Docker AMD64 / ARM64](https://img.shields.io/badge/Docker-AMD64%20%2F%20ARM64-2496ED?logo=docker&logoColor=white)](#quick-start)

**English** · [简体中文](./README-zh-CN.md)

[Why Rukksh?](#why-rukksh) · [Clients](#clients) · [Quick start](#quick-start) · [Build from source](#build-from-source)

</div>

## Why Rukksh?

I started Rukksh because I wanted to build and maintain my own version of Codex. Along the way, I became curious about a few questions.

- How do you build an AI agent from scratch?
- How can knowledge graphs help agents connect what they know?
- What should an agent remember, and what should it forget?
- How can an agent learn from experience and become more useful over time?

Rukksh is where I explore these questions, build things, break things, and learn by doing.

## Clients

| Platform | Distribution | How to use |
| --- | --- | --- |
| **macOS** | [GitHub Releases](https://github.com/ginpika/rukksh/releases/latest) (`arm64` / `x64` `.dmg`) | Drag `Rukksh.app` into `Applications`. Supports both built-in local server mode and remote mode. |
| **Windows** | [GitHub Releases](https://github.com/ginpika/rukksh/releases/latest) (`x64` portable `.zip`) | **No installer required** — unzip anywhere and double-click `Rukksh.exe`. |
| **Android** | Web PWA (no APK required) | Open your Rukksh Web instance in Chrome / Edge and tap **Add to Home screen / Install app**, or install from **Settings → Instance Site**. |

See [docs/release-pipeline.md](./docs/release-pipeline.md) for local packaging, code signing secrets, and release automation details.

## Quick start

With Docker installed, run the prebuilt image.

```sh
docker run -d --name rukksh --init --restart unless-stopped --shm-size 256m \
  -p 127.0.0.1:18081:18081 -v rukksh-data:/data ghcr.io/ginpika/rukksh:latest
```

Open [localhost:18081](http://localhost:18081) and go to **Settings → Models** (设置 → 大模型). Add your model endpoint, test the connection, and set the model as the default.

## Build from source

You'll need Git, Docker, and Docker Compose 2.24.0 or later.

```sh
git clone https://github.com/ginpika/rukksh.git
cd rukksh
RUKKSH_HOST_PORT=127.0.0.1:18081 docker compose up -d --build
```

Open [localhost:18081](http://localhost:18081) and configure your model as in [Quick start](#quick-start).
