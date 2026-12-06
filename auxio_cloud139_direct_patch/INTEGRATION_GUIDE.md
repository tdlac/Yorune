# Auxio 跳过 AList 直连中国移动云盘接入说明

本补丁包基于中国移动云盘官方 Skill（`cm-cloud-manage-2.0.4` / `IDaaS_AUT_KMS_v3.1.1`）的正式开放接口协议实现，**纯 Kotlin 原生接入**，无需额外依赖，也无需在手机上运行 AList 或外部二进制。

## 1. 文件覆盖与新增清单

请按对应包路径放入你的 Android 工程 `app/src/main/java/org/oxycblt/auxio/` 下：

- **新增目录 `webdav/cloud139/`**
  - `Cloud139Url.kt`：生成稳定的 `https://cmcloud139.internal/f/<fileId>/<path>` 虚拟地址，保证曲库 UID、离线下载和封面缓存键不随直链过期而变化。
  - `Cloud139AuthClient.kt`：实现官方 IDaaS（`https://idaas.cmpassport.com`）的 RSA-OAEP-SHA256 + AES-128-GCM 数字信封加密、`preAuth` 授权取票、29 分钟短期 `creditToken` 自动续期及 `sdkUnbinding` 退出解绑。
  - `Cloud139Client.kt`：实现官方个人云开放接口（`https://openapi.yun.139.com/open-ai-space`）的目录分页列举（`/file/list`）、预签名直链获取与内存缓存（`/file/getDownloadUrl`、`batchGetDownloadUrl`）及鉴权失效单次自动换票重试。
  - `Cloud139Scanner.kt`：并发递归扫库，完整保留原有的封面选择、祖先封面继承和特典子目录归位逻辑。
- **修改文件（完全兼容原有 WebDAV / AList 模式）**
  - `settings/WebDavSettings.kt`：新增 `RemoteBackendMode`（`WEBDAV` / `CLOUD139`）、`cloud139RootPath` 及 IDaaS 凭据存储。
  - `playback/service/WebDavDataSource.kt`：遇到 `cmcloud139.internal` 地址时自动解析为预签名 CDN 直链（不附带 WebDAV Basic Auth 头），遇到 CDN 401/403 自动刷新直链并重试一次；ExoPlayer 在线播放与 `WebDavDownload` 离线下载同时生效。
  - `webdav/WebDavSyncer.kt`：根据 `webDavSettings.backendMode` 自动分流至 `Cloud139Scanner` 或原有 `WebDavScanner`。
  - `webdav/WebDavMetadataParser.kt`：音频头尾 HTTP `Range` 探测自动解析移动云盘预签名直链。
  - `webdav/WebDavCoverCache.kt`：封面下载自动解析预签名直链，本地缓存文件名仍锚定稳定虚拟 URL 的 MD5。
  - `webdav/browse/WebDavBrowserViewModel.kt`：支持在直连模式下直接逐层浏览移动云盘目录并关联曲库曲目。

## 2. 设置页 UI 接入示例（Settings Fragment）

由于原上传文件不包含设置页 Fragment/XML，你在现有 WebDAV 设置页里增加一个「连接方式」切换与「登录移动云盘」按钮即可：

```kotlin
// 1. 切换模式（WebDAV / 中国移动云盘直连）
webDavSettings.setBackendMode(RemoteBackendMode.CLOUD139)

// 2. 设置扫描根目录（默认 "/"，可填如 "/Music"）
webDavSettings.setCloud139RootPath("/Music")

// 3. 点击「登录 / 检查授权」按钮（在 lifecycleScope.launch 中调用）
when (val res = cloud139Client.loginOrCheckAuth()) {
    is Cloud139AuthClient.AuthResult.NeedsUserAuth -> {
        // 打开官方授权页（浏览器或移动云盘 App 内完成确认）
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.authPageUrl)))
        // 提示用户完成授权后，再点一次「确认授权」即可自动换取长期 accessToken
    }
    is Cloud139AuthClient.AuthResult.Authorized -> {
        // 授权成功，直接触发原有曲库同步流程即可
    }
    is Cloud139AuthClient.AuthResult.Error -> {
        // Toast 提示 res.message
    }
}

// 4. 退出 / 切换账号
lifecycleScope.launch {
    cloud139Client.logout()
}
```
