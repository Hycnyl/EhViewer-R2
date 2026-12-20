# EhViewer R2 开发交接

R2 是独立的 Android 源码仓库。初始快照取自 [EhViewer Revived v1.17.45](https://github.com/Hycnyl/EhViewer-Revived/tree/2f797282f7cfb7264680817422f2427073e3f42e)，提交为 `2f797282f7cfb7264680817422f2427073e3f42e`。R2 的 Git 历史从本仓库开始。要追溯分支前的变更，可在源仓库按该提交和文件路径检索。

| 标识 | 初始值 | 用途 |
| --- | --- | --- |
| 代码仓库 | `Hycnyl/EhViewer-R2` | 关于页、普通更新、CI 更新和发布元数据 |
| 安装名称与应用 ID | `EhViewer` · `moe.hycnyl.ehviewer` | 与 Revived 共用安装位置。调试包追加 `.debug` |
| Kotlin 命名空间 | `com.hippo.ehviewer` | 应用代码、生成的 `BuildConfig` 和 Android 组件名 |
| 版本 | `1.17.45` · `180120` | 继承的源码基线。首次 R2 发布前同时递增版本名和版本码 |
| 许可 | [GPL v3 或更新版本](LICENSE) · [NOTICE](NOTICE) | 分发时保留许可、版权及相应源码 |

[代码入口](#从哪里读代码) · [数据边界](#数据边界) · [开发和验证](#开发和验证) · [签名与发布](#发布边界)

## 从哪里读代码

[settings.gradle.kts](settings.gradle.kts) 注册六个模块。[build-logic](build-logic/convention/src/main/kotlin) 是独立引入的 Gradle 约定插件构建。应用由 Kotlin 和 Jetpack Compose 实现，核心库使用 Kotlin Multiplatform 的 `commonMain` 和 `androidMain` 源集。

| 路径 | 职责和边界 |
| --- | --- |
| [app](app/src/main) | Android 入口、导航、站点访问、搜索、画廊、阅读器、下载和设置。调用数据与 UI 模块 |
| [core/common](core/common/src) | 画廊模型、协程工具、路径和文件系统抽象。Android 实现负责普通文件与 Storage Access Framework（SAF）访问 |
| [core/data](core/data/src) | Room 数据库、实体、DAO、迁移及 DataStore 封装。应用层通过 `EhDB` 和 `Settings` 使用 |
| [core/i18n](core/i18n/src/commonMain/moko-resources) | moko-resources 字符串、数组等多语言资源。英语在 `base`，中文在 `zh-rCN`、`zh-rHK`、`zh-rTW` |
| [core/ui](core/ui/src) | 可复用的 Compose 组件、图标和手势。应用主题位于 `app` 的 `ui/theme` |
| [benchmark](benchmark/src/main) | Macrobenchmark、启动及帧性能测量、Baseline Profile 生成。测试场景配合 [app 的专用源集](app/src/benchmark) 使用 |

下文的应用相对路径从 [app/src/main/kotlin/com/hippo/ehviewer](app/src/main/kotlin/com/hippo/ehviewer) 开始。

### 启动、浏览和搜索

1. [AndroidManifest.xml](app/src/main/AndroidManifest.xml) 指定 `EhApplication` 和 `ui/MainActivity`。`EhApplication` 加载 `libehviewer.so`，初始化数据访问与下载管理，提供 Ktor 客户端和 Coil 图片加载器。Ktor 根据可用性和设置选用 Cronet 或 OkHttp。
2. `MainActivity` 承载 Compose Destinations 的 `DestinationsNavHost`。页面实现集中在 `ui/screen`、`ui/reader` 和 `ui/settings`。导航代码由 KSP 生成。
3. `GalleryListViewModel` 将 `ListUrlBuilder` 保存到 `SavedStateHandle`，通过 Paging 的 `Pager` 和 `PagingSource` 调用 `EhEngine.getGalleryList`。站点、请求与响应解析分别从 `client/EhUrl.kt`、`EhRequestBuilder.kt`、`EhEngine.kt` 和 `client/parser` 查起。搜索请求在引擎层按规则限速。
4. `CombinedSearchBuilderDialog` 与 `CombinedSearchSheet` 复用 [search](app/src/main/kotlin/com/hippo/ehviewer/search) 下的表达式和标签模型。`SearchExpression` 解析、校验搜索条件，分类等参数由 `ListUrlBuilder` 处理。`TagIdentity` 以英文命名空间和原名识别标签。`EhTagDatabase` 提供显示译名，译名不参与持久化身份判断。

### 阅读和原生代码

`ui/reader/ReaderScreen.kt` 中的 `usePageLoader` 按入口和可用文件选择加载器。画廊入口优先使用已完成的 CBZ 或 ZIP，否则进入 `useEhPageLoader`。直接打开本地归档走 `useArchivePageLoader`。两者都提供 [PageLoader](app/src/main/kotlin/com/hippo/ehviewer/gallery/PageLoader.kt) 给分页阅读器和条漫阅读器，页面操作可通过 `save(index, file)` 取得实际文件。

[原生构建入口](app/src/main/cpp/CMakeLists.txt) 使用 CMake 和 Corrosion 连接 C、Rust 与 Android。`app/src/main/cpp/archive.c` 通过 libarchive 处理归档，[Rust 模块](app/src/main/rust/src) 的 `parser` 负责部分站点解析，`img` 包含边界检测、二维码等图像处理。变更 JNI 接口时同时核对应用层 `jni`、原生符号与调用方。

### 下载、增量复用和恢复

| 场景 | 执行路径 | 维护要点 |
| --- | --- | --- |
| 普通下载 | `DownloadService` 处理前台服务与通知，`DownloadManager` 管理队列、状态和记录。`SpiderQueen` 调度页面获取，`SpiderDen` 处理本地命中、图片写入和归档 | 阅读与下载可共享同一 GID 的 `SpiderQueen`。停止下载不代表全部读写都已结束 |
| 版本链 | `GalleryVersionLoader` 和 `GalleryNewerVersionLoader` 服务两种版本视图，`GalleryVersionTimeline` 与 `GalleryVersionActions` 复用状态图标和操作 | `GalleryVersionData.incrementalCandidates` 利用首版信息与首版页面的新版本列表（GND）发现候选，独立于完整父子链展示 |
| 增量准备 | [IncrementalDownload](app/src/main/kotlin/com/hippo/ehviewer/download/IncrementalDownload.kt) 通过 `StateFlow` 驱动准备、预览、执行。`IncrementalPageSources` 建立文件索引，`IncrementalPageReuse` 生成计划并执行 | GID 和 Gallery Token 确认画廊，pToken 匹配页面。来源包括正式散图、持久化临时散图、归档和 Coil 缓存。归档按条目原页码匹配 |
| 缓存导出 | `CachedPageExport`、`CachedPageSources`、`CachedPageOutput` 与 `LocalPageCopy` | 本地可恢复页数与站点总页数分开。导出文件、下载记录和原有缓存具有不同生命周期 |
| 元数据刷新 | `download/SpiderInfoRefresh.kt` 协调逐画廊处理，`spider/SpiderInfoFetch.kt` 获取 MPV 或预览分页指纹 | `SpiderInfoOutput` 负责发布，手动修复身份需有可信依据。普通保存保留身份检查 |

增量预览期间原下载可以继续。确认后，`pauseForIncrementalDownload` 在必要时暂停目标和已授权的来源，并等待相关写入结束。执行前复查目标、目录与复用量，显著变化返回预览。`buildReusePlan` 计算的是预计值，`executeReusePlan` 只统计实际提交成功的图片，随后由 `queueIncrementalTarget` 交回原队列补页和归档。取消时保留已提交页面。

[GalleryWorkGate](app/src/main/kotlin/com/hippo/ehviewer/download/GalleryWorkGate.kt) 按 GID 协调阅读、下载、导出和删除。修改这段代码时保留队列与文件操作之间的互斥关系。增量任务内部直接调用公开停止接口可能通过 `cancelFor` 取消自身。

## 数据边界

| 数据 | 存储与入口 | 备份和兼容性 |
| --- | --- | --- |
| 主数据库 | `eh.db`，Room `EhDatabase` v23。[实体与迁移声明](core/data/src/commonMain/kotlin/com/ehviewer/core/database/Database.kt) 和 [EhDB](app/src/main/kotlin/com/hippo/ehviewer/EhDB.kt) | 保存画廊、下载项、目录映射、下载标签、历史、本地收藏、阅读进度、过滤项与搜索组合。`exportDB` 先执行 WAL 检查点和整理，再复制数据库。`importDB` 在临时库中打开旧文件后分项合并，包括同名组合冲突处理 |
| 搜索建议 | `search_database.db`，Room `SearchDatabase` v2，`suggestions` 表 | 单独的建议库。已保存的搜索组合在主库 `QUICK_SEARCH` 表 |
| 设置 | `Settings` 继承 `DataStorePreferences(null)`，默认名为 `<applicationId>_preferences` | [Android 实现](core/data/src/androidMain/kotlin/com/ehviewer/core/preferences/DataStorePreferences.android.kt) 负责迁移同名 SharedPreferences。保留旧键及值类型 |
| 收藏标签 | [TagFavorites](app/src/main/kotlin/com/hippo/ehviewer/search/TagFavorites.kt) 使用 `tag_favorites` DataStore | 单独导入导出 JSON。保持 `ehviewer-revived-tag-favorites` 格式标记和版本 1，避免旧文件失效 |
| 图片及元数据缓存 | `cacheDir/image_cache` 与 `cacheDir/spider_info_v2_1` | 分别为 Coil 图片缓存和 1 GiB SpiderInfo 磁盘缓存。图片容量来自 `read_cache_size_2`（Int，MB），换算字节时使用 Long。缓存可能被系统回收 |

**数据库约束**　R2 继承上游数据库兼容性要求。普通开发可调整 DAO、查询、事务、观察和记录读写。表、字段、索引、键和约束、Entity 持久化结构、Schema 版本与迁移路径的改变需维护者事前明确授权。不得以破坏性迁移、清空或重建数据库解决兼容问题。涉及数据库时对照 [历史 Schema](core/data/schemas) 检查差异，并在交付中说明结果。

### 下载目录与文件写入

- `DownloadInfo.downloadDir` 由下载根目录和登记的 `dirname` 解析。目录可以是本地路径或 SAF 授权位置。目录恢复、删除前使用 `DownloadDirectoryIdentity.kt` 校验归属，移除记录和删除文件是独立意图。
- 散图保存在画廊子目录。CBZ 下载的中间图片保存在 `getExternalFilesDir(null)/temp/<gid>`，可供续传。正常完成后正式目录保存 `<gid>.cbz`、`ComicInfo.xml`、`.ehviewer`。读取已有下载也支持 `<gid>.zip`。归档验证成功后才清理原散图。
- [SpiderInfo](app/src/main/kotlin/com/hippo/ehviewer/spider/SpiderInfo.kt) 使用 CBOR，保留旧文本读取路径。`pages` 是已确认的画廊总页数，`cachedPageCount` 描述缓存救援的本地范围。`SpiderQueen` 按变更设置检查点并在关键节点保存，目录副本和缓存副本分开跟踪。
- [LocalPageCopy](app/src/main/kotlin/com/hippo/ehviewer/spider/LocalPageCopy.kt) 负责暂存、检查和发布。`.rescue-incomplete`、`.download-incomplete` 是未完成标记。[SpiderInfoOutput](app/src/main/kotlin/com/hippo/ehviewer/spider/SpiderInfoOutput.kt) 在普通路径上用暂存替换，在 SAF 上使用 `.ehviewer.previous` 和 `.ehviewer.writing` 支持回滚。不要将这些文件作为通用垃圾清除。
- 主库备份不包含实际下载图片、上述独立存储或系统授予的 SAF 权限。迁移前另存需要保留的文件，迁移后检查目录授权。

## 开发和验证

在 Android Studio、Antigravity 或终端中打开带 `.git` 的仓库根目录。应用构建会调用 Git 读取当前提交及时间，单独下载源码 ZIP 缺少这些信息。

- JDK 21，[Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties) 9.8.2，AGP 9.5.0，Kotlin 2.4.21。依赖版本集中在 [版本目录](gradle/libs.versions.toml)。
- Android SDK Platform 37.2，Build Tools 37.0.0，NDK 30.0.16248370，CMake 3.31.6。Min SDK 26，Target SDK 36。安装检查还用到 platform-tools，发布复核需要 Build Tools 36.0.0。
- 安装 GNU m4 和 rustup。按 [rust-toolchain.toml](rust-toolchain.toml) 安装固定 nightly、rust-src 与四个 Android 目标。首次构建需要获取 Maven、Cargo 和 CMake 依赖。SDK 位置通过 `ANDROID_HOME` 或未跟踪的 `local.properties` 指定。

以 Linux 为例，在仓库根目录执行所需命令。调试构建无需正式签名材料。

```sh
./gradlew :app:compileDefaultDebugKotlin spotlessCheck
./gradlew :app:testDefaultDebugUnitTest --tests '*SearchExpressionTest' --tests '*SpiderInfoTest'
./gradlew :app:assembleDefaultDebug -PbuildAbis=arm64-v8a
```

| 改动范围 | [GitHub Actions](.github/workflows) 与测试入口 |
| --- | --- |
| 搜索、收藏标签 | `combined-search.yml` 检查表达式与标签预览，并比对初始 Schema 目录和 `QuickSearch.kt` 的 Git 对象 |
| 交互与主题、缓存 | `archive-ui.yml`、`interaction-ui.yml`、`reading-cache.yml`。其他 Compose 专项可按 [单元测试类名](app/src/test/kotlin/com/hippo/ehviewer) 筛选 |
| 文件、下载和增量复用 | `download-protection.yml`、`incremental-download.yml`，配合 [Android 测试](app/src/androidTest) 与 SAF 测试提供器 |
| 性能及构建 | `performance.yml` 用于帧、启动、Profile 采集。`build.yml` 生成 Profile、检查阅读器覆盖、编译并打包五种未签名 APK |

界面修改优先使用 Material 动态主题。新增文案优先覆盖英语、简繁中文，再核对日语及其他语言的占位符和回退。按改动选择专项检查，分别记录 JVM、模拟器和真机结果。

## 构建、签名和更新渠道

[应用构建配置](app/build.gradle.kts) 的 `repoName` 生成 `BuildConfig.REPO_NAME`，同时供关于页和 [AppUpdater](app/src/main/kotlin/com/hippo/ehviewer/updater/AppUpdater.kt) 使用。稳定通道优先取非预发布的公开版本。CI 通道查默认分支最近一次成功的 `push` 构建，按提交匹配公开 Release。未签名 Artifact 不会直接成为应用内更新。

### 发布边界

1. 在 `app/build.gradle.kts` 一起递增 `versionName` 和 `versionCode`，在 R2 运行 [build.yml](.github/workflows/build.yml)。首次构建将 `reuse_profile_run` 留空。此后仅在工具链和关键阅读路径未变的快速修复中复用本仓库上一正式版的 Profile。
2. 从成功的运行下载 `unsigned-release-<源码 SHA>`，核对仓库、提交、Artifact ID、下载摘要和 `build-info.json`，检出相同提交后签名。[tools/release.py](tools/release.py) 使用 Python 3.11 以上版本、Android SDK 与 JDK。密钥库和凭据必须在仓库外，目录权限 0700，文件 0600。
3. 建立 `v<版本名>` 草稿，目标指定完整源码 SHA。只把五个 APK、`release-info.json` 和 `SHA256SUMS.txt` 放在 ZIP 根目录。将这个公开 ZIP 作为 Git blob 交给 R2，保留 blob SHA 和 ZIP 文件的 SHA-256。发布器也支持 `ehviewer-release-parts-v1` 分片清单。
4. 手动运行 [release.yml](.github/workflows/release.yml)。输入 `tag`、`source_commit`、`signed_blob`、`bundle_sha256`，选择已通过的 `focused_ui_workflow`。工作流会核验构建与签名、安装和升级，发布后重新下载校验。默认矩阵为 API 26、33、36。`quick_release` 仅用于明确要求的快速发布。
5. API 33 的首次升级检查使用 Revived v1.17.45 的 universal 和 x86_64 公开 APK，核对固定 SHA-256。R2 有稳定版后改用本仓库前一稳定版。首次从 Revived 切换到 R2 需要用户手动安装同签名、高版本码的包。

签名命令示例中，`UNSIGNED` 指解压后的构建产物目录，`SIGNED` 指尚未创建的输出目录，`VAULT` 指受控的私有目录。不要使用真实凭据替换提交中的示例。

```sh
python3 tools/release.py sign --input "$UNSIGNED" --output "$SIGNED" --vault "$VAULT"
python3 tools/release.py verify --input "$SIGNED"
```

### 签名身份与配置

沿用证书 SHA-256 `67afb9dab5d2234ed83bc3dd8c13faaeadf4940be0a6749e0aafb9ae9e8e143f`，启用 APK Signature Scheme v2、v3。更换证书会影响覆盖安装。若凭据缺失，先由维护者恢复原备份。

仓库之间不会复制 Actions Secrets。Revived 的签名步骤单独执行，常设的 `build.yml` 生成未签名包，`release.yml` 接收已签名包。配置 Secret 本身不会触发签名。若继续使用 Actions 中的独立签名作业，由维护者在 R2 手动配置下列值。

| Secret 名称 | 约定内容 |
| --- | --- |
| `EHVIEWER_KEYSTORE_B64` | `release.p12` 文件的 Base64 编码 |
| `EHVIEWER_STORE_PASSWORD` | 完整 `credentials.json` 的 Base64 编码，包含 `storePassword` 和 `keyPassword`。签名前核对证书并确认 `keyAlias` 为实际私钥别名 |

只在受信任的签名环境临时还原文件。不得在提交、构建日志、Artifact 或 Release 中包含密钥、凭据或编码副本。作业结束应清除临时私有目录。
