---
trigger: always_on
description: Yorune（Auxio 4.1.5 衍生版）项目强制设计规则与工程踩坑点约束，所有 UI/布局/主题/交互改动必须严格遵循。
---

# Yorune 设计规则与工程踩坑点（项目级强制约束）

> **生效范围**：本项目（Yorune / Auxio 4.1.5）内所有新增页面、弹窗、抽屉、组件与重构任务必须严格遵循。
> **约束原则**：仅遵循已确认的规范；标注为 **`待确认`** 的边界项在实施前须先向用户确认，严禁擅自臆造偏好或技术要求。

---

## 一、视觉风格

### 1.1 整体风格定位（Editorial Audio MD3）
- **适用范围**：全应用所有页面、抽屉、弹窗与详情页。
- **具体要求**：
  - 遵循 **Editorial Audio MD3（编排感静奢音声播放器）** 气质：克制低饱和、强排版层次、圆角语义卡片分组、清晰元数据胶囊、充足呼吸留白。
  - 品牌名称统一为 **Yorune**，面向同人音声/专辑收藏与长时聆听场景。
  - 所有视觉尺寸与颜色优先引用集中式 Token（`app/src/main/res/values/tokens.xml`）与 Material 3 主题语义属性（`?attr/color*`）。
- **禁止事项**：
  - 禁止在文案或说明中残留上游名称 `Auxio`。
  - 禁止引入高饱和彩虹装饰色或无语义的彩色底块（如按哈希分配彩虹色相）。
  - 禁止新写复杂弹窗沿用旧式原生无边框 `AlertDialog` 裸排版。
- **例外条件**：简单二次确认弹窗（仅含标题、一段说明、`取消/确认` 两按钮）允许沿用标准 `MaterialAlertDialogBuilder`；**关于页与开源许可证内的 GPLv3 上游 Auxio 署名与仓库致谢予以豁免**。

### 1.2 封面呈现风格
- **适用范围**：发现页、专辑/社团/艺术家/流派网格、各详情页头部封面。
- **具体要求**：
  - 封面比例支持三档选择（`ImageSettings.kt`）：默认 **原尺寸（`ORIGINAL`）**，可选 **强制方形（`1:1`）** 与 **强制横幅（`4:3`）**。
  - 原尺寸模式下封面直接浮于画布之上，**不得出现灰底外框、上下灰条或卡片阴影**。
- **禁止事项**：
  - 禁止在有图封面的外层 `MaterialCardView` 上保留默认灰色背景或 `cardElevation > 0dp`。
  - 禁止在流派/歌单多图拼贴画布上使用灰色底色。
- **例外条件**：无封面回退到占位图标（`NullCover` 或空集合）时，允许保留灰色卡片底色以维持图标识别度。

---

## 二、布局结构

### 2.1 页面级容器与层级
- **适用范围**：主页、设置页、独立二级设置页（如「云端存储」）、详情页。
- **具体要求**：
  - **独立扩展型模块**（如「云端存储」多源管理）必须做成独立二级 Fragment 页面（顶部返回 `MaterialToolbar` + `NestedScrollView` 卡片列表），不得塞进固定 Tab 弹窗。
  - **三类聚合详情页（社团 / 艺术家 / 流派）头部结构统一**：`CollapsingToolbarLayout` + 左侧 `104dp × 104dp` 透明底 `16dp` 圆角封面卡 + 右侧信息区 + 底部 `MaterialDivider` + `TabLayout`。
  - **详情页标题消重**：头部展开时 `Toolbar` 标题必须为空，滚动折叠（约 `≥ 72%` 折叠行程）后再显现。
- **禁止事项**：
  - 禁止在「发现」页常驻右下角随机播放悬浮 FAB（避免遮挡「最近收听 → 更多 >」）。
  - 禁止将多个互相独立的网盘直连与 WebDAV 塞进互斥 2-Tab 弹窗。
