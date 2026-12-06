# Auxio 4.1.5 播放页多布局方案补丁说明

本压缩包按标准 Android 项目目录组织（`app/src/main/...`），可直接解压覆盖到 `Auxio-4.1.5/` 仓库根目录，或直接交由 Qoder / Git 审查合入。

## 一、三套布局设计要点

| 布局预设 | 适用场景 | 核心结构与差异 |
| --- | --- | --- |
| **封面优先 (`COVER_FIRST`)** | 欣赏封面插图、默认习惯 | 完整保留现有 `fragment_playback_panel.xml`（含 `layout-h360dp` / `layout-h520dp`）、1:1 `ViewPager2` 轮播、单击切内嵌歌词、音频规格胶囊与自定义底栏 |
| **歌词优先 (`LYRICS_FIRST`)** | 边听边核对台本 / 双语字幕 | 与沉浸式全屏歌词（`FullscreenLyricsDialog` 的满幅模糊封面氛围底 + 自动淡化浮层）明确区分：保持「夜色留白」平色暗底与圆角台本卡片；顶部 64dp 紧凑作品卡（44dp 迷你封面 + 左对齐曲名/CV + 收藏 + 完整曲目菜单）；无歌词时居中展示静态封面与提示；**取消独立底栏、不保留独立均衡器与音频规格入口**，将循环与队列并入主控行以释放纵向台本空间；均衡器自动保留在顶栏 `[⋯]` 菜单中 |
| **紧凑信息 (`COMPACT_INFO`)** | 长轨同人音声、曲库管理 | 顶栏常驻作品/专辑名（点击进专辑）；左图右文头卡（96dp 封面 + 2 行折行标题 + CV/社团 + 收藏）；中部为**可自选、可拖拽排序的同人作品元数据摘要卡**；点底栏歌词按钮可在摘要卡与内嵌歌词之间平滑切换 |

## 二、紧凑模式可自选同人元数据字段（`CompactMetaField`）

可在 **设置 → 外观 → 紧凑模式作品摘要字段** 中自由勾选与拖拽排序（默认勾选前 5 项带 ★ 标记）：

- **作品编号 (`RJ_CODE`) ★**：优先取 `DoujinMeta.productId`，无 DLsite 记录时回退 `RjCodeExtractor`（点击进专辑）
- **社团 (`CIRCLE`) ★**：取 `DoujinAggregator.circleOf`，回退专辑艺术家（点击进专辑）
- **CV / 人物 (`CV_AND_CAST`)**：整合 `DoujinMeta.cv` 与 `albumCharacterNames`，回退曲目艺术家（点击进艺术家）
- **系列 (`SERIES`)**：取 `DoujinMeta.seriesName`（点击进专辑）
- **分类标签 (`GENRES`)**：取 `DoujinMeta.genres` 前 4 项，回退本地流派
- **听书进度 (`WORK_PROGRESS`) ★**：取 `WorkProgressStore`，展示已听轨数与当前轨号（点击进专辑）
- **场景书签 (`BOOKMARKS`) ★**：取 `BookmarkStore`，展示书签数量与最新备注，**点击直接打开 `BookmarkListDialogFragment`**
- **音频规格 (`AUDIO_SPEC`) ★**：取 `AudioFormatHelper.formatAudioSpec`（点击进歌曲详情）
- **发售日期 (`RELEASE_DATE`)**：取 `DoujinMeta.releaseDate`，回退曲目年份

## 三、改动文件清单

### 新增文件
- `app/src/main/java/org/oxycblt/auxio/playback/CompactMetaFormatter.kt`
- `app/src/main/java/org/oxycblt/auxio/playback/CompactMetaDialog.kt`
- `app/src/main/res/layout/fragment_playback_panel_host.xml`
- `app/src/main/res/layout/fragment_playback_panel_lyrics.xml`
- `app/src/main/res/layout/fragment_playback_panel_compact.xml`
- `app/src/main/res/layout/item_compact_meta_row.xml`
- `app/src/main/res/layout/dialog_compact_meta.xml`

### 修改文件
- `app/src/main/java/org/oxycblt/auxio/IntegerTable.kt`
- `app/src/main/java/org/oxycblt/auxio/playback/PlaybackLayout.kt`
- `app/src/main/java/org/oxycblt/auxio/playback/PlaybackSettings.kt`
- `app/src/main/java/org/oxycblt/auxio/playback/PlaybackViewModel.kt`
- `app/src/main/java/org/oxycblt/auxio/playback/PlaybackBottomActionController.kt`
- `app/src/main/java/org/oxycblt/auxio/playback/PlaybackPanelFragment.kt`
- `app/src/main/java/org/oxycblt/auxio/list/menu/MenuDialogFragmentImpl.kt`
- `app/src/main/java/org/oxycblt/auxio/settings/categories/UIPreferenceFragment.kt`
- `app/src/main/res/xml/preferences_ui.xml`
- `app/src/main/res/navigation/outer.xml`
- `app/src/main/res/values/settings.xml`
- `app/src/main/res/values/strings.xml` / `values-zh-rCN/strings.xml` / `values-zh-rTW/strings.xml`

## 四、本地合入与验证命令

覆盖文件后，在 `Auxio-4.1.5` 目录执行：

```bash
./gradlew --offline :app:compileDebugKotlin :app:testDebugUnitTest
```

> 提示：修改 `navigation/outer.xml` 后 Safe Args 会在编译时自动生成 `UIPreferenceFragmentDirections.compactMetaFields()`，无需手动编辑生成代码。
