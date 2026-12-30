# Rukksh Logo 基底与底形候选

日期：2026-10-30

本轮确认的两种基底：**graphite 黑色**（首轮 A）与 **yellow 黄色**（首轮 C，用户随后澄清选择黄色）。青绿色不属于本次交付。

## 当前保留文件

- `png/rukksh-graphite-macos-white-1024.png`：已定稿的 Logo 源文件，`README.md` / `README-zh-CN.md` 直接引用此文件，桌面端图标由 Tauri CLI 据此生成至 `desktop/icons/`。
- `prompts.md`：生成提示词记录。

> 为控制仓库体积，其余未选用的候选原图、`.iconset`、重复 `.icns`、早期 `starter/` 草稿、导出脚本及含本机生成路径的 `provenance.json` 已从工作树移除，如需追溯可在 Git 历史中找回。

## macOS 说明

本项目 desktop/tauri.conf.json 当前通过 desktop/icons/icon.icns 打包 Mac 图标，因此附带可供该流程使用的传统 ICNS：16、32、128、256、512 pt 的 1× / 2×，最大像素图为 1024 × 1024。白色圆角底已绘制，画布外保留透明。

Apple 的新图标流程提供 Icon Composer 分层 .icon 格式；本目录的 ICNS 不应误称为分层 .icon 文件。后续如迁移 Icon Composer，应使用完整方形背景层和独立前景层重新组合，避免重复圆角遮罩。

参考：[Apple App icons](https://developer.apple.com/design/human-interface-guidelines/app-icons)、[Icon Composer](https://developer.apple.com/documentation/xcode/creating-your-app-icon-using-icon-composer)。

