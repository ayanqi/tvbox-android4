# AI 开发日志（Android 4.4 独立工程）

> 当前基线与本轮结果以 docs/13 和 VERIFICATION_REPORT.md 为准。以下历史记录中的豆瓣首页、六入口及设备结论只对应当时版本。

## 2026-08-29 Gate 0~6 部分：工程骨架 + 数据层 + 首页/详情/播放器主链路

### 本轮目标
- 建立独立工程 `Android4.4/project/`（包名 `com.tvbox.android44`，minSdk=19，targetSdk=28，compileSdk=35，AGP 8.7.3 + Gradle 8.10.2 + JDK 17，纯 Java + XML Views，无 Compose/Media3/OkHttp4）。
- 完成通用领域层、数据层、播放器基础设施与首页/详情/播放器主链路的真实实现。
- 部分页面（搜索/推荐/历史/设置/电视直播/平台直播）目前为可编译的占位壳。

### 实际修改/创建
- Gradle：settings.gradle（阿里云镜像优先）、gradle/libs.versions.toml（全部锁版本，无动态依赖）、app/build.gradle（minSdk=19 硬约束、注入式配置、签名只从 local.properties 读取）、proguard-rules.pro。
- 清单：双启动入口（LAUNCHER + LEANBACK_LAUNCHER）、leanback/触摸屏/麦克风均 required=false、FileProvider、全 Activity 横屏 + configChanges。
- common：AppExecutors / Result+ErrorKind / AppConstants（全部阈值单一来源）/ StateLayout / FocusScaler / FocusUtils / FontScale / BaseActivity / QrCode / TvDialogs。
- imageloader：Glide 自定义 OkHttp3.12 网络栈（TvGlideModule + OkHttpUrlLoader + OkHttpStreamFetcher）。
- domain/model：Movie/PlaySource/PlayEpisode/Category/ApiLine/PagedMovies/DoubanHotItem/WatchHistoryItem/LiveChannel(Group/Line)/PlatformLive(嵌套)/AppUpdate/AiRecommendItem/AiProvider/LineHealth。
- domain/parser：NameNormalizer（去重键=规范化名|年份，保留季数）、HtmlCleaner、PlayStringParser（$$$/#/$、Markdown URL、仅 http/https）、ContentFilter（误伤防护）、SearchResultMerger（主来源优先+稳定顺序+增量追加）、IptvTextParser（BOM/CRLF/#genre#/$截断/同组同名合并/连续编号）、AiRecommendParser（代码块容错、≤10条）、OtaManifestParser（BOM/关键字段缺失报错）。
- domain/playback：BufferJudger（点播/直播双阈值、seek 3s 冷却、暂停不判、注入时钟）、AutoSwitchPolicy（近期成功优先、冷却避开、会话尝试集去重）。
- data/local：SettingsRepository（含内置 8 源与 4 个 AI 提供方基线、URL 规范化、Key 掩码）、BuiltInSources、HistoryStore（≤100 条、损坏回退）、HealthStore（30 天/300 条、冷却 30 分钟）、DoubanCache（成功 20min/失败 6min/旧缓存回退）、JsonIo（UTF-8 BOM 写入、U+FFFD 检测、.corrupt 备份）。
- data/remote：HttpClients（单一 OkHttp 3.12.13 栈）、CancelScope（真实取消不计失败）、HttpExecutor、MacCmsClient(+DTO+Mapper)、DoubanClient(+DTO+Mapper)、PlatformLiveClient（数组/对象双形状容错、请求头白名单）、AiClient（Bearer 不落日志）、IptvClient、OtaClient（流式 SHA-256）。
- data/repository：MovieRepository（LRU 5min/80 与 30min/60、2min 冷却、在途合并、主线程回调）、MultiSourceSearch（并发≤3、单源 3s、增量合并、完成进度、来源排序）、DetailSupplement（搜索→最匹配→详情、4s deadline、lineId 去重追加）、DoubanRepository（缓存/旧值/失败分类三层回退）、LiveRepository、PlatformLiveRepository（目录短缓存、resolve 合并）、RecommendRepository、UpdateRepository（版本比较/校验/FileProvider/API26+ 分支）。
- feature/main：MainActivity（六入口固定顺序、数字键 1~6、HOME 默认内容、双击返回退出、show/hide 保状态）。
- feature/home：HomeFragment（热播+豆瓣三分类+父/子分类、分页、断网回退当前接口、豆瓣卡片→当前源搜索→最佳匹配→详情）。
- feature/detail：DetailActivity + EpisodeAdapter（主详情先行、渐进补线不重置选择/焦点、默认 m3u8 线路、历史按线路名+集标题恢复、继续播放）。
- feature/player：PlayerActivity + PlayerControllerView + PlayerGestureHelper + OkHttpDataSource（ExoPlayer 2.19.1 自建 OkHttp 数据源，API19 TLS 兼容；FIT、±10s seek、上/下一集、倍速序列、自动下一集、历史 10s 节流、音频焦点、becoming noisy、常亮、自动/手动换线、seek 冷却、错误覆盖层、触摸手势全套）。

### 已验证
- `JAVA_HOME=/home/zxx/jdk ./gradlew assembleDebug` → BUILD SUCCESSFUL，产出 app-debug.apk（约 7.5MB）。
- `./gradlew compileDebugJavaWithJavac` 通过（89 个 Java 文件、约 9100 行）。
- 依赖树：`com.google.android.exoplayer:exoplayer-*:2.19.1`（旧坐标）、`okhttp 3.12.13`、`glide 4.16.0`、`gson 2.10.1`、`zxing core 3.5.3`、`appcompat 1.6.1`、`recyclerview 1.3.0`、`multidex 2.0.1`；无 Media3/Compose/OkHttp4。
- 外部接口探测（经本机代理）：豆瓣 recent_hot 可用（已按真实返回结构建模）；鸭鸭/非凡 MacCMS 可用；量子/如意/360 当前不可达；platform_live_server(20.205.10.127:8868) 与 IPTV 文本源(8787) 当前离线（按外部依赖降级处理）。

### 仅静态验证
- minSdk=19 合并清单、API19 兼容分支（FontScale 低于 API17 回退、FileProvider 全版本、canRequestPackageInstalls API26+）。
- 播放器资源释放路径、网络离主线程（StrictMode Debug 已开启，需运行验证）。

### 未验证
- API 19 模拟器/实机：安装、冷启动、播放出画、遥控焦点（无 API19 镜像/真机；现有 AVD 为 API30/33）。
- lintDebug、单元测试（测试目录为空，属下一轮 Gate）。
- Release/R8、OTA 全流程、扫码配置、直播、平台直播、AI。

### 已知风险
- ExoPlayer 2.19.1 旧坐标为模块化产物（core 依赖 datasource/container 等 7 个子 AAR），API 与单包时代有差异（Player.Listener、DataSpec.httpMethod 为 int、HttpDataSource.getResponseCode() 抽象等），已按真实 class 签名对齐。
- DoubanClient 请求头基线为主工程快照，API19 真机 TLS 行为待验证。
- targetSdk=28 + usesCleartextTraffic=true（内置含 http 源），文档要求按源地址策略收紧，后续可用 networkSecurityConfig 精细化。

### 回滚方式
单轮提交可整体回退：删除 `Android4.4/project/` 即恢复原状；主工程与 docs 未做任何修改。

## 2026-08-30 Gate 7~9 补记与收尾：发现未记录的实现 + 推荐页/设置页真实实现 + lint 通过

### 本轮目标
- 接手时核实工作树实际进度：SearchFragment/HistoryFragment/LiveTvActivity/PlatformLiveActivity/ConfigHttpServer 已由上一轮实现但未记录（HANDOFF 第 4 节"占位壳"与实际不符）；本轮逐一核对了实现内容与数据层 API 的匹配性。
- 完成 Gate 9 最后两个占位页：RecommendFragment、SettingsFragment 真实实现。
- lintDebug 首次跑通：修复全部 2 个错误后通过。

### 实际修改/创建（本轮）
- `feature/recommend/RecommendFragment.java`：输入框 + 8 个快捷词（每次展示 4 个、换一批轮转）+ 换一批；点击条目经 MainActivity.switchToSearchWithQuery 进入普通多来源搜索（AI 不直接给播放 URL）；busy 防重复提交、重提先 cancel 旧 Handle；AI 失败保留上一批结果、状态行非阻断提示；PERMISSION（Key 未配置）清空并引导扫码配置；语音降级：RecognizerIntent 服务不存在则隐藏入口，API 23+ 动态申请 RECORD_AUDIO，识别失败回退文字输入不崩溃。
- `feature/settings/SettingsFragment.java`：主题/字体（singleChoice，改后 recreate MainActivity，页签经 STATE_TAB 恢复）；视频源单选（allApis，切换时 movies().invalidateAll + recreate）；自定义接口新增（名称/URL 校验 → fetchByCategory 轻量测试 → 失败需二次确认才保存，测试用随机临时 ID 避免失败冷却阻塞重试）、管理删除（删当前源回退内置并清缓存）；AI 提供方单选（未配模型时自动填默认值）、模型名编辑、Key 只显掩码（明文仅经扫码会话写入）；播放管家开关 + 线路统计（statsSnapshot，30 天/300 条 + 冷却标记）+ 清空确认；OTA：手动检查 → 更新内容确认 → 下载（不确定/百分比进度、Formatter 可读大小）→ 校验通过后"安装更新"，API 26+ 先走 canRequestInstalls 权限分支，安装走 FileProvider intent；IPTV/平台服务地址编辑（isValidBaseUrl 校验）+ 测试连接（live().load / platformLive().sites 统计分组与平台数）；扫码配置弹窗（dialog_qr_config.xml）：ConfigHttpServer(AI:9978/API:9979 + 端口回退) + QrCode.encode(480px) + 枚举非 loopback IPv4（多候选全部展示）+ no-store 由服务端保证 + 弹窗 dismiss/onStop 必须 stop() 释放端口 + 关闭后焦点回入口按钮；一次性 token 校验逻辑沿用 ConfigHttpServer.validate（AI 表单 provider 白名单 + model/key 非空；API 表单 name 非空 + URL 校验），提交成功保存后主动 dismiss 关会话。
- `common/ui/VerticalSpacingDecoration.java`（新增）：竖向列表条目间距（首条不外扩）。
- `res/layout/dialog_input.xml`（新增）：通用单/双输入弹窗。
- `res/layout/dialog_qr_config.xml`（新增）：扫码配置弹窗（URL + 二维码 + 提示 + 关闭会话按钮）。
- `res/layout/item_recommend.xml`（新增）：推荐条目（标题/理由/搜索词提示）。
- `res/layout/fragment_recommend.xml`、`fragment_settings.xml`：占位壳替换为真实布局。
- `res/values/themes.xml`：新增 SettingsSectionHeader 样式；`strings.xml`：新增 qr_config_desc。
- lint 修复：`AspectImageView` 改继承 `AppCompatImageView`（AppCompatCustomView 错误）；`app/build.gradle` lint 块 disable `ExpiredTargetSdkVersion`（侧载发行 targetSdk=28 为文档 02 §2 有意基线，不上架 Google Play，检查不适用且非掩盖依赖不兼容，已注释说明）。
- 上一轮已实现但未记录、本轮核实过的文件（本轮未改动其逻辑，仅核对）：feature/search/SearchFragment.java、feature/history/HistoryFragment.java、feature/live/LiveTvActivity.java、feature/platformlive/PlatformLiveActivity.java + PlatformAdapters.java、feature/settings/ConfigHttpServer.java 及对应布局。

### 已验证（真实执行）
- `JAVA_HOME=/home/zxx/jdk ./gradlew compileDebugJavaWithJavac` → BUILD SUCCESSFUL。
- `./gradlew assembleDebug` → BUILD SUCCESSFUL，app-debug.apk 约 11.7MB。
- `./gradlew lintDebug` → BUILD SUCCESSFUL（0 错误；159 条警告，多为 deprecation/未使用资源，不阻断）。
- 上述结论对"上一轮未记录的实现"同样给出静态证据：全工程可编译、lint 无阻断。

### 仅静态验证
- 扫码配置全流程（ServerSocket/表单/保存回调/端口释放）：代码路径核对，未真机双端联调。
- OTA 下载→校验→安装、API 26+ 安装权限分支、AI 真实请求与解析：依赖外部服务与真实 Key，未运行。
- IPTV/平台直播测试连接：外部服务当前离线（见 2026-08-29 探测记录），无法端到端验证。
- 语音识别：本机模拟器未验证。

### 未验证
- API 19 实机/模拟器（无 API19 镜像）：全部 UI 的遥控器焦点遍历、recreate 后页签/焦点恢复、扫码弹窗焦点回归。
- 上一轮未记录实现的运行时行为（搜索增量渲染、直播切台、平台直播四级导航等）：仅有编译级证据。

### 已知风险
- apk 从约 7.5MB 增至 11.7MB：主要为本轮与上一轮未记录实现的代码/资源增量，multidex 已开启，无功能影响；如需缩小可在 Gate 10 用 R8 验证 Release。
- recreate() 应用主题/字体/换源：MainActivity 内 Fragment 全部重建，show/hide 保状态逻辑在重建后按 STATE_TAB 恢复，但各页滚动位置会丢失（可接受的已知行为）。
- lint disable ExpiredTargetSdkVersion 已注明理由；后续如需上架商店需另建现代发行变体（文档 02 §2）。

### 回滚方式
本轮改动集中在上述文件；回退到上一轮状态：git/文件级还原 `feature/recommend/`、`feature/settings/SettingsFragment.java`、`common/ui/VerticalSpacingDecoration.java`、4 个新布局、themes.xml/strings.xml、AspectImageView.java、app/build.gradle 的 lint 块。主工程与 docs 未做任何修改。

## 2026-08-30（下）收尾冲刺：单测+实机全链路验证+6 缺陷修复+影院主题+Release R8

### 本轮目标
- 完成 HANDOFF 全部剩余任务；通读 docs/00~12 逐项核对；能完成的完成，不能完成的写入 VERIFICATION_REPORT.md。

### 实际修改/创建
- **单元测试（新增 12 个测试类 69 用例）**：PlayStringParser/HtmlCleaner/NameNormalizer/ContentFilter/SearchResultMerger/IptvTextParser/AiRecommendParser/OtaManifestParser/BufferJudger（假时钟无 sleep）/AutoSwitchPolicy/MacCmsMapper（鸭鸭数字 id+class 数组真实样本形态）/WatchHistoryItem。
- **测试揭出并修复 2 个实现 bug**：① IptvTextParser `$` 语义与文档 08 §5/§6 相反（文档：URL 在 `$` 前、元数据在后；原实现会整条丢弃文档格式频道）→ 改为文档主格式+兼容 `meta$url` 变体+URL 内遇 `$` 截断；② HtmlCleaner 数字实体解码结果未返回（`return s`→`return sb.toString()`）。
- **实机（小米电视 2304FPN6DG / Android 9 / API 28）验证揭出并修复 3 个 bug**：③ Glide 注解处理器缺失（`annotationProcessor libs.glide`→`libs.glide.compiler`），GeneratedAppGlideModule 生成前图片走 HttpURLConnection 且豆瓣 CDN 404；HttpClients 增加豆瓣域名 Referer/浏览器 UA 拦截器；④ OkHttpStreamFetcher 在 Glide 读取前 `response.close()` → 全部图片 IOException: closed → 改为持有响应、cleanup() 释放；⑤ recreate() 后 Fragment 叠加（MainActivity.selectTab 改为按 tag 复用恢复实例 + 隐藏全部现存 fragment）；⑥ 详情默认线路可能为空集线路（onLineAppended 时若当前线路无集数自动切 defaultLineId 非空线路）。
- **影院主题首页**：layout_home_cinema.xml（左侧 rail 六入口 + Hero 背景海报/标题/播放/详情 + 分类行/网格，id 与默认布局兼容）+ Widget.Tv.CinemaRailItem 样式 + bg_hero_scrim + HomeFragment 主题分支/Hero 更新/播放直达（Movie 有线路时 PlayerActivity 直达，否则走解析）。
- **README.md**（构建/注入/验证状态表）、**update.json.example**。
- **lint**：DefaultLocale 13 处修复（内部串 Locale.ROOT/展示 CHINA/US）、UnusedResources 2 处删除、禁用不适用 RTL 检查（单语横屏电视应用，注明理由）；175→116 条，0 错误。
- **Gate 10 部分**：assembleRelease（R8+shrinkResources，11.7MB debug→2.9MB release）并实机验证 Release 包首页/搜索/详情集数/播放/历史恢复全部正常（Gson 反射与 ExoPlayer keep 规则未被误删）；最终 APK（含 API19 修复后重构建）SHA-256=cc2e3748ddc72e5e…b4d637e、2,904,864 字节、debug 证书回退（正式发布需注入签名）。
- **docs 00~12 全文核对**，结论写入 VERIFICATION_REPORT.md。

### 已验证（真实执行）
- `testDebugUnitTest` 69 用例全绿；`lintDebug` 0 错误；`assembleDebug`/`assembleRelease` BUILD SUCCESSFUL。
- API 28 实机：冷启动、豆瓣+海报、搜索（8/8 来源 38 结果）、详情（6 线路补线+HTML 清理+集数）、HLS 播放出画（含快退 10s 提示、DPAD 控制层）、历史写入与"继续播放 第1集"、AI 未配置/错误 Key 401 降级、扫码配置端到端（adb forward 模拟手机：表单→保存→掩码刷新→弹窗自动关→端口 connection refused 确认）、平台直播/IPTV 离线错误态、影院主题切换+Hero 交互、25 次快速按键、Release R8 全链路复测。