- **例外条件**：**专辑详情页作为单品展示特例，保留当前全宽 4:3 大封面 + 独立信息卡 + 分段胶囊 Tab + 吸顶条布局**；专辑、艺术家、流派、社团等纯列表/网格 Tab 允许保留随机播放 FAB；**真平板/展开折叠屏（`sw600dp`）启用详情页双栏，`sw600dp-w720dp` 启用播放+队列双栏；手机横屏（`sw < 600dp`）统一使用单栏紧凑横向布局**。

### 2.2 模态容器分类与结构
- **适用范围**：全应用所有弹窗（Dialog）与底部抽屉（BottomSheet）。
- **具体要求**：
  - **居中模态卡片**（睡眠定时器、智能筛选、多值分隔符、云端源配置、悬浮歌词样式）：
    - 外层统一为 `RoundModeMaterialCardView`，圆角 `@dimen/token_radius_modal`（`28dp`），描边 `1dp` `?attr/colorOutlineVariant`，背景 `?attr/colorSurfaceContainer`，窗口透明居中。
    - 三段式固定骨架：**顶部标题栏（左标题 + 右关闭 `×`）+ 细分割线 → 中间 `NestedScrollView` 滚动内容区 → 细分割线 + 底部右对齐操作栏（取消 + 主色胶囊主按钮）**。
    - 长内容弹窗高度受限于屏幕高度的 `84%` 左右，防止截断按钮。
  - **底部抽屉**（排序依据、曲目更多操作、定制视图、自定义播放页）：
    - 统一继承 `ViewBindingBottomSheetDialogFragment`，强制 `skipCollapsed = true`、`state = STATE_EXPANDED`，根布局自动叠加 `navigationBars` 底部安全区 Inset。
    - 顶部配 `BottomSheetDragHandleView` + 标题行 + 细分割线。
- **禁止事项**：
  - 禁止底部抽屉以半展开（`STATE_COLLAPSED`）打开导致底部按钮被挤出屏幕。
  - 禁止底部抽屉按钮或最底行 Chip 与系统手势横条重叠。
- **例外条件**：首页右上角溢出菜单形态 **`待确认`**。

### 2.3 底部悬浮迷你播放条遮挡防护
- **适用范围**：所有承载底部悬浮迷你播放条的主页面与详情页。
- **具体要求**：
  - 悬浮迷你条下方至屏幕底部之间必须绘制与画布一致的渐变淡出与实心托底（`PlaybackBottomSheetBehavior.kt`）。
  - 可滚动列表底部预留充足 `paddingBottom`（常规 `88dp`–`96dp` 且 `clipToPadding="false"`）。
- **禁止事项**：禁止底层列表文字或封面从悬浮迷你条下方与手势条之间的缝隙透出。
- **例外条件**：无。

### 2.4 信息架构与设置归类
- **适用范围**：设置主页及全部设置子页。
- **具体要求**：
  - **唯一入口原则**：同类功能只保留一处主入口（播放页自定义收敛为单一「自定义播放页」入口；均衡器统一收口至 App 内置 MD3 均衡器）。
  - **临时动作不进持久化设置**：一次性倒计时工具（如睡眠定时器）仅保留在播放页、曲目菜单等实时场景，不放入全局设置页。
  - **作用范围显式标注**：仅对本地曲库生效的开关（如本地自动重载、本地并发扫描加速）必须在标题与副标题中明确标注「仅限本地曲库」。
  - **无效开关零容忍**：在目标曲库架构下无法产生实际效果的开关必须移除。
- **禁止事项**：禁止在设置页平铺重复的配置项，禁止保留无实际作用的开关。
- **例外条件**：备份恢复后缺少 WebDAV 密码时的引导跳转允许直达配置弹窗。

---

## 三、色彩

