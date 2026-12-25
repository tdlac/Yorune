<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp" width="112" alt="Yorune icon" />
</p>

<h1 align="center"><b>Yorune</b></h1>

<p align="center">
  <b>同人音声与专辑收藏播放器</b> · 由 <b>tdlac</b> 开发<br/>
  <sub>ZIP 直读 / 网盘与 NAS 多源曲库 / 双语沉浸歌词 / 隐私脱敏 · 基于 Auxio 4.1.5 (GPLv3)</sub>
</p>

<p align="center">
  <a href="https://github.com/tdlac/Yorune/releases/latest">
    <img alt="Version" src="https://img.shields.io/github/v/release/tdlac/Yorune?style=flat&label=version&color=1E2430" />
  </a>
  <a href="LICENSE">
    <img alt="License: GPL v3" src="https://img.shields.io/badge/license-GPL%20v3-C49A62?style=flat" />
  </a>
  <img alt="Min SDK" src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-5B6D8A?style=flat" />
  <a href="https://github.com/tdlac/Yorune/releases/latest">
    <img alt="Download APK" src="https://img.shields.io/badge/Download-Latest%20APK-2B59C3?style=flat&logo=android&logoColor=white" />
  </a>
</p>

<p align="center">
  <a href="#界面预览--showcase">界面预览</a> ·
  <a href="#核心特性--features">核心特性</a> ·
  <a href="#下载--download">下载安装</a> ·
  <a href="#本地构建--building">本地构建</a> ·
  <a href="#反馈--feedback">问题反馈</a>
</p>

<br/>

<p align="center">
  <img src="docs/showcase/24_ai_subtitle.webp" width="24%" alt="字幕识别与 AI 翻译（v1.1.0 新功能）" />
  <img src="docs/showcase/25_statusbar_lyrics.webp" width="24%" alt="状态栏悬浮歌词（v1.1.0 新功能）" />
  <img src="docs/showcase/29_immersive_lyrics.webp" width="24%" alt="沉浸歌词图片框三形态（v1.1.0 新功能）" />
  <img src="docs/showcase/20_player.webp" width="24%" alt="听抓播放页" />
</p>

## 简介 / Overview