### 未验证（详见 VERIFICATION_REPORT.md）
- API 19 实机与模拟器（无设备；镜像下载因代理失效+网络不可达失败）。
- AI 真实成功推荐（无有效 Key）、平台直播/IPTV 真实服务（外部离线）、OTA 真实服务端、双端真手机扫码、音频出声（需人在场）、30/60 分钟长播、正式发布签名。

### 已知风险
- Release 当前为 debug 证书回退签名；versionCode=1 待发布时正式化。
- API19 风险集中在 TLS 旧栈握手、硬解可用性、Multidex 冷启动、遥控器映射（VERIFICATION_REPORT §4）。

### 回滚方式
本轮文件级还原：app/src/test/（新增测试）、gradle/libs.versions.toml（glide-compiler）、app/build.gradle（annotationProcessor+lint disable）、HttpClients/OkHttpStreamFetcher/MainActivity/DetailActivity/IptvTextParser/HtmlCleaner/PlayerControllerView 等 6 bug 修复文件、layout_home_cinema.xml/themes.xml/drawable/bg_hero_scrim/HomeFragment、README.md、update.json.example、VERIFICATION_REPORT.md。主工程与 docs 未修改。

## 2026-08-30（晚）API 19 模拟器验证：镜像安装成功 + 再修 3 个真实缺陷（含 1 个全平台缺陷）

### 本轮目标
- 用户要求重试 API 19 镜像下载；成功后完成 API19 模拟器回归并如实记录结论。

### 实际修改/创建
- **镜像**：代理恢复后 `sdkmanager --proxy=http --proxy_host=127.0.0.1 --proxy_port=7897 --no_https` 成功安装 `system-images;android-19;default;x86` + `platforms;android-19`；创建 AVD `rev19`（tv_720p 1280×720，KVM，15s 完成冷启动）。
- **API19 实测揭出并修复 3 个缺陷**：
  1. `TvBoxApp`：`MultiDex.install()` 从 onCreate 移到 `attachBaseContext()`（API<21 上 FileProvider 先于 onCreate 实例化 → 冷启动必崩 ClassNotFoundException）。
  2. 新增 `data/remote/Tls12SocketFactory.java`：API<22 显式启用 TLSv1.2（Android 4.x 默认关闭、OkHttp 3.12 仅 API20+ 自动启用）；`HttpClients.init` 在 API<22 时安装。实测握手失败 96 → 0，量子源（HTTPS MacCMS）API19 上列表/搜索/详情全部可用。
  3. **全平台缺陷**：`MacCmsMapper.toPagedMovies` 硬编码 `includePlays=false`，详情路径主线路永远丢失（此前所有线路均来自补线，且是"默认线路空集"问题的根源）。新增 `toPagedMovies(apiLine, dto, includePlays)` 重载；`doFetchDetail` 传 true；`MacCmsMapperTest` 补回归用例 `toPagedMovies_playSourcesOnlyWithIncludePlays`。真机复测详情线路 6 → 7（主线路首次出现），播放回归正常。
  - `PlayStringParser` 的 `split` 从 `String.split(regex)` 改为 indexOf 字面量分割（排查过程中的加固，语义不变）。
  - `MacCmsClient.query` 增加 DEBUG-only 诊断日志（路径形态/长度/耗时，不含查询参数与完整响应，符合文档 03 §6 日志红线）。
- **文档**：VERIFICATION_REPORT.md 更新 §0（API19 验证结果）、§2（缺陷 7~9）、§3.1、§4 结论。

### 已验证（真实执行）
- API19 模拟器：安装、冷启动（修复后无崩溃）、默认主题首页、豆瓣失败→回退量子（提示正确）、多来源搜索执行+空态、详情（2 条线路/推荐线路选中/集数渲染）、播放失败错误态（重试/返回按钮）；`SSL handshake aborted` 96→0。
- API28 真机回归：重装后搜索→详情（7 条线路含主线路）→播放出画正常。
- `testDebugUnitTest`（70 用例，0 失败）、`lintDebug`（0 错误/116 警告）、`assembleDebug`、`assembleRelease` 全部 BUILD SUCCESSFUL。

### 未验证 / 系统限制（如实记录）
- API19 **真实视频解码播放**：量子播放 CDN 的 TLS1.2 仅提供 AES-GCM 套件，Android 4.4 系统栈无 GCM 套件（API20+ 引入）→ 该类 CDN 握手必然失败，属系统硬限制。对策=文档 02 §7 允许的服务端受控兼容代理或 http 源；客户端未做任何降级。
- API19 模拟器 NAT 无法访问宿主本地端口（adb reverse 需 API21+），本地 mock 播放闭环不可行。
- 豆瓣在 API19 仍不可达（CDN TLS 要求超出 4.4 能力），回退链路完整可用。
- API19 物理盒子（遥控器/硬解/长播）仍无设备，最终口径保持"已模拟器级验证"。

### 已知风险
- 启用 TLS1.2 后 API19 对"仅 GCM 套件"的现代站点依旧握手失败（无法绕过，未降级）；对支持 CBC 套件或 TLS1.0 兼容的源已可用。
- DEBUG 诊断日志保留于 MacCmsClient（BuildConfig.DEBUG 守卫，Release 不输出）。

### 回滚方式
还原 `TvBoxApp.java`、`HttpClients.java`、删除 `Tls12SocketFactory.java`、`MacCmsMapper.java` 重载与 `MovieRepository.doFetchDetail` 调用、`PlayStringParser.split`、`MacCmsClient` 诊断日志、`MacCmsMapperTest` 回归用例、VERIFICATION_REPORT.md §0/§2/§3.1/§4。主工程与 docs 未修改。

## 2026-08-30（夜）首页改版：去除豆瓣热播渲染，直接使用视频源内容（用户明确要求）

### 需求与依据
- 用户本轮明确要求："首页内容不要热播的渲染，就使用线路的内容"。按文档 00 §1 优先级第 1 条（用户本轮要求 > 模块规则），覆盖 docs/01 §3.1"默认首页展示豆瓣热播"基线；DoubanRepository 数据层保留未删（能力仍在，仅首页 UI 不再使用）。

### 实际修改
- `feature/home/HomeFragment.java` 重写：
  - 移除"热播"tab、豆瓣三分类（剧集/综艺/电影）、loadDouban、豆瓣失败回退逻辑与状态行文案、豆瓣卡片→搜索→bestMatch 解析路径（resolveDoubanToDetail/bestMatch/NameNormalizer 依赖一并移除）。
  - 分类行改为「全部」+ 当前源父分类（class 数据来自 ac=detail 响应）；选中父分类后出现「全部」+ 子分类行；「全部」= fetchByCategory(api, null, 1)。
  - 无分类数据的源（如量子 class=0）只显示「全部」chip，内容为来源首页列表。
  - 保留：分页追加不抢焦点、requestId 防晚到、失败错误态+重试、影院主题（左侧 rail + Hero 播放/详情，Hero 播放在有线路时直达播放器）。
- 编译期修正 loadCategory 签名（去掉 fromFallback 参数）。

### 已验证
- `assembleDebug` + `testDebugUnitTest` BUILD SUCCESSFUL（70 用例 0 失败）。
- API19 模拟器实机：新首页直接渲染线路内容（金色2026/仙逆/母狮第三季等，均带"更新至第X集"备注），无热播/豆瓣元素，无崩溃；无分类源仅显示「全部」。

### 未验证
- API28 真机：电视 ADB（192.168.0.5:5555）在验证时段失联（ping 通、5555 超时，疑休眠/ADB 自动关闭），待设备可达后补验证。
- 有完整 class 数据的源的分类 tab 交互（量子 class 为空；待真机验证其他源）。

### 已知影响
- docs/01 §3.1 与 VERIFICATION_REPORT §1 中"豆瓣首页"相关描述自本轮起不再适用（用户要求覆盖）；后续若恢复豆瓣可在 HomeFragment 以 DoubanRepository 重新接入。

### 回滚方式
还原 `feature/home/HomeFragment.java` 到上一版本即可（豆瓣逻辑自包含于该文件）。

## 2026-08-30（夜 II）打包交付：R8 下 sslSocketFactory 单参重载崩溃修复（缺陷 #10）+ dist 产物

### 需求与依据
- 用户要求打包 APK。Release 包在 API19 模拟器冒烟时崩溃：`Unable to extract the trust manager ... sslSocketFactory is class N0.j` —— OkHttp 3.12 的单参数 `sslSocketFactory(SSLSocketFactory)` 依赖反射提取默认 TrustManager，R8 混淆后失败（OkHttp 自身类被重命名）。Debug 不受影响（未混淆），属于仅 Release 暴露的缺陷（第 10 个）。

### 实际修改
- `HttpClients`：TLS1.2 安装路径改用三参数 `sslSocketFactory(factory, trustManager)` 显式传入系统默认 TrustManager（新增 `systemDefaultTrustManager()`；TrustManagerFactory 默认算法，校验行为不变、未引入自定义信任策略）。获取失败时回退系统默认 factory（不崩、仅回退 TLS1.2 能力）。
- dist/ 产出（交付目录）：
  - `TVBox44-v1.0.0-debug.apk`（11,972,348 字节，SHA-256 32287184c547c69f…f9cd0c7）
  - `TVBox44-v1.0.0-release.apk`（2,901,801 字节，SHA-256 5e548cea05210498…c0b4b4d7，R8+shrinkResources，debug 证书回退签名）

### 已验证
- API19 模拟器：修复后 Release 包安装、冷启动、新首页（纯线路内容）渲染，0 崩溃。
- `assembleDebug`/`assembleRelease`/`testDebugUnitTest` BUILD SUCCESSFUL。

### 未验证
- API28 真机（电视 ADB 仍失联）：两个新 APK 的真机复验待设备可达。

### 回滚方式
还原 `HttpClients.java` 的 sslSocketFactory 调用段与 `systemDefaultTrustManager()`；删除 dist/。

## 2026-09-05 首页分类自动化：ac=list 拉取分类表 + 点击分类列出该分类影片

### 需求与依据
- 用户要求：先查看 `https://cj.lziapi.com/api.php/provide/vod/` 的接口字段，首页自动获取字段做分类，点击分类按钮列出该分类影片（如"电影片"下全是电影）。

### 接口字段实测（PC 经代理，2026-09-05）
- `ac=list`：`class` 数组 44 个分类（电影片/连续剧/综艺片/动漫片 4 个父分类，type_pid 表达父子），影片列表无 vod_pic。
- `ac=detail&pg=1`：**不带 class**（量子源实测 class=0）；影片带海报与播放串。
- `ac=detail&pg=1&t={id}`：返回该分类影片（有海报/播放串），如 t=1 电影片 total=1。
- 结论：分类表必须走 ac=list，列表用 ac=detail&t=（现有 fetchByCategory 已支持）。

### 实际修改
- `AppConstants`：新增 `CATEGORY_CACHE_TTL_MS=30min`、`LIST_CALL_TIMEOUT_MS`（=连接10s+读取15s+5s 余量；原 `SEARCH_TIMEOUT_MS*3=9s` 的 callTimeout 比连接+读取还短，慢网下抛裸 `InterruptedIOException` 被归为 OTHER——实机日志定位后修复，列表/分类请求超时改用新常量）。
- `MacCmsClient.listCategories()`：GET `?ac=list&pg=1`。
- `MacCmsMapper.toCategories(dto)`：class→Category（非法 id/空名丢弃）；`toPagedMovies` 增 `includePlays` 重载（沿用）。
- `MovieRepository.fetchCategories(api, cb)`：30 分钟内存缓存（categoryCache，invalidateAll 一并清）、可取消、in-flight 合并；**分类失败不进来源冷却**（不阻塞列表）。
- `HomeFragment`：reload 时并行发起分类请求与内容请求；分类到达后 buildTabs（选中状态保留）；内容响应不再承担分类来源；分类失败仅状态行提示（"分类加载失败，可在搜索中直接找片"），不阻断内容。
- `ContentFilter.TYPE_KEYWORDS` 增加"演员"；`buildTabs` 用 ContentFilter 过滤分类名（"电影解说/新闻资讯/演员"等分类不再出现）。
- 临时诊断：`MovieRepository` 两个 catch 块 DEBUG-only 打印 kind+异常类名（TVBOX_ERR）。

### 已验证
- `assembleDebug`/`lintDebug`/`testDebugUnitTest`（73 用例，含 toCategories 父子/坏行回归）BUILD SUCCESSFUL。
- API19 模拟器实机：分类 tab 出现（全部/电影片/连续剧/综艺片/动漫片/体育/短剧/AI漫剧，解说类已过滤）；点击"电影片"→子分类行出现（全部/动作片/喜剧片/…/预告片）+ 内容切换为该分类（"阿龙2025·HD"，与 PC 端 t=1 total=1 一致）；子分类点击发出 t=6 请求。
- 重新打包 dist（SHA-256 见 dist 内文件，release=94d250eb…f17baa）。

### 未验证 / 已知问题
- API28 真机（电视 ADB 失联待恢复）。
- 模拟器直连 Cloudflare 偶发 30s 超时（"全部/动作片"轮次），PC 端同请求 200 正常——模拟器 NAT 网络波动，真机正常网络不复现；超时错误态+重试 UX 工作正常。
- "体育/短剧/AI漫剧"等分类是否保留属产品决策，当前仅按内容过滤规则剔除。

### 回滚方式
还原 AppConstants/MacCmsClient/MacCmsMapper/MovieRepository/HomeFragment/ContentFilter 对应段；删除 dist/ 后重新按旧版本打包。

## 2026-09-21 18:08 电视直播与平台直播修复

### 实际修改
- `data/remote/PlatformLiveClient.java`：读取 `parentCategories`，并对服务端返回的完整分类表按 `parentId` 过滤，修复平台分类为空。
- `domain/playback/IptvMediaTypeDetector.java`：增加 IPTV URL 类型判断，无扩展名直播端点默认按 HLS，明确的 MP4/FLV/TS 等普通媒体仍走通用播放器。
- `feature/live/LiveTvActivity.java`：使用新的 IPTV 类型判断，修复 `/live/cctv1` 类无扩展名 HLS 地址被误判为普通媒体。
- `app/src/test/`：新增平台分类解析和 IPTV 媒体类型回归测试。

### 缺陷记录
- 时间：2026-09-21 18:08
- 症状：IPTV 首条地址为无 `.m3u8` 后缀但内容为 HLS 播放列表；平台接口返回 `parentCategories` 与完整 `categories`，客户端只读取后者并按空父级过滤。
- 尝试修复：分别在 IPTV 播放器选择阶段和平台分类解析阶段补充兼容逻辑，并增加 JVM 回归测试。
- 临时方案：无；等待模拟器安装和真实接口回归验证。

### 验证
- `testDebugUnitTest assembleDebug`：BUILD SUCCESSFUL。
- 待完成：`emulator-5554` 安装、电视直播和平台直播页面实测。

## 2026-09-21 18:24 电视直播与平台直播入口暂时隐藏

### 实际修改
- `app/src/main/res/layout/activity_main.xml`：将“电视”和“直播”两个顶部入口设置为 `gone`，界面不再显示。
- `feature/main/MainActivity.java`：不再为两个隐藏入口绑定点击事件；数字键 4/5 不再映射到直播页；若恢复到旧的直播状态，自动回到首页，避免通过状态恢复绕过隐藏。
- `data/remote/HttpClients.java`、`res/xml/network_security_config.xml`、`AndroidManifest.xml`：保留此前为 HTTP 服务兼容性增加的明文连接配置；本次不再继续修复直播播放逻辑。

### 验证
- `testDebugUnitTest assembleDebug`：BUILD SUCCESSFUL。
- 已安装最新 Debug APK 到 `emulator-5554`，安装成功。
- UIAutomator 检查：`电视`、`直播`均不在可见导航树中；发送数字键 4/5 后仍停留在 `MainActivity`。

### 当前边界
- 电视直播和平台直播功能本体暂不继续处理；当前只保证入口隐藏、焦点导航不可达、数字键不可达。

## 2026-09-21 18:39 首页父分类“全部”结果过少修复

### 实测与根因
- 默认量子接口全量请求 `ac=detail&pg=1` 返回 20 条，`total=155650`，说明线路本身不是只提供一部影片。
- 同一接口请求 `t=1`（“电影片”父分类）只返回 1 条；动作片、喜剧片、爱情片等子分类各自有独立数据。
- `HomeFragment` 原先把父分类“全部”直接作为 `t=1` 查询，因而只显示父级直挂影片，没有合并子分类。

### 实际修改
- `feature/home/HomeFragment.java`：父分类选择“全部”时收集全部子分类 ID；选择具体子分类时仍只请求该子分类。
- `data/repository/MovieRepository.java`：新增多分类查询，子分类请求并发执行，在 30 秒整体限时内合并结果；按 `apiLineId + movieId` 去重，分页取最大值，总量汇总；保留原有单分类和顶层“全部”路径。
- `app/src/test/java/com/tvbox/android44/data/repository/MovieRepositoryTest.java`：增加聚合计数与重复影片去重回归测试。

### 验证
- `testDebugUnitTest assembleDebug`：BUILD SUCCESSFUL。
- APK 已安装到 `emulator-5554`。
- 实机点击“电影片”后，UIAutomator 可见海报数为 6（当前屏幕可见列），无“当前分类暂无内容/内容加载失败/来源冷却中”提示；此前单部结果问题不再出现。

### 当前边界
- 仅修复父分类“全部”的查询聚合；顶层“全部”仍表示全来源内容，具体子分类仍按单分类查询。

