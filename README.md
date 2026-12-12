<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp" width="112" alt="Yorune icon" />
</p>

<h1 align="center"><b>Yorune</b></h1>

<p align="center">
  <b>把囤积变成随时能听的图书馆</b><br/>
  面向同人音声与专辑收藏的离线与云端音频播放器<br/>
  <sub>A calm, editorial Material 3 audio player crafted for voice works and album collections.</sub>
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
  <img src="docs/showcase/01_daily_pick.webp" width="24%" alt="发现页·今日推荐" />
  <img src="docs/showcase/10_album_detail.webp" width="24%" alt="作品页·一站直达" />
  <img src="docs/showcase/21_player.webp" width="24%" alt="听抓播放页" />
  <img src="docs/showcase/17_cloud.webp" width="24%" alt="云盘直连" />
</p>

## 简介 / Overview

**Yorune** 由 **tdlac** 基于 [Auxio](https://github.com/OxygenCobalt/Auxio) 4.1.5 深度定制开发，面向同人音声、ASMR 与专辑收藏场景，遵循 **Editorial Audio MD3** 设计语言。

> [!NOTE]
> 启动时每天最多静默检查一次 GitHub 最新 Release，发现新版本时在「关于」页提醒（亦可手动检查）。仅向 GitHub 公共 API 发起版本查询，**不上传任何个人信息**。

## 核心特性 / Features

| 模块 | 亮点能力 |
| :--- | :--- |
| **多源曲库融合** | 支持本地 SAF 目录、中国移动云盘/夸克网盘直连、WebDAV / AList、局域网 SMB/NAS；支持离线缓存与直接复用。 |
| **音声与专辑编排** | 社团/系列自动聚合、CV 反查库存、多值标签与自定义改标、DLsite 资料关联、特典图文/视频直翻、四维打分与购买记录。 |
| **沉浸聆听体验** | Media3 ExoPlayer 引擎、波形进度条、封面取色与 4 层主题配色、日文大字/中文小字双语歌词、场景书签、内置 MD3 均衡器与按轨睡眠定时。 |
| **高度自定义与防社死** | 自定义首页模块/视图/排序、复杂条件智能筛选、收听统计、仅 Wi-Fi 播放与外放自动静音保护。 |
| **完整备份与迁移** | 支持将设置、收听统计、评价、曲库索引与封面缓存打包导出为 `yorune_backup_*.zip` 并跨设备恢复。 |

## 界面预览 / Showcase

点击下方分组展开全部 **24 张功能展示图**：

<details open>
<summary><b>🎧 沉浸播放、双语歌词与助眠（4 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/21_player.webp" width="24%" alt="听抓播放页" />
  <img src="docs/showcase/22_lyrics.webp" width="24%" alt="双语歌词" />
  <img src="docs/showcase/23_bookmark.webp" width="24%" alt="场景书签" />
  <img src="docs/showcase/24_sleep_timer.webp" width="24%" alt="睡眠定时" />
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
<summary><b>💿 作品详情、特典与听后感（6 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/07_custom_tag.webp" width="32%" alt="自定义标签" />
  <img src="docs/showcase/08_extras.webp" width="32%" alt="人物介绍与特典" />
  <img src="docs/showcase/09_video_playlist.webp" width="32%" alt="附赠视频选集" />
</p>
<p align="center">
  <img src="docs/showcase/10_album_detail.webp" width="32%" alt="作品页一站直达" />
  <img src="docs/showcase/11_rating_review.webp" width="32%" alt="四维打分与听后感" />
  <img src="docs/showcase/12_purchase_record.webp" width="32%" alt="购买记录与资料整合" />
</p>
</details>

<details>
<summary><b>☁️ 多源云盘、离线与智能筛选（4 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/17_cloud.webp" width="24%" alt="云盘直连" />
  <img src="docs/showcase/18_offline.webp" width="24%" alt="离线下载与缓存复用" />
  <img src="docs/showcase/19_safe_play.webp" width="24%" alt="仅 Wi-Fi 与外放静音" />
  <img src="docs/showcase/20_smart_filter.webp" width="24%" alt="智能筛选列表" />
</p>
</details>

<details>
<summary><b>🎨 自定义外观与收听统计（4 张）</b></summary>
<br/>
<p align="center">
  <img src="docs/showcase/13_home_modules.webp" width="24%" alt="自定义首页模块" />
  <img src="docs/showcase/14_view_custom.webp" width="24%" alt="定制列表视图" />
  <img src="docs/showcase/15_sort.webp" width="24%" alt="丰富排序依据" />
  <img src="docs/showcase/16_stats.webp" width="24%" alt="收听统计" />
</p>
</details>

<details>
<summary><b>🗺️ 一图总览（24 张全景合集）</b></summary>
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
