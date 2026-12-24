# 0016 安卓客户端的技术栈与模块

## 背景

旧版安卓代码已经删除，留在标签 `android-legacy`；新客户端从 M2 起写在 `android/` 里。动手之前，要定下用什么写界面、怎么分模块、哪些库可以引入，免得各个切片各选各的。

约束：

- 平台基线见 [ADR 0002](0002-android-baseline.md)：最低安卓 12（API 31），只出 arm64-v8a 和 x86_64。
- 协议、合并规则和权限规则不能绑死在安卓上，以后可能有鸿蒙和 iOS 客户端（[章程](../charter.md)）。
- GeoCrew-Native 的 AAR 已经在 Gradle 8.14、AGP 8.13、Kotlin 2.4 上构建通过，本机和 CI 都验证过。

## 决定

- **语言与构建**：
  - 只用 Kotlin，Gradle 用 Kotlin DSL，依赖版本统一写在 `gradle/libs.versions.toml`；
  - Gradle、AGP、Kotlin 的版本和 GeoCrew-Native 保持一致，升级时两边一起升；
  - 字节码目标 JVM 17。
- **界面**：Jetpack Compose 加 Material 3，单个 Activity。界面只读状态、发起动作，不直接改数据（[ADR 0010](0010-action-registry.md)）。
- **基础库**：kotlinx.coroutines 做并发，kotlinx.serialization 做 JSON。暂不引入依赖注入框架，在应用入口手工组装。
- **模块**：
  - `app`：安卓应用，界面和组装；
  - `core:*`：不用安卓 API 的纯 Kotlin（JVM）模块，放动作注册表、协议 v1 客户端、合并和权限规则这些。它们在电脑上就能跑单元测试。以后真要给 iOS 用，可以把它们改成 Kotlin 多平台（KMP）模块；鸿蒙 NEXT 用不了 Kotlin，靠的是协议文档和共用测试样例；
  - 需要安卓 API 或原生库的部分（工程存储、地图）放安卓库模块，随对应的切片加。
- **测试**：
  - `core:*` 用 kotlin.test（JUnit 4）在 JVM 上跑；
  - 合并和权限规则读 `protocol/testdata/` 下和服务端共用的样例；
  - 需要设备的测试放仪器测试，在 CI 的模拟器上跑（和 GeoCrew-Native 一样）。
- **GeoCrew-Native 的 AAR**：做工程存储（GPKG）那个切片时再定怎么取用。倾向于 GeoCrew-Native 在 GitHub Releases 发布 AAR，构建时按固定版本和 SHA-256 下载。发布前要负责人同意。

## 理由

- Compose 是安卓现在的主流写法，状态驱动界面，和"界面只发动作"的架构对得上。
- 纯 Kotlin 的 `core` 模块把规则和安卓隔开，测试快；以后改成多平台模块时也不用先拆。
- 先不用依赖注入框架：模块少的时候手工组装更直白，需要时再加。
- 和 GeoCrew-Native 用同一套版本，少一类兼容问题。

## 代价与后果

- Compose 和 Material 3 会让安装包大几兆，按章程，体积不设上限，可以接受。
- 新引入的库要写进[许可证清单](../licenses.md)：Kotlin 标准库、kotlinx、AndroidX 和 Compose 都是 Apache-2.0；JUnit 4 是 EPL-1.0，只在测试时用，不随应用发布。
- 以后要引入依赖注入、数据库框架之类的，另写 ADR。

## 状态

已采纳（2026-11-26）。

2026-11-26 补充：负责人定了 GeoCrew-Native 先不发布，等稳定了统一发。客户端用 GeoCrew-Native CI 产出的 AAR：`android/native.properties` 写明用哪一次 CI 运行和 AAR 的 SHA-256，`android/scripts/fetch-native.sh` 下载并核对。

2026-11-27 补充：新加纯 Kotlin 模块 `core:files`，放内置文件管理器的动作（列出、新建文件夹、重命名、复制、移动、删除）和按扩展名认文件种类，在电脑上测。

