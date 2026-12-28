# Legado（阅读）个人定制分支

基于 [LegadoTeam/legado](https://github.com/LegadoTeam/legado) 的个人定制分支，差异以 fork 时上游 `6bcd103` 为基线，非官方发行版。切换版本或恢复备份前请先做好备份。

## 新增与改动

- **Xiaomi MiMo 云 TTS**：内置引擎 `-101`，支持 `mimo-v2.5-tts`、`voiceclone`、`voicedesign`；可配置预置音色、风格、朗读要求、温度、User-Agent 和自定义端点；按 API Key 自动识别按量计费或 Token Plan 端点；voiceclone 可导入不超过 10 MB 的 mp3/wav 样本。
- **联系上下文**：朗读设置新增开关，默认关闭，仅对内置 MiMo TTS 生效。
- **仿起点排版**：内置排版首位新增「仿起点」及日/夜背景图；旧配置升级时自动补齐；分享默认配置按名称匹配「预设5」。
- **我的页重排**：分为「常规」（书源管理、规则管理、书签、阅读记录）和「功能设置」（主题设置、备份与恢复、其它设置、Web 服务、关于）；新增独立「规则管理」页。
- **朗读缓存修复**：播放与下载分离，只播放完整缓存；失败或取消时清理残片；失败段落继续朗读时重试且不误翻页；下一章预取最多 15 条或 2 页。在线朗读跳过仅含标点或空白的行，不再用静音音频代替。
- **自动备份**：默认关闭，可在备份设置开启，选择仅本地或本地+WebDAV，间隔至少 1 天。
- **设置项归位**：主题模式与主界面选项移入主题设置；自动备份、本地密码移到备份设置靠前位置。
- **检查更新**：恢复关于页「检查更新」及启动自动检查，更新源指向 `zheshilimao/legado` 的 GitHub Releases。

## 移除的功能

- **AutoTask 自动任务**：页面、编辑/调试/批量执行/定时调度/导入导出、创建任务入口、任务隔离 Cookie、`autoTask.json` 备份及 `auto_task_rules` 表（DB 114 删除）。
- **MCP 服务**：服务、认证、工具接口、设置/帮助/Web 入口及相关依赖。
- **文件管理**：应用内文件管理页面与入口；本地书导入导出仍可用。
- **Web 统一登录与访问令牌**：统一登录、会话、手动/自动令牌、令牌镜像、Keystore 加密与轮换及相关设置；`/getJsSourceApiTokenRequired` 仅兼容返回 `false`。Web 服务固定使用 HTTP `1122` / WebSocket `1123`。
- **服务自启动**：启动应用时自动开启 Web/MCP 服务的开关和 `ServiceAutoStart`。
- **Android 16 实时更新通知**：相关设置、权限及实时更新通知适配。
- **检查测试版更新**：关于页不提供测试版更新入口；保留「检查更新」，指向个人仓库 Releases。
- **我的页自定义与退出**：自定义入口、移入更多机制及退出入口。

## 保留与调整

- Web 服务保留书架、书源/订阅源、搜索、调试、HTTP 日志、备份恢复和 `/llms.txt`；仍校验 Host/Origin、`sec-fetch-site` 和 WebSocket 子协议。默认允许局域网访问，可在「我的 → 功能设置 → 其它设置」调整；删除、恢复、覆盖导入需开启危险操作开关。详见 [api.md](api.md)。
- 带认证代理的网页登录独立进程与 Profile 机制保留，详见 [PROXY_WEB_LOGIN.md](PROXY_WEB_LOGIN.md)。
- 其余阅读、书源/订阅、本地书、字典、段评、听书、WebDAV、主题、备份恢复与数据库迁移保留。

## 构建

JDK 21、Android SDK（`compileSdk 36`）、Gradle Wrapper 9.9.4、AGP 9.5.3；`minSdk 23`。

```bash
./gradlew :app:testAppDebugUnitTest
./gradlew :app:assembleAppRelease
```

签名通过 `RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 提供；不含 Firebase / Google Play services 可加 `-PcleanTelemetry=true`。

## 文档与许可

- [api.md](api.md)、[PROXY_WEB_LOGIN.md](PROXY_WEB_LOGIN.md)、[modules/web/README.md](modules/web/README.md)、[AI_POLICY.md](AI_POLICY.md)
- 更新日志：`app/src/main/assets/updateLog.md`；应用内帮助：`app/src/main/assets/web/help/md/`。
- GPL-3.0，详见 [LICENSE](LICENSE)。感谢 Legado 原作者、[LegadoTeam](https://github.com/LegadoTeam) 及社区贡献者；MiMo 云 TTS 为可选第三方服务。
