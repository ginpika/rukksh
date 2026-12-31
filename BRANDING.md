# `branding.json` 配置说明

根目录的 [`branding.json`](./branding.json) 定义项目的品牌名称与标识：

```json
{
  "displayName": "Rukksh",
  "slug": "rukksh",
  "identifier": "cc.ginpika.rukksh"
}
```

## 字段说明

### `displayName`

- **含义**：面向用户显示的正式名称。
- **格式**：无字符限制，可使用中文、大写字母和空格。
- **作用**：
  - 网页默认标题与 `application-name` / `apple-mobile-web-app-title` 标签。
  - 实例默认名称（未自定义站点名称时的回退值，同时用于 PWA 清单的 `name`、`short_name` 和 `description`）。
  - 首页搜索中主智能体的回退显示名。
  - 桌面端窗口标题、引导页标题、macOS「关于」面板标题及应用名（`desktop/tauri.conf.json` 的 `productName`）。
  - 符合 `^[A-Za-z0-9][A-Za-z0-9_-]*$` 时同时作为桌面端可执行文件名（`desktop/Cargo.toml` 的 `[[bin]].name`），否则回退到规范化后的 `slug`。

### `slug`

- **含义**：供构建、部署与运行时内部使用的机器标识。
- **格式**：小写字母、数字和连字符，以字母或数字开头（`^[a-z0-9][a-z0-9-]*$`，macOS 打包脚本会校验该格式）。
- **作用**：
  - Spring 应用名（`spring.application.name`）。
  - 后端 Maven `artifactId` 与 `name`、健康检查返回的 `service` 字段：`<slug>-backend`。
  - 桌面端内置后端 JAR 文件名：`<slug>-backend.jar`。
  - Docker Compose 本地镜像名：`<slug>:latest`。
  - 终端会话容器前缀：`<slug>-term-`；工作空间接入已有容器的输入框占位符：`<slug>-backend`。
  - 桌面引导页远程地址输入框占位符：`https://<slug>.example.com`。

### `identifier`

- **含义**：桌面应用在操作系统中的唯一标识。
- **格式**：反向域名格式（通常末段与 `slug` 一致）。
- **作用**：
  - 写入 `desktop/tauri.conf.json` 的 `identifier`，用于识别安装包并命名应用配置/数据目录（如 Windows 的 `%APPDATA%\<identifier>`、macOS 的 `~/Library/Application Support/<identifier>`）。

> 桌面打包直接读取品牌配置。若要永久更新开发环境和 Docker 的默认值，运行 `node scripts/project.mjs brand`，写入 `desktop/tauri.conf.json`、`desktop/Cargo.toml`、`backend/pom.xml` 和 `docker-compose.yml`。