2026-11-27 再补充：应用内相机用 CameraX 1.7.0（`camera-camera2`、`camera-lifecycle`、`camera-view`，Apache-2.0），ADR 0011 定了拍照默认用应用内相机。用 `LifecycleCameraController` 加 `PreviewView`：后置摄像头全屏预览，按下快门写一张 JPEG 到应用缓存，再作为附件导入工程（ADR 0004）。CameraX 1.7 要求 compileSdk 36、AGP 8.9.1 及以上，和现在的构建一致。摄像头权限放进权限页，没给过的拍照时再问。录像、录音以后做，用 CameraX 的 VideoCapture 和系统的录音接口。

2026-12-23 补充：录像也用 CameraX，不加新依赖：`camera-view` 本来就带着同一版本的 `camera-video`（Apache-2.0），`LifecycleCameraController` 直接能录。按 720 线录成 MP4，一段最长 5 分钟；播放用系统自带的 `VideoView` 和 `MediaPlayer`。

2026-12-23 再补充：`core:files` 还放读 zip 的 `ZipReader` 和认国标编码的 `Gbk`，文件管理器和 `storage`（导入 KMZ、压缩包里的 Shapefile）都用它们，所以 `storage` 也依赖这个模块。不用系统的 `ZipFile`，是因为安卓 14 起它查重名时把文件名一律当 UTF-8 读，国标编码的不同名字会变成同一个，整个 zip 就被拒绝。

2026-12-24 补充（duet 第五路）：新加纯 Kotlin 模块 `core:geology`，放赤平投影、玫瑰花图、统计图这些图件的算法和画法，见 [ADR 0027](0027-figures.md)。同一天又加了 `core:report`，放写 Word 和 PDF 报告的代码，也在那份 ADR 里。

2026-12-24 补充：新加纯 Kotlin 模块 `core:style`，放矢量图层样式的模型（`LayerStyle`、分类、分级、规则、点的形状）和颜色，不碰 Compose，在电脑上测。地图、图例、PDF、图片都从它取。界面用的颜色和它的 `StyleColor` 之间在应用的 `StyleColors.kt` 里换。

2026-12-24 补充（duet 第六路）：`app` 也加仪器测试，叫"界面走查"：像用户一样从打开应用开始，按界面上的字一步步点，每一步截一张全屏的图，由改界面的人（或 AI）看过才算做完。

- **依赖**：`androidx.compose.ui:ui-test-junit4`（Apache-2.0，版本跟着 Compose 的 BOM），只在 `androidTest` 里用，不随应用发布。它带进来的 Espresso 用约束提到 3.7.0，旧的在安卓 16 上一跑就停。`ui-test-manifest` 也许可用，但是走查打开的是真的 `MainActivity`，用不着，没有加。
- **写在哪**：`android/app/src/androidTest/kotlin/org/geocrew/android/walk/`，公用的在这一层，走查按主题放在下面的文件夹里，写法见 `Walk.kt`。只在模拟器上跑，因为它会删光工程、改系统设置。
- **四种样子**：中文深色、中文最大字体（安卓 16 上跑），英文浅色、英文横屏（安卓 12 上跑）。安卓 13 才能单独设应用的语言，安卓 12 的模拟器本来就是英文，这样分，每台模拟器只跑两遍。
- **CI**：在设备测试的任务里，`storage` 的跑完接着跑（`android/scripts/device-tests.sh`）。每个安卓版本开两台模拟器，用 AndroidJUnitRunner 自带的分片（`numShards`、`shardIndex`）各跑一半：走查越加越多，一台跑不完。截图存成产物 `walk-screenshots-api-31-1`、`-31-2`、`-36-1`、`-36-2`，走查失败时也存，失败那一刻的画面叫 `FAILED`。模拟器用 `pixel_5` 的外形：默认那种屏幕最多只能放大到 320 dp 宽，比现在的手机都窄。
- **不比对像素**：截图给人看，不和存好的图逐点比较。不同安卓版本、不同动态取色都会差几个点，比对只会让人学会忽略它；会出错的地方在走查里直接写成"应该看到什么"。

## 相关

- [ADR 0002](0002-android-baseline.md)
- [ADR 0003](0003-gis-engine.md)
- [ADR 0010](0010-action-registry.md)