**Yorune** 是 **tdlac** 基于 [Auxio](https://github.com/OxygenCobalt/Auxio) 4.1.5 二次开发的 Android 本地音乐播放器，遵循 **GPLv3**，面向同人音声、ASMR 与专辑收藏场景，采用 **Editorial Audio MD3** 设计语言。

本地目录、ZIP 压缩包、网盘 / WebDAV / AList / SMB 统一入库；ZIP 无需解压即可作为虚拟目录直接播放。社团、系列与 CV 自动聚合，配合双语沉浸歌词、状态栏歌词与锁屏脱敏等隐私控制，围绕长时聆听与私人收藏设计。音乐文件与收听数据默认留在你的设备上。

> [!NOTE]
> 启动时每天最多静默检查一次 GitHub 最新 Release，发现新版本时在「关于」页提醒（亦可手动检查）。可在应用内直连 GitHub Release 资源下载 APK，下载完成后校验 SHA-256 再安装，也可改用浏览器下载。仅向 GitHub 公共 API 发起版本查询，**不上传任何个人信息**。

## 核心特性 / Features

| 模块 | 亮点能力 |
| :--- | :--- |
| **多源曲库融合** | 支持本地 SAF 目录、中国移动云盘/夸克网盘直连、WebDAV / AList、局域网 SMB/NAS；**ZIP 压缩包无需解压即可作为虚拟目录浏览并直接播放**，支持加密 ZIP（WinZip AES / ZipCrypto，密码经 AndroidKeyStore 加密保存）与压缩包套压缩包；支持本地并发扫描加速、增量重扫与离线缓存复用。 |
| **音声与专辑编排** | 社团/系列自动聚合、CV 与登场人物反查库存（同人物其他作品）、多值标签与自定义改标、DLsite 资料关联与官方系列未入库作品直达、特典图文/视频直翻、四维打分与购买记录；作品收藏夹与「稍后再听」、元数据编辑、同人系列作品中心。**追更体系**：在 CV / 社团详情页点铃铛、或在系列弹窗点「追更」，后台定期检索 DLsite 公开新作并推送本地通知（首次静默建基线、可关闭深夜推送），支持「立即检查」与「近期发现的新作」列表。 |
| **沉浸聆听体验** | Media3 1.5.0 ExoPlayer 引擎（支持 Android 15+ 16 KB 内存页）、封面取色与 4 层主题配色、日文大字/中文小字双语歌词与全屏沉浸歌词（图片框支持浮层 / 上下 / 通话三种形态）、场景书签、自适应单行状态栏与桌面悬浮歌词、独立倍速弹窗、A-B 片段摘选（可连播全部 / 从此处连播 / 单段循环）、内置 5 段均衡器（含 ASMR 场景预设：低语/清晰/轻柔/放松/聚焦）、ReplayGain 响度补偿、按轨睡眠定时（一键复用上次设置）与续听提醒。 |
| **字幕识别、AI 翻译（Beta）与打轴编辑** | 通义听悟语音转写生成 SRT 字幕、女性向抓马特化 AI 翻译 API（支持主流服务商预设、模型拉取与自定义 System Prompt）、全屏可视化波形时间轴与句子编辑器（逐句打轴、拆分合并与批量平移）；字幕仅保存在 Yorune 内部，不改动音乐目录。通义听悟转写为实验性 Beta（首次打开提示风险），依赖第三方网页接口与个人登录凭据，可能受限流或接口变更影响。 |
| **高度自定义与防社死** | 自定义首页模块/视图/排序、全局字号与圆角尺度、复杂条件智能筛选、听音回顾卡片、多款应用图标切换、桌面播放小组件与 Tasker 自动化；隐私与防社死（锁屏/通知栏脱敏、多任务高斯模糊、隐藏作品）、仅 Wi-Fi 播放与外放自动静音保护。 |
| **完整备份与迁移** | 支持将设置、收听统计、评价、曲库索引与封面缓存打包导出为 `yorune_backup_*.zip` 并跨设备恢复。 |
| **应用内更新（v1.2.0）** | 静默检查 GitHub 最新 Release，可应用内直连下载 APK 并校验官方 SHA-256 后安装，失败回退浏览器下载；不上传个人信息。 |

## 界面预览 / Showcase

点击下方分组展开全部 **29 张功能展示图**（含 **v1.1.0 新增 6 张**，标 🆕；相近功能已合并展示）：

<details open>
<summary><b>🆕 v1.1.0 新功能（6 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/24_ai_subtitle.webp" width="32%" alt="🆕 字幕识别与 AI 翻译（Beta）" />
  <img src="docs/showcase/25_statusbar_lyrics.webp" width="32%" alt="🆕 状态栏悬浮歌词" />
  <img src="docs/showcase/26_playback_speed.webp" width="32%" alt="🆕 播放倍速独立弹窗" />
  <img src="docs/showcase/27_app_icons.webp" width="32%" alt="🆕 多款应用图标切换" />
</p>
<p align="center">
  <img src="docs/showcase/28_equalizer.webp" width="32%" alt="🆕 内置 5 段均衡器" />
  <img src="docs/showcase/29_immersive_lyrics.webp" width="32%" alt="🆕 沉浸歌词图片框三形态" />
</p>
</details>

<details>
<summary><b>🎧 沉浸播放、双语歌词与助眠（4 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/20_player.webp" width="24%" alt="听抓播放页" />
  <img src="docs/showcase/21_lyrics.webp" width="24%" alt="双语歌词" />
  <img src="docs/showcase/22_bookmark_clip.webp" width="24%" alt="场景书签与 A-B 片段剪辑" />
  <img src="docs/showcase/23_sleep_timer.webp" width="24%" alt="睡眠定时" />
</p>
</details>

<details>
<summary><b>🔍 曲库发现与社团 / CV 检索（6 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/01_daily_pick.webp" width="32%" alt="每天随机推荐" />
  <img src="docs/showcase/02_auto_aggregate.webp" width="32%" alt="社团自动聚合" />
  <img src="docs/showcase/03_official_series.webp" width="32%" alt="官方系列关联" />
</p>
<p align="center">
  <img src="docs/showcase/04_cv_filter.webp" width="32%" alt="CV 反查库存" />
  <img src="docs/showcase/05_search_hero.webp" width="32%" alt="多维搜索" />
  <img src="docs/showcase/06_genres_tags.webp" width="32%" alt="流派与标签" />
</p>
</details>

<details>
<summary><b>💿 作品详情、特典与听后感（5 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/07_custom_tag.webp" width="32%" alt="自定义标签" />
  <img src="docs/showcase/08_extras.webp" width="32%" alt="人物介绍与特典" />
  <img src="docs/showcase/09_video_playlist.webp" width="32%" alt="附赠视频选集" />
</p>
<p align="center">
  <img src="docs/showcase/10_album_detail.webp" width="32%" alt="作品页一站直达" />
  <img src="docs/showcase/11_rating_review.webp" width="32%" alt="四维打分与听后感" />
</p>
</details>

<details>
<summary><b>☁️ 多源云盘、离线与智能筛选（4 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/16_cloud.webp" width="24%" alt="云盘直连" />
  <img src="docs/showcase/17_offline.webp" width="24%" alt="离线下载与缓存复用" />
  <img src="docs/showcase/18_safe_listening.webp" width="24%" alt="锁屏脱敏与外放静音" />
  <img src="docs/showcase/19_smart_filter.webp" width="24%" alt="智能筛选列表" />
</p>
</details>

<details>
<summary><b>🎨 自定义外观与收听统计（4 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/12_home_modules.webp" width="24%" alt="自定义首页模块" />
  <img src="docs/showcase/13_view_custom.webp" width="24%" alt="定制列表视图" />
  <img src="docs/showcase/14_sort.webp" width="24%" alt="丰富排序依据" />
  <img src="docs/showcase/15_listening_stats.webp" width="24%" alt="收听统计与听音回顾卡片" />
</p>
</details>

<details>
<summary><b>🗺️ 一图总览（29 张全景合集）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/00_overview.webp" width="100%" alt="Yorune 宣传图集总览" />
</p>
</details>

## 下载 / Download

最新签名 APK 与对应源码归档见 [**GitHub Releases**](https://github.com/tdlac/Yorune/releases/latest)，每次发布的 Release Notes 均附带 **SHA-256** 校验值供核验。

## 本地构建 / Building

<details>
<summary>展开查看环境要求、Gradle 构建命令与签名配置</summary>

环境要求：JDK 21、Android SDK（`compileSdk 36` / `minSdk 24`）。

```bash
# 运行单元测试
./gradlew :musikr:testDebugUnitTest :app:testDebugUnitTest

# 构建 Debug APK
./gradlew :app:assembleDebug
```

若需构建自签 **Release APK**，在项目根目录创建 `keystore.properties`（已被 `.gitignore` 忽略，请勿提交）：

```properties
storeFile=yorune-release.jks
storePassword=your_store_password
keyAlias=yorune
keyPassword=your_key_password
```

也可以不落盘密码，改为设置环境变量（构建脚本优先读取 `keystore.properties`，缺失时回落到下列变量）：

```bash
export YORUNE_KEYSTORE_PATH=/absolute/path/to/yorune-release.jks
export YORUNE_KEYSTORE_PASSWORD=your_store_password
export YORUNE_KEY_ALIAS=yorune
export YORUNE_KEY_PASSWORD=your_key_password
```

然后执行：

```bash
./gradlew :app:assembleRelease
```

---

## 反馈 / Feedback

- 问题与建议请提交到 [GitHub Issues](https://github.com/tdlac/Yorune/issues)。报告播放或扫描异常时，请在应用内「关于 → 导出诊断日志」生成 `yorune_diagnostics_*.zip` 并一并附上。
- 源码与使用说明见[仓库主页](https://github.com/tdlac/Yorune)；上游 Auxio 的链接仅用于 GPLv3 署名，不提供本版本支持。

---

## 开源协议与致谢 / License & Attribution

- 本项目遵循 **GNU General Public License v3.0 (GPLv3)** 发布，完整协议文本见 [`LICENSE`](LICENSE)。
- Yorune 基于 Alexander Capehart 的开源项目 [Auxio](https://github.com/OxygenCobalt/Auxio)（v4.1.5）二次开发，上游原作者不维护亦不为本发行版提供支持。
- 运行时集成的第三方开源组件与许可清单详见 [`LICENSES.md`](LICENSES.md) 及 [`licenses/`](licenses/)。
