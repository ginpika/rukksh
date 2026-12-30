<div align="center">

<img src="./design/brand/logo-candidates-2026-10-30/png/rukksh-graphite-macos-white-1024.png" alt="Rukksh" width="96" height="96">

# Rukksh

*An experimental project to build an AI agent that continuously learns, remembers, and iterates on itself to assist in my daily life.*

[![GitHub Release](https://img.shields.io/github/v/release/ginpika/rukksh?display_name=release&label=release)](https://github.com/ginpika/rukksh/releases/latest)
[![Docker build and verify](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml)
[![Docker AMD64 / ARM64](https://img.shields.io/badge/Docker-AMD64%20%2F%20ARM64-2496ED?logo=docker&logoColor=white)](#quick-start)

**English** · [简体中文](./README-zh-CN.md)

[Why Rukksh?](#why-rukksh) · [Quick start](#quick-start)

</div>

## Why Rukksh?

Codex is great, and Antigravity is a good ADE too, but as commercial software they can't offer 100% white-box **interpretability** into the AI.

I want to know how AI actually thinks—just out of curiosity. Why not write one myself? And I really want to build one anyway.

- How to build an AI agent from scratch, and what its architecture looks like
- How changes in context architecture and prompts affect an agent
- Analyzing the results of those changes across the full Request to Response pipeline
- Having explored knowledge graphs before, whether a graph-centered, multi-structure (fundamentally text-based) memory architecture is more helpful for AI
- How to use an AI Memory + Agent architecture to build—or simulate—silicon-based life
- How to build better AI tools to improve efficiency in life and work
- And much more...

This project lets me freely explore these questions—Rukksh is the result.

## Quick start

With Docker installed, run the prebuilt image.

```sh
docker run -d --name rukksh \
  -p 18081:18081 \
  -v rukksh-data:/data ghcr.io/ginpika/rukksh:latest
```

Open [localhost:18081](http://localhost:18081), go to system settings, add a model endpoint, test the connection, and set that model as the default.
