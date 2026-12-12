# 枕边声 (PillowCast)

> 把抖音与哔哩哔哩里的声音带到枕边——音频下载、合集整理、在线直听、息屏助眠播放。

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Platform: Android](https://img.shields.io/badge/Platform-Android%208.0%2B-green.svg)](#构建与运行)

**枕边声 (PillowCast)** 是一款完全免费、开源、无广告、无后端服务器的 Android 原生音频提取与助眠播放器。通过分享链接即可将**抖音**或**哔哩哔哩（B 站）**的单条视频、多 P 稿件、完整合集以及**博主 / UP 主主页投稿**（小说、评书、历史故事、相声、播客、助眠白噪音等）提取为无损 `.m4a` 音频或直接在线收听，并围绕睡前息屏听书场景进行了深度打磨。

> 当前 v1.1.0 版本专注**通过分享链接获取内容**（系统分享菜单 / 首页粘贴 / 剪贴板自动识别），不内置浏览发现页。日常功能**默认免登录即可使用**；如需突破 B 站 UP 主主页匿名 30 条分页限制，可在设置中**可选登录哔哩哔哩账号**（凭证仅通过本机 Android Keystore 硬件加密保存，并支持每日自动无感续期保活；抖音侧维持纯匿名解析以规避账号风控）。

---

## 核心特性

### 1. 链接获取与双平台解析
- **系统分享直达**：在抖音或哔哩哔哩中点击「分享 → 枕边声」，呼出透明底部弹窗即时解析，无需切出当前浏览流。
- **首页粘贴与剪贴板识别**：支持直接粘贴含中文口令的分享文案、`b23.tv` 短链或裸 `BV` 号；回到应用前台时自动识别剪贴板链接（适配 Android 10+ 隐私限制，可在设置中开关）。
- **抖音与哔哩哔哩全场景支持**：
  - **抖音（纯匿名）**：支持单条视频/图文（可自动反查所属合集）、合集（Mix）完整目录与**博主主页作品列表**解析，内置匿名分享页解析、隐藏 WebView 与可视人机验证兜底，同时预留自建 `Douyin_TikTok_Download_API` 服务地址配置；
  - **哔哩哔哩（默认匿名 + 可选登录）**：支持 `b23.tv` 短链、`BV`/`av` 单视频（自动反查所属合集/系列）、多 P 视频（自动识别全部 `分P` 供选集或整套下载）、UP 主合集（`ugc_season`）、系列（`series`）及**UP 主主页全部投稿**；内置匿名 `buvid3` 会话与 WBI 签名，优先直取 DASH 192kbps 高音质独立音频流并无损重封装为标准 `.m4a`。
- **B 站可选登录与长效自动保活**：
  - 支持官方 Web 二维码扫码、一键唤起本机 B 站 App 授权、保存二维码相册扫码以及本机网页登录；
  - 登录凭证使用 **Android Keystore（AES-256-GCM）** 硬件加密本地存储，绝不上传、不打日志、不写入 JSON 备份；
  - 内置 B 站官方 Cookie 续期协议（RSA-OAEP `correspondPath` + 自动轮换）与 24 小时后台保活任务，长期维持登录态免频繁重登；分页自动慢速随机延迟并带限流熔断保护。

### 2. 无损音轨抽取与合集批量下载
- **原生无损抽取**：采用 Android 原生 `MediaExtractor` + `MediaMuxer` 直接抽取 AAC 音轨封装为 `.m4a`，不引入 FFmpeg、不重编码、保留完整人声；图文/无视频作品自动兜底提取背景音乐并提示。
- **完整音频元数据**：纯 Kotlin 写入 MP4/M4A 标签（标题、作者、合集专辑名、集数、封面图），其他本地音乐播放器也能正确归类。
- **合集选集与下载队列**：支持全选 / 反选 / 区间选集、多任务并发控制（默认 2 并发）、仅 Wi-Fi 下载、暂停 / 恢复 / 失败自动重试与前台通知栏进度。
- **合集追更**：支持对任意合集开启「订阅追更」，手动或每日定时检查新增集数并增量入队下载。

### 3. 在线听与按需转本地
- **免下载在线直听**：基于 Media3 `SimpleCache` 边下边播，流式缓冲 30s–180s、自动预缓存下一集，播放链接过期自动静默刷新。
- **一键转存本地**：在线听过程中可随时「保存为本地离线音频」，复用已缓存数据减少重复流量消耗；支持「仅 Wi-Fi 在线听」与 LRU 缓存上限管理。

### 4. 睡前助眠播放器
- **后台与息屏稳定播放**：基于 AndroidX Media3（`ExoPlayer` + `MediaSessionService`），支持通知栏与锁屏控制、**暂停/停止音量平滑渐弱至无声**（恢复播放柔和淡入）、耳机拔出/蓝牙断开自动暂停，内置小米/华为/OPPO/vivo/三星息屏保活引导。
- **精细倍速与音频增强**：0.5x–2.0x（步进 0.1）变速不变调、合集独立倍速记忆、合集级跳过片头/片尾、跳过静音片段（`SkipSilence`）、人声响度均衡（`LoudnessEnhancer`）。
- **助眠定时关闭**：
  - 预设时长（10–120 分钟）+ 自定义时长 + 「播完本集后停止」 + 「再听 2/3/5 集后停止」；
  - 暂停播放时倒计时同步暂停，恢复播放继续计时；
  - 结束前音量渐弱（15s / 30s / 60s）、定时停止自动回退（防睡着漏听）、摇一摇延长 10 分钟、每晚固定时间自动开启定时。
- **纯黑 OLED 床头模式**：播放页一键切换 `#000000` 纯黑极简大按钮界面并自动调低屏幕亮度，退出后自动恢复。

### 5. 本地资料库与数据安全
- **清晰分类管理**：合集（双列封面网格）、单曲、歌单（内置「我的收藏」与自定义歌单），支持单曲批量加入歌单、移入合集或新建自定义分组、本地全文搜索。
- **存储统计与 JSON 备份迁移**：设置页可查看本地音频与在线缓存占用，支持通过系统文件选择器导出/导入纯资料库元数据 JSON（合集、音频记录、播放进度、歌单）。
- **隐私与零追踪承诺**：无自有服务端、无广告、无任何统计埋点；所有音频与数据库仅保存在用户本机，JSON 导出文件严格不包含任何 Cookie 或隐私凭证。

---

## 快速上手

1. 前往 [GitHub Releases](https://github.com/ZhangFengran/PillowCast/releases) 下载最新 APK 并安装（要求 Android 8.0 / API 26 及以上）。
2. 打开抖音或哔哩哔哩，找到想听的视频、多 P 稿件、合集或博主 / UP 主主页：
   - **方式 A**：点击「分享 → 更多 → 枕边声」，在底部弹窗直接点击「在线听」或「下载音频 / 批量选集下载」；
   - **方式 B**：复制分享链接后打开「枕边声」，点击顶部自动识别横幅或粘贴到输入框解析。
3. （可选）如需拉取 B 站 UP 主超过 30 条的全部历史投稿，可前往 **设置 → 哔哩哔哩账号** 登录（建议小号，支持一键唤起 B 站 App 授权与每日自动保活续期）。
4. 首次使用建议在 **设置 → 息屏防杀后台与电池优化引导** 中关闭系统省电限制，确保锁屏长听不断播。
5. 可在 **设置 → 检查应用更新** 中随时检查 GitHub Releases 新版本。

---

## 模块结构

本项目采用标准 Android 多模块 Clean Architecture（Kotlin + Jetpack Compose + Material 3 + Hilt + Room + DataStore + WorkManager + Media3）：

```text
├── app/               # Compose UI、导航、ShareActivity 分享弹窗、GitHub 更新检查与 Hilt 装配
├── parser/            # 独立解析层：双平台链接提取、WBI 签名、博主/UP 主解析、B 站登录与自动续期协议、WebView 兜底
├── core/
│   ├── model/         # 纯 Kotlin 领域模型与通用枚举
│   ├── database/      # Room 数据库（Tracks / Collections / Progress / Downloads / Playlists）
│   ├── datastore/     # DataStore 偏好设置 + Android Keystore (AES-256-GCM) 加密凭证存储
│   └── media/         # 原生 MediaExtractor/MediaMuxer 抽取、M4A 标签写入、下载队列、Media3 播放服务、追更、保活与备份
└── .github/workflows/ # GitHub Actions 自动测试与 Release 构建流水线
```

---

## 构建与运行

### 环境要求
- Android Studio（内置 JBR 25）或 JDK 25
- Android SDK（`compileSdk = 37`，`minSdk = 26`）

### 常用命令
```bash
# 运行全部单元测试
./gradlew :core:model:test :parser:test :core:media:testDebugUnitTest :app:testDebugUnitTest

# 构建 Debug APK
./gradlew :app:assembleDebug

# 构建开启 R8 压缩与资源裁剪的 Release APK
./gradlew :app:assembleRelease
```

---

## 致谢

本项目在实现与架构设计上依赖或参考了以下优秀开源项目（完整清单与协议见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)）：

- [AndroidX Media3](https://github.com/androidx/media) (Apache-2.0)
- [Douyin_TikTok_Download_API](https://github.com/Evil0ctal/Douyin_TikTok_Download_API) (Apache-2.0)
- [DouK-Downloader](https://github.com/JoeanAmier/TikTokDownloader) (GPL-3.0)
- [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect) (CC BY-NC 4.0，接口与 WBI 签名文档参考)
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) (Unlicense)
- [AntennaPod](https://github.com/AntennaPod/AntennaPod) (GPL-3.0)
- [Voice](https://github.com/PaulWoitaschek/Voice) (GPL-3.0)
- [Seal](https://github.com/JunkFood02/Seal) (GPL-3.0)
- [NewPipe](https://github.com/TeamNewPipe/NewPipe) (GPL-3.0)

---

## 免责声明

- 本项目仅供**个人学习与研究使用**，下载内容仅限个人离线收听；
- 下载内容的版权归原作者及平台所有，**禁止用于任何商业用途或二次传播**；
- 使用者应遵守相关平台用户协议及当地法律法规，因使用本项目产生的一切后果由使用者自行承担；
- 本项目与抖音（Douyin / ByteDance）及哔哩哔哩（Bilibili）无任何隶属或合作关系；
- 若相关权利人认为本项目存在侵权，请通过 GitHub Issue 联系，确认后立即处理。

## 开源许可

本项目基于 [GNU General Public License v3.0 (GPL-3.0)](LICENSE) 开源。
