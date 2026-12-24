# 许可证清单

> 状态：引入新依赖时，先更新本表；标"待核实"的，发布前要查清。

## 1. 本项目

| 目录或仓库 | 许可证 |
|---|---|
| `protocol/` 下的文档 | CC BY 4.0 |
| `protocol/conformance/` | Apache-2.0 |
| `server/`、`android/` | Apache-2.0 |
| `manual/`、官网内容 | CC BY 4.0 |
| 其余代码、GeoCrew-Native、GeoCrew-Plugins | Apache-2.0 |

## 2. 计划使用的第三方组件

| 组件 | 许可证 | 备注 |
|---|---|---|
| GDAL | MIT | 排除属于 GPL 的可选依赖（如 poppler），GeoCrew-Native 的 CI 逐个检查许可证 |
| PROJ | MIT | |
| GEOS | LGPL-2.1 | 安卓上编成单独的 .so，保证用户可以替换重新链接。服务端辅助程序是静态链接，本项目完全开源，满足要求；闭源的分叉要自己处理好 LGPL 的义务 |
| GNU libiconv | LGPL-2.1+ | 安卓自带的 iconv 读不了 GBK 编码的 Shapefile，所以要带上它（M1 验证发现）。和 GEOS 一样编成单独的 .so。只带库，不带属于 GPL 的 iconv 命令行程序 |
| GDAL、PROJ 的间接依赖 | 宽松许可 | libtiff（libtiff）、libgeotiff（MIT）、libpng（libpng-2.0）、libjpeg-turbo（BSD-3-Clause 与 IJG）、libwebp（BSD-3-Clause）、zstd（BSD-3-Clause 与 GPL-2.0 双许可，按 BSD-3-Clause 用）、zlib（Zlib）、liblzma（0BSD）、Expat（MIT）、json-c（MIT）、nlohmann-json（MIT），以及编译期用的 fast_float、libdivide |
| libc++（NDK） | Apache-2.0 WITH LLVM-exception | 安卓上以 libc++_shared.so 随应用发布 |
| SQLite | 公有领域 | |
| MapLibre Native | BSD-2-Clause | 只要求在开源许可页里附上版权声明和许可证全文，不要求在地图上显示它的标志 |
| MapLibre 的手势库 | BSD | 随 MapLibre 带进来 |
| MapLibre 的 GeoJSON 和 Turf 库，OkHttp、Okio、Gson、Timber | Apache-2.0 | 随 MapLibre 带进来；OkHttp 应用也直接引用同一版本，用它的拦截器给栅格出瓦片（ADR 0006） |
| QuickJS | MIT | 插件引擎，待技术验证 |
| llama.cpp | MIT | 手机端模型，以后再用 |
| MNN | Apache-2.0 | 手机端模型，以后再用 |
| sherpa-onnx、Vosk | Apache-2.0 | 语音模型本身的许可待核实 |
| ZXing、CameraX 等 AndroidX 库 | Apache-2.0 | CameraX 1.7 已用于应用内相机（2026-11-27，见 ADR 0016 的补充）；ZXing 的 core 3.5.4 用来在手机上画二维码（2026-11-29，ADR 0024） |
| Kotlin 标准库、kotlinx.coroutines、kotlinx.serialization | Apache-2.0 | 安卓客户端的基础库，见 ADR 0016 |
| Jetpack Compose、Material 3 | Apache-2.0 | 安卓客户端的界面，见 ADR 0016 |
| JUnit 4 | EPL-1.0 | 只在测试时用，不随应用发布 |
| AndroidX Test（runner、ext.junit、Espresso）、Compose 的 ui-test-junit4 | Apache-2.0 | 仪器测试和界面走查用，不随应用发布，见 ADR 0016 |
| UnifiedPush 连接库 | Apache-2.0 | 待核实 |
| coder/websocket | ISC | 服务端 |
| pgx | MIT | 服务端 |
| modernc.org/sqlite | BSD-3-Clause | 服务端 |
| Preact | MIT | 网页端，编进服务端，见 ADR 0023 |
| MapLibre GL JS | BSD-3-Clause | 网页端的地图，编进服务端，见 ADR 0023。它的构建里带着自己的依赖（earcut、pbf、kdbush、geojson-vt、gl-matrix 等，许可都是 MIT、ISC、BSD）；网页的开源许可页（`/licenses.txt`）由构建时按实际打进去的包生成，附版权声明和许可证全文 |
| qrcode-generator | MIT | 网页端登录页的二维码，见 ADR 0023 |
| Vite、@preact/preset-vite | MIT | 只在构建网页端时用，不随程序发布 |

服务端的间接依赖（golang.org/x 系列、google/uuid、modernc 系列等）都是 BSD 或 MIT 类许可，发布前用工具生成完整清单。

## 3. 数据

| 数据 | 条款 |
|---|---|
| EPSG 数据集 | EPSG 的使用条款（2026-12-08 核对了 epsg.org/terms-of-use.html，duet 写的）：免费提供，不得为盈利而分发数据集本身，可以随有自己价值的软件一起分发；发布或传递时要注明 IOGP 拥有数据集（6.4），并告诉接收方有这份使用条款（6.1）；按原样提供、不担保；只可按条款表 1 的方式改写参数。随 PROJ 的 proj.db 打进安卓应用；应用的「关于」里有「坐标系数据」一行，写了 IOGP 和条款地址，点开是条款原文 |
| 世界地磁模型 WMM2025 的系数 | CC0，公有领域，不用署名（2026-12-24 看的 [data.gov 上的条目](https://catalog.data.gov/dataset/world-magnetic-model-2025)，duet 写的）。美国 NCEI 和英国地质调查局做的，用到 2029-12-31，到时换 WMM2030。系数写在 `core/project` 的 `sky/Magnetism.kt` 里，是从 MIT 许可的 pygeomag 1.1.0 带的 WMM_2025.COF 抄来的（NOAA 的网站在写代码的机器上打不开），用公布的 12 组检验值核对过 |
| OpenStreetMap | ODbL，须署名；衍生数据库须以同样条款共享。我们不分发 |
| Copernicus DEM | 免费，须署名。GLO-30 的署名原文见[合规清单](compliance.md)（2026-12-08 核对了许可 PDF）；GLO-90 没核对 |
| AWS Terrain Tiles | 按数据来源署名，清单见[合规清单](compliance.md)（2026-12-08 核对了 joerd 的署名文件；只用国内一块时列哪几句没定） |
| 天地图及各家商业图源 | 按各自的服务条款，由用户自带 Key 使用 |

## 4. 模型

| 内容 | 条款 |
|---|---|
| 通义千问开源模型（Qwen3 等） | 多数尺寸用 Apache-2.0，具体到所选尺寸要核实 |
| DeepSeek 开源模型 | R1 用 MIT，允许蒸馏；用它的接口输出做训练之前，要核对接口条款（待核实） |
| OpenAI、Anthropic 等的输出 | 条款禁止用来训练与其竞争的模型，**不拿来训练** |

## 5. 发布要附带的

- 每次发布都附上第三方声明文件。
- 对 LGPL 组件，写明源码的获取方式。
