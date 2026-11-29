# 0023 网页端的技术栈：Preact、Vite、MapLibre GL JS

- 状态：已采纳（2026-11-29）
- 相关：[ADR 0020](0020-web-console.md)（网页端指挥台）、[ADR 0006](0006-rendering-and-styles.md)、[ADR 0014](0014-certificates.md)、[ADR 0018](0018-online-projects.md)、协议 v1 第 12 节

## 背景

ADR 0020 定了服务端自带网页端：地图用 MapLibre GL JS，界面框架在 Svelte 和 Preact 里选一个，用 Vite 构建，产物编进服务端。根目录的规则要求引入新依赖之前先写 ADR，并更新许可证清单。这份 ADR 定下具体用什么、代码放哪、怎么构建和发布。

## 决定

### 1. 依赖

| 组件 | 用途 | 许可证 | 随程序发布 |
|---|---|---|---|
| Preact | 界面框架 | MIT | 是 |
| MapLibre GL JS | 网页地图 | BSD-3-Clause | 是 |
| qrcode-generator | 登录页的二维码 | MIT | 是 |
| Vite、@preact/preset-vite | 构建 | MIT | 否，只在构建时用 |

- **选 Preact 不选 Svelte**：Preact 运行时只有几 KB，写的就是普通的 JavaScript 加 JSX，不另有一门语言和编译器；网页端主要是地图和几张表，用不上 Svelte 的长处。
- 版本写死在 `package-lock.json` 里，构建用 `npm ci`。升级时一起看许可证有没有变。
- 网页的"开源许可"页列出随程序发布的这几项，附上版权声明和许可证全文（MapLibre GL JS 的 BSD-3-Clause 要求）。

### 2. 代码放在哪

- 源码在 `server/web/`，是一个独立的 npm 项目。
- 构建产物输出到 `server/internal/webui/dist/`，Go 用 `embed` 编进程序。产物不提交到仓库，只留一个占位文件。没构建过时，服务端照常编译、运行，打开网页显示"这个服务端没有带网页端"。
- 网页端和接口同一个地址：`/` 是网页，`/api/` 是接口（ADR 0020）。网页的入口页不缓存，带哈希的静态文件可以长期缓存，它们不含工作区的数据。

### 3. 构建和发布

- **发布**（`server-release.yml`）和 **Docker 镜像**先构建网页，再编译服务端，所以发出去的程序都带网页端。
- **CI**（`server.yml`）多一个任务：`npm ci`、`npm run build`，确认网页能构建。
- 本机开发服务端不用装 Node；要改网页时在 `server/web/` 下 `npm run dev`，接口转发到本机的服务端。

### 4. 界面

- 中文和英文，按浏览器的语言选，和手机端一样说直白的话。
- 只用自带的样式，不引入组件库；配色跟着系统的浅色、深色。

## 理由

- 依赖少：随程序发布的只有三个库，都是宽松许可。
- 自托管的人只下载一个程序，网页端就在里面（ADR 0020）。
- 开发服务端的人不受影响：没有 Node 也能编译和测试。

## 代价与后果

- 发布和 Docker 构建要装 Node。
- 前端多一套依赖要跟进安全更新。
- 没有 Node 时编出来的服务端不带网页端，要看说明才知道。