### 3.1 四层配色模型与表面色阶体系（深浅色通用）
- **适用范围**：全应用浅色模式、深色模式、纯黑深色模式，以及所有内置预设与自定义 4 层主题。
- **具体要求**：
  - 全站主题统一采用 **4 层颜色种子模型**（`AccentLayerSeeds`，由 `AccentPalette.deriveScheme()` 推导并经 `AccentThemer.applyPalette()` 通过 `ColorResourcesOverride` 覆写）：
    - **第 1 层（画布 `canvas`）**：主页、设置页、详情页背景（`?attr/colorSurface` / `colorBackground`）；纯黑深色模式强制锁定 `#000000`。
    - **第 2 层（容器与播放承托 `container`）**：语义分组卡片（`?attr/colorSurfaceContainerLow` / `?attr/colorSurfaceContainer`）、弹窗、悬浮迷你条与播放页底色（`R.color.playback_surface*`）。
    - **第 3 层（主强调色 `primary`）**：核心按钮、播放/暂停键、进度条与激活态控件（`?attr/colorPrimary`、`?attr/colorPrimaryContainer`、`playbackAccent`）。
    - **第 4 层（次级点缀色 `secondary`）**：格式胶囊、状态徽章、次级高亮（`?attr/colorSecondary`、`?attr/colorSecondaryContainer`、`?attr/colorTertiary`）。
  - 所有文字与前景对比色均通过 HCT + WCAG 2.1 对比度守护（正文/主控件 `≥ 4.5:1`，次级组件 `≥ 3.0:1`）自动推导，不开放手动文字层。
- **禁止事项**：
  - 禁止在布局 XML 或业务 Kotlin 中硬编码 `#RRGGBB` / `#AARRGGBB` 替代主题表面色、文字色或主色。
  - 禁止在资料页系列分组中使用哈希生成的彩虹色。
  - 禁止擅自覆盖用户选择的主题配色或自定义 4 层种子色。
- **例外条件**：封面角标深色半透明蒙层上允许 `#FFFFFF`；悬浮歌词预览底色切换允许专用预设色值。

### 3.2 动态强调色、封面取色与配色持久化约束
- **适用范围**：播放页进度条（`WavySlider.kt`）、播放控制控件、4 层预设与自定义配色方案（`Accent.kt`、`AccentThemer.kt`）。
- **具体要求**：
  - 开启「封面取色」时，进度条滑块圆点（`thumb`）与已播放波浪轨道（`activeTrack` / `wavePaint`）必须保持完全一致的强调色；播放强调色必须基于当前实际 `R.color.playback_surface` 背景色执行 WCAG 对比度守护。
  - 自定义配色所有层种子色统一以 **24-bit RGB（`seed and 0x00FFFFFF`）** 存储，未设置哨兵为 `-1`，读取统一经 `AccentThemer.normalizeStoredSeed()` 还原为不透明 ARGB。
  - `Accent.DYNAMIC`（`16`）与 `Accent.CUSTOM`（`17`）的持久化索引必须永久保持不变；新增预设仅可追加在 `18+`，通过 `Accent.DISPLAY_ORDER` 控制界面展示顺序。
- **禁止事项**：
  - 禁止同一进度条出现滑块与已播轨道双色割裂。
  - 禁止使用 `raw >= 0` 判断带 Alpha 的 ARGB 整数是否已设置。
  - 禁止在 `ColorResourcesOverride` 中覆写 `R.color.playback_accent` / `R.color.playback_on_accent`（会破坏 `PlaybackAccent.detectRoles()` 哨兵识别）。
- **例外条件**：无。

---

## 四、字体

### 4.1 集中式字号阶梯
- **适用范围**：所有新建与重构页面、弹窗、抽屉、卡片。
- **具体要求**：统一引用 `app/src/main/res/values/tokens.xml` 的 7 档字号 Token：
  - `@dimen/token_text_overline`（`11sp`）：协议胶囊、微标签、次级角标。
  - `@dimen/token_text_caption`（`12sp`）：辅助说明、状态文案、滑杆数值、详情计数。
  - `@dimen/token_text_body_sm`（`13sp`）：分组小标题（加粗 + `colorOnSurfaceVariant` 或 `colorPrimary`）、输入框正文、次级按钮。
  - `@dimen/token_text_body`（`14sp`）：常规列表项正文、复选框文字、主要按钮文字。
  - `@dimen/token_text_title_sm`（`16sp`）：卡片主标题、详情页主体标题。
  - `@dimen/token_text_title_md`（`18sp`）：居中模态弹窗标题（`inter_semibold`）。
  - `@dimen/token_text_title_lg`（`20sp`）：底部抽屉大标题（加粗）。
