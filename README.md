# HyperOS 桌面壁纸状态栏修复 (LSPosed 模块)

包名：`io.github.hyperosfix.wallpaper`

## 解决的问题

1. **Android 17 `IWallpaperManager` Binder 事务号错位**：
   HyperOS 4 系统桌面（`com.miui.home`）纯由 Rust (`libapp_launcher.so`) + Flutter (`libapp.so`) 构成，没有 `.dex` 文件。其 Rust 侧硬编码了旧版 Android `IWallpaperManager` 事务号（`getWallpaperWithFeature=5`、`getWallpaperInfoWithFlags=12`、`getWallpaperColors=26`），在 Android 17 上实际分别对应 `6`、`14`、`28`，导致调用异常 `EX_TRANSACTION_FAILED`、状态栏颜色适配中断，重启后一直停留在默认的深色图标。
   模块通过在 `system_server`（`android`）Hook `IWallpaperManager$Stub.onTransact`，仅对 `targetSdk <= 36` 的 `com.miui.home` 且参数结构校验匹配时，将旧事务号动态重映射到当前系统 `IWallpaperManager$Stub` 的真实事务号。
2. **第三方动态壁纸未上报 `WallpaperColors`**：
   如「馒头地球」（`ooo.oxo.apps.earth`）未重写 `WallpaperService.Engine.onComputeColors()`，导致系统 `getWallpaperColors` 返回 `null`。
   模块在 `system_server` 的 `WallpaperManagerService.getWallpaperColors` 后置兜底（优先读取 `theme_magic` 的 `status_bar_rect` 深浅度，其次针对 `ooo.oxo.apps.earth` 或夜间模式下的桌面返回深色背景提示），并在 `ooo.oxo.apps.earth` 进程内 Hook `WallpaperService$Engine.onComputeColors` 补充深色壁纸提示。

## 启用方法

1. 从 GitHub Actions Artifact 下载或安装 `release/*.apk`。
2. 打开 **LSPosed 管理器** → **模块** → 启用「HyperOS 桌面壁纸状态栏修复」。
3. 勾选作用域：
   - **系统框架 (`android`)**：必选。
   - **馒头地球 (`ooo.oxo.apps.earth`)**：推荐勾选（可选）。
4. 重启手机生效。

## GitHub Actions 构建

推送至 `main` 分支或手动触发 `Build Release APK` workflow 即可自动编译、签名、校验并上传 Release APK Artifact。
如需使用自定义签名密钥，可在仓库 Secrets 中配置 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；未配置时 CI 会自动生成临时密钥签名。
