# Takanashi

## 简介

Takanashi 是一款 Android 影视聚合播放器：通过用户导入的 **规则** 获得 **播放源**，搜索影片并播放。应用本身不内置任何规则内容，规则由独立的社区规则仓库 [`ShiroRikka/TakanashiRules`](https://github.com/ShiroRikka/TakanashiRules) 提供，用户可在应用内浏览、逐条安装，也可以粘贴单条规则 JSON 文本或选择本地 `.json` 文件导入。

## 功能

- **多源聚合搜索**：并发查询全部启用的播放源，按「规整片名 + 年份」聚合为卡片，带「N 源」徽标；失败源可见并可单源重试，空结果源与疑似搜索不可用源单独标注。
- **影片详情与选集**：Hero 背景 + 海报 + 播放源切换 + 简介 + 线路切换 + 4 列剧集网格。
- **多线路播放**：支持 `/play/<id>` 播放页地址补全、多线路解析、默认线路避开仅含 `/share/` 的线路、播放失败重试当前集或重试并切换线路。
- **收藏 / 播放记录 / 继续观看**：以 `(规则标识, vodId)` 为唯一键；播放记录支持断点续播与历史管理。
- **投屏**：支持直投（DLNA）与中转投屏两种方式。
- **规则管理**：启用 / 排序 / 删除 / 检查更新 / 全部更新、已下架规则标注、自定义规则仓库地址。
- **外观**：深浅三态、9 套种子色预设（默认清爽绿 `#22C55E`）、动态配色、OLED 纯黑、系统字体切换与实时预览。

## 截图

待补。

## 安装

1. 前往 [GitHub Releases](https://github.com/ShiroRikka/Takanashi/releases) 下载最新正式版 `Takanashi-<版本号>.apk` 并安装（release keystore 签名，可在应用内检查并安装更新）。
2. 开发构建可前往滚动预发布 [`latest-build`](https://github.com/ShiroRikka/Takanashi/releases/tag/latest-build) 下载 `Takanashi-latest.apk`（与正式版同一 release keystore 签名，可覆盖安装，但滚动替换、不作为应用内更新源）。

说明：包名为 `com.github.shirorikka.takanashi`，如曾安装旧版 FreeTV，请先卸载旧版再安装（数据不继承、不迁移）；此前装过 debug 签名 `latest-build` 的设备需卸载重装一次。

## 首次使用与规则仓库

首次启动且没有已安装规则时会进入引导页，页面即默认规则仓库 `ShiroRikka/TakanashiRules` 的规则列表，点「安装」即可加入本地；也可跳过或之后在「我的 → 规则管理」中随时添加。

- 默认规则索引基址为 `https://raw.githubusercontent.com/ShiroRikka/TakanashiRules/main/`，自动按 `gh-proxy → ghfast → 直连` 镜像链回退。
- 可在「规则仓库设置」中改为自定义仓库地址（须为 http/https，可为目录或以 `index.json` 结尾；自定义地址一律直连）；留空恢复默认。
- 只接受与规则仓库相同 schema 的单条规则 JSON 对象（`id / name / api / version? / author?`）；不接受数组、规则 URL 或旧 `{cache_time, api_site}` 配置。

## 隐私与免责声明

- 应用**不内置任何规则 / 播放源内容**；所有影片数据、封面与播放流均来自用户导入规则所指向的第三方采集站，应用不托管、不存储、不分发任何影视内容。
- **无遥测、不收集任何用户数据**，无账号体系、无广告 SDK；不向开发者或第三方上报搜索词、观看记录或设备信息。
- 本地数据仅存于设备：规则列表与自定义仓库地址存于 `takanashi_rules`；偏好 / 收藏 / 播放记录 / 搜索历史存于 `takanashi_user`；应用更新偏好与下载状态存于 `takanashi_update`，已下载的更新安装包在缓存目录 `app_update/`；搜索成功页缓存仅驻内存 10 分钟、不落盘。应用不参与 Android 云备份与换机迁移（`allowBackup="false"`），也不提供导出 / 导入；可在「我的 → 清除全部本地数据」整体清除本地数据（图片缓存不包含在内）。
- 版权归各内容提供方所有；如认为应用或关联仓库侵犯您的权益，请通过 GitHub Issues 联系处理。
- 仅限个人合法用途；使用者应遵守所在地法律法规。

## 致谢

| 项目 | 说明 |
| --- | --- |
| [`Predidit/Kazumi`](https://github.com/Predidit/Kazumi)（GPL-3.0） | 视觉 / 组件语言与信息架构的设计启发；未移植其代码 |
| [`Predidit/KazumiRules`](https://github.com/Predidit/KazumiRules) | 规则仓库与规则治理的范式参考；未复制其内容 |
| [`mtvpls/MoonTVPlus`](https://github.com/mtvpls/MoonTVPlus) | CMS 源处理链路的对照参考；未移植其代码 |
| [`hafrey1/LunaTV-config`](https://github.com/hafrey1/LunaTV-config) | 仅参考源 URL 事实，未复制其配置文件或编排 |

## 许可

本应用采用 **GPL-3.0-only** 许可，全文见 [LICENSE](./LICENSE)。规则仓库 [`ShiroRikka/TakanashiRules`](https://github.com/ShiroRikka/TakanashiRules) 整仓采用 MIT 许可并附免责声明，两份仓库许可独立。

## 开发

- 环境：JDK 21+、Android SDK（compileSdk 37.1）。
- 应用运行环境：Android 12（API 31）及以上。
- 运行单测：`./gradlew test`
- 运行 lint：`./gradlew lintDebug`
- 构建 debug APK：`./gradlew assembleDebug`
- `local.properties` 与任何凭据不得入库（已在 `.gitignore` 中忽略）。