- **禁止事项**：
  - 禁止新增 `11.5sp`、`12.5sp`、`13.5sp` 等非阶梯碎字号。
  - 禁止在抽屉内将二级分组标题设为与主标题同级的过大字号。
- **例外条件**：悬浮歌词实时预览字号由用户滑杆动态控制（`10sp`–`34sp`）。

### 4.2 字体家族与等宽数字
- **适用范围**：品牌标识、标题、技术规格/数值。
- **具体要求**：
  - 首页品牌名 `Yorune` 保持现有衬线体气质；弹窗/卡片标题使用 `@font/inter_semibold` 或系统粗体。
  - 音频格式规格胶囊支持按可用宽度自动三级降级缩略（完整规格 → 格式+码率 → 仅格式），禁止挤压换行。
  - 全站等宽字体（`monospace`）统一 `TextAppearance` 命名规范 **`待确认`**。
- **禁止事项**：禁止短标签按钮（如 `15分`、`30分`）发生文字折行。
- **例外条件**：无。

---

## 五、间距

### 5.1 4dp 基准网格
- **适用范围**：所有新建与重构布局的内边距与外边距。
- **具体要求**：严格基于 `tokens.xml` 的 4dp 网格：
  - `@dimen/token_space_xs`（`4dp`）：紧邻图标与文字、主副标题微间距。
  - `@dimen/token_space_sm`（`8dp`）：同类按钮间距、Chip 横向间距、小区块间距。
  - `@dimen/token_space_md`（`12dp`）：卡片内部区块间距、卡片间垂直间距。
  - `@dimen/token_space_lg`（`16dp`）：标准卡片内边距、常规容器左右留白。
  - `@dimen/token_space_xl`（`20dp`）：独立二级页左右页边距、居中弹窗与底部抽屉左右内边距。
  - `@dimen/token_space_2xl`（`24dp`）：大区块垂直分隔。
- **禁止事项**：禁止在新建布局中随意使用非 4dp 网格硬编码值（除输入框 `14dp` 圆角等已确认规格外）。
- **例外条件**：`1dp` 分割线（`@dimen/token_divider_height`）与 `2dp` 主副文本微间距允许使用。

---

## 六、组件样式

### 6.1 圆角家族
- **适用范围**：全应用所有卡片、输入框、按钮、徽章与模态框。
- **具体要求**：统一引用 `tokens.xml`：
  - `@dimen/token_radius_xs`（`8dp`）：微容器（仅历史兼容）。
  - `@dimen/token_radius_sm`（`12dp`）：网格封面卡片圆角。
  - `14dp`：`TextInputLayout.OutlinedBox` 四角圆角、系列子块卡片圆角、紧凑方胶囊按钮。
  - `@dimen/token_radius_md`（`16dp`）：详情页头部封面卡、模态框内部语义分组卡片。
  - `@dimen/token_radius_lg`（`20dp`）：独立页面主卡片（如云端存储源卡片、摘要卡）。
  - `@dimen/token_radius_modal`（`28dp`）：居中模态弹窗外框。
  - `@dimen/token_radius_pill`（`999dp`）：所有筛选/标签 Chip、胶囊按钮、协议/状态小徽章。
- **禁止事项**：禁止混用直角输入框、方角 Chip（`4dp`/`8dp`）或未描边的杂乱圆角块。
- **例外条件**：封面圆角受用户「圆角尺度」设置全局缩放影响。

