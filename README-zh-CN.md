<div align="center">

<img src="./design/brand/logo-candidates-2026-10-30/png/rukksh-graphite-macos-white-1024.png" alt="Rukksh" width="96" height="96">

# Rukksh

*我想做一个会学习、有记忆、能和我一起工作的 AI 智能体。这个实验还在继续。*

[![客户端发布流水线](https://github.com/ginpika/rukksh/actions/workflows/release.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/release.yml)
[![Docker 构建与验证](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml)
[![Docker AMD64 / ARM64](https://img.shields.io/badge/Docker-AMD64%20%2F%20ARM64-2496ED?logo=docker&logoColor=white)](#快速开始)

[English](./README.md) · **简体中文**

[为什么做 Rukksh？](#为什么做-rukksh) · [客户端与移动端](#客户端与移动端) · [快速开始](#快速开始) · [从源码构建](#从源码构建)

</div>

## 为什么做 Rukksh？

最初做 Rukksh，是因为我想自己开发和维护一个属于我的 Codex。写着写着，我开始好奇几个问题。

- 怎么从零开始开发一个 AI 智能体？
- 知识图谱能怎样帮助智能体把已有的知识联系起来？
- 智能体应该记住什么，又该忘掉什么？
- 智能体怎样才能从经验中学习，越用越能帮上忙？

我在 Rukksh 里探索这些问题，动手做，搞砸了再试，边做边学。

## 客户端与移动端

| 平台 | 分发方式 | 使用说明 |
| --- | --- | --- |
| **macOS** | [GitHub Releases](https://github.com/ginpika/rukksh/releases/latest)（`arm64` / `x64` `.dmg`） | 打开镜像将 `Rukksh.app` 拖入 `Applications`，支持内置本机后端与远程实例双模式。 |
| **Windows** | [GitHub Releases](https://github.com/ginpika/rukksh/releases/latest)（`x64` 免安装 `.zip`） | **无需安装程序**，解压到任意目录后双击 `Rukksh.exe` 即可运行。 |
| **Android** | Web PWA（无需 APK） | 使用 Android Chrome / Edge 访问你的 Rukksh 网页实例，通过菜单 **「添加到主屏幕 / 安装应用」** 或 **设置 → 实例站点** 直接安装到桌面。 |

本地构建打包、代码签名密钥配置及自动化发版流程见 [docs/release-pipeline.md](./docs/release-pipeline.md)。

## 快速开始

安装 Docker 后，运行预构建镜像。

```sh
docker run -d --name rukksh --init --restart unless-stopped --shm-size 256m \
  -p 127.0.0.1:18081:18081 -v rukksh-data:/data ghcr.io/ginpika/rukksh:latest
```

打开 [localhost:18081](http://localhost:18081)，进入 **设置 → 大模型**。添加模型端点，测试连接，然后将该模型设为默认模型。

## 从源码构建

需要安装 Git、Docker 和 Docker Compose 2.24.0 或更高版本。

```sh
git clone https://github.com/ginpika/rukksh.git
cd rukksh
RUKKSH_HOST_PORT=127.0.0.1:18081 docker compose up -d --build
```

打开 [localhost:18081](http://localhost:18081)，按照[快速开始](#快速开始)中的步骤配置模型。