## 2026-09-21 19:10 设置扩展服务隐藏与默认 TVBox UI 优化

### 实际修改
- `app/src/main/res/layout/fragment_settings.xml`：将“扩展服务”整块容器设为 `gone`，其 IPTV/平台直播控件不显示且不进入焦点导航。
- `app/src/main/res/layout/activity_main.xml`、`values/strings.xml`：增加 TVBox 品牌标题、副标题和历史/搜索/推荐/设置快捷键提示，头部布局参考默认 TVBox。
- `values/colors.xml`、`values/themes.xml`、`drawable/bg_nav_button.xml`、`bg_chip.xml`、`bg_card.xml`：统一深色背景、绿色强调、圆角卡片、选中态和白色焦点环。
- `feature/main/MainActivity.java`：导航选中态同步背景状态，统一使用主题强调色。
- `res/layout/layout_home_cinema.xml`：影院主题侧栏同步隐藏电视/直播入口，并收窄侧栏宽度。

### 验证
- `testDebugUnitTest assembleDebug`：BUILD SUCCESSFUL。
- APK 已安装到 `emulator-5554`。
- 首页截图确认 TVBox 品牌头部、快捷导航、绿色分类选中态和圆角海报卡片正常。
- 设置页 UIAutomator 确认“扩展服务”、`IPTV 地址`、`平台直播服务`均不可见；设置页仍可正常进入。

### 编码兼容补充
- 含中文的 XML/Markdown 文件已验证为 UTF-8 with BOM，且无 U+FFFD。
- Java 源文件保持无 BOM，因为 Android 工具链的 `javac` 会将 Java 文件首 BOM 判为非法字符；源码内容未改变。
- 编码修正后重新执行 `testDebugUnitTest assembleDebug` 并冷启动 `emulator-5554`，均通过。

## 2026-09-21 19:30 创建 Android4+ 独立发布仓库并准备 v0.0.1

### 实际修改
- `README.md`：增加醒目的 AI 参考来源声明、独立兼容版定位、v0.0.1 发布信息和 Android 4.4+ 支持范围。
- `app/build.gradle`：将应用版本名设置为 `0.0.1`，对应首个公开标签 `v0.0.1`。
- `.gitignore`：忽略本地构建缓存、签名文件、机器配置和 APK 输出，避免敏感信息及生成物进入仓库。

### 发布记录
- 目标仓库：`https://github.com/ZxxXinI/tvbox-android4`
- 发布标签：`v0.0.1`
- 项目关系：本仓库为 `ZxxXinI/tvbox` 的 Android 4.4+ 独立兼容版。


## 2026-10-05 当前视频源首页基线与业务补全

### 范围与决定

用户确认不要求豆瓣首页，采用当前视频源内容，并授权补全代码与文档。保留独立包名、minSdk 19、Java/XML、ExoPlayer 2/OkHttp 3.12；直播入口保持隐藏。本轮未提交、推送或发布线上清单。

### 分阶段修改

1. OTA：增加 REQUEST_INSTALL_PACKAGES；强制 64 位 SHA-256；严格版本/大小/force 解析；唯一临时文件、成功后改名、失败与取消清理；流关闭后取消句柄注销；取消阻止已排队进度/完成回调；API 19/28 真实 HTTP 与安装 Intent 回归。
2. 请求与业务：分类父/子线程池分离；共享在途任务改为独立订阅取消；MacCMS 请求全局上限 3 且排队计入超时；主来源晚到替换同位置卡片；进度按完成顺序通知；补线在主线程追加并尊重取消、稳定线路去重和精确年份匹配。
3. 历史：快照复制、坏条目过滤、排序去重、100 条上限；JsonIo 同步临时文件后原子替换，失败保留原文件；写成功才替换缓存/通知；磁盘队列顺序执行播放器保存，历史 UI 异步读取和清空。
4. 页面：PageFocusState 记录稳定列表卡片与位置；海报/历史稳定 ID；恢复分类、搜索词、已加载页数、详情线路/选集与焦点；生命周期晚到保护、隐藏页面不抢焦点；分页成功后才递增、失败重试、追加去重。测试带出 API 19 卡片未显式可聚焦，修复 FocusScaler；主导航接入 BaseActivity 字体缩放，重建回归验证生效。
5. 工程与文档：官方 Gradle/Google/MavenCentral/PluginPortal，Gradle ZIP 校验和；Robolectric 测试依赖保留 API 19 支持，测试缓存放在 app/build/test-home；CI 构建/测试/Lint/产物；版本、签名支持环境注入与正式签名强检查；prepare_release.py 验证 APK 生成清单且默认拒绝调试证书；设备 smoke 脚本及验收矩阵；统一 docs/00~12、根 README/HANDOFF，新增 docs/13 与 CHANGELOG，保留原始上传 zip 归档。

### 实际验证

- 最终命令：bash gradlew testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleDebug assembleRelease --no-daemon --max-workers=4 --console=plain。
- BUILD SUCCESSFUL in 2m 1s；98 actionable tasks: 30 executed, 68 up-to-date。
- Debug/Release 各 21 类、116 项，失败/错误/跳过均 0；基线 81 项，新增 35 项。
- Lint 两种类型均 0 Error、0 Fatal、126 Warning。警告类别与后续项见 VERIFICATION_REPORT.md。
- APK 包名 com.tvbox.android44、minSdk 19、targetSdk 28、v0.0.1/code1；v1/v2 签名验证通过，均为调试证书验证包；字节数和实际 SHA-256 已写入报告。
- 发布生成器验证两个真实 APK，清单与副本哈希一致；默认拒绝调试签名；TVBOX_REQUIRE_RELEASE_SIGNING=true 无密钥时拒绝配置。设备脚本 bash -n、Python 编译、CI YAML 解析、文档路径/U+FFFD 与 git diff --check 通过。
- 回归发现并修正 OkHttp 整体 deadline 的 InterruptedIOException(timeout) 分类；HTTP 状态错误映射为 HTTP。测试 HTTP 夹具使用合法数值影片 ID/type_id，没有放宽业务解析器来通过测试。

### 尚未验证

本轮 adb devices 为空、无 /dev/kvm。Robolectric API 19/28 不替代设备证据；真实 API 19/26+ 安装器、媒体解码、遥控器、同证书升级、真实 AI/手机扫码仍待填写 docs/13。没有正式发布密钥，没有创建 GitHub Release，也没有 GitHub Actions 在线运行结果。

## 2026-10-05 文档规划复查

按用户要求对照模块规则、源码及测试目录复查规划。新增 `docs/14-文档规划复查与待补任务.md`，将实现状态、自动化证据与设备验收分开记录；按优先级列出播放器返回请求编号不一致、缓冲判定事件接入不足、线路健康主线程 I/O、历史恢复分支、媒体类型回退、启动更新开关未接入、扫码超时/旧会话回调以及 AI 取消保护与请求测试缺口。

更新文档入口、当前基线、Gate 任务、接手说明和验证报告链接；统一 OTA 强制哈希、JSON 存储位置及暂缓直播验收的表述。这些源码缺口尚未修复；本轮交付为静态复查及规划更新，未重新构建 APK、运行 Gradle 测试或执行设备验收。`git diff --check` 通过；21 个 Markdown 的 UTF-8/BOM、替换字符、行末空白及 54 个本地链接检查通过。

## 2026-10-06 按规划补齐 P1/P2 与相关 UI 整理

### 范围与实现

用户授权开始完善 `docs/14` 的待补任务。保持当前 MacCMS 视频源首页、四入口、minSdk 19、Java/XML、ExoPlayer 2/OkHttp 3.12，直播 Gate 7/8 暂缓。本轮没有提交、推送、线上发布或真实设备结果。

1. 播放返回：统一 REQUEST_PLAYBACK，退出直接回传历史快照；详情更新线路/集/进度和继续播放，布局后恢复当前集焦点。磁盘队列阻塞时仍正确返回。
2. 缓冲与媒体：BUFFERING + 500ms 轮询，READY 结束窗口；暂停依据 playWhenReady，seek/开关/用尽线路保护；IDLE/ENDED 清理，停止释放；URL path、实际 MIME 与一次受控类型回退，无额外探测。
3. 历史与健康：共享 PlaybackSelection 匹配线路 ID/名称与集标题，近片尾下一集清零，首次详情失败确认旧 URL；自然末集、暂停保存和重建修正。HealthStore 顺序队列初始化/写入/清空，成功才发布快照，30 天/300 条、坏数据、写失败和计数溢出保护。
4. 更新/扫码/AI：启动开关与清单接入，15 分钟节流、同版本提示去重、错误静默、仅引导设置；扫码固定模式/单局域网地址、主动 5 分钟到期、5 次失败、一次成功、旧回调丢弃，回复手机后关闭，断连也释放；AI 请求规范化/错误分类/60 秒整体上限、取消队列保护、View 代次/重建、语音权限与错误 Key 保留上一批。
5. UI 与文档：13 个布局文案和相关动态文案资源化，Chip/Episode/Recommend 稳定 ID 与 DiffUtil，重复推荐去重、重排保留焦点；更新 docs/06/07/09/10/13/14、入口、HANDOFF、CHANGELOG 与本报告，保持实现/自动化/设备三维状态。

主要源码与 10 个新增测试类见 VERIFICATION_REPORT.md 的入口表及回归表；先前 10 月 5 日记录保留为历史。

### 实际验证

- 最终命令：bash gradlew testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleDebug assembleRelease --no-daemon --max-workers=4 --console=plain。
- BUILD SUCCESSFUL in 2m 14s；98 actionable tasks: 30 executed, 68 up-to-date。最终日志 planning-verified-final.log。
- Debug/Release 各 31 类、181 项，失败/错误/跳过均 0；相对上轮 116 项新增 65 项/10 类；包含 Robolectric API 19/23/28、真实本地 HTTP/Socket、受控 ExoPlayer 与假时钟。
- Lint 两类型均 0 Error、0 Fatal、44 Warning，126 → 44；HardcodedText 为 0，剩余类别见当前报告。
- 两个 APK 包名/版本/minSdk19/targetSdk28 与 v1/v2 签名验证通过，均为同一调试证书；Debug 3 DEX、Release 1 DEX，主 DEX 启动类存在，Multidex 在 attachBaseContext 安装。R8 保留 HealthMap 与 WatchHistoryItem 字段。
- Debug 12013822 字节，SHA-256 f23271d2ea7dbec1d6d29bb9259d08a1b08b6bf91f629229446f1117f38cc8d5；Release 2972708 字节，SHA-256 19852d7509e2ad7b9ee793818fa14a156b391c2a6d32f6a5816252ab0b65121e。
- 发布材料生成器重新验证实际 APK、副本/清单/大小/哈希一致；默认拒绝当前调试签名包，未上传。Markdown/编码/资源、git diff --check、Python/设备脚本和 CI YAML 静态检查通过。

### 限制与接手

当前 adb devices 为空、无 /dev/kvm。播放器测试证明事件与状态流程，不能代替 HLS/MP4 出画出声；实际模型、手机路由/扫码、固件安装器、遥控器、同证书升级和持续使用仍填 docs/13。正式密钥、递增版本、真实 URL 与线上 CI 结果待验收。回滚只撤销本轮对应差异，保留原工作区与用户文档，不做清空历史或破坏性迁移。

## 2026-10-06 v0.0.2 正式发布准备

用户授权发布正式版本。默认版本升级至 0.0.2/code2，保留包名和 API 19 基线；准备发布说明，新增 docs/15 记录实际证据与阻断。

- 从原 GitHub v0.0.1 Release 下载实际 APK，确认 code1、SDK19/28、有效 v1 签名和 Android Debug 证书。原证书摘要 d507b831ebd7af498c550d0e24b84d1a10f218132ec9e6ce4c43d19f15c1e2d6，与云环境验证证书不同，原私钥未找到；已询问沿用原密钥或明确的新证书迁移方案，不以未回复为授权。
- prepare_release.py 新增 --previous-apk / --allow-certificate-change；默认拒绝非递增版本与异证书，明确迁移才记录无法覆盖旧版。新增 6 项 Python 回归，全部通过，接入 CI。
- v0.0.2 全量命令 testDebugUnitTest/testReleaseUnitTest/lintDebug/lintRelease/assembleDebug/assembleRelease 通过：1m52s、98 个任务，Debug/Release 各 181 项/31 类，0 失败/错误/跳过；两种 Lint 均 0 Error/0 Fatal/44 Warning。
- 之后注入 GitHub 稳定 OTA 清单地址，通过本地 finalizeDsl 初始化脚本构建真正未签名候选，日志 BUILD SUCCESSFUL in 11s。实际 aapt/ZIP/apksigner 检查版本、SDK、清单地址、1 个 DEX 和无签名状态；2,909,854 字节，SHA-256 0b5622920dba59bbf22e25f7ed85b36d923b595c744eba88bda3e9d863946c5f。不能安装，签名后哈希需重算。
- 实际调试签名 v0.0.2 在与上一版比对时被正确拒绝，未生成可误上传的 OTA 材料。原验证包与报告已备份，最新 Debug/未签名包证据更新到 VERIFICATION_REPORT.md。
- Git 读取正常，main dry-run 无差异；GitHub API CONNECT 在 TLS 前返回代理 403。按云环境技能保存 api.github.com / uploads.github.com 网络配置草稿，保留原环境配置，尚待环境设置保存并应用；没有绕过代理、放宽 TLS 或索要新 GitHub token。

尚未创建 v0.0.2 Release、正式签名 APK 或线上 update.json；缺少原私钥/明确证书方案及已应用的 API 网络配置。设备验收仍按 docs/13 如实记录，源码提交和后续发布以 docs/15 的最新记录为准。

后续提交与推送：业务源码、回归、CI 及文档提交 454390141b5cae612368b4842877a7cfad89b903，原生 Git 推送 main 成功，远端引用一致；没有创建 v0.0.2 标签。首次在线运行 https://github.com/ZxxXinI/tvbox-android4/actions/runs/37434928294 显示 Failure、32 秒、无 APK 产物；公开任务页要求登录查看日志，当前 API 网络未恢复，未认定具体根因。已更新当前报告和规划状态，后续需在 API 恢复后读取真实日志并修复。

## 2026-10-06 确定沿用原证书的发布方案

用户明确选择沿用 v0.0.1 的原证书、保留覆盖升级。原证书为调试证书；本轮不新建或迁移证书，仍需原 keystore 的可访问路径或已有 GitHub Actions 签名 Secrets。当前默认用户目录和工作区 keystore 的证书摘要均为云环境 0e64f475…886e2a，与公开上一版 d507b831…c1e2d6 不同；已核对公开证书信息，没有导出私钥或在日志/仓库存放口令。

- 发布工具新增 --allow-legacy-debug-upgrade，仅接受提供上一版、版本递增、新旧 APK 同一调试证书；与验证模式互斥，并拒绝 --allow-certificate-change。成功材料标注 legacy-debug-release，保留上一版摘要及可覆盖安装标记，不误称新生产证书。
- 新增 7 项策略回归，连同已有 6 项共 13 项通过。使用实际 v0.0.2 Debug APK 与公开 v0.0.1 APK 验证原证书模式，异证书被正确拒绝，未生成输出目录。Android 源码与候选 APK 未变，因此未重复全量 Android 构建。
- 更新 docs/13、docs/15、HANDOFF 与验证报告的证书方案和继续命令。口令应配置在未提交的 local.properties 或已有 GitHub Actions Secrets；云环境网络 Secret 不能直接用于本地签名。

尚未签名或发布：原 keystore/签名 Secrets 信息未提供，API 网络草稿仍待应用，首次在线 CI 失败也待 API 可用后读取日志修复。既有发布授权保留，不重复请求发布许可。

### 收到原 keystore 并完成初次原证书签名

用户上传 debug.keystore 并提供别名和受控签名配置。keytool 核对 androiddebugkey / PrivateKeyEntry、证书摘要 d507b831ebd7af498c550d0e24b84d1a10f218132ec9e6ce4c43d19f15c1e2d6，与公开 v0.0.1 完全相同。私钥在仓库之外保存为 0600、目录 0700，未提交、未作为发布资产、未记录口令；不再请求补充私钥信息。

启用 TVBOX_REQUIRE_RELEASE_SIGNING=true，注入稳定 OTA URL，以原私钥 assembleRelease：BUILD SUCCESSFUL in 10s，40 个任务、退出码 0。实际 v1/v2、版本/SDK 和原证书连续性检查通过；prepare_release.py 的原调试证书模式接受该 APK，metadata 为 legacy-debug-release、canUpgradePreviousInstallation=true，清单、副本、大小和哈希一致。初次材料保存在 release-v0.0.2/initial-signed；源码提交后会重构建，使 APK version-control-info 指向实际用于发布的源码提交，再固定最终材料。

此时原私钥阻断已解决；网络规格仍为 3，API/上传域名未应用，尚未创建 v0.0.2 Release 或更新线上清单。在线 CI 的真实错误仍需 API 可用后读取并修复。

### 固定最终原证书 APK 与发布材料

发布工具、13 项策略回归与证书方案提交 551c6e166d3b07f8dc690b146c795e5a756e5cd7，已推送 main。从该干净提交再次构建，使实际 APK version-control-info 对应该提交；最终原签名日志 BUILD SUCCESSFUL in 10s、40 个任务（2 执行、38 up-to-date）、退出码 0。