### 6.2 卡片、输入框、Chip 与按钮规范
- **适用范围**：设置子页、模态弹窗、底部抽屉、资料页。
- **具体要求**：
  - **语义分组卡片**：`RoundModeMaterialCardView`，`cardBackgroundColor="?attr/colorSurfaceContainerLow"`、`cardElevation="0dp"`、`strokeWidth="1dp"`、`strokeColor="?attr/colorOutlineVariant"`。
  - **输入框**：`Widget.Material3.TextInputLayout.OutlinedBox` + `14dp` 圆角；多值自定义输入必须在右侧提供 **「添加」按钮**，下方用带 `×` 关闭图标的胶囊 Chip 展示已添加项。
  - **列表配置行**：首页模块等排序开关弹窗仅保留 `[复选框 + 标题] [编辑（若需）] [拖拽手柄]`，与「媒体库标签」一致。
  - **图标徽章**：曲目菜单 `@dimen/token_icon_badge`（`34dp`），云端存储源卡片 `@dimen/token_icon_badge_lg`（`40dp`）圆形底。
  - **主/次按钮**：主操作用实心/Tonal 胶囊按钮（高 `40dp` 或 `48dp`），次操作用文本或描边胶囊按钮。
  - **网格封面卡片点击态**：发现页、专辑/社团/艺术家网格及详情网格统一使用 `@drawable/bg_grid_card_item`（`14dp` 圆角遮罩水波纹 + 选中态）配合内部 `12dp` 圆角 `RoundModeMaterialCardView`，禁止在网格卡片上使用 `selectableItemBackgroundBorderless`（避免大圆形水波纹错位）或直角 `ui_item_bg`。
- **禁止事项**：禁止用旧式自定义矩形 `EditText` 背景替代 `TextInputLayout`；禁止只给输入框不给「添加」与已添加项管理。
- **例外条件**：原生 `Preference` 列表项由设置框架统一渲染。

---

## 七、交互状态

### 7.1 禁用态与条件联动
- **适用范围**：所有依赖前置条件的开关与按钮。
- **具体要求**：
  - 条件不满足时必须显式置为禁用态并提示原因（如显式「浅色」主题下禁用「纯黑深色」）。
  - 未配置凭据的云端源点击启用开关时自动拦截并弹出该源专属配置弹窗。
- **禁止事项**：禁止在条件不满足时保持开关可点击却无反馈。
- **例外条件**：无。

### 7.2 播放页内嵌歌词与底栏交互
- **适用范围**：播放页「封面优先」与「歌词优先」两种布局。
- **具体要求**：
  - 封面优先切至内嵌歌词时，音频规格胶囊与底栏操作图标均保持位置与间距稳定（严禁动态修改 `bottomActions` 约束导致图标横向位移）。
  - 当底栏已含「歌词/封面切换」按钮，或「歌词优先」无背景关闭回调时，必须隐藏歌词区右上角 `◎` 按钮。
  - 播放页顶栏曲名（`playback_top_title`）与全屏歌词顶栏曲名（`fullscreen_title`）必须与主曲名统一采用 `TextAppearance.Auxio.DisplaySong`（字号 `20sp` / 横屏 `18sp`、`colorOnSurface`）。
  - 全屏沉浸歌词页底控采用 Namida 极简风格（细进度条 + `时间 | 上一首 | 圆形播放键 | 下一首 | 时间`，不放多图标功能排），播放静止 2.5s 后顶栏与底控自动淡化。
- **禁止事项**：禁止同屏出现两个重复切换按钮，禁止保留死按钮。
- **例外条件**：无。

### 7.3 离线/本地优先数据持久化
- **适用范围**：DLsite 资料抓取、实付金额录入、本地备份与恢复。
- **具体要求**：
  - DLsite 抓取与实付金额录入默认直写本地轻量化索引（`local_dlsite.ndjson`，剔除 `raw_api`/`circle_works`），读取时本地优先回退云盘。
  - 所有新增本地持久化数据必须同步接入 `Backup.kt` 导出/恢复并在恢复后即时重载内存索引。
- **禁止事项**：禁止因第三方网盘只读或 AList 离线阻断资料抓取。
- **例外条件**：无。

