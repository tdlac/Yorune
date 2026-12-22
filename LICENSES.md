# 许可证与第三方声明

本应用是基于 [Auxio](https://github.com/OxygenCobalt/Auxio) 4.1.5 的**非官方修改构建**（下称"本构建"）。本文说明本构建的授权状态、修改范围，以及随附的全部第三方组件。上游的声明页 <https://github.com/OxygenCobalt/Auxio/wiki/Licenses> 只覆盖上游自身的依赖，本构建的依赖已发生变化，以本文为准。

## 1. 整体授权

本构建的**全部**源码（含上游代码与本构建的新增/改写部分）以 **GNU GPLv3**（或更新版本）发布，全文见仓库根目录 [`LICENSE`](LICENSE)。

- 不得改用其它许可证，也不得附加 GPLv3 之外的限制条款；本项目的 `LICENSE` 中没有 GPLv3 §7 的附加条款。
- 上游源文件的 GPLv3 版权头与 `@author` 行全部保留。

## 2. 修改声明（GPLv3 §5a(2)）

本构建相对上游 4.1.5 的主要新增/改写部分：

| 位置 | 内容 |
| --- | --- |
| `app/src/main/java/org/oxycblt/auxio/webdav/` | WebDAV 流播、库构建与扫描、DLsite 元数据 |
| `app/src/main/java/org/oxycblt/auxio/review/` | 用户评价（专辑/曲目星级） |
| `app/src/main/java/org/oxycblt/auxio/detail/extra/` | 特典图片 / PDF / 文本 / 视频查看 |
| `app/src/main/java/org/oxycblt/auxio/playback/lyrics/` | 歌词仓库与显示 |
| `app/src/main/java/org/oxycblt/auxio/image/coil/WebDavRemoteFetcher.kt` | 封面远程取图 |
| `app/src/main/java/org/oxycblt/auxio/playback/`（面板部分） | 播放面板重写 |

上述文件沿用了仓库统一的版权头模板（由 `build.gradle` 里 spotless 的 `licenseHeaderFile("NOTICE")` 自动套用，写死为 `Copyright (c) <年份> Auxio Project`）。这些新增文件的实际作者为 **tdlac**；上游代码的版权归属与版权头保持不变。

§5a(2) 的字面要求是"修改过的文件要带显著声明说明其被修改"。本节按模块整体声明，是一种务实做法；若要改成在每个新增文件头补一行 `Portions copyright (c) 2026 tdlac`，先跑一次 `gradlew spotlessCheck` 验证——本仓的头部由 spotless 按 `NOTICE` 模板统一比对，我没有验证过额外补行会不会被判定为不合规。

## 3. 源码提供方式（GPLv3 §6）

分发本构建的 APK 即构成 GPLv3 意义上的传播，必须同时提供**该二进制对应的完整源码**（含上文新增模块与构建脚本），同为 GPLv3。

获取方式：**公开仓库 <https://github.com/tdlac/Yorune>**。与公开 APK 对应的源码位于该仓库 `main` 分支及相应版本 tag；应用内「链接与反馈 → 源代码」直接指向同一地址。仓库为 Public，任何下载者都可获取、修改和再分发对应源码，满足 GPLv3 §6。

APK 只通过 GitHub Releases 分发；每次发版应一并上传该 tag 的源码归档（GitHub 自动生成的 Source code 归档即可），确保二进制与源码一一对应。若日后把仓库改为私有，必须同步改为随 APK 附赠完整源码归档，否则再次构成对 §6 的违反。

## 4. 随附的第三方库

下表按本构建 `:app:dependencies releaseRuntimeClasspath` 的实际解析结果整理（即真正打进 APK 的运行时依赖），不是照抄 README。已随附的许可全文：[`licenses/Apache-2.0.txt`](licenses/Apache-2.0.txt)（覆盖下表绝大多数条目）；字体许可见第 5 节与 `licenses/` 目录；GPLv3 见根目录 `LICENSE`。

| 组件 | 作者 | 用途 | 许可证 |
| --- | --- | --- | --- |
| [androidx](https://github.com/androidx/androidx)（core / appcompat / activity / fragment / lifecycle / navigation / preference / recyclerview / viewpager2 / constraintlayout / coordinatorlayout / media / car.app / room / sqlite / window 等） | [Google](https://github.com/google) | 应用框架与索引数据库 | Apache-2.0 |
| [media3](https://github.com/androidx/media)（exoplayer / session / ui / common / datasource / **datasource-okhttp** / decoder / extractor / container / database，1.3.1） | Google | 播放与会话 | Apache-2.0 |
| [jellyfin-androidx-media](https://github.com/jellyfin/jellyfin-androidx-media)（`org.jellyfin.media3:media3-ffmpeg-decoder`，1.3.1+2，内含 [FFmpeg](https://ffmpeg.org/) 音频软解） | Jellyfin / FFmpeg Contributors | 软件音频解码（FLAC / ALAC / WMA 等兜底） | Apache-2.0（Java 封装） / LGPL-2.1+（FFmpeg 原生库） |
| [SMBJ](https://github.com/hierynomus/smbj)（0.15.0，已排除 BouncyCastle） | Jeroen van Erp (Hierynomus) | 局域网 SMB / NAS 直连 | Apache-2.0 |
| [Material Components](https://github.com/material-components/material-components-android)（1.14.0-alpha10） | Google | 界面组件 | Apache-2.0 |
| [Kotlin](https://github.com/JetBrains/kotlin) stdlib / parcelize、[coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[serialization](https://github.com/Kotlin/kotlinx.serialization)、annotations | JetBrains | 语言运行时 | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp)（4.12.0）+ [Okio](https://github.com/square/okio)（3.16.4） | Square | WebDAV 取流与缓存 IO | Apache-2.0 |
| [Coil 3](https://github.com/coil-kt/coil)（coil-core 3.4.0） | Coil-kt | 图片加载 | Apache-2.0 |
| [Timber](https://github.com/JakeWharton/timber)（5.0.1） | Jake Wharton | 日志 | Apache-2.0 |
| [FloatingActionButtonSpeedDial](https://github.com/Leinardi/FloatingActionButtonSpeedDial)（3.3.0） | Alessandro Cravotto | 主页浮动操作盘 | Apache-2.0 |
| [commons-text](https://github.com/apache/commons-text)（1.15.0）+ commons-lang3（3.20.0） | Apache Software Foundation | 模糊搜索 | Apache-2.0 |
| [Dagger 2 / Hilt](https://github.com/google/dagger)（2.59.2）、[Guava](https://github.com/google/guava)（33.7.2-android）、error_prone_annotations、jspecify | Google | 依赖注入 | Apache-2.0 |
| javax.inject / jakarta.inject | Oracle / Eclipse | 注入注解 | Apache-2.0 |
| jsr305（3.0.2） | FindBugs 项目 | 空值注解 | BSD-3-Clause |
| checker-qual（3.37.0） | [Checker Framework](https://github.com/typetools/checker-framework) 团队 | 类型检查注解 | MIT / GPL-2.0（含 Classpath Exception）双许可 |
| [Tasker Plugin Library](https://github.com/joaomgcd/TaskerPluginSample)（0.4.10） | João Dias | Tasker 集成 | GPLv3（POM 标为 "Tasker Plugin Sample License"，文本实为 GPLv3） |

与上游声明页的差异：

- 上游列的 Spotless、ktfmt、LeakCanary 只在**构建期**使用，不进 APK；本表只列随分发的运行时依赖。
- **本构建新增**：OkHttp / Okio / media3-datasource-okhttp（WebDAV 流播引入）、`org.jellyfin.media3:media3-ffmpeg-decoder`（内含 FFmpeg 音频软解，用于修复 Android 9 高通 `OMX.qti.audio.decoder.flac` 缺陷并增强多格式兼容）、SMBJ（局域网 SMB/NAS 直连），上游清单里没有。

## 5. 字体（上游清单未覆盖）

`app/src/main/res/font/` 中实际存在 6 个字体文件。它们**不是同一种许可证**：MiSans 是小米专有许可（**不是** SIL OFL），另外四个是 SIL OFL 1.1。

| 文件 | 字体与用途 | 版权方 | 许可证 | 随附许可全文 |
| --- | --- | --- | --- | --- |
| `misans_regular.ttf` | MiSans Regular——**小米官方未修改原文件**（Version 4.009，29,758 字形 / 29,571 码位），取自官方 `MiSans.zip` 的 `MiSans/ttf/MiSans-Regular.ttf`，SHA-256 `9c120f0a849bc0aa5048daae2a3c0f6eecd828b5b33fce682a9622833f5feea6`。UI 正文与标题主字体；`misans.xml` 中权重 400 指向本文件 | Beijing Xiaomi Mobile Software Co., Ltd.（版权声明 ID 0 内嵌于字体） | **MiSans 字体知识产权许可协议**（不可转让、可撤销，非 OFL） | [`licenses/MiSans-License.txt`](licenses/MiSans-License.txt) |
| `misans_semibold.ttf` | MiSans Semibold——**小米官方未修改原文件**（Version 4.009，29,758 字形 / 29,571 码位），取自官方 `MiSans.zip` 的 `MiSans/ttf/MiSans-Semibold.ttf`，SHA-256 `77c23f31ae124867778344970155a0c8d34a89897dedaab81aeee82ff00a4ce6`。`misans.xml` 中权重 600/700 指向本文件 | 同上 | 同上 | 同上 |
| `auxio_lyric_sc_bold.otf` | Auxio Lyric Sans SC Bold（4596 字形 / 4597 码位）—— [Noto Sans SC / Source Han Sans SC](https://github.com/notofonts/noto-cjk) Bold 700 的**修改版**：子集化并把 `hhea`/`OS_2` 垂直度量对齐到它替换掉的字体（880/−120，upm 1000），用于歌词中文显示 | 2014-2025 Adobe（保留字体名 "Source"）；修改：Auxio fork 2026 | SIL Open Font License 1.1 | [`licenses/NotoSansSC-OFL.txt`](licenses/NotoSansSC-OFL.txt) |
| `marcellus_regular.ttf` | Marcellus Regular——衬线展示体，品牌字 wordmark 专用（`typography.xml` 的 `TextAppearance.Auxio.Wordmark`，首页工具栏标题 + 关于页应用名，26sp）；只含拉丁字形，中日文回落系统字体 | Brian J. Bonislawsky DBA Astigmatic (AOETI)，保留字体名 "Marcellus" | SIL Open Font License 1.1 | [`licenses/Marcellus-OFL.txt`](licenses/Marcellus-OFL.txt) |
| `maple_mono_regular.ttf` | Maple Mono Regular——等宽字体，用于数字/代码风格文本（专辑详情、字幕编辑器、状态栏歌词样式等）；拉丁子集（113 字形），SHA-256 `2006e4e862cd6877230a0aac19a7fbcfda875c5b52d347d3b8301768186f4865` | 2022 The Maple Mono Project Authors，内嵌 name ID 0 保留原始版权声明 | SIL Open Font License 1.1 | [`licenses/MapleMono-OFL.txt`](licenses/MapleMono-OFL.txt) |
| `maple_mono_semibold.ttf` | Maple Mono SemiBold——同上字体的 Semibold 字重（113 字形），SHA-256 `9bc0ae9d27dd9c9738ac70d0dcc22aa9a0de345928231bfd4dcc0c2dbcbb602b`；`maple_mono.xml` 中权重 600/700 指向本文件 | 同上 | 同上 | 同上 |

### MiSans 的义务履行情况

小米《MiSans 字体知识产权许可协议》[官方原文](https://hyperos.mi.com/font/download)要求：

- **第 2(1) 条**："应在软件中特别注明使用了 MiSans 字体" → 应用「关于 → 第三方开源组件许可」对话框中已加入中英双语声明。
- **第 2(4) 条**："应在 MiSans 字体的任何副本中保留版权声明和本协议" → 字体文件 name ID 0 保留了小米版权声明；协议中英全文随附于 `licenses/MiSans-License.txt`。
- **第 2(3) 条**：禁止**单独**分发字体文件，但明确允许分发"使用 MiSans 字体创作的应用 App"等作品。本构建把字体作为 App 源码资源随 App 一并分发，不属于单独出租、再许可或售卖字体。
- **第 2(2) 条**：禁止"对 MiSans 字体或其任何单独组件进行改编或二次开发"。✅ 两个 MiSans 文件均为小米官方 TTF 原文件（从 <https://hyperos.mi.com/font/zh/download/> 的 `MiSans.zip` 中按原样提取，29,758 字形 / 29,571 码位），未做子集化、改名或任何字形/度量修改，符合本条要求。

代价是 APK 体积增加约 14 MB（两个字重各约 8 MB）。字体许可本身仍是可撤销、不可转让的专有许可，不是 OFL；若小米将来撤销授权，本项目需相应更换字体。

### OFL 字体的义务履行情况

- `auxio_lyric_sc_bold.otf` 是修改版：按 OFL 1.1「PERMISSION & CONDITIONS」第 (3) 条不得使用保留字体名 "Source"，故内部 family name 改为 `Auxio Lyric Sans SC`；name ID 0 保留 Adobe 版权声明与修改说明，许可全文随附，满足第 (2) 条。
- `maple_mono_regular.ttf` / `maple_mono_semibold.ttf` 是 Maple Mono 的拉丁子集（113 字形），font name ID 0 保留原版权声明，许可全文随附 `licenses/MapleMono-OFL.txt`；该字体未声明 Reserved Font Name，子集后沿用 "Maple Mono" 名称不违反 OFL 1.1 第 (3) 条。
- `inter_regular.otf` / `inter_semibold.otf` 已从 `res/font/` 删除；`licenses/Inter-OFL.txt` 仅作历史留存，不代表当前分发内容。

本构建不含任何厂商系统字体（早先的 `hiragino_sans_gb_w6.otf` 属大日本Screen/Apple 专有字体，无再分发权，已删除并由上述 OFL 子集替换）。

## 6. 参考过的项目（致谢，非义务）

上游声明列出的鸣谢，照录：[Material Files](https://github.com/zhanghai/MaterialFiles)（GPLv3）、[Music Player GO](https://github.com/enricocid/Music-Player-GO)（GPLv3）、[Vanilla Music](https://github.com/vanilla-music/vanilla)（GPLv3）、[Vinyl Music Player](https://github.com/AdrienPoupa/VinylMusicPlayer)（GPLv3）、[Mutagen](https://github.com/quodlibet/mutagen)（GPLv2）。这几项是**上游**的致谢，照抄进来是为了让这份文档自洽。其中四个是 GPLv3：即便上游真的移植了它们的代码，那部分仍以 GPLv3 分发，与本构建一致，不产生额外义务；Mutagen 是 GPLv2 且为 Python 项目，属于思路参考（GPLv2 与 GPLv3 不兼容，所以这里只能是参考，不能是移植）。

本构建追加：[namida](https://github.com/namidaco/namida) —— 播放面板参考过它的交互与规格，代码为 Kotlin 原生重写，**未复制其源码**。著作权只保护表达、不保护思路与实现方式，因此这里不产生许可义务，列为致谢纯属惯例。

边界（记住这一条就够）：若日后**逐行翻译**了对方的代码，那部分文件会成为衍生作品、落到对方许可证下，届时需要单独声明并把该文件按兼容条款发布。

另外：工作区原存的 `namida_ref/ui/` 是对方源码的摘录副本（130 个 `.dart`）。它只与"源码包往外发时该排除什么"有关（§8），与本应用的许可证无关；该参考目录已于 2026-11-28 从本工作区删除。

## 7. 原生二进制（`.so`）与 TagLib 说明

- **不含 TagLib**：上游 musikr 模块通过 JNI 使用 TagLib（LGPL-2.1），本构建未启用：`musikr/src/main/cpp/taglib/` 为空目录，`musikr/build.gradle` 中 `externalNativeBuild`/`cmake` 已注释，不承担 TagLib 义务。
- **随附 FFmpeg 软解库**：当前构建通过预编译依赖 `org.jellyfin.media3:media3-ffmpeg-decoder:1.3.1+2` 打入 `libffmpegJNI.so`（通过 `abiFilters` 仅保留 `arm64-v8a` 与 `armeabi-v7a`），遵循 LGPL-2.1+，与本项目 GPLv3 兼容。
- **16 KB 内存页兼容说明**：`1.3.1+2` 预编译的 `libffmpegJNI.so` 为 4 KB ELF 对齐（`p_align = 4096`）。运行时在 `ExoPlaybackStateHolder` 中通过 `FfmpegLibrary.isAvailable()` 防御性探测，若在强制 16 KB 内存页设备上无法加载则安全回落至系统 `MediaCodecAudioRenderer` 不崩溃；后续将 Media3 升级至 1.5+ 时需同步升级至 16 KB 对齐版 `media3-ffmpeg-decoder`。

## 8. 本地素材清理状态

2026-11-28 已从仓库工作区删除以下不参与构建的本地素材。后续打包时仍应确认它们没有被重新加入：

- `namida_ref/`（约 64 MB）——内含 `ui/` 下 namida 项目的 130 个 `.dart` 源码摘录，以及他人发布的 `caress-1.2.0-arm64.apk`。前者是别人的源码，后者是别人的二进制，都不该随我的源码包外发。
- `gemini chat/`、根目录的 `*.py` / `*.jsonl` / `*.log` 分析脚本与缓存——含本地曲库路径与抓包缓存。

## 9. 分发闸门清单（发第一个外部版本前逐条打勾）

1. ☑ §3 已填公开仓库 <https://github.com/tdlac/Yorune>；发 Release 时确认源码归档与 APK 使用同一 tag。
2. ☑ 关于页已新增「链接与反馈」卡片（源码 / 使用说明 / Issue），链接统一集中在 `util/ProjectLinks.kt`；上游 Auxio 链接仅保留为 GPLv3 署名，不再充当本项目源码。
3. ☑ 包名策略已定：`applicationId` 为 `io.github.tdlac.yorune`，`values/donottranslate.xml` 的 `pkg_authority_cover` 已同步为 `io.github.tdlac.yorune.image.CoverProvider`，不会与上游发生 provider authority 冲突。注意升级用户数据不会自动迁移。
4. ☑ 使用自己的 `yorune-release.jks` 签名（`keystore.properties` 不入库）；版本为 `1.2.0` / `versionCode 10200`，与上游 75 不冲突。
5. ☑ 应用名与图标已改为 Yorune：`rootProject.name`、`info_app_name`、`@mipmap/ic_launcher` 均已切换。
6. ☑ 按 §8 复核：密钥、APK、`release-page/`、`.agents/`、日志等均未进入 Git 追踪。
7. ☑ `LICENSES.md` 与 `licenses/` 已随源码入库。
8. ☑ 崩溃弹窗「报告」按钮已恢复，指向 `ProjectLinks.ISSUES`（Yorune 自己的 Issue 区），同时保留复制堆栈。
9. ☑ §5 的 MiSans 风险已处理：`misans_regular.ttf` / `misans_semibold.ttf` 已换成小米官方未修改原文件（29,758 字形 / 29,571 码位，SHA-256 见 §5），不再子集化；版权声明、协议全文与应用内署名齐备。
