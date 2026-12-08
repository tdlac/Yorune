<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp" width="112" alt="Yorune icon" />
</p>
<h1 align="center"><b>Yorune</b></h1>
<p align="center">
  面向同人音声与专辑收藏的离线与云端音频播放器<br/>
  A calm, editorial Material 3 audio player crafted for voice works and album collections.
</p>
<p align="center">
  <img alt="Version" src="https://img.shields.io/github/v/release/tdlac/Yorune?style=flat&label=version&color=1E2430" />
  <a href="LICENSE"><img alt="License: GPL v3" src="https://img.shields.io/badge/license-GPL%20v3-C49A62?style=flat" /></a>
  <img alt="Min SDK" src="https://img.shields.io/badge/API-24%2B-5B6D8A?style=flat" />
</p>

---

## 下载 / Download

最新签名 APK 与对应源码归档见 [Releases](https://github.com/tdlac/Yorune/releases/latest)，每次发布的 Release notes 中附 SHA-256 校验值。

---

## 简介 / Overview

**Yorune** 由 **tdlac** 基于 [Auxio](https://github.com/OxygenCobalt/Auxio) 4.1.5 深度定制开发，面向同人音声、ASMR 与专辑收藏场景，遵循 **Editorial Audio MD3** 设计语言。

### 核心特性
- **应用内更新提醒**：启动时每天最多一次静默检查 GitHub 最新 Release，发现新版本时在「关于」页提示；也可随时手动检查。仅向 GitHub 公共 API 发起版本查询，不上传任何个人信息。
- **多源曲库融合**：支持本地 SAF 目录、WebDAV、局域网 SMB/NAS 与网盘直连，支持音频缓存与离线优先浏览。
- **音声与专辑编排**：支持社团/系列聚合、多值标签分隔符、自定义主页模块、智能筛选与 DLsite 资料关联及本地化索引。
- **沉浸聆听体验**：基于 Media3 ExoPlayer 引擎，支持波形进度条、封面取色与 4 层自定义主题配色、内嵌/全屏/桌面悬浮歌词、内置 MD3 均衡器与睡眠定时器。
- **完整备份与迁移**：支持将设置、收听统计、评价、曲库索引与封面缓存打包导出为 `yorune_backup_*.zip` 并跨设备恢复。

---

## 本地构建 / Building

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