### 7.4 动效与过渡反馈
- **适用范围**：页面切换、抽屉展开、列表项水波纹。
- **具体要求**：可点击行必须绑定 `?attr/selectableItemBackground`；**全站微交互统一收口至 M3 Expressive Spring（`Animations.kt` 的 `Spatial` / `Effect`，支持全属性 tag 级并发取消与 `onDestroyView` 清理）；Fragment 导航统一使用 `MaterialSharedAxis`（层级下钻如详情/筛选用 `Z` 轴，设置子页用 `X` 轴）；全屏媒体弹窗统一 `Animation.Auxio.FullscreenDialog` 纯淡入淡出（避免不透明窗口位移露底）；播放/暂停采用圆润矢量图标（`ic_play_arrow_rounded_24` / `ic_pause_rounded_24`）配合 `150ms` 淡入淡出与 `0.90→1.0` Spring 微弹反馈**。
- **禁止事项**：禁止可点击条目无点击反馈。
- **例外条件**：纯展示型摘要卡与不可点标签；**全屏歌词跟读滚动（`LyricScrollController`）保留 `240–520ms` 动态时长与定制 `PathInterpolator(0.2, 0, 0, 1)` 作为阅读舒适度特例**。

---

## 八、响应式适配

### 8.1 弹窗与抽屉视口约束
- **适用范围**：所有居中模态卡片与底部抽屉。
- **具体要求**：
  - 居中模态弹窗宽度按屏幕宽度 `90%`–`92%` 计算，设最大宽度上限 `420dp`–`440dp`。
  - 复杂长表单弹窗高度上限控制在屏幕高度 `84%`，内部 `NestedScrollView` 滚动，顶栏与底栏固定不裁切。
  - 网格列数支持按屏幕宽度自适应（`screenWidthDp >= 600` 4 列，常规竖屏 3 列，或遵循用户定制视图）。
- **禁止事项**：禁止长表单弹窗高度无上限导致底部按钮溢出。
- **例外条件**：内容极短的弹窗可用 `WRAP_CONTENT` 配合内部 `NestedScrollView`。

### 8.2 多布局资源变体同步
- **适用范围**：所有含分辨率限定符目录（`layout/`、`layout-h360dp/`、`layout-h480dp/`、`layout-h520dp/`、`layout-sw600dp/`、`layout-w600dp/`）的布局文件。
- **具体要求**：修改公共视觉属性时必须同步检查并更新所有变体文件；**真平板/展开折叠屏双栏目录必须带 `sw600dp` 限定符（`layout-sw600dp/`、`layout-sw600dp-w720dp/`），播放页按高度分 `layout-h520dp/`（竖排）与 `layout/`（紧凑横排）；宽屏外围页经 `applySafeReadingInsets` 限制阅读宽度 `720dp`，悬浮迷你条限制 `640dp`，网格经 `responsiveGridSpan` 自适应列数，并统一透传 `displayCutout` 与 `IME` 安全区**。
- **禁止事项**：禁止只改 `res/layout/` 而遗漏 `layout-h480dp/` 等真机命中变体。
- **例外条件**：明确针对特定断点的差异化布局调整。

---

## 九、可访问性

### 9.1 触控目标与可读性
- **适用范围**：全应用可点击按钮、图标、Chip 与文本。
- **具体要求**：
  - 主要按钮高度 `≥ 40dp`（全宽主按钮 `@dimen/token_touch_target` = `48dp`）；纯图标按钮必须设 `contentDescription`。
  - 正文统一使用 `sp` 单位；单行截断文本必须配 `ellipsize="end"`。
  - 颜色必须使用 Material 3 成对语义色以保证浅/深色可读性。
- **禁止事项**：禁止纯图标按钮缺 `contentDescription`；禁止用 `dp` 定义正文字号。
- **例外条件**：抽屉/弹窗内紧凑 Chip 与微胶囊按钮允许 `30dp`–`36dp` 高度；屏幕阅读器焦点顺序、WCAG 对比度等级与 RTL 镜像 **`待确认`**。

---

## 十、工程踩坑点必查清单

> 为避免单文件超过 24 KB 上限导致规则截断，完整工程踩坑清单（#1–#29）已独立拆分至 `.agents/rules/yorune-pitfalls.md`，修改代码前须一并遵守。
