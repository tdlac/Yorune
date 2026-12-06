---
name: android-adb-verify
description: >-
  Build the Yorune (Auxio) Android debug APK on Windows and run real-device
  tap, rotation, and screenshot self-verification via ADB. Use whenever
  compiling the Android app or verifying UI/layout fixes on a connected phone.
---

# Yorune Windows 编译与 ADB 真机验收指南

## 1. 本机工具链路径（Windows PowerShell）

- **JDK (`JAVA_HOME`)**：默认环境未配置 `JAVA_HOME`，执行 Gradle 前必须设置 Android Studio 内置 JBR：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  .\gradlew.bat :app:assembleDebug
  ```
- **ADB 路径**：`adb` 不在默认 `PATH` 中，统一使用绝对路径：
  ```powershell
  $adb = "C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe"
  ```
- **测试包名**：Debug 安装包为 `org.oxycblt.auxio.debug`，APK 输出位于 `app\build\outputs\apk\debug\app-debug.apk`。
- **安装与拉起**：
  ```powershell
  & $adb install -r app\build\outputs\apk\debug\app-debug.apk
  & $adb shell monkey -p org.oxycblt.auxio.debug -c android.intent.category.LAUNCHER 1
  ```

## 2. 安全截屏与目视验收（避坑 UTF-16LE 损坏）

Windows PowerShell 下**严禁** `adb exec-out screencap -p > file.png`，必须先落盘手机再 `pull` 到当前会话 `scratch/` 目录，然后用 `read_file` 目视查验：

```powershell
& $adb shell screencap -p /sdcard/verify.png
& $adb pull /sdcard/verify.png "<artifactDir>\scratch\verify.png"
& $adb shell rm /sdcard/verify.png
```

## 3. 控件定位与交互技巧

- **读取精确坐标**：优先 `uiautomator dump /sdcard/ui.xml` 拉回本地用 PowerShell `[xml]` 解析 `bounds`。若页面存在加载转圈或视频播放动画导致 `ERROR: could not get idle state`，改用截图估算坐标点按或在界面稳定后重试。
- **快速定位测试数据**：`adb shell input text` 不支持中文，需在曲库搜索特定专辑（如含 `.mp4` 特典视频）时，先通过 debug 包的 `run-as` 从 `files/webdav_library.json` 中检索对应的纯 ASCII `RJ` 号，再输入 `RJ` 号搜索：
  ```powershell
  & $adb shell "run-as org.oxycblt.auxio.debug grep -o '.\{0,120\}\.mp4.\{0,40\}' files/webdav_library.json | head -n 5"
  ```

## 4. 竖屏 / 横屏切换与现场恢复

切换方向测试前**必须先记录原值**，验收结束务必还原：

```powershell
# 记录原值
& $adb shell settings get system accelerometer_rotation
& $adb shell settings get system user_rotation

# 切竖屏 (0) / 横屏 (1)
& $adb shell settings put system accelerometer_rotation 0
& $adb shell settings put system user_rotation 0   # 或 1

# 验收完毕还原（按记录的原值恢复）
& $adb shell settings put system user_rotation 0
& $adb shell settings put system accelerometer_rotation 1
```

## 5. 三形态（竖屏 / 手机横屏 / 模拟平板）真机验收 SOP

1. **删除布局限定符目录后必先 Clean**：
   - 若删除或重命名过 `res/layout-*` 目录，编译前务必执行 `.\gradlew.bat :app:clean :app:assembleDebug`，防止 AGP 增量缓存残留旧 `.flat` 导致真机加载已删布局崩溃。

2. **Android 15+ / ColorOS 强制横屏命令**：
   - 仅改 `settings put system user_rotation 1` 可能不刷新 WMS 旋转状态，需组合使用：
     ```powershell
     & $adb shell wm fixed-to-user-rotation enabled
     & $adb shell wm user-rotation lock 1
     ```

3. **模拟平板形态（`wm density 280`）**：
   - 对 `1200×2608` 屏幕，`wm density 280` 等效 `686×1490dp`，可精准命中 `sw600dp` 与 `sw600dp-w720dp` 双栏布局：
     ```powershell
     & $adb shell wm density 280
     & $adb shell am force-stop org.oxycblt.auxio.debug
     & $adb shell monkey -p org.oxycblt.auxio.debug -c android.intent.category.LAUNCHER 1
     ```

4. **防盲点与防崩溃前置检查**：
   - 每次切换形态或启动后，先执行以下两条检查确认目标包在前台且零崩溃，再根据截屏读取真实坐标点按：
     ```powershell
     & $adb shell "dumpsys window windows | grep mCurrentFocus"
     & $adb logcat -d -s AndroidRuntime:E
     ```

5. **验收完毕强制还原清单**：
   ```powershell
   & $adb shell wm density reset
   & $adb shell wm user-rotation lock 0
   & $adb shell wm user-rotation free
   & $adb shell wm fixed-to-user-rotation default
   & $adb shell settings put system user_rotation 0
   & $adb shell settings put system accelerometer_rotation 1
   & $adb shell "rm -f /sdcard/yorune_*.png /sdcard/ui.xml"
   & $adb shell wm density
   & $adb shell "dumpsys window displays | grep -E 'mCurrentRotation|mUserRotation'"
   ```