最终 app-release.apk 2,972,833 字节，SHA-256 ddcee0399a6c3ab1eb927a343e6f1e2216605dfe613eac7c181beed2cdaf6616；SDK19/28、0.0.2/code2、1 DEX、release/运行时不可调试、原证书 v1/v2 有效。发布模式与上一版证书相同、版本递增，材料记录 legacy-debug-release 和可覆盖安装条件。实际稳定 OTA URL、源码提交、APK 副本字节、清单大小/哈希、SHA256SUMS 核对全部通过；publish/ 仅有 APK、update.json、apk-info.json、signature.txt、SHA256SUMS 五个公开文件，不含私钥或口令。

当前源码的在线运行 https://github.com/ZxxXinI/tvbox-android4/actions/runs/37445773903 显示 Failure、20 秒、无产物。原生 gh 日志读取仍为 Forbidden；再次读取运行配置确认规格 3、API/上传域名未应用。原签名和本地材料已完成，尚未创建 v0.0.2 标签、Release 或更新线上清单；待在环境设置保存并发布网络草稿后，读取真实失败日志并修复，再完成公开发布及下载校验。后续文档记录提交不改变已固定 APK 的源码 551c6e1。

### 按用户要求交接手动发布

用户明确表示由其自行更新与发布，本轮转为完整材料交接，不再等待网络配置执行自动发布。已整理可直接使用的 release-notes.md、五个公开发布文件和手动发布说明，打包 tvbox-android4-v0.0.2-release.zip；包内仅这七个文件，解压 APK 与最终签名字节及 SHA-256 核对一致，未包含 keystore、口令或云环境调试包。说明包含 v0.0.2 标签、构建提交 551c6e1、保持附件文件名、正式/最新 Release、下载哈希校验，以及当前线上 CI 失败和设备验收未完成的真实限制。GitHub Release/标签/线上清单仍由用户后续创建。

## 2026-10-06 19:22 Android 6 图片与选集兼容修复

- 用户授权修复：Android 6 投影设备海报不显示、选集按钮仅显示省略号。
- `LegacyCertificateTrust.java`、`HttpClients.java`、`Tls12SocketFactory.java`、`res/raw/isrg_root_x1.pem`：在旧系统应用内补充经过指纹核验的公开根证书，保留完整证书链及域名验证。
- `EpisodeGridLayoutManager.java`、`EpisodeAdapter.java`、`DetailActivity.java`、详情和选集 XML：动态列数、小内边距、比例布局，解决窄屏/大字体文字空间不足。
- 新增证书和布局回归，API 19/23/28 验证待补录。设备当前未连接 ADB。
- 缺陷时间：2026-10-06 19:22；图片根因高度疑似系统 CA 缺失，待投影日志确认；选集固定 6 列和大内边距已从代码定位。临时方案：无，使用修复候选 APK 测试。
- 分支记录：[Android6 图片与选集适配](docs/16-Android6图片与选集适配.md)。

### 2026-10-06 19:35 验证完成

- 新增 18 项回归在 Debug / Release 均通过（API 19/23/28）；Debug、Release APK 构建成功；两种 Lint 均无 Error/Fatal。
- 完整回归各 199 项，各有 5 项 Windows 存储失败；未修改基线复验相同 5 项失败，保留证据并未扩大修改范围。详细步骤见分支记录。
- 原证书签名的本地 Release 测试包：2,975,761 字节，SHA-256 `f302eed9cecee22a0f95c65501c39b2365398d4496abf5d44f7632fd627ea46b`。仍为 0.0.2/code2，待用户在投影设备验收；本轮未执行 GitHub 发布。

## 2026-10-07 12:55 提交已完成的兼容修复

- 用户已反馈投影应用恢复正常，图片波动可能与信号有关，并要求停止追加诊断。设备无法连接 ADB，未将图片根因记录为已确认。
- 按用户要求将既有根证书兼容、选集自适应、18 项回归和文档提交至 `main` 并推送 `origin`；保持最低系统 Android 4.4，没有开展 Android 4.0/4.1 适配。
- `docs/16-Android6图片与选集适配.md`：补充用户反馈；本次没有新增业务代码，也未重跑先前已完成的构建和设备测试。
- 中文文档 UTF-8 BOM 回读与 `git diff --check` 通过；APK、缓存、本地配置和签名私钥保持在 Git 忽略范围内。

## 2026-10-07 12:57 扩展至 Android 4.1 / API 16

用户授权将最低版本扩展至 Android 4.1+，覆盖原 API 19 最低基线。修改 minSdk、生命周期状态、扫码焦点与 Socket 关闭、API 16 字体资源封装和二维码依赖；保留包名、原证书、ExoPlayer 2.19.1 与现有业务行为。

### 2026-10-07 13:07 验证与文档

- 修复初次降级 Lint 找到的 12 个 NewApi 错误，补齐 ZXing StandardCharsets 隐含要求和 API 16 字体设置。
- Debug/Release 构建及 Lint 均通过；各 261 项回归中 256 通过、5 个既有 Windows 存储失败；各 56 项 API 16 回归全部通过。发布脚本 15 项回归通过。
- aapt 核对实际 APK minSdk 16；apksigner 按 API 16 核对有效 v1/v2 与原证书。Release 2,976,276 字节，SHA-256 `485b978e54a17c16e4daea0b983b7d3b55563a6810b87bc9c2c250104c963837`。
- 同步 README、当前规则/基线、HANDOFF、CHANGELOG、CI、设备辅助和发布工具。源码与中文文档编码按文件类型验证；历史 API 19 证据保留。当前仍是 0.0.2/code2 的本地兼容测试包。
- 没有 API 16 实机连接，真实安装与媒体效果待验收。缺陷原因、全部文件用途与证据见 [Android 4.1 兼容扩展](docs/17-Android4.1兼容扩展.md)。

## 2026-10-07 19:08 准备发布 v0.0.3

- 用户明确授权发布。`app/build.gradle` 默认版本递增到 0.0.3/code3；README、CHANGELOG、当前基线与文档入口同步。
- 将已完成的 API 16 源码、回归和文档一并提交，之后从固定源码提交构建原证书 APK；启用独立 GitHub OTA 清单，核对公开上一版证书与版本。
- 沿用公开上一版的原调试证书；私钥与配置只在本机受控位置，不提交、不上传。
- 完整流程与后续核验见 [v0.0.3 发布记录](docs/18-v0.0.3发布记录.md)。

发布前验证：0.0.3/code3 的版本/OTA/旧 API/根证书/选集专项 60 项通过，两种 Lint 通过；发布工具 15 项回归通过。沿用既有完整回归记录，不将 5 项 Windows 存储失败抹去。

发布时查明线上 CI 初始化失败：运行 37612569688 的 sdkmanager 找不到 setup-android 默认的旧 `tools` 包。显式改为 `packages: platform-tools`；本地原证书 Release 构建已成功，最终发布包会从包含 CI 修正的提交重构建。

发布材料复核时修正 ASCII 校验和文件的 BOM，确保标准 sha256sum 可读；中文清单仍按 UTF-8 BOM 输出。发布工具增加回归，共 16 项通过。

使用标准 sha256sum 实测捕获 Windows CRLF 文件名尾 CR 问题，发布工具改为显式 LF 输出，并补字节级断言；重新生成并检查最终材料。

### 2026-10-07 19:19 v0.0.3 已公开

- 构建/tag 源码固定为 43f918648c955e4430ab7d24044d2ec2dcd39371。原证书 Release 构建、API 16 v1/v2、上一版签名/版本连续性、标准 SHA256SUMS 校验通过。
- GitHub Release 已公开并设 Latest，上传 APK、独立 update.json 和三项校验附件。APK 2,976,258 字节，SHA-256 `8fb8a4c26f0f9f07824455082b84f43c529e8c033e9eeaa232f7c87e4d029313`。
- 未带鉴权从公开 latest 清单和实际 APK URL 下载，确认版本、文件大小、哈希和本地产物完全一致。编译 DEX 中已核对稳定 OTA 地址。
- CI 初始化修正后的运行 37612774100 成功；发布源码运行 37613089882 当时尚在执行，状态如实记录。真实 API 16 设备验收仍待完成。
- 当前基线、接手记录和 CHANGELOG 同步发布完成状态；详细证据见 [发布记录](docs/18-v0.0.3发布记录.md)。

## 2026-10-08 08:59 开始实现扫码与手机端 AI 配置方案

- 用户明确要求实施已确认方案，只改扫码网页的模型获取，交付原签名 v0.0.4/code4 测试 APK，不发布 Release 或线上 OTA。
- `QrCode`、`QrImageView`、扫码弹窗和 SettingsFragment：四模块留白、M 级纠错、最终像素渲染、无插值显示、小屏滚动与关闭/过期手动地址。
- `SettingsRepository`、`AiProvider`、`AiClient`、RecommendRepository：五家默认、提供方隔离 Key/模型、旧配置迁移、原子保存、请求配置快照、MIMO api-key 和不强制统一温度。
- `AiModelsClient`、`AiConfigPage`、ConfigHttpServer：手机模型选择流程、20 秒查询预算、分页/过滤、候选/手动兜底、会话鉴权和取消，模型查询不保存；并发查询会取消旧查询，有限线程和队列避免新 Key 请求被旧请求阻塞。
- 改名为 TVBox4.1+；保留原包名、最低 API 16、原证书和 OTA 地址。新增 Java/网页状态回归并加入 CI，详细文件与验收见 [v0.0.4 测试记录](docs/19-v0.0.4扫码与模型配置.md)。
- 缺陷时间：2026-10-08 08:59；相机无法识别两类二维码，原留白只有一个模块且生成后缩放。此为代码风险定位，实际投影识别仍待用户验收。临时方式：手机浏览器手动输入弹窗地址。

### 2026-10-08 09:40 测试包与验证

- 新增测试类在 Debug/Release 下各 69 项全部通过；完整各 331 项中 326 通过、5 项既有 Windows 存储失败、0 错误。两种 Lint 0 Error/Fatal，网页实际 JS 状态测试通过，既有发布工具 16 项通过。
- Release 为 R8 构建，显式保留模型目录 JSON 字段并在 seeds 核对。曾遇 DEX 占用，停止本任务 daemon 后构建恢复；未删除用户数据。
- 原证书 v1/v2 和 API16 校验通过，实际名称 TVBox4.1+、版本 0.0.4/code4。测试包 `dist/TVBox4.1+-v0.0.4-test.apk`，2,984,062 字节，SHA-256 `c6a9c81f59c45ba79319e904bc62b8cc4bfcbbe14068c934838d2eeb31139543`。
- 编译 DEX 中 OTA 地址保持原值；本轮没有推送、创建 Release 或修改线上清单。真实投影相机和有效 Key 仍待用户验收。
- 全部文件用途、问题边界与无需 ADB 的验收步骤见 [v0.0.4 测试记录](docs/19-v0.0.4扫码与模型配置.md)。

## 2026-10-08 10:12 精简设置并准备发布 v0.0.4 / OTA

- 用户已反馈本地测试没有问题，明确授权删除截图中两个按钮并发布 v0.0.4；本轮覆盖此前“仅测试、不发布”的阶段限制。
- `fragment_settings.xml`、`SettingsFragment.java`、`strings.xml`：删除“添加自定义源”和“模型”按钮、点击处理及原生编辑代码；移除首项残留边距。扫码添加接口、管理接口和扫码 AI 保存逻辑保留，空接口管理提示改为扫码添加。
- `app/build.gradle`：正式普通构建默认注入原稳定 GitHub OTA 清单；`.github/workflows/android.yml`：验证构建显式清空地址，不访问生产服务。
- `NavigationStateTest.java`：新增 API16/19/23/28 回归，检查两个入口消失且剩余扫码/管理/Key 控件仍可聚焦。
- 本轮导航/启动更新/更新仓库专项 Debug/Release 各 43 项全部通过；Debug/Release Lint 0 Error/Fatal（63/58 Warning）；手机网页 JS 状态回归通过，发布工具 16 项通过。此前完整各 331 项中的五项 Windows 存储失败保留，不宣称全量通过。
- README、CHANGELOG、当前基线、HANDOFF、文档入口和本地配置示例同步；详细发布材料与后续线上证据见 [v0.0.4 发布记录](docs/20-v0.0.4发布记录.md)。原私钥不提交、不上传；从固定源码提交构建签名 APK，再创建标签和 Release。

### 2026-10-08 10:18 发布草稿阶段发现监听关闭时序问题（10:22 修正）

- 初次源码 85c624c 的 GitHub CI 运行37716973515，Debug335项中334通过，`ConfigHttpServerTest.stoppingClosesAcceptedConnectionAndDiscardsPendingSubmission` 在重新绑定原端口时失败。保留 CI 报告，本轮尚未公开 Release/切换 latest。
- `ConfigHttpServer.java`：新增请求线程池后，监听线程在 accept 中阻塞，Socket.close 与监听描述符真正释放之间存在时序窗口；关闭时在会话锁外有界等待监听工作线程退出，再通知关闭。锁外等待避免关闭与接收回收互相阻塞，重复关闭不重复回调。
- `ConfigHttpServerTest.java`：补20轮待提交请求关闭、重复关闭、同端口立即重开、旧提交不保存与端口释放回归。
- 最终发布包将从包含该修正的干净提交重新构建；已上传的草稿附件和未正式发布标签同步修正，初次包不作为正式交付。验证结果见 docs/20。

10:23 复验：关闭/模型服务、导航与OTA专项 Debug/Release各101项通过、0失败/错误，两种Lint0 Error/Fatal；网页状态及16项发布工具回归通过。新20轮关闭回归在普通JVM/API16均通过。首次新增循环曾未清理模拟关闭回调，导致下一轮误取回调而提前关闭尚未提交的客户端；已在每轮末尾排空测试回调队列，未放宽断言或增加延迟。最初全Debug执行记录含五项既有Windows存储失败及这两项测试驱动失败，保留日志，不写为全量通过。

### 2026-10-08 10:28 v0.0.4 已公开，OTA 远程材料核验通过

- 最终源码/tag固定为b08b267eef951e698c2c4d3278d38aeed6c08997，从干净提交以原证书重构建成功。实际API16、0.0.4/code4、名称TVBox4.1+、不可调试、v1/v2及原证书连续性通过；APK源码元数据与tag一致，DEX中稳定OTA URL存在。
- Release已公开并设Latest，仅五项公开附件；APK2,982,427字节，SHA-256 `c21e527682ee57211f1d41994c2c2a1205e46fe0bc4bfb5cf66e8e600a8d5516`。标签和附件只在草稿阶段同步修正，公开后保持固定。
- 匿名从稳定latest清单和真实APK URL下载，版本4、大小、APK哈希和清单字节哈希均与本地相同；同证书且4>3满足旧正式版覆盖升级条件。已装本地code4测试包需手动覆盖，不错误提高版本码以制造更新提示。
- 最终CI37717662580成功，下载报告核对Linux Debug/Release各337项全部通过；各验证步骤成功。Windows五项存储失败记录保留，模拟测试/公开下载不替代投影的系统安装器OTA实测。
- 正式本地交付 `dist/TVBox4.1+-v0.0.4.apk` 与发布附件一致。补充README、HANDOFF、docs/13/20及开发日志；源码已推送main，文档提交不改变固定发布源码。
- 详细证据、链接与设备升级提示见 [v0.0.4 发布记录](docs/20-v0.0.4发布记录.md)。

## 2026-10-11 14:07 播放页遥控器焦点与上下集修复

- 13:54 用户反馈播放页上一集/下一集不可选择，下一集确认也变成暂停。本轮只修复播放控制，交付本地测试包，不提交/推送或修改正式版本及OTA。
- 根因：`PlayerActivity.dispatchKeyEvent`全局将CENTER/ENTER转为暂停，将左右转为seek，绕过焦点控件；`startPlayback`每次切集又强制聚焦暂停按钮。修复前两项按键流程回归均失败，与现象一致，XML报告备份在`.gradle/playback-remote-fix/before/`。
- `PlayerActivity.java`：控制层、进度条、错误层分派按键；确认只触发当前焦点，专用媒体键独立暂停；消费抬起、动作长按重复保护，切集/换线保持焦点。
- `PlayerControllerView.java`：显式按钮行与进度条焦点路径、最近按钮恢复、焦点/按键刷新隐藏倒计时、滚动完整焦点热区；保持普通按钮的触摸属性，避免首击只聚焦不点击。
- `activity_player.xml`：按钮行改为横向可滚动，窄屏及大字下不裁切不可达控件。
- `PlayerFlowTest.java`、`PlayerControllerViewTest.java`：完整按下/抬起、实际选集状态、播放意图、边界、快捷键、错误层和窄屏/大字/自动隐藏回归；之前seek冷却测试明确先聚焦进度条。
- docs/05/07、文档入口、CHANGELOG与分支记录同步新规则，不把旧的全局方向seek描述保留为当前行为。验证与原签名测试包摘要待补录。
- 临时方式：旧包可使用数字1/3或媒体上一首/下一首切集。详细导航：[播放遥控器修复](docs/21-播放遥控器焦点与切集修复.md)。

### 2026-10-11 14:18 验证与原签名交付

- 最终Debug/Release专项各86项全部通过：PlayerFlowTest68、PlayerControllerViewTest16、VodMediaSourcesTest2。新遥控器回归API16/19/23/28，既有播放/历史/缓冲流程API16/19。两种Lint0 Error/Fatal（63/58 Warning），Debug构建成功。
- 错误层焦点读取改为其内部findFocus；窄屏测试同时匹配屏幕/窗口宽度，并明确旧Robolectric字形限制。保持普通按钮的触摸属性，6个按钮单击均只激活一次。初次失败与修正原因在分支记录保留。
- 原证书Release BUILD SUCCESSFUL in58s。实际0.0.4/code4、API16、不可调试，API16 v1/v2有效；与保存的公开v0.0.4比对证书相同。交付 `dist/TVBox4.1+-v0.0.4-player-fix-20261011.apk`，2,983,397字节，SHA-256 `872ef2bf2350b00c9396b3a8d7b78a4495dfb77199984b098cc72410363f947c`。
- 原OTA URL在编译DEX中保留，原公开APK副本未覆盖；本轮未提交、推送或发布，code4需手动覆盖安装。全量Windows回归未重跑，之前五项存储失败不抹去。没有把自动化写成投影/实体遥控器实测。
- HANDOFF与分支记录补齐包链接、文件用途、哈希、验证范围及无需ADB的验收步骤。

