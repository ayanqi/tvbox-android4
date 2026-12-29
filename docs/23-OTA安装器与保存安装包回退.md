# OTA 安装器入口与保存安装包回退

日期：2026-10-11 15:15（Asia/Shanghai）  
状态：已包含于 v0.0.6/code6 并发布；专项自动化、签名和线上 OTA 材料核验通过；设备 OTA 操作由用户验收。

## 问题

设置页下载并校验 OTA 安装包后，原实现使用通用 `ACTION_VIEW` 打开 APK。测试设备上该 Intent 同时匹配系统安装器及 WPS、网盘等应用，实际进入“打开方式”选择器，而不是直接交给安装器。

当应用没有“安装未知应用”权限时，原界面只提示前往系统授权，没有“保存安装包”选项，用户无法从应用内便捷地取得已下载 APK。

## 修改

- `UpdateRepository.buildInstallIntent()` 改用安装专用 `ACTION_INSTALL_PACKAGE`，继续通过 FileProvider 提供只读内容 URI。
- 缺少安装权限时，设置页现在提供“保存”“去授权”“取消”三个选项；保存不会消耗或删除应用内已校验的下载文件。
- 保存目标为公开 `Download/TVBox/`：Android 10+ 使用 MediaStore；Android 4.1–9 使用公共下载目录，Android 6–9 申请旧版外部存储权限。保存时校验复制字节数，失败时清理未完成输出。
- 保留原有 OTA 下载、大小与 SHA-256 校验、安装授权流程及包名/版本配置。

## 验证边界

- `UpdateRepositoryTest` 专项 18 项通过，覆盖安装 Intent 与保存副本/源文件保留；`lintRelease` 和 `assembleRelease` 成功。
- 本地测试 APK：`app/build/outputs/apk/release/app-release.apk`。这是同签名、`v0.0.4 / versionCode 4` 的本地测试构建，不是 GitHub 发布包，也不会被 OTA 清单提供。
- ADB 诊断确认旧通用 Intent 会进入应用选择器；修改后的设备安装器点击流程、真实保存目录及无权限回退尚未完成设备验收。用户已要求自行测试，本轮不再操作设备。
- 诊断期间临时修改的 `REQUEST_INSTALL_PACKAGES` AppOp 已恢复为 `allow`。没有卸载应用或清除数据；测试 APK 以相同签名和相同版本码覆盖安装在测试设备上。

## 发布状态

修复版已沿用原签名递增为 v0.0.6/code6，保留 v0.0.5 Release；发布材料及公开下载证据见 [v0.0.6 发布记录](24-v0.0.6-OTA安装修复发布.md)。设备安装器与保存流程仍待用户测试，不将自动验证写成设备验收。

## 后续改进：下载完成提示与安装器异常回退

- 2026-12-25 22:17，ADB 日志显示 `update-13.apk` 已进入安装流程，但应用发出的 `ACTION_INSTALL_PACKAGE` 收到 `ActivityNotFoundException`；通过 ADB 查询则可找到系统安装器。此结果说明应用发出的请求未交给安装器，不代表 APK 校验失败或设备没有安装器。
- 下载通过大小及 SHA-256 校验后，主界面在获得前台焦点时只自动提示一次，提供「安装更新」「保存」「取消」。后台完成时等用户回到主界面，不在其他应用或播放页面上弹窗；关闭后仍可在设置中手动打开。
- 安装保留权限检查。通用的安装专用请求未被接收时，仅向该请求实际匹配的可导出系统安装器重试一次；仍无法打开或系统拒绝时，弹窗内直接提供「保存」。不退回通用文件选择器，也不自动确认系统安装。
- 保存沿用已校验的 APK，可通过文件管理器在 `Download/TVBox` 找到。测试包未替换已发布的 OTA。

## 2026-12-27：兼容只注册 APK 打开动作的系统安装器

- 现象：主 TVBox 能安装，TVBox4.1+ 下载后却报告找不到安装器。根因是兼容版的 APK MIME 把 `android.package` 写成了 `android-package`，且重试保留原类型。ADB 在 API 28、已装兼容版 v0.0.13 的设备上用相同 URI 查询：错误类型的 `ACTION_INSTALL_PACKAGE` 和 `ACTION_VIEW` 都无匹配；正确类型 `application/vnd.android.package-archive` 两种均匹配 `com.android.packageinstaller/.InstallStart`。查看匹配不等于实际启动安装器或安装完成。
- 由 `AppConstants.APK_MIME` 统一用于安装、保存和媒体扫描，回归测试以标准 APK MIME 模拟安装器。
- 保留安装专用请求。找不到处理程序时，追加定向 `ACTION_VIEW`（APK MIME），只接受已识别安装器包内的可导出系统组件。仅能打开 APK 的普通应用（包括系统文件管理器）不纳入候选，不启动通用选择器。必要时仍可显式重试原安装动作。
- Android 7.0 及以上使用 FileProvider URI，连同 `ClipData` 传递临时只读权限；Android 4.1–6.0 保留已校验缓存文件的旧分支，只显式交给系统安装器。系统明确拒绝安装时不再尝试其他入口，保留授权提示与保存 APK。
- 在旧版里下载安装时仍执行旧版的安装逻辑。要启用修复，需先手动覆盖安装包含修复的 APK；不需要卸载或清除数据。
