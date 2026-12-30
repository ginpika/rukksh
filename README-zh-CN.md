<div align="center">

<img src="./design/brand/logo-candidates-2026-10-30/png/rukksh-graphite-macos-white-1024.png" alt="Rukksh" width="96" height="96">

# Rukksh

*一个实验性的项目，旨在构建一个持续学习、记忆、自我迭代的 AI Agent 来协助我的日常生活*

[![最新版本](https://img.shields.io/github/v/release/ginpika/rukksh?display_name=release&label=release)](https://github.com/ginpika/rukksh/releases/latest)
[![Docker 构建与验证](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml/badge.svg)](https://github.com/ginpika/rukksh/actions/workflows/docker-build.yml)
[![Docker AMD64 / ARM64](https://img.shields.io/badge/Docker-AMD64%20%2F%20ARM64-2496ED?logo=docker&logoColor=white)](#快速开始)

[English](./README.md) · **简体中文**

[为什么做 Rukksh？](#为什么做-rukksh) · [快速开始](#快速开始)

</div>

## 为什么做 Rukksh？

Codex 非常优秀，Antigravity 也是一个很好的 ADE，但它们作为商业软件难以像白盒一样 100% 的展现 AI 的**可解释性**。

而我想要知道 AI 是如何思考的，只是出于好奇。为什么不自己写一个呢 ？而且我正想要写一个

- 怎么从零开始开发一个 AI 智能体，它的架构是怎样的
- 上下文架构、提示词的变化会怎样影响 Agent 的
- 我想基于 Request to Response 的完整链路去分析这些变化带来的结果
- 我曾经了解过知识图谱，我开始思考以图为核心的、多种结构并存的（本质是基于文字）的记忆架构是否对 AI 更有帮助
- 怎样利用 AI Memory + Agent 架构来构建或者说模拟硅基生命
- 如何构建更好的 AI 工具，来为生活和工作提效
- 还有很多......

我在这个项目里可以自由的探索这些问题，rukksh 就是这个产物。

## 快速开始

安装 Docker 后，运行预构建镜像。

```sh
docker run -d --name rukksh \
-p 18081:18081 \
-v rukksh-data:/data ghcr.io/ginpika/rukksh:latest
```

打开 http://localhost:18081，进入系统设置，添加大模型端点，测试连接，然后将该模型设为默认模型。