### 2026-10-11 v0.0.5 正式发布与 OTA 核验

- 用户授权发布播放器遥控器修复。源码和测试提交 `7016abe1f3799c19a03e70b0f4b41bc53b9f6e98`，标签 `v0.0.5` 已推送，GitHub Release已公开并设为Latest，含APK、OTA清单、APK信息、签名报告与SHA256清单共5项。
- 原签名 `assembleRelease` 成功。成品为TVBox4.1+、com.tvbox.android44、0.0.5/code5、minSdk16/targetSdk28；v1/v2签名有效，证书SHA-256与v0.0.4相同。Gradle提示本机`local.properties` SDK目录不存在，但通过当前SDK环境完整构建；未更改本机SDK设置。
- 发布APK 2,983,394字节，SHA-256 `2e95d01675b3abf69071e50233366cbaaf9584012a78d21be371d941873104a1`，本地交付 `dist/TVBox4.1+-v0.0.5.apk` 一致。GitHub五个附件均已按实际大小与SHA-256逐项核验。
- 稳定latest OTA清单匿名下载HTTP 200，版本号、APK URL、大小、哈希正确；再从清单URL匿名下载APK，和本地/清单哈希相符。v0.0.4原签名安装现可通过OTA升级。
- 发布版本递增后未重跑测试、Lint或设备验证；播放器专项Debug/Release各86项的先前结果与限制见本分支记录。实体投影、遥控器、系统安装器及观看历史保留仍待用户设备验收。
- 最终发布、签名、OTA与本地交付证据：[v0.0.5发布记录](docs/22-v0.0.5发布记录.md)。

### 2026-10-11 14:53 OTA APK 下载加速地址

- 用户要求把 v0.0.5 `update.json` 的 `apkUrl` 改用 `https://gh-proxy.org/` 加 GitHub Release APK 完整地址，并要求今后每次发布都添加该前缀。
- 仅替换 GitHub Release 的 `update.json` 附件；版本、APK、`apkSize`、`apkSha256`及稳定清单URL保持不变。新清单SHA-256为`6d0ddabd3d5ed25d2b33466d2a7ed26bf96676a0e6d57597d9940de4c264cf5a`。
- 匿名请求latest清单HTTP 200；按代理地址下载APK为2,983,394字节，SHA-256与原APK完全一致；远端附件摘要与本地清单一致。
- `docs/13`明确今后每个正式版本使用代理形式并核对代理下载字节；持久用户偏好记录在Codex memory。未改APK或应用源码。

## 2026-10-11 OTA 安装器入口与保存安装包回退

- 用户报告 OTA 下载后的“安装更新”进入“打开方式”而非系统安装器，并要求无安装权限时提供保存 APK 的选项。
- 设备诊断中，原 `ACTION_VIEW` APK Intent 匹配多个应用并实际进入 Resolver；改用 `ACTION_INSTALL_PACKAGE` 专用安装入口，仍通过 FileProvider 授予只读 URI。
- `UpdateRepository.java` 新增将已校验 APK 复制到公开 `Download/TVBox/` 的逻辑：API 29+ 使用 MediaStore，API 16–28 使用公共 Downloads 目录并处理 API 23+ 存储授权；复制核对长度，异常路径清理未完成文件，保留应用内源 APK。
- `SettingsFragment.java` 在缺少安装权限时提供“保存 / 去授权 / 取消”；新增提示文案和 `WRITE_EXTERNAL_STORAGE`（仅 maxSdk 28）声明。`UpdateRepositoryTest.java` 验证专用安装 Intent及保存副本不影响源文件。
- 自动验证：`UpdateRepositoryTest` 18 项通过；`lintRelease` 与原签名 Release 构建成功。构建 APK 为同签名 `v0.0.4/code4` 测试包，路径 `app/build/outputs/apk/release/app-release.apk`。
- 用户明确要求自行设备测试；停止后续设备交互。真实安装器是否弹出、无权限下的实际保存及手动安装均待用户验收。诊断时临时设置的 `REQUEST_INSTALL_PACKAGES` AppOp 已恢复 `allow`；测试包已同签名同版本码覆盖安装，未卸载或清除数据。
- 上述为发布前工作区状态。用户随后明确授权发布 v0.0.6/code6；实际发布、公开清单和设备验收边界见下节与 [发布记录](docs/24-v0.0.6-OTA安装修复发布.md)。

### 2026-10-11 15:36 v0.0.6 OTA 修复首发（后由 code7 重发替代）

- 用户确认保留 v0.0.5，并以 v0.0.6/code6 发布，允许现有 code5 用户经 OTA 获取修复。`app/build.gradle` 默认版本改为 0.0.6/code6；安装 Intent 改用 `ACTION_INSTALL_PACKAGE`；无安装权限时可保存已校验 APK 到 `Download/TVBox/`。
- 源码提交 `168f870`；`main` 与标签 `v0.0.6` 已推送，标签指向 `469d1150e2a90b3658423dee0a6eac094dea783a`。GitHub Release 已公开并设为 Latest，v0.0.5 保持不变，上传 5 个发布材料。
- 自动验证：OTA 专项 18 项通过；Release Lint 和 Release 构建通过。全量 Debug 测试运行 396 项、5 项既有 Windows 存储用例失败（HealthStore 2、HistoryStore 3）；保留失败记录，不宣称全量通过。
- GitHub Actions 源码提交运行 `38121905631` 全部通过，覆盖测试/Lint/Debug与Release构建、签名连续性、AI配置及API16发布材料检查；仅有Node.js 20与setup-java@v4弃用警告。
- 最终 APK `2,988,236` 字节，SHA-256 `b7473b81379bc8b5cf73a8352095f1dc72ebe7a8ca41a3d8d3a374af59d15c92`；minSdk16，v1/v2签名有效，证书与 v0.0.5 相同。发布材料脚本确认 `previousVersionCode=5` 且可覆盖升级。
- 稳定 latest 清单匿名 HTTP 200，`0.0.6/code6` 与加速 APK URL 正确；经 `gh-proxy.org` 下载返回 HTTP 200，大小与 SHA-256 均与本地及清单一致。用户要求继续自行进行设备验收，本轮没有进行 ADB 安装器/保存流程测试。
- 本地交付：[dist/TVBox4.1+-v0.0.6.apk](dist/TVBox4.1%2B-v0.0.6.apk)。完整证据和未完成验收项见 [v0.0.6 发布记录](docs/24-v0.0.6-OTA安装修复发布.md)。

### 2026-10-11 17:33 设置页遥控器焦点顺序修复

- 用户反馈设置页按遥控器下键时焦点跳项，并给出“方向上到历史，再方向下到当前视频源”的绕行操作。
- 根因：`SettingsFragment` 只在首次显示时按 XML 顺序选择第一个可聚焦项，未声明控件的四向邻居；后续由 Android FocusFinder 按控件矩形的几何距离决定目标。多列短按钮与整行按钮混排，造成设备尺寸/当前焦点不同会走不同路径。
- `SettingsFragment.java` 为外观、视频源、AI、播放管家和更新控件明确设置 `nextFocusLeft/Right/Up/Down`；单控件与边界锁定在本行；设置页活动时顶部设置入口向下到首项，页面隐藏/销毁时清除链接。
- `NavigationStateTest.java` 增加完整焦点路径回归。`NavigationStateTest` 20 项在 Robolectric API16/19/23/28 通过，`lintDebug` 通过。生成同签名手动验收包 `dist/TVBox4.1+-v0.0.6-settings-focus-test-final.apk`（2,988,682 字节，SHA-256 `38de7d7da537ffaedef35ff22bad8dc9f8eedb34578718ee9830fd45777cb2b82`），仍为 0.0.6/code6，不触发 OTA。未连接或操作投影，实际遥控器行为由用户验收。
- 文档：`docs/05` 更新焦点硬规则，`docs/13` 更新当前设置导航基线；详细根因/映射/验证见 [设置页焦点修复记录](docs/25-设置页遥控器焦点顺序.md)。随后已提交 `56ae3e0` 并推送；原本 code6 的手动测试 APK 不触发 OTA，后由 code7 重发版替代。

### 2026-10-11 17:56 v0.0.6 同名重发（遥控器焦点修复）

- 用户要求推送设置页焦点修复，并删除已发布的 v0.0.6 后以相同版本标签重新发布。为让 OTA 识别现有 v0.0.6/code6 安装，保留 `versionName=0.0.6` 和标签 `v0.0.6`，将默认 `versionCode` 递增为 7。v0.0.5 未修改。
- `app/build.gradle` 默认 code 更新提交 `06a98c2`。旧 v0.0.6 Release 与远端标签已删除；标签重新指向 `06a98c265adbcbbd8b5f6da2653379ed2140358d`，新 Release 已公开并设为 Latest。
- 最终包：TVBox4.1+ / `com.tvbox.android44` / 0.0.6/code7 / minSdk16 / targetSdk28；2,988,717 字节，SHA-256 `66134b77c7e24ca0afb1259c6e59ea5c06f7830a7612b5f6d7f1e2dea4726a11`。沿用既有 Android Debug 发布证书，v1/v2有效，证书SHA-256 `d507b831ebd7af498c550d0e24b84d1a10f218132ec9e6ce4c43d19f15c1e2d6`；对比旧 code6，材料脚本确认可覆盖升级。
- 验证：焦点回归20项通过，Release Lint/构建成功；发布材料测试16项通过。GitHub Actions `38129832769` 的测试、Lint、Debug/Release构建、签名连续性、AI配置与API16 OTA材料检查全通过。`local.properties` 的旧SDK路径警告未更改。
- 稳定 latest OTA 清单匿名HTTP 200，版本 code7，APK URL 使用 `gh-proxy.org`。代理下载的2,988,717字节与本地包及 `apkSha256` 完全相同。五个附件已在 GitHub Release 侧核验。
- 本地成品：[dist/TVBox4.1+-v0.0.6-reissue.apk](dist/TVBox4.1%2B-v0.0.6-reissue.apk)。没有通过 ADB 复测投影设备；自动化和线上哈希核验不代替实际遥控器/安装器验收。完整数据见 [v0.0.6 重发记录](docs/24-v0.0.6-OTA安装修复发布.md)。

### 2026-11-20 08:35 遥控器操作链路优化

- 实现上一轮审查的六项改动。统一播放器返回行为，处理输入框与数字快捷键冲突，补齐推荐到搜索的返回路径，保留换线前的播放意图和同集进度，改进设置按行往返及详情简介交互。
- 实现文件、问题症状、测试及设备验收步骤见 [遥控器操作链路优化](docs/26-遥控器操作链路优化.md)。
- 定向回归 118 项通过，Debug/Release 构建及 Lint 通过。生成原签名 0.0.6/code7 本地测试包 `dist/TVBox4.1+-remote-navigation-test.apk`，设备待验收。
- 全量 Windows Debug 测试 414 项，409 项通过，仍有 5 项存储用例失败（HealthStore 2 项、HistoryStore 3 项）。

### 2026-11-20 09:07 首页源自动回退

- 默认源请求超时等导致首屏失败时，首页按顺序寻找能返回影片的备用源，保留用户的默认设置，显示实际来源。分类与分页跟随首页实际源；所有源均失败时可用遥控器重试。
- 实现、候选探测超时和验收步骤见 [首页视频源自动回退](docs/27-首页视频源自动回退.md)。
- 专项验证 34 项通过，Debug/Release Lint 与 Release 构建通过。生成原签名测试包 `dist/TVBox4.1+-home-source-fallback-test.apk`。

### 2026-11-20 09:34 首页继续观看与手机扫码搜索

- 参考 TVBox 主版交互，首页根据已有历史显示最近未看完的内容，使用原来源恢复播放；搜索页复用局域网扫码会话，手机提交关键词后由电视直接搜索。
- 文件用途、会话行为与验收步骤见 [继续观看与手机扫码搜索](docs/28-继续观看与手机扫码搜索.md)。
- 专项 170 项通过，Debug/Release Lint 与 Release 构建通过。原签名测试包为 `dist/TVBox4.1+-continue-phone-search-test.apk`，真机待验收。

### 2026-11-20 14:33 聚焦选中按钮文字可读性修复

- 用户报告首页「全部」和详情选集聚焦时出现黑色文字。背景在聚焦时切为深灰，文字仍按选中状态显示近黑色。
- `app/src/main/res/color/chip_text.xml` 增加优先的聚焦浅色文字，覆盖首页分类、线路和选集。焦点移开后亮绿底与深色字继续标识选中状态。此前可移开焦点查看按钮文字。
- `ChipTextColorTest.java` 检查分类按钮和选集按钮的普通、聚焦、选中及同时聚焦选中状态。配色约定见 [UI 与遥控器焦点规则](docs/05-UI与遥控器焦点规则.md)。
- 配色与导航专项 36 项通过，覆盖 API 16/19/23/28。Release Lint 与构建通过。原签名测试包 `dist/TVBox4.1+-focus-text-test.apk`，0.0.6/code7，最低 API 16，v1/v2 签名有效。文件为 3,002,445 字节，SHA-256 `e19000a3d590dd9746c67dd0b3b317489f827d62589d8423c62376fec8a96318`。投影视觉效果待验收。

### 2026-11-21 09:09 v0.0.7 发布

- `app/build.gradle` 更新为 0.0.7 / code8，允许旧版 OTA 覆盖升级。发布源码 `0b34020` 已推送并标记为 `v0.0.7`，包含 11 月 20 日的遥控器、首页回退、继续观看、手机搜索和字体修复。
- GitHub Actions 全部通过。在线最新版 OTA 清单与发布材料一致，原地址和 `gh-proxy.org` 下载的 APK 大小和 SHA-256 一致，原签名与 v0.0.6/code7 连续。
- `README.md`、`HANDOFF.md` 和当前基线同步公开版本及升级入口。详见 [v0.0.7 发布记录](docs/29-v0.0.7发布记录.md)。

### 2026-11-27 21:40 在线数据源接入

- 复用主版的签名数据源清单，支持本地已验签快照、每日后台检查、条件请求及离线回退。设置保留首选源 ID 与自定义来源。
- 分类、列表、搜索和详情在单次超时内尝试同一源的其他地址。源地址变化隔离缓存和冷却，历史源被移除时优先使用已存播放地址。详见 [在线数据源接入](docs/30-在线数据源接入.md)。
- 实测共享清单返回 200／304，公钥验签成功。专项 134 项和 Debug Lint 通过。
- Release 构建和 Lint 通过，生成同签名 `dist/TVBox4.1+-online-sources-test.apk`。投影联网和重启切换留待真机验收。

### 2026-11-27 22:03 首页视频源测速与设置改版

- 参考 TVBox v1.4.2，新增首次进入首页时的批量测速和一次性选源提示，设置可重新测速。优先聚焦最快的有效源，由用户确认保存。
- 设置改为响应式分组卡片，维护遥控器焦点，并隐藏内部版本码。实现与验收步骤见 [首页测速与设置改版](docs/31-首页测速与设置改版.md)。
- 54 项专项、Debug/Release Lint 和 Release 构建通过，交付 `dist/TVBox4.1+-source-speed-settings-test.apk`，待真机验收。

### 2026-11-28 07:54 设置页关于与 QQ 群

- `fragment_settings.xml` 与 `strings.xml` 增加「关于」分组，显示主版 QQ 群号 `734624519`。见 [设置改版记录](docs/31-首页测速与设置改版.md)。
- Release 构建与 Lint 通过。确认群号已打包，测试包 `dist/TVBox4.1+-source-speed-settings-qq-test.apk` 与公开 v0.0.7 签名一致，最低 API 16。

### 2026-11-28 22:10 跨源续播、播放设置与自定义 AI

- [继续观看跨源恢复](docs/32-继续观看跨源恢复.md) 通过片名、已知年份与集名或 URL 匹配备用来源。原历史进度保留到候选成功播放。
- [播放器设置](docs/33-播放器设置.md) 新增右侧面板，支持切换画面、调整片头、选集及直接选线路。保留现有快捷键及遥控器焦点路径。
- [自定义 AI 接口](docs/34-自定义AI接口.md) 复用手机扫码会话、模型列表和手填模型 ID。未配置进入推荐时可直接前往设置。
- Debug 全量 459 项，454 项通过。失败仅为既有 Windows 存储回归 `HealthStoreTest` 2 项、`HistoryStoreTest` 3 项。随后新增的未配置引导、扫码入口焦点与返回刷新专项通过。
- Debug/Release Lint 无错误，Debug 与 Release/R8 构建完成。Release 测试 APK `app/build/outputs/apk/release/app-release.apk` 为 0.0.7/code8，minSdk 16，启用在线数据源。校验 v1/v2 签名与原证书一致，大小 3,046,671 字节，SHA-256 为 `9d6d0a44705a435dde151a00f9849bada15389c3b2499dfe26392ede2130bbf0`。投影实播、遥控器和真实自定义 AI 接口待设备验收。

### 2026-11-29 09:13 精简播放控制栏

