# TVBox4.1+（Android 4.1+ 兼容版）

> 本软件由 AI 参考 [ZxxXinI/tvbox](https://github.com/ZxxXinI/tvbox) 编写，是独立维护的兼容版，不代表上游官方发布。

本版本为 **v0.0.12 / code12**，显示名称 **TVBox4.1+**，包名 `com.tvbox.android44`。最低 Android 4.1 / API 16，targetSdk 28、compileSdk 35。使用 Java + XML Views、ExoPlayer 2 和 OkHttp 3.12。沿用原发行 Debug 证书。此次版本码与 v0.0.11 相同，用户可手动下载覆盖安装。

扫码和手机端 AI 配置的改动、验证及测试步骤见 [v0.0.4 测试记录](docs/19-v0.0.4扫码与模型配置.md)。OTA 安装器与保存安装包修复见 [v0.0.6 发布记录](docs/24-v0.0.6-OTA安装修复发布.md)。

[GitHub 下载](https://github.com/ZxxXinI/tvbox-android4/releases/latest) · [Gitee 下载](https://gitee.com/zhen-xin/tvbox-android4/releases)

Android 4.1 扩展的改动与验证见 [兼容记录](docs/17-Android4.1兼容扩展.md)。最低安装版本已下调并加入 API 16 回归，真实设备播放与遥控器仍需验收。仓库、目录和包名保留原标识，以保持既有安装与签名连续性。

## 当前功能

- **视频源首页**：默认进入「全部」，按来源展示影片、分类与分页。默认源首屏加载失败或返回空列表时会尝试备用源。支持筛选的接口在电影或剧集分类中显示可用的类型、板块或年份。设置中可关闭「豆瓣热播」入口。
- **继续观看与手机搜索**：首页显示最近六部未看完的影片，选择卡片按原片源与进度续播。搜索页可用遥控器菜单键打开二维码，手机扫码输入片名后电视自动搜索。
- **点播**：多源增量搜索、渐进补线、H.264/AAC MP4 与未加密 HLS 播放、倍速（最高 3.00x）、进度跳转、上下集和实验去广告。设置可选择自动、优先硬解或优先软解，可分别关闭点播时钟、底部进度线和快捷键提示。
- **点播缓存**：详情页多选剧集缓存、播放设置中缓存当前集、后台暂停与续传、缓存管理、已缓存剧集离线播放。使用范围及测试结果见 [点播缓存与离线播放](docs/40-点播缓存与离线播放.md)。
- **历史与播放管家**：最多 100 条历史、线路/集标题恢复、详情失败时确认尝试旧地址、后台顺序保存；可分别设置首次加载和播中缓冲的自动换线等待时间，异步记录线路健康。
- **AI 与扫码配置**：默认 DeepSeek、Qwen、GLM、KIMI、MIMO，普通中国区 API 地址自动填写。手机填 Key → 获取模型列表 → 选模型 → 保存；查询失败可用明确标注的候选或手动输入。按提供方分别保存模型和 Key，保留旧配置。两类二维码按实际像素生成、留白四模块，会话到期/成功后关闭并释放端口。
- **OTA**：确认后可离开设置或按 Home，回到「设置 → 版本更新」可查看进度和取消。下载通过大小和 SHA-256 校验后，可选择安装或保存到 `Download/TVBox/`。系统强制结束应用后可重新检查并下载。
- **精简设置**：删除电视端“添加自定义源”和“模型”按钮及对应遥控器焦点；视频源新增与 AI 模型选择统一通过扫码网页，保留接口管理、提供方和 Key 状态。
- **播放页遥控器**：方向键移动控制按钮焦点，确认执行当前按钮；进度条焦点下左右快进/快退10秒；数字键和媒体切集可用。
- **首页导航**支持历史(1)、搜索(2)、推荐(3)、电视(4)、平台直播(5)和设置(6)。电视默认全屏播放，按确认键打开分组频道栏。平台直播可搜索当前分类中的主播名或房间标题，并本机收藏房间。从房间卡片按下可到收藏按钮。两页均可配置服务地址。

首页不要求豆瓣。当前约定与设备验收见 [docs/13-当前版本基线与验收清单.md](docs/13-当前版本基线与验收清单.md)。

## 构建与验证

环境：JDK 17、Android SDK platform 35、build-tools 34.0.0 与 35.0.0；Gradle 8.10.2 的官方分发文件带 SHA-256 校验。

```bash
bash gradlew testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleDebug assembleRelease \
  --no-daemon --max-workers=4 --console=plain -PTVBOX_OTA_MANIFEST_URL=
```

APK 位于 `app/build/outputs/apk/debug/` 和 `release/`。测试覆盖纯领域逻辑及 Robolectric API 16/19/23/28；CI 在 `.github/workflows/android.yml`，上传 APK、测试、Lint 和验证清单材料。

上方验证命令显式清空 OTA 地址，避免测试访问线上服务。正式版默认检查 GitHub 更新清单。请求失败或清单无法解析时，尝试 Gitee 的 `main/update.json`。加速下载失败时可尝试清单中的 Gitee APK 镜像，两处都需要通过同一个大小和 SHA-256 校验。设置 → 检查更新可手动触发；打开启动检查后，发现新版本会提示，下载通过大小/哈希校验后交给系统安装器，不会静默安装。

设置项可通过 Gradle 属性、环境变量或未提交的 `local.properties` 注入，参考 [local.properties.example](local.properties.example)。正式发布配置原签名，递增 `TVBOX_VERSION_CODE`，启用 `TVBOX_REQUIRE_RELEASE_SIGNING=true`；未配置签名的 Release 仅为调试签名验证构建。

发布材料由 [scripts/prepare_release.py](scripts/prepare_release.py) 从实际 APK 生成；默认拒绝调试证书，不执行上传或线上发布。完整命令与发布顺序见 `docs/13`。

## 安装与使用

1. 侧载 APK 到 API 16 或以上测试设备。
2. 设置中选择可用视频接口，或扫码添加自定义 MacCMS 接口。
3. 首页直接浏览该源内容；AI 推荐需配置实际可用的模型服务。

安装原签名且版本码低于 12 的用户可在「设置 → 检查更新」升级到本版。v0.0.11/code12 用户可手动下载 v0.0.12/code12 覆盖安装。今后版本码升至 13 时，这两个版本均可接收 OTA 提示。

本版变更见 [变更记录](CHANGELOG.md) 和 [开发日志](AI_DEV_LOG.md)。历史发布记录见 [v0.0.7](docs/29-v0.0.7发布记录.md)、[v0.0.6](docs/24-v0.0.6-OTA安装修复发布.md)、[v0.0.5](docs/22-v0.0.5发布记录.md)、[v0.0.4](docs/20-v0.0.4发布记录.md) 和 [v0.0.3](docs/18-v0.0.3发布记录.md)。

## 验证与接手

当前 Android 4.1 扩展的构建、测试、签名和 Lint 结果见 [兼容记录](docs/17-Android4.1兼容扩展.md)；此前验证见 [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md)。Android 4.1 模拟器验收记录见开发日志，真实设备的画面、声音与实体遥控器仍需验收。

- [文档入口](docs/README.md)
- [接手说明](HANDOFF.md)
- [开发日志](AI_DEV_LOG.md)
- [变更记录](CHANGELOG.md)

历史开发日志中的设备结果仅对应当时版本，不替代本轮验收。
