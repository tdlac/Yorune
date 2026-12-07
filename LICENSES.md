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

获取方式：**待定** —— 本构建仍在开发中，源码仓库尚未公开。

在填上这一条之前不要把 APK 发给别人：没有对应的源码提供途径，分发即构成对 GPLv3 §6 的违反。可以先按「随 APK 一并附赠源码压缩包」或「公开仓库 + 在关于页写明地址」两种做法任选其一。

## 4. 随附的第三方库

下表按本构建 `:app:dependencies releaseRuntimeClasspath` 的实际解析结果整理（即真正打进 APK 的运行时依赖），不是照抄 README。已随附的许可全文：[`licenses/Apache-2.0.txt`](licenses/Apache-2.0.txt)（覆盖下表绝大多数条目）；字体许可见第 5 节与 `licenses/` 目录；GPLv3 见根目录 `LICENSE`。

| 组件 | 作者 | 用途 | 许可证 |
| --- | --- | --- | --- |
| [androidx](https://github.com/androidx/androidx)（core / appcompat / activity / fragment / lifecycle / navigation / preference / recyclerview / viewpager2 / constraintlayout / coordinatorlayout / media / car.app / room / sqlite / window 等） | [Google](https://github.com/google) | 应用框架与索引数据库 | Apache-2.0 |
| [media3](https://github.com/androidx/media)（exoplayer / session / ui / common / datasource / **datasource-okhttp** / decoder / extractor / container / database，1.3.1） | Google | 播放与会话 | Apache-2.0 |
| [Material Components](https://github.com/material-components/material-components-android)（1.14.0-alpha10） | Google | 界面组件 | Apache-2.0 |
| [Kotlin](https://github.com/JetBrains/kotlin) stdlib / parcelize、[coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[serialization](https://github.com/Kotlin/kotlinx.serialization)、annotations | JetBrains | 语言运行时 | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp)（4.12.0）+ [Okio](https://github.com/square/okio)（3.16.4） | Square | WebDAV 取流与缓存 IO | Apache-2.0 |
| [Coil 3](https://github.com/coil-kt/coil)（coil-core 3.4.0） | Coil-kt | 图片加载 | Apache-2.0 |
| [Timber](https://github.com/JakeWharton/timber)（5.0.1） | Jake Wharton | 日志 | Apache-2.0 |
| [FloatingActionButtonSpeedDial](https://github.com/Leinardi/FloatingActionButtonSpeedDial)（3.3.0） | Alessandro Cravotto | 主页浮动操作盘 | Apache-2.0 |
| [commons-text](https://github.com/apache/commons-text)（1.15.0）+ commons-lang3（3.20.0） | Apache Software Foundation | 模糊搜索 | Apache-2.0 |
| [Dagger 2 / Hilt](https://github.com/google/dagger)（2.59.2）、[Guava](https://github.com/google/guava)（32.1.3-android）、error_prone_annotations、jspecify | Google | 依赖注入 | Apache-2.0 |
| javax.inject / jakarta.inject | Oracle / Eclipse | 注入注解 | Apache-2.0 |
| jsr305（3.0.2） | FindBugs 项目 | 空值注解 | BSD-3-Clause |
| checker-qual（3.37.0） | [Checker Framework](https://github.com/typetools/checker-framework) 团队 | 类型检查注解 | MIT / GPL-2.0（含 Classpath Exception）双许可 |
| [Tasker Plugin Library](https://github.com/joaomgcd/TaskerPluginSample)（0.4.10） | João Dias | Tasker 集成 | GPLv3（POM 标为 "Tasker Plugin Sample License"，文本实为 GPLv3） |

与上游声明页的差异：

- 上游列的 Spotless、ktfmt、LeakCanary 只在**构建期**使用，不进 APK；本表只列随分发的运行时依赖。
- **本构建新增**：OkHttp / Okio / media3-datasource-okhttp（WebDAV 流播引入），上游清单里没有。

## 5. 字体（上游清单未覆盖）

`app/src/main/res/font/` 中实际存在 4 个字体文件。它们**不是同一种许可证**：MiSans 是小米专有许可（**不是** SIL OFL），另外两个是 SIL OFL 1.1。

| 文件 | 字体与用途 | 版权方 | 许可证 | 随附许可全文 |
| --- | --- | --- | --- | --- |
| `misans_regular.ttf` | MiSans Regular（Version 4.009，5103 字形 / 5089 码位）。UI 正文与标题主字体；`misans.xml` 中权重 400 指向本文件 | Beijing Xiaomi Mobile Software Co., Ltd.（版权声明 ID 0 内嵌于字体） | **MiSans 字体知识产权许可协议**（不可转让、可撤销，非 OFL） | [`licenses/MiSans-License.txt`](licenses/MiSans-License.txt) |
| `misans_semibold.ttf` | MiSans Semibold（Version 4.009，5103 字形）。`misans.xml` 中权重 600/700 指向本文件；品牌字 wordmark 也使用本文件（`typography.xml` 的 `TextAppearance.Auxio.Wordmark`，26sp） | 同上 | 同上 | 同上 |
| `auxio_lyric_sc_bold.otf` | Auxio Lyric Sans SC Bold（4596 字形 / 4597 码位）—— [Noto Sans SC / Source Han Sans SC](https://github.com/notofonts/noto-cjk) Bold 700 的**修改版**：子集化并把 `hhea`/`OS_2` 垂直度量对齐到它替换掉的字体（880/−120，upm 1000），用于歌词中文显示 | 2014-2025 Adobe（保留字体名 "Source"）；修改：Auxio fork 2026 | SIL Open Font License 1.1 | [`licenses/NotoSansSC-OFL.txt`](licenses/NotoSansSC-OFL.txt) |
| `marcellus_regular.ttf` | Marcellus Regular——上游遗留字体。wordmark 改用 MiSans 后已无任何代码引用；源码树中保留，Release APK 经资源压缩后不会打包 | Brian J. Bonislawsky DBA Astigmatic (AOETI)，保留字体名 "Marcellus" | SIL Open Font License 1.1 | [`licenses/Marcellus-OFL.txt`](licenses/Marcellus-OFL.txt) |

### MiSans 的义务履行情况

小米《MiSans 字体知识产权许可协议》[官方原文](https://hyperos.mi.com/font/download)要求：

- **第 2(1) 条**："应在软件中特别注明使用了 MiSans 字体" → 应用「关于 → 第三方开源组件许可」对话框中已加入中英双语声明。
- **第 2(4) 条**："应在 MiSans 字体的任何副本中保留版权声明和本协议" → 字体文件 name ID 0 保留了小米版权声明；协议中英全文随附于 `licenses/MiSans-License.txt`。
- **第 2(3) 条**：禁止**单独**分发字体文件，但明确允许分发"使用 MiSans 字体创作的应用 App"等作品。本构建把字体作为 App 源码资源随 App 一并分发，不属于单独出租、再许可或售卖字体。
- **第 2(2) 条**：禁止"对 MiSans 字体或其任何单独组件进行改编或二次开发"。

⚠️ **未决风险（发布前必须处理）**：当前两个 MiSans 文件各只有 5103 字形 / 5089 码位，明显少于小米官方全字库（约 29000 字符），呈现为**子集化产物**。若这些文件是在本地用 fontTools 裁剪生成的，则与第 2(2) 条冲突，小米可据第 5 条随时终止授权。可选处理方式：

- **方案 A（推荐）**：换成官方未修改的 MiSans 文件，或改用 SIL OFL 字体（例如本仓库已有的 Noto Sans SC 子集同族），彻底移除该风险；
- **方案 B**：保留现状，但在发布说明中如实披露子集化事实，并自行承担授权被撤销的风险。

在方案 A 完成前，不应把本项目表述为"完全合规"。

### OFL 字体的义务履行情况

- `auxio_lyric_sc_bold.otf` 是修改版：按 OFL 1.1「PERMISSION & CONDITIONS」第 (3) 条不得使用保留字体名 "Source"，故内部 family name 改为 `Auxio Lyric Sans SC`；name ID 0 保留 Adobe 版权声明与修改说明，许可全文随附，满足第 (2) 条。
- `inter_regular.otf` / `inter_semibold.otf` 已从 `res/font/` 删除；`licenses/Inter-OFL.txt` 仅作历史留存，不代表当前分发内容。

本构建不含任何厂商系统字体（早先的 `hiragino_sans_gb_w6.otf` 属大日本Screen/Apple 专有字体，无再分发权，已删除并由上述 OFL 子集替换）。

## 6. 参考过的项目（致谢，非义务）

上游声明列出的鸣谢，照录：[Material Files](https://github.com/zhanghai/MaterialFiles)（GPLv3）、[Music Player GO](https://github.com/enricocid/Music-Player-GO)（GPLv3）、[Vanilla Music](https://github.com/vanilla-music/vanilla)（GPLv3）、[Vinyl Music Player](https://github.com/AdrienPoupa/VinylMusicPlayer)（GPLv3）、[Mutagen](https://github.com/quodlibet/mutagen)（GPLv2）。这几项是**上游**的致谢，照抄进来是为了让这份文档自洽。其中四个是 GPLv3：即便上游真的移植了它们的代码，那部分仍以 GPLv3 分发，与本构建一致，不产生额外义务；Mutagen 是 GPLv2 且为 Python 项目，属于思路参考（GPLv2 与 GPLv3 不兼容，所以这里只能是参考，不能是移植）。

本构建追加：[namida](https://github.com/namidaco/namida) —— 播放面板参考过它的交互与规格，代码为 Kotlin 原生重写，**未复制其源码**。著作权只保护表达、不保护思路与实现方式，因此这里不产生许可义务，列为致谢纯属惯例。

边界（记住这一条就够）：若日后**逐行翻译**了对方的代码，那部分文件会成为衍生作品、落到对方许可证下，届时需要单独声明并把该文件按兼容条款发布。

另外：工作区原存的 `namida_ref/ui/` 是对方源码的摘录副本（130 个 `.dart`）。它只与"源码包往外发时该排除什么"有关（§8），与本应用的许可证无关；该参考目录已于 2026-11-28 从本工作区删除。

## 7. 关于 TagLib（本构建不适用）

上游 musikr 模块通过 JNI 使用 TagLib（LGPL-2.1）。**本构建不含 TagLib**：`musikr/src/main/cpp/taglib/` 为空目录，`musikr/build.gradle` 中 `externalNativeBuild`/`cmake` 已注释，且构建产物 APK 内没有任何 `.so`。因此本构建不承担 TagLib 的 LGPL 义务；若日后恢复原生元数据解析，需重新评估。

## 8. 本地素材清理状态

2026-11-28 已从仓库工作区删除以下不参与构建的本地素材。后续打包时仍应确认它们没有被重新加入：

- `namida_ref/`（约 64 MB）——内含 `ui/` 下 namida 项目的 130 个 `.dart` 源码摘录，以及他人发布的 `caress-1.2.0-arm64.apk`。前者是别人的源码，后者是别人的二进制，都不该随我的源码包外发。
- `gemini chat/`、根目录的 `*.py` / `*.jsonl` / `*.log` 分析脚本与缓存——含本地曲库路径与抓包缓存。

## 9. 分发闸门清单（发第一个外部版本前逐条打勾）

1. ☐ §3 填上源码获取方式，并确认该途径在发布后至少 3 年内可用。
2. ☐ 把关于页的 `LINK_SOURCE` / `LINK_LICENSES` 从上游换成 fork 仓库（`app/src/main/java/org/oxycblt/auxio/settings/AboutFragment.kt` 的 companion object）。
3. ☐ 决定包名策略：沿用 `org.oxycblt.auxio` 则与原版互斥安装（签名不同必须卸载）；换 `applicationId` 则用户数据落在新空目录、首次运行必须全量重扫，且 `CoverProvider` 的 authority 是硬编码字符串（`values/donottranslate.xml`），要手工同步改，否则与原版同装会 `INSTALL_FAILED_CONFLICTING_PROVIDER`。
4. ☐ 用自己的 keystore 签名；`versionName` 加 fork 后缀（如 `4.1.5-tdlac.1`），`versionCode` 不要与上游 75 同号，避免升级语义混乱。
5. ☐ 走 L1 换应用名与图标，避免被当成官方 Auxio：`values/donottranslate.xml` 的 `info_app_name`（消费点 4 处：manifest label、`music/service/TabNode.kt` 的车机根节点、`fragment_home.xml`、`fragment_about.xml`）；图标除了 `@mipmap/ic_launcher` 还有 `drawable/ic_auxio_24`（桌面小部件 `widget_default.xml` 与播放通知 `LyricNotificationManager.kt`）两处容易漏。
6. ☐ 按 §8 确认本地素材、构建缓存和临时分析产物未重新进入源码包。
7. ☐ 源码包与 APK 说明里都带上 `LICENSES.md` 与 `licenses/`。
8. ☐ 崩溃弹窗的「报告」按钮加回来，指向 fork 自己的反馈渠道（`home/ErrorDetailsDialog.kt`，本轮已摘除）。
9. ☐ **处理 §5 的 MiSans 子集化风险**：确认 `misans_*.ttf` 是小米官方原文件，或换成未修改的官方文件 / OFL 字体；在此之前不要声称完全合规。