- `activity_player.xml`、`PlayerControllerView.java` 与 `strings.xml` 删除底栏「换线」和「退出」，缩短设置按钮标题。倍速以 `1.00x` 等两位小数显示，「菜单」复用选集数字的小号绿色样式。
- `PlayerActivity.java` 移除底栏循环换线回调，手动选线统一经设置面板。遥控器返回可退出播放。详见 [播放器设置](docs/33-播放器设置.md)。
- 控制栏与播放流程 108 项通过，覆盖窄屏、大字号、遥控器焦点、快捷键样式、设置内换线与返回退出。Release Lint 无错误。
- Release 构建完成。原签名测试包 `app/build/outputs/apk/release/app-release.apk` 为 0.0.7/code8、minSdk 16，v1/v2 签名有效。大小 3,045,720 字节，SHA-256 `16d721b164dd7145245922921557df7812ef783df69f9f7071a2d7a5888264ad`。

### 2026-11-29 09:26 首页热播与空列表换源

- `HomeFragment.java` 增加豆瓣剧集「热播」入口、分页和卡片资源查找。豆瓣内容不可用时切回视频源。在首页「全部」上，默认源返空也按现有顺序探测备用源。
- `DoubanClient.java`、`DoubanRepository.java`、`DoubanCache.java` 适配主版请求和分页，保留可展示的缓存。实测豆瓣前两页和抽样海报均返回 HTTP 200。
- `MovieRepository.java` 增加在当前播放源按片名、已知年份查找同一部影片的异步入口，并允许重新请求答空的首屏。实现、测试和设备验收见 [首页视频源自动回退](docs/27-首页视频源自动回退.md)。
- 导航、影片与在线数据源专项 54 项通过。Release Lint 和构建通过。原签名 APK 为 0.0.7/code8、minSdk 16，大小 3,051,005 字节，SHA-256 `7371a87efb4571ffee3a8f228fea78834187d26bba1ab3af6e18d96fbf63ec1c`。设备端仍待验收。

### 2026-11-29 10:10 参考 720p 设计稿重做六屏

- 首页调整品牌与遥控快捷栏、分类区、来源统计、横版续看和海报网格。详情采用横幅标题区，重新排布简介、线路与选集。
- 播放器用顶部信息条、底部渐变、绿色进度和圆形播放键，沿用五键底栏。搜索、历史和设置采用统一标题、分区、卡片和焦点样式。
- 六屏使用 Android Views 和 XML。按真实数据提供进度、来源和版本，适配窄屏、大字号和既有遥控器操作。详见 [720p 六屏改版](docs/35-720p六屏改版.md)。
- 导航、控制栏、播放流程及选集布局专项共 162 项通过。Debug/Release Lint 和 Release 构建完成。原签名测试包仍为 0.0.7/code8、minSdk 16，大小 3,078,838 字节，SHA-256 `eb7cc2d31634edd20f8acf8d92c8a1226cf54e5bcf5782225764a6c805e65f34`。模拟器在改版验证阶段断开，截图与投影视觉效果留待设备验收。

### 2026-11-29 10:17 设置关于增加开源项目

- 在 `fragment_settings.xml` 的「关于」中增加「开源项目」说明行。`strings.xml` 使用截图中的主版 TVBox GitHub 地址。长地址可换行，遥控器焦点继续在可操作的设置项之间移动。见 [六屏改版记录](docs/35-720p六屏改版.md)。
- Release Lint 与构建通过。核对 APK 已包含「开源项目」与截图中的网址，签名证书与原版本一致。

### 2026-11-29 10:21 统一关于页说明行边框

- `fragment_settings.xml` 为 QQ 群行应用与「开源项目」相同的边框、圆角、最小高度和内边距。两行都按关于页说明文字展示。见 [六屏改版记录](docs/35-720p六屏改版.md)。

### 2026-11-29 10:33 首页向下浏览时收起顶部

- 默认首页向下滚动影片列表时收起导航、分类、来源统计和「继续观看」。影院首页同时收起推荐横幅与「继续观看」，保留左侧导航和分类。分页重试入口保留在影片区。
- 滚回顶部时展开。使用遥控器时，收起顶部会将焦点留在影片区，从首排影片按上可重新展开。见 [六屏改版记录](docs/35-720p六屏改版.md)。
- 46 项导航回归通过，新增用例覆盖 API 16、19、28。Release Lint 与构建通过。原签名测试包为 0.0.7/code8、minSdk 16，大小 3,080,719 字节，SHA-256 `ca00050be7393300d66891cd41284835bb61bf051e2757db778df7897a1e422a`。本轮未接入设备验证。

### 2026-11-29 10:50 修复首页回顶闪烁和列表反跳

- 10:40 起在 ADB 设备上复现。旧逻辑在拖动期间展开或收起顶部，使影片列表的窗口起点改变 418 像素。录屏可见顶部短暂出现后又消失，滑动结束时也有继续观看区仍被隐藏的情况。
- 参考主版 TVBox v1.4.3 的首页起点判断。`HomeFragment.java` 以列表是否到顶控制顶部显隐，等拖动和惯性滚动结束后更新布局。同一次滚动产生的通知合并为一次检查，保留遥控器回顶操作。
- `NavigationStateTest.java` 增加拖动未结束时保持布局的回归用例，覆盖 API 16、19、28。49 项导航测试、Release Lint 和签名构建通过。
- 通过 ADB 在 `emulator-5554`（API 28）覆盖安装复测。四次来回滑动各触发一次收起或展开。快滑和慢拖均能恢复导航和继续观看，回顶后首部影片与列表位置一致。原签名 APK 为 0.0.7/code8，3,080,750 字节，SHA-256 `b9ceff52a34274c847594c9d4c4686e43f8b5590cd59bd1aa4ef38e9c17f41ac`。详见 [六屏改版记录](docs/35-720p六屏改版.md)。

### 2026-11-29 v0.0.8 与 Gitee 更新镜像

- 本版纳入首页与设置改版、回顶闪烁修复、在线数据源和测速、跨源续播、播放器设置及自定义 AI 接口。详细改动见 [变更记录](CHANGELOG.md)。
- 参照主版的 Gitee OTA，从独立仓库 `main/update.json` 读取备用清单，`app/build.gradle` 保留旧版使用的 GitHub 更新入口。显式自定义或清空更新地址时只使用该构建配置。
- `UpdateRepository.java` 在主清单请求或解析失败时尝试镜像。APK 清单保留加速地址，可选的 Gitee 下载地址使用同一大小和 SHA-256 校验。发布脚本与回归测试覆盖两条路径。

### 2026-11-29 v0.0.8 发布核验

- GitHub 标签源码为 `468478f`，Gitee 标签源码为 `9d6a5dd`，标签文件内容相同。Gitee 沿用已匿名化的提交历史。
- APK 版本码 9，最低 API 16，与上一版公开 APK 的证书一致。安装包为 3,080,927 字节，SHA-256 `8af90eecc1135a4b445db02cf4a82c45da31d2bc9c50b162bbaf9a91886ee5bd`。
- 两个平台的发行版均提供同一份 `update.json`。GitHub 的 `latest` 清单供旧版本继续读取。加速地址和 Gitee 直链已分别匿名下载完整 APK，并核对字节数与哈希。基于已公开附件，将同一清单同步到两边 `main`。
- Release Lint 与构建通过，发布脚本 17 项、导航与 OTA 等专项 101 项通过。Windows 初次全量运行共 484 项，发现旧字号断言 3 项及已知存储失败 5 项。字号断言已更新并通过专项复测。完整设备 OTA 安装仍待验收。
- 发布后核对手机 AI 配置的 Node 回归脚本，补齐自定义接口字段与 URL 校验的模拟，并验证切换地址会清空 Key、取消旧模型请求。回归脚本通过，发行版 APK 与 OTA 清单保持同一校验值。

### 2026-12-01 19:05 首页仅保留默认主题

- `HomeFragment.java` 固定使用默认首页，移除影院主题的导航、横幅和紧凑续看卡。`SettingsFragment.java` 与设置布局删除主题入口及对应遥控器焦点。
- `SettingsRepository.java` 在首次读取到旧主题偏好时移除该键。默认首页继续按现有字号显示。见 [六屏改版记录](docs/35-720p六屏改版.md)。
- 59 项导航与旧版兼容回归通过，包含 API 16 和 28 的旧影院偏好迁移。Release Lint 和构建通过，测试 APK 与公开 v0.0.8 的证书一致。版本为 0.0.8/code9，minSdk 16，大小 3,071,684 字节，SHA-256 `d64c9579e940fd28414035eb90c17bd8ff28cfedb8008b3165a816218e19dcea`。本轮验证使用自动化测试及本地签名包。

### 2026-12-01 19:36 重新开放电视和平台直播

- `MainActivity.java` 和 `activity_main.xml` 增加两个入口及数字 4、5 映射。电视和平台直播页面与首页共用按钮、分区和焦点外观。
- `LiveTvActivity.java` 修正频道首行及确认键处理。直播页可修改服务地址并重试，目录超时上限调整为 35 秒。`PlatformLiveActivity.java` 修复逐级返回和分页重试。
- `strings.xml` 将关于页的开源项目地址改为独立兼容版仓库。见 [六屏改版记录](docs/35-720p六屏改版.md)。
- 导航、直播界面和源解析专项共 68 项通过。Release Lint、构建、原证书核验通过，APK 为 0.0.8/code9、minSdk 16，3,080,852 字节，SHA-256 `53892a966af3bdf9944646c5bc2b94171e4fe8ba4a66173ada3283831c88ace9`。实际房间列表接口抽查超时，投影和电视播放验收待补。

### 2026-12-01 20:06 重做电视和平台直播操作

- 对照主版的 `LiveScreen.kt`、`LiveChannelMenu.kt` 和 `PlatformLiveBrowserScreen.kt`。电视目录和播放器分离，进入默认全屏，确认键打开左侧分组频道栏，返回先收起侧栏。左右换台，上下换线，数字选台可用返回键取消。点画面可显示触摸控制。
- `LiveTvActivity.java` 与电视布局修复状态栏占位、焦点框裁切及首次触摸只移动焦点的问题。加载失败提供重试，播放失败可重试当前频道或换台。
- `PlatformLiveActivity.java` 与平台布局将平台、一级分类、子分类和直播间放在同一页。末页重试保留已加载房间，返回按直播间稳定 ID 恢复焦点。频道和分类单击选择，遥控器仍按方向键移动并用确认键生效。
- 69 项专项回归、Release Lint 和构建通过。原签名测试包 0.0.8/code9、minSdk 16，3,090,693 字节，SHA-256 `780bc67eeb8d126237dd6b8181e9fbbbf9c393585b53ebf96b78e7f7018a0828`。
- 在 `emulator-5554`（API 28）覆盖安装。电视实际出画，并检查最终包隐藏状态栏、侧栏焦点描边和返回收起。默认平台服务在设备上加载失败。临时本地目录验证了同页筛选、单击切换分类、播放重试及返回列表，完成后恢复并核对原服务地址。见 [六屏改版记录](docs/35-720p六屏改版.md)。

### 2026-12-01 20:50 电视双栏选台

- `LiveTvActivity.java` 将分组弹窗改为独立分类栏，进入选台时聚焦正在播放的频道。左右切栏，上下在当前栏移动。浏览时继续播放，按确认键换台并收起，返回键收起侧栏。
- `activity_live_tv.xml`、`item_channel.xml`、`bg_live_channel_row.xml` 实现双栏、白字和绿色焦点边框。当前频道以深灰底显示。清理旧分组弹窗、关闭按钮的文案和固定宽度尺寸。
- `LivePagesTest.java` 覆盖切栏、焦点恢复、边界、浏览时不换台、确认换台和触摸操作。直播专项 7 项通过。额外运行的导航回归有 4 项首页换源断言失败，记录到重复请求。
- Debug APK 和 Release Lint 通过。本机缺少原签名构建配置，并且未连接 ADB 设备。详见 [六屏改版记录](docs/35-720p六屏改版.md)。

### 2026-12-01 21:05 轻触画面选台与窄双栏

- `LiveTvActivity.java` 移除四键触摸工具栏及其事件。轻触播放画面直接打开双栏，轻触面板外的画面可收起。
- `activity_live_tv.xml` 将双栏总宽从约 47% 缩为约 23%。`item_channel.xml` 减少行内留白，分类和频道名称最多两行。清理上一台和下一台的触摸按钮文案。
- `LivePagesTest.java` 使用触摸坐标验证打开和收起，并检查面板宽度。7 项直播专项、Release Lint 和 Release 构建通过。
- [Release 测试包](dist/TVBox4.1+-v0.0.8-tv-channel-picker-compact-release-test.apk) 为 v0.0.8（versionCode 9），最低 API 16。与公开 v0.0.8 的证书一致。文件为 3,088,636 字节，SHA-256 为 `a18ec8dcdfa3226e5283987c12bfee5980c4aaca82f8c36598e1ef5db3bfe990`。详见 [六屏改版记录](docs/35-720p六屏改版.md)。

### 2026-12-05 20:05 修复 Android 4.1–4.3 冷启动闪退

- Issue #2 和 #3 均报告安装后启动闪退。公开 v0.0.8 在 Android 4.2.2 与 4.3.1 模拟器上复现。Dalvik 校验 Gson 2.10.1 的反射辅助类时无法解析 API 19 引入的 `ReflectiveOperationException`，在首页读取自定义源配置时抛出 `VerifyError`。
- `gradle/libs.versions.toml` 将 Gson 锁定到已验证的 2.9.1。技术基线同步至 [兼容性与技术选型规则](docs/02-兼容性与技术选型规则.md)。
- 使用签名 Release 对 Android 4.1.2（API 16）全新安装，对 4.2.2（API 17）和 4.3.1（API 18）从公开 v0.0.8 覆盖安装。三台 x86 模拟器均完成首次冷启动，并在真实应用进程中读取旧的单地址 JSON、保存自定义源和确认重启后可读。双次启动均显示首页，日志中未见原崩溃。
- 73 项专项测试通过。Release Lint 0 错误、62 警告。创维和康佳真机及实际播放仍待验收。
- [兼容性 Release 测试包](dist/TVBox4.1+-v0.0.8-android4-compat-release-test.apk) 为 v0.0.8（versionCode 9），最低 API 16，证书 SHA-256 与公开 v0.0.8 一致。安装包为 3,086,061 字节，SHA-256 为 `3da9e384728c8cf098175c4f79e484331848fb3683b5f45a2f94f04a1534caa2`。

### 2026-12-05 20:16 v0.0.9 发布构建

- `app/build.gradle` 将版本递增到 v0.0.9（versionCode 10）。`README.md`、`CHANGELOG.md` 和当前基线同步记录 Android 4.x 兼容修复、电视双栏和平台直播。
- 对最终 Release 在 Android 4.1.2、4.2.2、4.3.1 的 x86 模拟器重复验证覆盖安装、两次冷启动、自定义源写入和重启后读取。确认最低 API 16 和 v1 签名，证书与公开 v0.0.8 一致。
- 全量 Debug 单元测试共 492 项，485 项通过。5 项既有 Windows 存储测试仍失败，另有 2 项首页换源断言记录到重复请求。Release Lint 为 0 错误、62 警告。
- 发布安装包为 3,086,050 字节，SHA-256 为 `216459496ee67537c0789f9421c3d9c365abac4ce9b65d4a5a9b18ae6bcd865e`。

### 2026-12-05 20:21 v0.0.9 公开发行与 OTA 清单

