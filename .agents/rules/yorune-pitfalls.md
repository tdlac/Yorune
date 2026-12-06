---
trigger: always_on
description: Yorune（Auxio 4.1.5 衍生版）Android 工程踩坑点必查清单，覆盖主题覆写、触控事件、Edge-to-Edge、响应式布局与真机验收等高频陷阱。
---

# Yorune 工程踩坑点必查清单

> 从 `yorune-design-rules.md` 拆分而来，确保每份规则文件低于 24 KB 上限、零截断生效。

1. **底部抽屉与手势条重叠**：基类 `ViewBindingBottomSheetDialogFragment` 必须统一 `skipCollapsed = true`、`state = STATE_EXPANDED` 并叠加 `navigationBars` 底部 Inset；避免单个抽屉硬编码大 `paddingBottom`。
2. **悬浮迷你条漏底**：必须在 `PlaybackBottomSheetBehavior` 的 `CardLayers.draw()` 中绘制画布色渐隐与托底，不能只靠增加列表 `paddingBottom`。
3. **均衡器双入口割裂**：播放页均衡器必须通过 `NavController` 跳内置 `R.id.equalizer_fragment`，避免发系统 `MusicFX` Intent。
4. **封面取色进度条双色割裂**：`WavySlider` 重写 `setTrackActiveTintList` 时必须同步更新 `wavePaint.color` 与 `invalidate()`，且 `tmpTrackTintList` 需可空以防父类构造期 NPE。
5. **内嵌歌词底栏偏右与重复 `◎`**：隐藏音频规格胶囊时底栏需切居中；底栏已有歌词切换按钮或无关闭回调时必须隐藏右上角 `◎`。
6. **封面与详情首图灰边（三层坑）**：① 所有封面 `MaterialCardView` 及其 `layout-h360dp/`、`layout-h480dp/` 等变体全部需 `cardBackgroundColor="@android:color/transparent"` + `cardElevation="0dp"`；② `CoverView` 隐藏容器底色需同时覆盖 `Cover` 与非空 `CoverComposition`；③ 拼贴画布 `backgroundColor()` 需用 `?attr/colorSurface`（不能用 `Color.TRANSPARENT`，否则破坏 `SRC_IN` 遮罩）。
7. **社团详情页顶部标题重复**：采用 `CollapsingToolbarLayout` + 监听折叠偏移（`≥ 72%` 才显示 `toolbar.title`），销毁时移除监听；避免静态写死 `toolbar.title`。
8. **资料页系列彩虹硬编码色**：`DetailProfile` 禁止使用 `SERIES_HUES` + `HSLToColor`，统一用 `colorSurfaceContainerLow` + `1dp` `colorOutlineVariant` 语义卡片与 `999dp` 胶囊标签。
9. **旧式弹窗截断与折行**：复杂配置弹窗禁止裸塞原生 `AlertDialog`，统一迁移居中 `28dp` 模态卡 + `84%` 高度上限 + `NestedScrollView` + 单行紧凑胶囊按钮。
10. **多值分隔符缺少「添加」交互**：自定义输入旁必须配「添加」按钮与带 `×` 的胶囊 Chip 列表，保存时兜底收录输入框残余字符。
11. **首页模块行内多余删除图标**：内置模块行内隐藏垃圾桶图标，统一用复选框控制显隐，与「媒体库标签」一致。
12. **设置项重复/无效/浅色态失效**：收敛重复播放页设置、移除睡眠定时器与云端无效的「隐藏协作者」、浅色主题禁用「纯黑深色」、本地专属扫描项标明「仅限本地曲库」。
13. **发现页 FAB 遮挡内容**：`MainFragment` 在 `MusicType.DISCOVER` 下隐藏随机播放 FAB。
14. **远程存储被 2-Tab 锁死**：独立「云端存储」二级页 + 多源并行卡片 + `enabledCloudProviders` 持久化，解耦网盘直连与 WebDAV。
15. **DLsite 抓取依赖云盘写权限且漏备份**：默认直写本地轻量化索引 `local_dlsite.ndjson`（为云盘生成不依赖临时 `fileId` 的稳定目录键，剔除 `raw_api`/`circle_works`），并同步接入 `Backup.kt` 导出/恢复与即时重载。
16. **自定义配色符号位 Bug**：严禁用 `color >= 0` 判断带 Alpha 的 ARGB `Int`（不透明 ARGB 在有符号 `Int` 中恒为负数）；保存统一用 24-bit RGB（`seed and 0x00FFFFFF`），哨兵为 `-1`，读取统一走 `AccentThemer.normalizeStoredSeed()`。
17. **属性命名空间与 ADB 截屏工程坑**：`colorPrimary`/`colorError` 属于 `androidx.appcompat.R.attr`（非 `com.google.android.material.R.attr`）；Windows PowerShell 下禁止 `adb exec-out screencap -p > file.png`（会被转码为 UTF-16LE 损坏 PNG），必须先 `adb shell screencap -p /sdcard/tmp.png` 再 `adb pull`。
18. **全屏 `DialogFragment` 顶栏与状态栏重叠（Android 15+ 强制 Edge-to-Edge）**：`targetSdk >= 35` 下所有全屏弹窗（如 `VideoPlayerDialogFragment`、`ImageViewerDialogFragment`、`FullscreenLyricsDialog`）严禁仅靠 `fitsSystemWindows="true"`，必须在 `onViewCreated` 监听 `ViewCompat.setOnApplyWindowInsetsListener` 避让 `systemBars() or displayCutout()`（对视频页统一加在外层容器 `videoContentRow`，避免直接给 Media3 `PlayerControlView` 加底边距破坏收起动画），在 `onStart` 设置 `setDecorFitsSystemWindows(false)`、`LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` 并调用 `requestApplyInsets()`，`onDestroyView` 清理监听；纯黑背景媒体页仅对 `dialog?.window`（严禁回退到 `activity.window`）设置 `isAppearanceLightStatusBars/NavigationBars = false`；覆盖在播放器上的顶栏须设 `clickable="true"` 防误触穿透。
19. **`WavySlider` 暂停态动画泄漏**：`waveTransitionAnimation` 结束时须在 `addEndListener` 校验 `waveTransitionAnimation === animation` 并置 `null`，避免暂停静止态持续重绘掉电。
20. **`MainFragment` 预测性返回（Predictive Back）状态泄漏与除零**：`handleOnBackStarted` 在 `queueSheetShown()` 分支必须 `return`；`onPreDraw` 缩放比计算需守卫 `width > 0` 并缓存防抖；`FadingToolbarOffsetListener` 需守卫 `range <= 0`。
21. **手机横屏误触双栏（`w600dp`/`w720dp` 陷阱）**：现代全面屏手机横屏宽度常达 `850dp+`，仅用 `w600dp`/`w720dp` 会误启用平板双栏；真平板/展开折叠屏双栏目录必须带 `sw600dp` 前缀（如 `layout-sw600dp/`、`layout-sw600dp-w720dp/`），且双栏下隐藏左栏冗余队列按钮、统一左右 `ThemeOverlay.Auxio.Playback` 底色。
22. **挖孔屏与全面屏横屏安全区（`displayCutout` + `IME`）**：`MainActivity` 禁止给根容器直接加左右 padding 导致底部/背景穿帮；应通过 `systemBarInsetsCompat` 合并 `displayCutout()`、按容器层级精细下发左右安全区并在子级清零，输入框页面叠加 `imeBottomInsetCompat`；动态更新上下边距时（如 `FullscreenLyricsDialog.applyViewportPadding`）必须使用 `updatePadding(top = ..., bottom = ...)`，严禁 `setPadding(0, top, 0, bottom)` 覆盖清零左右安全区。
23. **跨布局复用 ViewBinding 的 `@NonNull` 提升与类型冲突**：`AlbumDetailFragment` 复用 `FragmentDetailBinding.bind(root)` 时，若某 ID 在全部 `fragment_detail.xml` 变体中出现即变为 `@NonNull`，`fragment_album_detail.xml` 须保持隐藏占位（如 `detail_cover_card`、`detail_header`、`detail_profile`、`detail_tabs` 等）；且 `detail_pane` 必须统一为 `NestedScrollView`，否则平板端触发 `ClassCastException`。
24. **禁止 AI 手写 AVD 矢量形变路径**：Play↔Pause 等 `AnimatedVectorDrawable` 须直接复用成熟开源兼容拓扑路径（如 `alexjlockwood/adp-delightful-details`），并确保 `<animated-selector>` 的 `drawable` 与 `transition` 状态一致。
25. **删除布局限定符目录后 AGP 增量缓存残留**：删除 `layout-w720dp/`、`layout-w600dp/` 等目录后，AGP `mergeDebugResources` 增量缓存可能保留旧 `.flat` 产物导致横屏加载已删布局崩溃，删目录后必须执行 `:app:clean`。
26. **居中模态弹窗横屏限高时内部列表未让出空间**：`configureCenteredModalWindow` 必须基于扣除 `systemBars + displayCutout` 后的可用高度按 `84%` 限高，且触发限高时将内部 `NestedScrollView`/`RecyclerView` 提升为 `height=0, weight=1`，防止 `dialog_accent`、`dialog_home_modules` 等无外层滚动容器的弹窗在横屏矮屏下裁切底栏按钮。
27. **`ColorResourcesOverride` 覆写播放强调色破坏哨兵检测**：`AccentThemer.applyPalette()` 可通过 `ColorResourcesOverride` 覆写 Material 3 `material_personalized_color_*` 与 `R.color.playback_surface*`，但**严禁**将 `R.color.playback_accent` / `R.color.playback_on_accent` 写入覆写表——`PlaybackAccent.detectRoles()` 依赖 XML 中的 `LEGACY_ACCENT`（`#E3D7C4` / `#4A4458`）哨兵识别待染色控件，覆写会导致封面取色与动态强调色失效；另注意 `android.content.res.Resources` 无 `clearLoaders()` 方法。
28. **非可点击子 View 挂载 `TooltipCompat` 吞掉父容器点击事件**：在可点击的 `RecyclerView` Item（如 `LinearLayout`）内部，纯展示子 View（如 `FourLayerSwatchView`）严禁调用 `TooltipCompat.setTooltipText(this, ...)`，否则 `TooltipCompat` 挂载的触摸/长按监听会拦截点击事件导致父项无法选中；无障碍描述只保留 `contentDescription`，需要 Tooltip 时只挂在真正绑定点击事件的根 View 上。
29. **`getAttrColorCompat()` 误传 `@color` 资源 ID 导致崩溃**：`Context.getAttrColorCompat(@AttrRes)` 仅能解析 `?attr/...` 主题属性，传入 `android.R.color.transparent` 等 `@color` 资源 ID 会导致 `resolveAttribute()` 返回 `0` 并抛出 `Resources$NotFoundException: Resource ID #0x0`；透明色或颜色资源必须使用 `ColorStateList.valueOf(Color.TRANSPARENT)` 或 `getColorCompat()`。
