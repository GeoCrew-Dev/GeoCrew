# android/：工作规则

先读根目录的 [CLAUDE.md](../CLAUDE.md)，再读 [ADR 0016](../docs/adr/0016-android-stack.md)（技术栈与模块）、[ADR 0010](../docs/adr/0010-action-registry.md)（动作注册表）和 [ADR 0002](../docs/adr/0002-android-baseline.md)（平台基线）。旧版的代码在标签 `android-legacy`，只作参考，不沿用。

## 规则

- **技术栈与模块**按 ADR 0016：Kotlin、Jetpack Compose、Material 3，一个 Activity。`core:*` 是不用安卓 API 的纯 Kotlin 模块，规则和协议放在那里，在电脑上测。
- **所有界面操作都走动作注册表**（ADR 0010），界面只读状态、发起动作，不直接改数据。
- **界面文字放进资源文件**，不写死在代码里。中英双语：默认的 `res/values/strings.xml` 是英文（系统是中文以外的语言时都用英文），中文放在 `res/values-zh/`；两边一起改。数量用 plurals。
- **界面设计**（负责人 2026-11-26 定）：Material Design 3，用动态取色，支持浅色、深色和跟随系统。按钮多用带波纹的圆形图标按钮。
  - 打开工程直接进地图；"定点"是主按钮。全局设置只在主页；地图的菜单里放工程设置；图层和字段在地图的图层页里管。
  - 界面文字短而直白：不写解释性的说明，不把负责人的要求原样写进界面；负责人给了措辞就照用。
  - 地图上固定的按钮不透明、一直在，不参与以后的自定义布局：退出、标题、保存、菜单、定点、AI。其余按钮（图层、撤销、重做等）半透明，以后可以自定义布局。
  - 主页的工程用大卡片，上面是上次离开时的地图缩略图。
  - 需要的权限都放在专门的权限页（负责人 2026-11-27 定）：每项一个"授权"；页底没授权完时是"跳过"，加一句以后可在设置里授权、用到时再问的提示，都授权了是"继续"。跳过的等用到时再问，文件不授权就把工程放在应用内。设置里的"权限"用同一个页面，不带提示和跳过。都授权了或跳过过，启动时就不再显示。
  - 竖屏、横屏都要能用。对话框一律用 `AppDialog`（`Dialogs.kt`），不直接用 Material 的 `AlertDialog`：内容放不下时滚动、按钮不动；手机横屏时不显示图标，表单和带图形的对话框（`twoPane`、`side`）左右分栏，弹出键盘时左边只留标题和按钮（负责人 2026-11-27 定的横屏做法）。
  - 好几行的提示、带按钮的提示用 `SnackbarHostState.tell`（`Components.kt`），一直留到点掉；地图上半透明的东西不用 `shadowElevation`，阴影会从里面透出来，用 `translucentEdge()`（2026-12-23）。
  - 每个页面在 S24 上用浅色、深色、中文、英文都看过再算做完；横屏在模拟器上看，不改手机的旋转设置。
- **新依赖**：先写 ADR，更新 [docs/licenses.md](../docs/licenses.md)，版本写进 `gradle/libs.versions.toml`。Gradle、AGP、Kotlin 的版本和 GeoCrew-Native 一起升。
- **读 zip 用 `ZipReader`**（`core:files`），不用系统的 `java.util.zip.ZipFile`：安卓 14 起，它会把文件名是国标编码的 zip 整个拒绝（2026-12-23）。文件没说自己是什么编码时，用同一个模块的 `Gbk.likely` 判断是国标还是 UTF-8。
- **合并和权限规则**要通过 `protocol/testdata/` 下和服务端共用的样例。
- **不提交** `local.properties`、签名密钥和本机的代理设置。

## 怎么构建和测试

- 需要 JDK 17 或以上，以及装了 platform 36 的 Android SDK（设好 `ANDROID_HOME`）。
- 先取 GeoCrew-Native 的 AAR：`android/scripts/fetch-native.sh`（要装好并登录 `gh`）。它按 `android/native.properties` 里写的 CI 运行编号下载，并核对 SHA-256。要试 GeoCrew-Native 的改动，把环境变量 `GEOCREW_NATIVE_AAR` 设成本地编出的 AAR 再运行。换版本就改 `native.properties`。
- `cd android && ./gradlew assembleDebug test lintDebug`
- 仪器测试要连着手机或模拟器：`./gradlew :storage:connectedDebugAndroidTest`。用到原生库的代码放安卓库模块（现在是 `storage`），它们只编译时引用 AAR，由 `app` 打包。
- 界面走查（ADR 0016）：`app/src/androidTest/` 里像用户一样从打开应用点起，每一步截图。新加、改动的页面都要有一段，写法看 `walk/Walk.kt`。只能在模拟器上跑（会删光工程、改系统设置）：`scripts/device-tests.sh walks`，图在 `build/walks/`；CI 上是产物 `walk-screenshots-api-31-1`、`-31-2`、`-36-1`、`-36-2`（每个安卓版本两台模拟器，各跑一半），下载下来看过才算做完。
- 快慢和内存：`scripts/speed.sh`，对着 [docs/budgets.md](../docs/budgets.md) 看。地图上的名字每一个是一张小图，超过 2000 个要素的图层只给看得到的画（`MapCrowd.kt`）：给地图加新的一种名字、符号时照着做，不要给每个要素各画一张。
- 能点的东西都要让读屏软件说得出是什么、开没开：一行里的单选用 `Modifier.choice`，开关用 `Modifier.switched`，单独站着的开关、滑块用 `Modifier.named`（`Components.kt`），`SpokenNamesTest` 会查。
- 同步客户端和真的服务端联调：在 `server/` 下 `go run ./cmd/geocrew-server -data /tmp/geocrew-live -push=false -tls=off`，再 `GEOCREW_TEST_SERVER=http://127.0.0.1:8080 ./gradlew :core:sync:test --rerun-tasks`；不设这个变量时联调测试跳过。
- 同步存储在模拟器上和真的服务端联调（照片上传、删除）：服务端同上，加上 `-join-per-minute 1000`（一轮联调里建工作区、加入的次数超过默认的每分钟 10 次，会被限流），再 `./gradlew :storage:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=org.geocrew.storage.LiveSyncTest -Pandroid.testInstrumentationRunnerArguments.geocrewServer=http://10.0.2.2:8080`；不给 `geocrewServer` 时跳过。
- 改了同步，再跑一遍三台手机随机乱改的测试：同上，类换成 `LiveConvergenceTest`，`-Pandroid.testInstrumentationRunnerArguments.convergenceSeeds=1..20` 给随机种子的范围（不给是 1..3）；两边不一样时报出种子和每一步。
- CI 是根目录的 `.github/workflows/android.yml`，改了 `android/` 或 `protocol/testdata/` 时运行。