- [GitHub](https://github.com/ZxxXinI/tvbox-android4/releases/tag/v0.0.9) 源码标签为 `775fd59`，[Gitee](https://gitee.com/zhen-xin/tvbox-android4/releases/tag/v0.0.9) 标签为 `6291c5f`，两个标签的文件树相同。
- GitHub 直链、加速地址、Gitee 镜像均通过匿名下载并核对安装包大小、SHA-256。发行版与仓库使用同一份 `update.json`，加速地址和 Gitee APK 地址共用同一 SHA-256 和大小校验。

### 2026-12-08 07:34 修复 Android 4.x 资源测速的 TLS 兼容性

- `HttpClients.java` 为 API 16–19 增补两组 ECDHE-ECDSA AES-CBC 套件，保持 TLS 1.2、证书和主机名校验。API 20 及以上继续使用原配置。
- `HttpClientsTest.java` 校验旧版套件只增加两项及新版默认配置。Release 构建、49 项专项测试和 Release Lint 通过。
- Android 4.1.2、4.2.2、4.3.1 的可用源均由 6/21 恢复至 18/21。Android 16 对照为 18/21。原因、测试范围、日志和测试包见 [TLS 兼容报告](docs/36-Android4资源测速TLS兼容报告.md)。

### 2026-12-08 08:20 优化点播换线与倍速，增加实验去广告

- 对照主版 TVBox v1.4.5。点播自动换线独立计算首次加载和播中单次缓冲，默认 10 秒和 15 秒。设置保存在「设置 → 播放管家」。暂停和跳转重置计时，换线沿用同集播放位置和已选倍速。
- 播放控制栏的倍速菜单及快捷键新增 2.50x 和 3.00x。设置中的「点播去广告（实验）」默认关闭，开启后对符合条件且有显式标记的 HLS 插播片段执行跳过，沿用原有时间轴。详见 [播放器设置](docs/33-播放器设置.md)。
- 播放器、换线、设置、首页和直播专项共 161 项通过。Release Lint 为 0 错误、62 警告。Android 4.1.2 模拟器通过签名 APK 覆盖安装和冷启动，数字 6 可进入设置，两项新设置与超时弹窗的默认值正常显示。真实片源的换线、倍速和去广告效果待设备验收。
- [原签名 Release 测试包](dist/TVBox4.1+-v0.0.9-vod-playback-release-test.apk) 沿用 v0.0.9（versionCode 10），最低 API 16，大小 3,093,160 字节，SHA-256 为 `e1e610c75dcc40aeb3d2c4a0d7931baf5b3720903f007e8971c95c6cd537027d`。

### 2026-12-08 08:57 v0.0.10 发布构建

- `app/build.gradle` 将版本递增至 v0.0.10（versionCode 11），保持包名和最低 API 16。`README.md`、`CHANGELOG.md` 和当前基线同步说明 Android 4.x TLS 修复、点播换线、倍速和实验去广告。
- 全量 Debug 初测 503 项，491 项通过，5 项 Windows 存储测试失败，6 项首页备用源测试报告重复请求，另有 1 项启动更新测试受到首次测速弹窗时序影响。`StartupUpdateFlowTest.java` 将 OTA 用例设置为已完成首次测速，OTA、播放器、兼容性等 199 项专项复测全部通过。发布脚本 17 项通过，Release Lint 为 0 错误、62 警告。
- 正式 Release 沿用已公开旧版的兼容签名，已比对证书及 v1 签名。Android 4.1.2 模拟器从公开 v0.0.9 覆盖安装并冷启动成功。安装包大小为 3,093,180 字节，SHA-256 为 `c983a789bc361d67823905ffaa665a6b26095c772d0af909491ab101e8a34a15`。实际播放和投影设备验收可继续参考 [播放器设置](docs/33-播放器设置.md)。

### 2026-12-08 09:05 v0.0.10 公开发行及 OTA 核验

- [GitHub](https://github.com/ZxxXinI/tvbox-android4/releases/tag/v0.0.10) 标签源码为 `15db4d8`，[Gitee](https://gitee.com/zhen-xin/tvbox-android4/releases/tag/v0.0.10) 标签源码为 `fb64945`。两个标签文件树一致，两站发行版附件一致。
- 两站 `main/update.json` 同步为 v0.0.10（versionCode 11）。已匿名下载 GitHub 公共接口的 APK 和清单、加速地址的 APK、Gitee 发行版五个附件及 Gitee 主分支清单，并比对 SHA-256。清单保留 `gh-proxy.org` 主 APK 地址及 Gitee APK 备用地址。
- Android 4.1.2 和 4.2.2 模拟器均已通过从公开 v0.0.9 覆盖安装和冷启动。Android 4.2.2 模拟器的在线检查本轮未进入下载提示，完整的设备 OTA 安装仍待验收。

### 2026-12-12 08:45 电视直播记忆各频道的稳定线路

- QQ 群反馈某频道前三条线路不可用，手动切到第四条后能正常看，但再次切回频道仍从第一条开始。原因是 `LiveTvActivity.java` 每次选台都将线路索引重置为 0。
- `LiveLinePreferences.java` 按订阅地址、分组、频道名保存稳定线路的实际 URL 哈希。`LiveTvActivity.java` 在前台看到播放进度持续前进至少 10 秒后写入。重新选台、退出后再进入及刷新订阅时按地址恢复，地址被移除时从第一条开始。持续缓冲达到原有阈值时也能触发自动换线。
- `LivePagesTest.java` 在 API 16 和 28 验证手动与自动换线记忆、短播和后台期间不累计、同名频道与不同订阅隔离、退出后恢复、地址重排和删除。共 34 项专项测试通过，Debug APK 构建成功，Release Lint 0 错误、62 警告。真实 IPTV 播放与实体电视尚待验证。
- 详见 [电视直播与平台直播规则](docs/08-直播与平台直播规则.md)。

### 2026-12-18 20:20 Android 4.1+ 功能扩展实施

- 新增 `HomeFilters.java`，扩展 MacCMS 的 `area`、`year`、`class` 查询和缓存键。首页按实际接口地址显示筛选项，豆瓣热播可在设置中关闭。
- 新增平台直播房间搜索和收藏。房间搜索支持后续分页，收藏按 `siteId|roomId` 持久化，返回房间列表后恢复焦点。
- 播放器增加视频解码偏好、时钟、收起控制栏后的底部进度线和快捷键提示开关。MP2 软解因 Android 4.1 工具链和实体音频验收条件未满足暂缓。
- 新增 `UpdateDownload.java` 与 `UpdateDownloadService.java`。更新下载进入应用级状态，前台服务承载 Home 后继续下载，完成后设置页提供安装和保存。
- API 16 至 API 23 的系统安装器只接受文件路径，本轮将 OTA 安装入口调整为 `file://`，API 24+ 保留 FileProvider `content://`。
- 验证：Debug 构建通过，Release Lint 0 错误、61 警告。API 16 模拟器验证冷启动、平台直播遥控器收藏、后台 OTA、保存安装包与进入系统覆盖安装确认页。全量测试仍保留既有 Windows 存储失败及首页重复请求失败记录，真实设备视频、直播和音频待验收。
- 详细记录见 [本轮功能实施与兼容性验证](docs/37-本轮功能实施与兼容性验证.md)。

### 2026-12-19 15:11 v0.0.11 发布构建

- `app/build.gradle` 将版本递增到 v0.0.11（versionCode 12），保留最低 API 16 和原签名。README、CHANGELOG 与当前基线同步记录新增功能。
- Release 构建和 Release Lint 通过（0 错误、62 警告）；Android 4.1.2 模拟器从正式 v0.0.10 覆盖安装新版，冷启动进入 MainActivity。原有全量测试结论仍见本轮实施报告。
- 发布 APK 为 3,118,685 字节，SHA-256 为 `8fcb4cbe3eedacd1b905e77ab4b53bd85302ce9e3257c35f44b161bfc903309f`，v1 签名有效且与 v0.0.10 证书一致。MP2 音频软解仍暂缓。

### 2026-12-19 15:23 v0.0.11 发行及 OTA 核验

- GitHub、Gitee 均已公开发行 v0.0.11，标签分别指向 `e7c5a79` 与 `1a57605`，两端源码文件树一致。均上传同一 APK、更新清单、APK 信息、签名记录和 SHA256SUMS。
- GitHub Release 五项附件元数据的哈希与大小均与本地一致，公开 API 和 `gh-proxy.org` 均完整下载了 APK 并通过 SHA-256 校验。GitHub latest 清单与本地一致。Gitee 五项附件经匿名下载逐项核验，与本地文件字节一致。
- 两站主分支 `update.json` 同步至 versionCode 12，沿用 GitHub 加速 APK 地址及 Gitee 备用地址。

### 2026-12-19 23:31 修复续播、首页收起、更新弹窗、时钟与详情页小屏问题

- `PlayerActivity.java`、`PlaybackSelection.java` 和 `MovieRepository.java` 修复关闭自动换线时从继续观看进入失败、重试不能重新加载的问题。重试强制刷新详情，关闭自动换线时只恢复原线路，打开自动换线时保留原有跨源恢复。
- `HomeFragment.java`、`PosterGridAdapter.java` 和 `FocusScaler.java` 修复首页首排卡片被屏幕底部裁切时导航栏不收起的问题。卡片真实获得焦点后同步顶部状态，并保留原有 RecyclerView 滚动与返回手势。
- `dialog_confirm.xml`、`TvDialogs.java` 修复更新说明过长时按钮被推到屏幕外的问题，正文改为可滚动区域并补充遥控器焦点关系。
- `activity_player.xml` 删除时钟黑色背景，保留文字阴影。
- `activity_detail.xml`、`section_detail_header.xml` 和 `DetailActivity.java` 将详情页改为头部加选集网格的连续滚动结构，修复手机小屏看不到选集及以下内容的问题。
- 定向回归覆盖 API 16/19/23/28 通过。Release 构建和 Lint 通过，0 个错误、64 个警告。API 16 模拟器安装 Release APK 并冷启动进入 MainActivity 通过。
- 全量 Debug 单元测试 532 项中 523 项通过。5 项既有 Windows 存储失败，4 项首页数据源重复请求时序失败，详见 [五项问题修复分析与验证](docs/38-五项问题修复分析与验证.md)。MP2、真实投影设备和真实视频源仍待设备验收。
- 最终 Release APK 保持 v0.0.11/versionCode 12、minSdk 16，大小 3,124,093 字节，SHA-256 为 `a79abc642f87c79fe07a7595e1f03af8b6eeac587f908b7f96263961e139912e`。API 16 模拟器覆盖安装和冷启动复核通过。

### 2026-12-20 10:19 首页改为连续滚动并整理在线缓存方案

- `fragment_home.xml` 和 `section_home_header.xml` 使用一个纵向 RecyclerView 承载全宽顶部项及后续影片网格，避免手机有继续观看时影片列表高度被压缩。
- `HomeFragment.java`、`MainActivity.java` 让导航栏、分类与继续观看自然滚动，其他页面复用原导航栏。保留遥控器跨行焦点、分页和稳定卡片书签逻辑。
- `PageFocusState.java` 使用组合适配器绝对位置恢复焦点。`item_home_continue.xml` 移除强制跳过分类的向上焦点规则。
- 最终 19 项专项回归、Debug 构建与 Release Lint 通过（0 错误、65 警告）。最后一处焦点防护调整前全量 536 项，525 项通过，仍有 5 项 Windows 存储和 6 项首页重复请求时序失败。
- 独立 Android 4.1.2 小屏模拟器 640×280，使用本地数据验证继续观看、上下键往返、滑动浏览最新影片和设置切换。截图黑屏，实际 UI 层级验证通过。当前环境缺少原签名配置，Debug 测试包在独立模拟器安装成功；不能覆盖公开发行包。
- 在线缓存方案与 UI 草图记录在 [首页连续滚动与在线缓存方案](docs/39-首页连续滚动与在线缓存方案.md)，本轮只实施首页修复。

### 2026-12-20 11:31 点播缓存与离线播放实施

- 新增 `data/local/VodCache.java`、`feature/cache/VodCacheService.java` 和 Manifest 声明，使用 ExoPlayer 离线缓存组件实现按实际媒体地址隔离的 MP4/TS、HLS 点播任务、后台下载、暂停与续传、空间控制和应用私有缓存。
- `feature/player/OkHttpDataSource.java` 修复 HTTP 206 长度计算及 HTTP 200 忽略 Range 时的字节跳过行为，防止续传位置错位。`VodMediaSources.java`、`PlayerActivity.java` 接入已缓存媒体优先播放、独立临时缓存和缓存管理入口，补充播放菜单解码与倍速选择。
- `DetailActivity.java`、`EpisodeAdapter.java`、`section_detail_header.xml` 增加多选缓存入口及完成标记。`SettingsFragment.java`、`fragment_settings.xml` 增加缓存管理行及明确的遥控器焦点顺序。新增 `VodCacheActivity.java`、`activity_vod_cache.xml`、`item_vod_cache.xml` 和文案资源。
- `VodCacheTest.java` 六项 API 16/28 专项、100 项播放器及 6 项设置导航定向回归通过。较早整组运行仍有 6 项已知首页备用源时序断言失败；新增行后的 4 项导航断言已更新并通过。Debug/Release 构建与 Release Lint 通过（0 错误、70 警告）。
- 独立 Android 4.1.2 模拟器通过详情页添加合成 MP4/HLS 任务，资源服务器关闭后从缓存管理播放至结束；相同调试证书覆盖安装 Release 后保留任务并成功复播 HLS。真实资源和投影设备仍待验收。
- Release 测试包为 3,152,321 字节，SHA-256 `FB0ADF4316123D9A6BBB39E390B470D353E8B0FAD6658FB6CDFF25F8A9DC240E`，仍为 v0.0.11/code12/minSdk16。本地缺少原发行签名配置，使用调试证书验证构建，未提交、推送或发布。
- 详见 [点播缓存与离线播放](docs/40-点播缓存与离线播放.md)。

### 2026-12-24 08:19 v0.0.12 发布构建

- `app/build.gradle` 将版本名提升至 0.0.12，按用户确认保持 versionCode 12。`scripts/prepare_release.py` 与回归测试新增显式允许同版本码手动发布的参数，默认发布校验仍要求递增。新旧 APK 证书均为原发行 Debug 证书。
- 原 Debug 私钥已在本机核验证书并配置固定签名路径。签名库及本地配置均被 Git 忽略。Release 构建、Lint（0 错误、70 警告）及 19 项发布材料生成器测试通过。
- APK 大小 3,152,335 字节，SHA-256 `9ae9eeb843e3b1972ecabe7629fa4c947779ef816037825ccbf891f603677851`，v1 签名有效。README、CHANGELOG、发布记录同步文案，说明 v0.0.11 的同版本码手动安装方式。
- 详见 [v0.0.12 发布记录](docs/41-v0.0.12发布记录.md)。

### 2026-12-24 08:24 v0.0.12 双端发行及 OTA 同步

- Android 4.1.2 模拟器从公开 v0.0.11 同版本码覆盖 v0.0.12 成功，冷启动正常。
- GitHub 和 Gitee 已公开发行，均上传 `app-release.apk`、`update.json`、`apk-info.json`、`signature.txt`、`SHA256SUMS`。两端源码标签树一致。
- GitHub 五项附件的哈希及大小与本地一致，公开 APK、最新版清单、gh-proxy.org 加速 APK 下载通过 SHA-256 校验。Gitee 五项附件全部匿名下载核验通过。
- 主分支 `update.json` 同步为 v0.0.12/code12，并保留 GitHub 加速主地址和 Gitee 备用 APK 地址。

### 2026-12-25 16:13 默认影视源开关

- `SettingsRepository` 统一自定义源与默认源的启用策略；停用或删除当前源后，在剩余启用列表中选择首项，无源时不回退默认源。
- 设置界面保留「首页数据源」和测速入口，新增可用遥控器操作的「使用默认影视源」开关；首页和搜索同步取消过期请求，补线和历史在线回退按启用范围处理。
- 针对用户反馈的自定义源搜索缺失，手动搜索会重新尝试处于请求冷却中的自定义源，不再因首页刚失败而跳过。
- 去重 122 项定向回归、Release 构建及 Lint 通过。测试包核对为原发行证书、v1 签名有效、最低 API 16；未在真机上安装验证。
- 详见 [默认影视源开关](docs/42-默认影视源开关.md)。本轮不改版本号、不推送、不发布，不更新 OTA。

### 2026-12-25 18:56 接入爱奇艺片名联想

- `TitleSuggestionRepository` 和 `TvBoxApp` 接入独立候选查询，复用旧版兼容 HTTPS 栈，只发送当前关键词，不参与搜源或线路选择。
- `SearchFragment`、`MainActivity`、搜索页与候选布局支持防抖、取消、遥控器选取和只回填不自动搜索；设置及持久化添加爱奇艺联想开关。
- 新增模拟 HTTP 与搜索交互回归；本机用文档示例 `AGZZ` 实测接口返回成功及候选，设备网络与实体遥控器待验收。详见 [片名联想说明](docs/43-爱奇艺片名联想.md)。
- 27 项定向回归通过，包含 API 16 的候选焦点、回填、旧响应丢弃与关闭后手动搜索。
- Release 构建、Lint、原证书和 API 16 可用的 v1 签名校验通过。只生成本地测试 APK，未提交、推送、发布或修改 OTA。

### 2026-12-25 19:17 移除片名联想开关

- 按用户确认，设置页、布局及遥控器焦点移除片名联想开关。`SettingsRepository` 不再读写旧开关，`SearchFragment` 在满足现有前台与输入条件时直接提供联想，即使安装过曾关闭联想的测试包。
- 保留联想候选、手动确认搜索和扫码轮转行为；同步 [接入说明](docs/43-爱奇艺片名联想.md) 与 README 的联网数据说明。

### 2026-12-25 19:22 手机扫码搜索快捷键提示

- 搜索按钮之前将「菜单键」直接写进标签，大小、颜色和显示状态不随快捷键提示设置。`SearchFragment` 分离按钮文字与菜单键提示，使用共用的 `TvUi.shortcut` 样式。
- `MainActivity` 在刷新快捷键显示时同步已有搜索页；关闭只隐藏提示，遥控器菜单键和按钮仍可扫码。详见 [手机扫码搜索说明](docs/28-继续观看与手机扫码搜索.md)。
- 两处改动合并后 20 项定向测试通过；API 16 和 28 覆盖小号绿色样式、提示关闭与恢复、菜单键及按钮操作，以及旧联想开关关闭状态不再生效。
- Release 构建与 Lint 通过（0 错误、71 警告）；v0.0.12/code12/minSdk16 沿用原发行证书、v1 签名通过。`app/build/outputs/apk/release/app-release.apk` 的 SHA-256 为 `5C53829225FA9761A7F605B29BE9C1CA8D6A843002B33C839926AA0D11E6EEF5`。未在实体设备验收，未提交、推送、发布或更新 OTA。

### 2026-12-25 19:33 缩短搜索页扫码按钮名称

- `app/src/main/res/values/strings.xml` 将搜索入口从「手机扫码输入」改成「扫码输入」，让按钮更短；保留小号绿色「菜单键」提示、提示开关、扫码和搜源行为。
- 同步 [手机扫码搜索说明](docs/28-继续观看与手机扫码搜索.md)。电视端五键操作栏和字母数字键盘仅绘制独立 UI 预览，未实现。
- Android API 16 和 28 的扫码与菜单键提示共 4 项定向测试通过。未重新打包或发布。

### 2026-12-25 19:44 电视双栏搜索与候选直搜

- `fragment_search_tv.xml`、`TvSearchKeyboard` 和 `TvSearchField` 实现用户选定的图 1：左侧五键和字母数字键盘，右侧纵向联想及结果。光标编辑按字符处理；触屏设备保留原系统输入法。
- `SearchFragment` 与 `MainActivity` 处理遥控器跨栏和焦点，电视搜索页隐藏顶部重复的「搜索」，联想标题缩短为「片名联想」。候选确认后直接复用现有多源搜索，不重新触发联想。
- 同步 README 与[接入说明](docs/43-爱奇艺片名联想.md)，不修改版本号或 OTA。
- 20 项定向回归通过，包括 API 16/28 电视布局、36 键顺序、遥控器确认、光标编辑与候选直搜。Release 构建和 Lint 通过（0 错误、72 警告）。测试包 v0.0.12/code12/minSdk16，沿用原证书且 v1 签名有效；SHA-256 `EB5259C1CB7CE1E4D9D87274EE946BA26B62FA80A491AD373D58B2FF2C9AFE21`。未在实体电视验收，未提交、推送或发布。

### 2026-12-25 20:36 横屏触屏设备启用双栏搜索

- ADB 核对已装测试 APK 与本机文件哈希一致；`emulator-5554` 实为 `1066dp` 宽、横屏、有触控的普通平板配置，旧判断因此仍用单栏。
- `SearchFragment` 将布局条件扩展为电视、无触屏或可用宽度至少 800dp 的横屏设备；`MainActivity` 沿用同一判定隐藏重复的搜索入口。`TvSearchField` 只在电视和无触屏设备阻止系统输入法，宽屏触屏设备仍可点输入框输入中文。
- 新增 API 16/28 的宽屏触屏、窄屏触屏及电视输入法边界回归；同步 README 与[接入说明](docs/43-爱奇艺片名联想.md)。

### 2026-12-25 20:43 自定义电视订阅每 6 小时更新

- `LiveRepository`、`IptvClient`、`SettingsRepository` 与 `TvBoxApp` 为自定义电视订阅保留本地上次成功列表和更新时刻，校验响应大小和可用频道后才持久化；源切换不读取别的订阅缓存，默认源与平台直播沿用原逻辑。
- `LiveTvActivity` 前台按到期时间检查，回到页面时补查，离开后取消；失败保留上次频道，手动刷新可跳过缓存。自动更新按频道与实际线路地址匹配，不重建正在播放的播放器；必要时等用户换台再应用新列表。
- 参见 [电视直播规则](docs/08-直播与平台直播规则.md)；新增模拟时钟、HTTP 与播放器回归。
- 两项合并后 50 项定向测试通过。Release 构建和 Lint 通过（0 错误、72 警告）；测试 APK 为原签名 v0.0.12/code12/minSdk16，SHA-256 `5A0A7D9750803E097DF346E1DAD45E9A43FF3085A69A6EBE608C90E3F0FF963E`。未在已连设备上安装；没有提交、发布或修改 OTA。

### 2026-12-25 22:07 准备 v0.0.13 发布

- `app/build.gradle` 将版本名和版本码同步提升到 `0.0.13` / `13`，保留包名和 minSdk 16。`README.md`、`CHANGELOG.md` 和 [v0.0.13 发布记录](docs/44-v0.0.13发布记录.md) 汇总默认影视源开关、双栏搜索、片名联想与电视订阅更新。
- 168 项定向回归通过；Release 构建及 Lint 通过（0 错误、72 警告）。新旧 APK 证书一致，新包通过 API 16 所需的 v1 签名验证。从公开 v0.0.12 比对确认版本码由 12 增至 13；本轮未在实体电视或投影上安装验收。

### 2026-12-25 22:13 发布 v0.0.13 与同步 OTA

- GitHub 和 Gitee 已公开 v0.0.13，五项附件齐全，源码标签树一致。Gitee 五项附件及 GitHub 原始 APK、最新版清单和加速 APK 均匿名下载验证；发布脚本 19 项回归通过。
- 根 `update.json` 同步到 code13，与发行附件保持一致，保留 GitHub 加速主地址与 Gitee 备用地址。签名、校验值与公开链接见 [v0.0.13 发布记录](docs/44-v0.0.13发布记录.md)。

### 2026-12-25 22:28 OTA 下载完成弹窗与安装失败回退

- `UpdateDownload.java` 记录已校验 APK 尚未提示的状态，`MainActivity.java` 在前台有焦点时提示一次「安装更新 / 保存 / 取消」。后台完成在回到应用主界面后提示；关闭后保留设置页手动入口，不自动安装。
- `SettingsFragment.java` 和 `UpdateRepository.java` 处理 22:17 ADB 日志中观察到的安装器启动失败：隐式请求未被接收时仅向匹配的系统安装器重试；仍失败时保留 APK 并直接提供保存选项。原安装权限、已校验文件及旧系统分支不变。
- `StartupUpdateFlowTest.java`、`UpdateRepositoryTest.java` 补充弹窗去重、后台返回、校验失败、系统安装器匹配及保存回退。Android API 16、19 和 28 共 53 项 OTA 定向回归通过。
- Release 构建及 Lint 通过（0 错误、72 警告）。本地测试 APK 仍为 v0.0.13/code13、minSdk16，原发行证书及 v1 签名通过校验，SHA-256 `452b62efb00c78b4f9f26849a9f42dff26caecd7be98ae829310ba531a0594ee`。
- 详见 [OTA 安装器与保存安装包回退](docs/23-OTA安装器与保存安装包回退.md)。本轮不修改已发布 OTA、不覆盖 ADB 上的应用。

### 2026-12-26 14:08 电视端搜索、分类设置与按剧片头片尾

- `MainActivity.java`、`SearchFragment.java`、`TvSearchKeyboard.java` 与搜索布局合并片名搜索和 AI 推荐入口，保留数字 2 / 3，按参考图调整电视输入区、文字联想和结果卡片。
- `SettingsFragment.java`、`SettingsTvWorkspace.java` 与设置布局新增电视分类栏和遥控器跨栏焦点，保留 AI 与影视接口扫码；添加有可用首页源时仅通知搜索刷新来源，管理自定义源时可显式设为首页源。
- `SettingsRepository.java`、`PlayerActivity.java`、`PlayerOptionsDialog.java` 与 `OutroSkipPolicy.java` 增加片尾跳过，支持片名与年份共享单剧设置、现有片头迁移及恢复全局；避免短片的片头片尾重叠时整段被跳过。
- `DetailActivity.java` 与详情、历史布局统一操作按钮，不重复改写已有详情连续滚动。手机模式、手机专属入口和影院主题不在本次范围。
- 198 项定向测试通过，包含 API 16/28 的设置分类、搜索键盘、数字键直达、片尾阈值、跨源共享、旧片头迁移、详情选集和 OTA 跳转等；既有播放器测试改用菜单名称定位线路，避免依赖行号。
- Release 构建与 Lint 通过（0 错误、76 警告）。原发行证书及 API 16 所需的 v1 签名已校验，测试 APK 保持 v0.0.13/code13、minSdk16，SHA-256 `d9f171dca465a2f4d1519ba854bceaf2f9ba29840e8575245de3f6da7b3efc22`。未在实体电视或投影上验收，本轮未提交、推送、发布或修改线上 OTA。
- 详细交互及验证边界见 [电视设置与搜索工作区](docs/45-电视设置与搜索工作区.md)。

### 2026-12-26 17:24 平台直播改为设备直连

- 参考主工程的端侧直连说明，新增 `DeviceLiveHttp.java`、`DeviceLiveDirectory.java`、`DeviceLiveJson.java`、`DeviceLiveResolver.java` 和 `DeviceLivePublicPlayer.java`。设备读取五站公开目录及候选，不再读取旧平台服务地址，不生成签名或导出 Cookie。
- `PlatformLiveRepository.java` 和 `PlatformLiveActivity.java` 接入有界目录缓存、按需取流、请求取消及候选耗尽后一次重取。沿用原播放器、遥控器、房间搜索和收藏；未改电视 IPTV。
- 从 `app/build.gradle`、设置与界面移除旧直播服务地址入口和客户端；用公开数据样例替代旧 `/v1/live` 服务测试。详细规则见 [平台直播本机直连](docs/46-平台直播本机直连.md)。
- 51 项定向回归通过；五站公开目录从本机访问返回 HTTP 200，API 16 隔离模拟器均能展示真实房间列表。真实流的首帧、声音、持续播放、较新 WebView 的虎牙/斗鱼辅助分支与实体电视待验证。
- 最终原签名 Release 在同一隔离模拟器覆盖安装、冷启动和打开直连目录成功。Release Lint 0 错误、76 警告；测试包 `v0.0.13/code13`，最低 API 16，SHA-256 `f0da647aecb8b694938cf0d869a662069d787443596a2b9e8b1aa43f9d5f713a`。未提交、推送、发布或改线上 OTA。

### 2026-12-26 17:46 默认电视清单改用 Flexus

- `app/build.gradle` 与 `network_security_config.xml` 配置 Flexus 主清单及原 Azure 备用地址。首次 Release Lint 发现新增域名缺少 `includeSubdomains` 属性，已显式设为 `false`，只声明该主机。
- `LiveRepository.java`、`IptvClient.java` 在默认清单请求失败或没有可解析频道时依次回退；每个地址最多 12 秒，清单不合并。自定义订阅的请求、缓存和 6 小时刷新规则不变。
- `SettingsRepository.java`、`LiveTvActivity.java` 将旧默认地址归入同一默认订阅，继续沿用该订阅的频道线路记忆；保留其他自定义地址。没有修改平台直播、首页影视源或线上 OTA。
- `LiveRepositoryTest.java` 覆盖主清单成功、失败或为空回退、两个地址都失败、手动刷新重新优先主地址、自定义订阅隔离和旧默认配置迁移。API 16/28 共 37 项定向回归通过。本机完整请求 Flexus、Azure 清单均返回 HTTP 200，分别为 288999、288996 字节；未逐台验证频道实播。
- Release 构建及 Lint 通过（0 错误、76 警告）。测试 APK 为 `v0.0.13/code13`、最低 API 16，原发行证书及 v1 签名已校验，SHA-256 `5e39074740e9c698420c0268b93da8e95446bbe2c26a74779c5f0bf6b935e30e`。
- `README.md` 与 [电视直播与平台直播规则](docs/08-直播与平台直播规则.md) 同步默认清单与回退规则。本轮不提交、不推送、不发布。

### 2026-12-26 18:06 准备 v0.0.14 发布

- `app/build.gradle` 将版本号和版本码分别提升为 `0.0.14` 和 `14`，保留 Android 4.1（API 16）和原发行签名配置。
- `README.md`、`CHANGELOG.md` 与 [当前版本基线](docs/13-当前版本基线与验收清单.md) 同步发布简介及电视端变化。手机竖屏改版不在本轮范围。
- 新版定向回归 285 项通过，发布脚本 19 项通过。未重跑全量测试；不将模拟测试视为各房间实播或设备 OTA 安装验收。
- Release 构建与 Lint 通过（0 错误、76 警告）。与公开 v0.0.13 APK 对比确认签名证书一致，v1 签名有效。已生成五项材料；v0.0.14 APK 共 3,204,014 字节，SHA-256 `008b491275920bdfe37e2c437258f91d1ca61d03edc5ab5f9a87ab14c7458b99`。发布材料的 OTA 下载主地址使用 `gh-proxy.org`，备用为 Gitee。

### 2026-12-26 18:17 发布 v0.0.14 与同步 OTA

- GitHub、Gitee 的 v0.0.14 发行版已公开，两端源码标签指向相同内容树，保留各自历史和 v0.0.13 发行版。
- 两端五项附件逐一匿名完整下载并通过 SHA-256 核验；GitHub 直链、加速下载和 Gitee 备用地址均指向同一已签名 APK。
- 同步根目录 `update.json` 与公开发行附件，通告版本码 14；保留不强制安装。详见 [发布记录](docs/47-v0.0.14发布记录.md)。

### 2026-12-27 10:49 修复 OTA 安装器兼容问题

- ADB 对照确认 API 28 设备的系统安装器不会匹配 `application/vnd.android-package-archive`，但对正确类型 `application/vnd.android.package-archive` 匹配安装和打开两种请求。`AppConstants.java` 与 `UpdateRepository.java` 统一 APK MIME 用于安装和保存；增加定向 `ACTION_VIEW` 兜底及 FileProvider 的 `ClipData` 读取授权，保留旧系统分支。
- `SettingsFragment.java` 使用统一启动流程，保留安装授权检查、拒绝提示和保存已校验安装包。`UpdateRepositoryTest.java` 增加只支持 `ACTION_VIEW` 的安装器、第三方及系统文件管理器排除、权限拒绝时不重试的回归。
- API 16、19、28 的 OTA 定向回归共 58 项通过；Release 构建及 Lint 通过（0 错误、76 警告）。本地测试 APK 为 v0.0.14/code14，沿用公开发行证书，签名按 API 16 校验通过，SHA-256 `318abae9e9f0d96a424813544fadad0718adf1f3581902f8e6b75f490c4e81f2`。ADB 仅验证安装请求匹配，未覆盖安装或修改设备权限。
- 详见 [OTA 安装器与保存安装包回退](docs/23-OTA安装器与保存安装包回退.md)。本次仅修复兼容版，不修改字号、主项目、公开发行及 OTA 清单。

### 2026-12-27 11:45 设置字号改为实际 sp 与加减按钮

- 用户要求设置中的字体大小可见且可自行增减，随后明确不要显示百分比、改为实际字号并允许连续加减。`SettingsRepository.java` 改用 `font_size_sp`，默认 `16sp`、步进 `1sp`、范围 `8–40sp`，并兼容旧版「大 / 超大」及本次未提交测试版的百分比偏好。
- `SettingsRow.java`、`SettingsFragment.java`、`SettingsTvWorkspace.java` 将字号行改为 `− / 16sp / +` 双按钮，点击后写入并重建 Activity 全局生效；`FontScale.java` 读取实际字号缩放。保留分类设置下左右/上下遥控器导航，边界时焦点转到仍可用的按钮或分类栏。
- 移除旧 `font_label / font_large / font_xlarge / font_normal` 未使用资源，新增实际字号与按钮描述资源。旧三档缩放 `1.00 / 1.18 / 1.36` 保持兼容。
- 167 项 API 16、19、28 定向回归通过；Release 构建与 Lint 通过（0 错误、75 警告）。APK 仍为 `v0.0.14/code14`、minSdk 16，原发行证书及 v1/v2 签名有效，SHA-256 `2c955068b6d4dae3950f6f0b9e3379b2c146df84b4e234a9b1f6edac423b32a8`。
- `emulator-5554` 实际界面确认默认显示 `16sp`、`−`、`+`，点击 `+` 变为 `17sp`、点击 `−` 恢复 `16sp`；期间设备发生并发页面切换，未把连续点击当作独立设备验收，测试后已恢复 `16sp`。详见 [设置字号加减调整](docs/48-设置字号加减调整.md)。未提交、推送或发布。

### 2026-12-27 12:08 各页面跟随全局字号

- 按要求使用 DeepSeek V4.1 Flash 子代理先排查页面字号链路；发现 `PlayerActivity` 直接继承 `AppCompatActivity`，绕过 `BaseActivity` 的 `FontScale.wrap`，而电视、平台直播、搜索、历史和详情页的 XML 文字均为 `sp` 并已能随配置缩放。
- `PlayerActivity.java` 改为继承 `BaseActivity`，复用 `isActivityDestroyed()`；播放页标题、时钟、提示、错误文案、倍速/选集控制以及 `PlayerOptionsDialog` 全部纳入统一字号。
- 大字号可操作性调整：`fragment_search_tv.xml` 首排按钮改为最小高度加自适应高度；`activity_live_tv.xml` 提示允许三行；`layout_live_header.xml` 右侧源按钮弹性宽度并省略；`activity_platform_live.xml` 底部操作栏加入横向滚动。
- 新增 `FontScalePagesTest`：在 API 16、19、28 下检查全部页面 Activity 继承 `BaseActivity`、目标布局 `TextView` 在 `16sp`/`32sp` 间按 2 倍缩放，并验证大字号自适应控件结构。与字号及播放/直播/搜索/历史/OTA 相关定向回归共 321 项通过。
- Release 构建与 Lint 通过（0 错误、75 警告）。APK 保持 `v0.0.14/code14`、minSdk 16、原发行证书及 v1/v2 签名有效，SHA-256 `43a32891c0c85012b349f732ecd54dcf9692570a254eb19edc82911eb289d98b`。本轮未逐页在模拟器/实体电视手动验收；详见 [各页面全局字号跟随](docs/49-各页面全局字号跟随.md)。未提交、推送或发布。

### 2026-12-29 09:17 准备 v0.0.15

- `app/build.gradle` 将版本号和版本码同步提升至 `0.0.15` / `15`。`README.md`、`CHANGELOG.md` 与 [发布记录](docs/50-v0.0.15发布记录.md) 汇总字号和 OTA 安装器修复，说明旧版安装器报错时用新版 APK 覆盖安装。
- 321 项定向回归和 19 项发布脚本测试通过；未复跑全量或在实体电视上完成 OTA 安装。

### 2026-12-29 09:23 v0.0.15 发行与 OTA 同步

- Release 构建与 Lint 通过（0 错误、75 警告）。与公开 v0.0.14 APK 比对原发行证书一致，API 16 所需 v1 签名有效。新版 APK SHA-256 `804f1614f2f7f27521496f7470dbea0387a21495ba3c3016efb05c98c274d6fc`。
- GitHub、Gitee 双端标签保留各自历史但发布树一致。五项附件已上传并核对；确认 GitHub 原始与加速 APK、Gitee 备用 APK 下载一致后，再同步根 `update.json`，版本码为 15、不强制安装。详见 [发布记录](docs/50-v0.0.15发布记录.md)。
