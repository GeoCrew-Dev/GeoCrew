# 同勘 GeoCrew 协同协议 v1（草案）

> 状态：草案，M2 期间逐节写，M3 实现。依据 [ADR 0008](../../docs/adr/0008-sync-and-merge.md)（同步与合并）和 [ADR 0009](../../docs/adr/0009-roles-and-permissions.md)（身份与权限）。v1 不兼容 v0，v0 的客户端不再支持；[v0 文档](protocol-v0.md)在 v1 写完之前只作参考。v1 的接口在 M3 实现时逐个写进 [`openapi.yaml`](openapi.yaml)（标签 `v1`），和 v0 的并存；已经写进去的有信息、建工作区、加入、工作区、成员、设备、身份、图层覆盖、操作日志、共享图层、结构变更、提交、拉取、处理冲突（2026-11-28），能力里声明了 `sync`；附件文件的上传和下载（9.2）也已写进去；聊天（第 11 节）的接口 2026-11-29 写进去。

## 1. 和 v0 的主要区别

- 以图层为中心：数据都是图层里的"行"，每行带全局 UUID，字段用稳定的字段 ID 作键，改名不影响合并。
- 按字段合并：客户端只提交改过的字段，服务端按字段做三方合并；落败的值写进冲突记录，不再整条覆盖。
- 编辑时间换算到服务端时钟，手机时钟不准不会影响谁胜出。

## 2. 章节进度

| 章节 | 状态 |
|---|---|
| 基本约定：格式、错误、能力一览、加入与鉴权（第 3 节） | 已写 |
| 工作区、成员与权限：规则（第 4 节）、接口（第 5 节） | 已写 |
| 行与合并（第 6 节） | 已写 |
| 图层与结构变更（第 7 节） | 已写 |
| 提交、拉取与冲突处理（第 8 节） | 已写 |
| 附件：附件行、分块上传、断点续传、先传缩略图（第 9 节） | 已写 |
| 实时通道：提醒、位置共享、权限变化后的处理（第 10 节） | 已写 |
| 聊天：频道、私信、消息、已读（第 11 节） | 已写 |
| 网页端：在电脑上登录、会话 Cookie（第 12 节） | 已写 |
| 团队的 AI 模型服务：设置、额度、代问（第 13 节） | 已写 |
| 任务：指派、进度、做完了（第 14 节） | 已写 |
| 审核：要审核的图层、通过和退回、改过变回待审（第 15 节） | 已写 |
| 统计：每人每天、每个图层和类别的条数和长度（第 16 节） | 已写 |
| 桌面 GIS 直接连：OGC API – Features（第 17 节） | 已写 |

## 3. 基本约定

### 3.1 传输与格式

- **传输**：HTTPS + JSON（UTF-8），接口路径以 `/api/v1` 开头；实时通道用 WebSocket（`wss://`）。证书见 3.4 和 [ADR 0014](../../docs/adr/0014-certificates.md)。
- **时间**：RFC 3339 的 UTC 字符串，例如 `2026-11-25T12:00:00Z`，可以带小数秒。
- **标识**：
  - 行、图层、修改 ID 由客户端生成 UUID，写成小写、带连字符的 36 位文本。离线也能生成，不会重复。
  - 工作区、成员、身份、冲突的 ID 由服务端生成，是 1–64 位的字母、数字、`-` 或 `_`，客户端只能原样使用，不要解析。
- **几何**：GeoJSON 几何对象，坐标按图层的坐标系，轴顺序一律东、北，见 6.1 和 7.1。
- **兼容**：
  - 双方都必须忽略不认识的 JSON 字段、不认识的实时消息类型和不认识的能力名。
  - 不认识的错误码，按 HTTP 状态码处理。

### 3.2 错误格式

出错时，响应体是：

```json
{ "error": "forbidden", "message": "edit_rows is required", "permission": "edit_rows" }
```

`error` 是稳定的机器码，客户端按它处理；`message` 只给人看，不保证措辞。个别错误带额外的键，表里写明。

| 状态码 | 机器码 | 含义 |
|---|---|---|
| 400 | `bad_json` | 请求体不是合法的 JSON |
| 400 | `invalid` | 缺参数，或参数的格式、取值不对 |
| 400 | `hash_mismatch` | 上传的文件和声明的哈希对不上（9.2） |
| 401 | `unauthorized` | 令牌缺失、错误或已被吊销 |
| 403 | `forbidden` | 没有权限；`permission` 写明缺哪一项（第 4 节） |
| 404 | `not_found` | 资源不存在，或无权知道它存在 |
| 404 | `bad_invite` | 邀请码不存在或已经重置 |
| 404 | `not_uploaded` | 附件行引用的文件还没传上来（9.3） |
| 409 | `stale` | 基于旧版本修改，比如结构变更（7.3）；带上当前状态的键在各节写明 |
| 409 | `archived` | 工作区已归档，不能修改 |
| 409 | `offset_mismatch` | 分块上传的位置不对；`offset` 写明服务端已经收到多少字节（9.2） |
| 413 | `batch_too_large` | 一次提交的条数超过 `max_push_batch` |
| 413 | `too_large` | 请求体或文件超过上限 |
| 409 | `too_many` | 个数到了上限（17.1） |
| 429 | `rate_limited` | 请求太频繁；`Retry-After` 头写明多少秒后再试 |

提交里单条修改被拒，不按整个请求出错，见 8.1。

### 3.3 服务端信息与能力

```
GET /api/v1/info
```

不需要令牌，客户端添加服务器和检查更新时调用：

```json
{
  "protocol": 1,
  "server": "geocrew-server",
  "version": "0.3.0",
  "capabilities": ["sync", "files", "realtime", "gdal"],
  "limits": { "max_push_batch": 500, "max_pull_batch": 1000, "max_file_size": 1073741824 }
}
```

- `protocol` 是协议的大版本，v1 为 `1`。客户端遇到自己不支持的大版本，提示用户升级应用或服务端，不要接着请求。
- `version` 是服务端的版本号，比较规则见 [releases.md](releases.md)。
- `limits`：`max_push_batch` 是一次最多提交几条修改（8.1）；`max_pull_batch` 是拉取时 `limit` 的上限，超过的按上限处理（8.2）；`max_file_size` 是单个附件的字节数上限，由管服务器的人定。

客户端只在服务端声明了某项能力时才打开对应的功能，没声明就隐藏，或者提示"服务器不支持"，不要靠请求失败来判断。自己写服务端的，可以只做核心部分，再一项项往上加。

| 能力 | 含义 |
|---|---|
| `sync` | 行同步、合并和冲突处理（第 6–8 节），以及成员与权限（第 4 节）。核心能力，必须有 |
| `create` | 接受新建工作区。运维可以关掉，只留管理员用命令行创建 |
| `files` | 附件（第 9 节） |
| `realtime` | 实时通道（第 10 节） |
| `chat` | 聊天（第 11 节） |
| `web` | 网页端（第 12 节） |
| `ai` | 团队的 AI 模型服务（第 13 节） |
| `tasks` | 任务（第 14 节） |
| `calls` | 紧急求助、点名、外出报备（11.6） |
| `review` | 审核（第 15 节） |
| `stats` | 统计（第 16 节），以及行里的 `made_at`（8.2） |
| `ogc` | 桌面 GIS 用标准接口直接读（第 17 节） |
| `gdal` | 服务端带 GDAL 辅助程序（[ADR 0013](../../docs/adr/0013-server-gdal-helper.md)），可以做坐标转换和多格式导出。某个平台上辅助程序不可用时，服务端不声明这一项，依赖它的功能隐藏 |

其余能力随对应的章节补上。

### 3.4 加入与鉴权

**创建工作区**（需要 `create` 能力）：

```
POST /api/v1/workspaces
{ "name": "2026 秋季填图", "nickname": "张三", "device": "Galaxy S24", "type": "shared" }
```

返回 `{workspace, member, token}`：新工作区、组长自己的成员信息和令牌。创建人就是组长。`type` 是工作区类型（4.8），不写就是 `shared`，不认识的返回 `400 invalid`。服务端没有声明 `create` 时返回 `403 forbidden`。

**加入**：

```
POST /api/v1/join
{ "invite_code": "K7QX2MPA", "nickname": "李四", "device": "Mate 60" }
```

返回同样的 `{workspace, member, token}`，新成员只有组员身份。邀请码 8 位，不区分大小写，不含容易混淆的 0、O、1、I；有 `manage_members` 权限的人可以重置，旧码立即失效。

**令牌**：

- 之后的请求在头部带 `Authorization: Bearer <令牌>`。
- 令牌只在创建、加入时返回一次，服务端只存哈希。
- 每台设备一枚令牌，`device` 是给人看的设备名。
- 用邀请码加入，每次都是一个新成员。同一个人换手机，要保留身份和自己建的行，不能重新加入，而要给原来的成员添一台设备：在旧手机上生成一次性的转移码，或者由有 `manage_members` 权限的人生成（接口在成员一节里写）。
- 每台设备的令牌可以单独吊销，本人和有 `manage_members` 权限的人都可以操作，丢了手机时用。
- 成员被移出工作区时，他的所有令牌立即失效，实时连接断开。

**邀请二维码**：

```
geocrew://join?server=<URL 编码的根地址>&code=<邀请码>&pin=<公钥指纹>
```

- `pin` 是服务端证书公钥（SubjectPublicKeyInfo，DER 编码）的 SHA-256，写成不带填充的 base64url，见 [ADR 0014](../../docs/adr/0014-certificates.md)。
- 带 `pin` 时，`server` 必须是 `https://` 地址，否则客户端拒绝。客户端只认公钥和它一致的证书，不看证书链、有效期和主机名，所以证书续期、IP 变了都不用重新邀请。客户端把指纹和服务器地址存在一起，之后每次连接都这样检查。
- 服务端换了密钥（比如换机器时没带上原来的密钥），带指纹的客户端都会连不上。客户端要明确提示"服务器的密钥变了"，让用户扫新的邀请码，或者和组长核对新指纹后再更新，不能自动接受。
- 不带 `pin` 时（服务端用的是正式证书），按系统的证书机构正常校验。
- 手动输入服务器地址加入的，客户端显示证书的公钥指纹，让用户和组长核对后再保存。组长在工作区页能看到指纹，服务端启动时也会打印出来。

## 4. 工作区、成员与权限

本节写权限的规则（[ADR 0009](../../docs/adr/0009-roles-and-permissions.md)），接口见第 5 节。

### 4.1 身份

- **组长**：每个工作区只有一位，拥有全部权限，不受任何设置限制，可以转让。组长丢了手机时，由服务端管理员用命令行转给别人。
- **组员**（`member`）：每个成员都有的基础身份，组长可以改它的权限。新工作区里，组员的权限按工作区类型填好（4.8），默认的"共享"大致相当于 v0 的组员。
- **自定义身份**：组长或有"管理身份"权限的人可以新建，比如副组长、采样员、访客。一个人可以有多个身份。
- 每个身份有一个位置 `position`，数字大的排在上面。组员的位置是 0。

### 4.2 权限清单

| 分组 | 权限 |
|---|---|
| 工作组 | `manage_members` 管理成员、`manage_roles` 管理身份、`manage_workspace` 修改工作组（改名、归档）、`manage_settings` 修改共享设置、`post_announcements` 发公告 |
| 图层 | `manage_layers` 新建和删除共享图层、`edit_schema` 修改结构和样式、`edit_rows` 编辑要素、`delete_rows` 删除要素、`review` 审核、`assign_tasks` 指派任务 |
| 交流 | `send_messages` 发消息、`start_rollcall` 发起点名、`delete_messages` 删除别人的消息、`manage_channels` 管理频道（11.1） |
| 位置 | `view_locations` 查看组员位置 |
| 数据 | `view_rows` 看哪些行、`keep_rows` 手机上留哪些行、`export_data` 导出和下载整组数据、`create_view_links` 生成网页查看链接、`create_ai_links` 生成 AI 读写链接 |
| 插件 | `manage_plugins` 安装和启用插件 |

- 分档的权限，从低到高：
  - `edit_rows`、`delete_rows`：`none`、`own`（只限自己建的行）、`all`；
  - `view_rows`：`own`（只看得到自己建的行）、`all`；
  - `keep_rows`：`none`（手机上不留）、`own`（只留自己建的行）、`team`（在队时看得到的都留，离开后只留自己建的）、`all`（看得到的都留，离开后也留）。
- 其余权限只有开和关，只接受 `true` / `false`，保存身份时服务端拒绝别的值。
- 没写的就是关，分档的没写就是最低一档。例外是基础身份 `member`：它没写 `view_rows`、`keep_rows` 时按 `all` 算。
- `view_rows` 由服务端执行（8.2、9.2）；`keep_rows` 由客户端照做，服务端管不了，见 4.9。
- `view_layer` 只能按图层设置（4.4）：没有覆盖时，每个人都能看到每个图层。
- **安全权利**不在清单里，任何设置都关不掉：发紧急求助、回应点名、报外出和返回、退出工作组、开关自己的位置共享。

### 4.3 计算规则

成员在全局的权限，是他所有身份（包括组员）的权限合在一起：开关类只要有一个身份开了就算开；分档的取最高一档。组长永远拥有全部权限。

### 4.4 图层覆盖

每个图层可以为某些身份单独设置 `view_layer`、`view_rows`、`keep_rows`、`edit_rows`、`delete_rows`。算某人在某个图层上的权限时，按 Discord 的规则：

1. 先取他在全局的权限（4.3）。
2. 组员身份在这个图层上有覆盖的，用覆盖的值替换。
3. 他的其他身份里，有在这个图层上覆盖了同一项的（身份的 `layer_defaults` 有这一项，也算覆盖，见下），取这些覆盖里最高的一档替换。没有覆盖的身份，不参与这一步。

- **图层默认覆盖** `layer_defaults`：自定义身份可以带一组对所有图层都生效的覆盖，项目和取值和图层覆盖一样（`view_layer`、`view_rows`、`keep_rows`、`edit_rows`、`delete_rows`）。第 3 步里，一个身份在这个图层上没有覆盖某一项时，它的 `layer_defaults` 里有这一项，就当作它在这个图层上的覆盖；这个图层上专门设的覆盖优先。以后新建的图层也一样生效，不用另外设。基础身份 `member` 不能带：它的全局权限就是它的默认值。
- 用途：客户端的预设身份"只读"（ADR 0009），就是一个没有全局权限、`layer_defaults` 为 `{edit_rows: "none", delete_rows: "none"}` 的自定义身份。成员加入后由有 `manage_members` 的人分给他；组员身份给的其余权限（发消息、看位置等）照旧。"图层只读"是组员身份在这个图层上的覆盖 `{edit_rows: "none", delete_rows: "none"}`，只有组长能设，对副组长也生效。

所以组员身份上的覆盖对所有人都生效，包括副组长：要让某个身份例外，就在那个身份上也设覆盖。某人有采样员（全局可编辑全部）和访客（这个图层上不能编辑）两个身份时，访客的覆盖会把他在这个图层上的编辑权去掉。组长不受图层覆盖限制。

能看到一个图层（`view_layer`），才能编辑或删除它的行；这个图层上 `view_rows` 为 `own` 时，看不到别人建的行，也不能编辑、删除它们（`forbidden`）。`own` 表示只能动自己建的行，行的创建人是第一次提交这一行的成员。新建行需要 `edit_rows` 至少为 `own`，新行算作创建人自己的行。

### 4.5 上下顺序

- 成员的级别是他身份里最高的位置；组长高于所有人。
- 有 `manage_roles` 的人，只能修改、删除排在自己最高身份下面的身份；给身份授权时，只能授出自己拥有的权限，分档的不能高于自己那一档。
- 有 `manage_members` 的人，只能把排在自己下面的身份分给别人，只能调整或移出级别比自己低的成员。
- 任何人都不能管理组长，也不能用这些权限管理自己。

### 4.6 离线时被拒的修改

离线时做的修改，联网后如果因为权限变了被拒绝（8.1 的 `forbidden`），就留在手机上，标为"未能提交"，不删除。

### 4.7 共用测试样例

权限规则的测试样例在 [`protocol/testdata/permissions/cases.json`](../testdata/permissions/cases.json)：一个设好身份、成员和图层覆盖的工作区，加上一组提问和答案。服务端（`server/internal/perm`）和安卓客户端都必须逐条通过；客户端离线时用同一套规则自己判断。

### 4.8 工作区类型

建工作区时选一种类型（3.4 的 `type`），服务端按下表给基础身份填好权限，见 [ADR 0019](../../docs/adr/0019-workspace-types.md)。类型只是一套预设，服务端不另外存：之后组长照常改基础身份和图层覆盖。客户端拿基础身份的权限对照下表的六项，认出是哪种类型，都对不上就是"自定义"；换类型就是按下表改基础身份（5.4）。

| `type` | 类型 | `view_rows` | `keep_rows` | `edit_rows`、`delete_rows` | `export_data` | `create_view_links`、`create_ai_links` |
|---|---|---|---|---|---|---|
| `shared` | 共享（默认） | `all` | `all` | `all` | 开 | 开 |
| `collab` | 协作 | `all` | `team` | `all` | 开 | 开 |
| `own` | 各自采集 | `own` | `own` | `own` | 开 | 开 |
| `secret` | 保密 | `all` | `none` | `all` | 关 | 关 |

四种类型的基础身份还都有 `assign_tasks`、`send_messages`、`view_locations`。`own`（各自采集）还把工作区设置 `member_dms` 设为 `false`，组员之间不能私信（11.2）；其余类型为 `true`。

### 4.9 手机上留什么

`keep_rows` 按图层算（4.4），客户端照做（[ADR 0019](../../docs/adr/0019-workspace-types.md)、[ADR 0018](../../docs/adr/0018-online-projects.md)）：

- `none`：只在打开时有，关掉时只留没发出的修改和没上传的文件，就是 ADR 0018 的在线工程。
- `own`：自己建的行常留；别人建的行只在打开时有，关掉就删。
- `team`、`all`：看得到的都留。
- 有一个图层不是 `all`，整个工程就放在应用自己的目录里，加密，禁止截屏，和在线工程一样。
- 离开、被移出、工作区解散后：`none` 的全删；`own`、`team` 的只留自己建的行；`all` 的都留。留下的成为本地工程。
- **能导出的**：没有 `export_data` 的都不能导出；有的，`none` 不能导出，`own`、`team` 只能导出自己建的行，`all` 能导出看得到的全部。
- **兜底**：客户端连续 `keep_lease_days` 天（5.1）没有从服务端得到过回应，`team` 的图层先按 `own` 收起；再联系上时，用 `layers` 从 `since=0` 补拉这些图层（8.2）取回。`keep_lease_days` 为 0 时不兜底。
- 组长改了类型、身份或覆盖后，客户端按 10.4 跟着收起或取回。

## 5. 工作区、成员与身份的接口

第 4 节的规则落到接口上。下面以 `/api/` 开头的是完整路径，其余的都省略了前缀 `/api/v1/workspaces/{ws}`。每个接口要的权限写在后面；不满足时返回 `403 forbidden`（3.2）。

### 5.1 工作区

- `GET /api/v1/workspaces/{ws}`：工作区信息 `{id, name, archived_at?, leader, fingerprint, invite_code?, access_version, keep_lease_days}`。
  - `fingerprint` 是服务端证书的公钥指纹（3.4），组长核对用；服务端没有自己的证书（比如放在反向代理后面）时不带。
  - `invite_code` 只返回给有 `manage_members` 的人。
  - `access_version` 是请求人自己的权限版本（10.2）。
  - `keep_lease_days` 是 4.9 的兜底天数，新建的工作区是 3，0 表示不兜底。
  - `member_dms`：组员之间能不能私信（11.2）。
- `PATCH /api/v1/workspaces/{ws}` `{name?, archived?, keep_lease_days?, member_dms?}`：改名、归档或重新打开、改兜底天数、开关组员之间的私信，要 `manage_workspace`。`keep_lease_days` 是 0 到 365 的整数，否则 `400 invalid`。归档期间不能修改的范围和 v0 相同：提交、上传、改设置、发言都返回 `409 archived`；读取、拉取、实时通道和成员管理照常。
- `GET /api/v1/invites/{code}`：凭邀请码先看一眼工作区，再决定加不加入：`{name, view_rows, keep_rows, export_data}`，后三项是基础身份在全局的权限（4.2），客户端据此告诉加入的人能看到什么、手机上留什么（4.8、4.9）。图层覆盖（4.4）可能让某些图层更严，加入后按实际的权限算。不用令牌，和加入一起限流（`429 rate_limited`）。邀请码不存在或已经重置时 `404 bad_invite`，工作区已归档时 `409 archived`。
- `POST /invite/reset`：重置邀请码，返回 `{invite_code}`，要 `manage_members`。

### 5.2 成员

- `GET /members`：`[{id, nickname, roles, joined_at}]`，所有成员都能读。`roles` 不含基础身份 `member`。
- `PATCH /members/{id}` `{nickname?, roles?}`：
  - `nickname` 只能改自己的。
  - `roles` 是新的完整列表。按 4.5，要能管理这个成员（`CanManageMember`），而且加上和去掉的每个身份，都要排在自己下面。
- `DELETE /members/{id}`：移出成员，要能管理他。成员也可以这样移出自己，即退出工作组，这是安全权利，任何设置都关不掉；只有组长不能退出，要先转让，否则返回 `409 leader_must_transfer`。
- `POST /leader` `{member}`：组长把组长转给另一个成员，只有组长能调。原组长变成普通成员，保留原来的其他身份。组长丢了手机时，由服务端管理员用命令行转让。

### 5.3 设备

- `GET /members/{id}/devices`：`[{id, device, created_at, last_seen_at}]`。本人和能管理他的人可以读。
- `DELETE /devices/{id}`：吊销一台设备的令牌，本人和能管理设备主人的人可以操作。那台设备的实时连接立即以 `4401` 断开。
- `POST /members/{id}/transfer-code`：生成一次性的转移码，返回 `{code, expires_at}`。只有本人和组长能生成：本人换手机时在旧手机上生成；手机丢了，由组长代为生成。别人不能生成，否则就能冒充这个成员。转移码 12 位，用的字符和邀请码一样，不区分大小写，输入时可以带空格和 `-`；10 分钟内有效，只能用一次，新生成的会让这个成员之前没用过的作废；生成和使用都记进操作日志，并通知这个成员的其他设备（10.2 的 `transfer_code`、`device_added`）。
- 新手机拿转移码调用 `POST /api/v1/join` `{transfer_code, device}`，得到同一个成员的新令牌，身份和自己建的行都不变（3.4）。

### 5.4 身份

- `GET /roles`：`[{id, name, position, permissions, layer_defaults, version}]`，所有成员都能读。基础身份的 `id` 固定是 `member`，位置固定是 0。`layer_defaults` 是 4.4 的图层默认覆盖，没有时为空对象。
- `POST /roles` `{name, position, permissions, layer_defaults?}`：新建身份，返回新身份，要 `manage_roles`。`position` 必须低于自己的级别，大于 0；`permissions` 里的每一项都要自己能授出（4.5）；`layer_defaults` 里的每一项都不能高于自己在全局的那一档（和 5.5 的覆盖一样）。
- `PATCH /roles/{id}` `{name?, position?, permissions?, layer_defaults?, base_version}`：修改身份，要能管理这个身份（`CanManageRole`），新的 `position` 也要低于自己的级别；改到的权限要能授出，`layer_defaults` 整体替换，规则同上。基础身份只能改 `permissions`（带 `layer_defaults` 返回 `400 invalid`），而且只有组长能改：每个人都有基础身份，包括排在修改人上面的人（和 5.5 的覆盖一样）。`base_version` 和当前的 `version` 不同时，返回 `409 stale`，带上当前的身份。
- `DELETE /roles/{id}`：删除身份，要能管理它。基础身份不能删（`400 invalid`）。删掉后，成员身上的这个身份一并去掉，图层覆盖里的也一并删除。
- `permissions` 里的值按 4.2：`edit_rows`、`delete_rows` 取 `"none"`、`"own"`、`"all"`，其余取 `true` / `false`；不认识的权限名返回 `400 invalid`。`layer_defaults` 只接受 5.5 覆盖里的那五项，取值也一样。

### 5.5 图层覆盖

- `GET /layers/{layer}/overrides`：`{<身份 ID>: {view_layer?, view_rows?, keep_rows?, edit_rows?, delete_rows?}}`，所有能看到这个图层的成员都能读。
- `PUT /layers/{layer}/overrides/{role}` `{view_layer?, view_rows?, keep_rows?, edit_rows?, delete_rows?}`：整体替换这个身份在这个图层上的覆盖，空对象表示去掉覆盖。要能管理这个身份；每一项的值都不能高于自己在全局的那一档（和给身份授权一样，4.5）。基础身份 `member` 上的覆盖对所有人生效，包括排在设置人上面的人（4.4），所以只有组长能设。

### 5.6 共享图层

- `POST /layers` `{id, name, geometry_type, crs, fields, style?, form?, order?}`：新建共享图层，要 `manage_layers`。`id` 是客户端生成的 UUID；同一个 `id` 已经建过、结构也相同时返回原来的图层（重试安全），结构不同时返回 `409 stale`。新图层的 `schema_version` 是 1（7.1）。
- `DELETE /layers/{id}`：删除共享图层，要 `manage_layers`。图层行记为已删除（墓碑），它的行和附件行都留着，`POST /layers/{id}/restore` 可以恢复。删除和恢复都会让图层行出现在拉取结果里（8.2），带上 `deleted`；客户端看到 `deleted: true` 就在本地隐藏这个图层和它的行，其中待上传的修改按 4.6 标为"未能提交"。删除后它的行不再出现在拉取结果里，提交到它上面的修改返回 `unknown_layer`。
- **本地工程加入工作区**：客户端先按上面的接口把本地的每个图层建到服务端（`id` 不变），再把行当作新行，按 8.1 分批提交，附件按第 9 节上传。中途断了，按同样的 `id` 重来即可。

### 5.7 变化的通知与日志

- 每次修改成员、身份或覆盖后，服务端在实时通道发 `members_changed`；实际权限因此变了的成员，`access_version` 加 1，并收到 `access_changed`（10.2）。
- 改权限、分配身份、移出成员、吊销设备、转让组长，都记进操作日志：`GET /audit?before=<id>&limit=100` 按时间倒序返回 `[{id, at, by, action, target, detail}]`，只有组长能读。移出成员（`remove_member`）、离开（`leave`）的 `detail` 带 `nickname`，删除身份（`delete_role`）的带 `name`：人和身份都不在列表里了，客户端靠它写出名字，较早的记录没有。日志不能修改，也不能删除。服务端管理员用命令行做的（比如替丢了手机的组长转让组长），`by` 是空字符串。

### 5.8 自己的权限

- `GET /access`：请求人自己算好的权限，所有成员都能读：

  ```json
  { "access_version": 7, "leader": false,
    "permissions": { "edit_rows": "own", "view_rows": "all", "keep_rows": "team", "export_data": true, "send_messages": true },
    "layers": { "4f0e…": { "view_layer": true, "view_rows": "own", "keep_rows": "team", "edit_rows": "own", "delete_rows": "own" } } }
  ```

  - `permissions` 是 4.2 里的每一项，按 4.3 合在一起；`layers` 是自己看得到、没删的每个共享图层上，4.4 能覆盖的那几项。看不到的图层不列出，和别处一样当作没有。
  - 组长的 `leader` 为 `true`，样样都是最高一档。
- 客户端用它决定手机上留什么、能导出什么（4.9），不用自己读身份和覆盖再算。存下来，`access_version` 变了（10.2、10.4）再读。

## 6. 行与合并

### 6.1 行

- 每行属于一个图层，有全局唯一的 UUID，由创建它的客户端生成。
- 字段的键是图层结构里的字段 ID，不是字段名。几何是一个名为 `geom` 的字段，值是 GeoJSON 几何对象，坐标用图层的坐标系；几何整体算一个字段。
- 服务端为每个字段记四样东西：值、最后修改人、编辑时间（换算到服务端时钟，见 6.3）、最后修改它的序号 `seq`。
- 删除也按字段记：`deleted` 的值为 `true` 或 `false`。删除的行保留全部字段（墓碑），可以恢复。

### 6.2 提交一条修改

客户端每次只提交自上次同步以来改过的字段：

```json
{
  "row": "8d3c6f0e-0c1a-4d7e-9a43-3f1d9b0f4e21",
  "base_seq": 5,
  "client_now": "2026-11-25T12:00:00Z",
  "set": {
    "f1": { "value": "D001", "edited_at": "2026-11-25T11:50:00Z" },
    "geom": { "value": { "type": "Point", "coordinates": [114.0, 30.0] }, "edited_at": "2026-11-25T11:50:00Z" }
  },
  "delete": { "value": true, "edited_at": "2026-11-25T11:55:00Z" }
}
```

| 字段 | 说明 |
|---|---|
| `base_seq` | 客户端最后一次看到这一行时，服务端的序号；新建的行为 `0` |
| `client_now` | 发出请求时客户端的时钟；批量提交时写在请求顶层，对其中所有修改有效（8.1） |
| `set` | 改过的字段，各带新值和客户端记下的编辑时间；没改的字段不要带 |
| `delete` | 可选。`true` 删除，`false` 恢复；值不是布尔值的请求被拒绝 |

修改人由服务端按鉴权身份填写，不由客户端提供。批量提交的请求和响应见 8.1。

### 6.3 编辑时间

服务端把客户端的编辑时间换算到自己的时钟：

> 编辑时间（服务端）= 服务端收到请求的时间 −（`client_now` − `edited_at`）

换算结果晚于服务端当前时间的，按服务端当前时间算。

### 6.4 合并规则

服务端逐个字段处理 `set` 里的修改。字段的 `seq` 大于 `base_seq`，说明客户端修改之后别人也改过它，称为"并发修改"。

1. **没有并发修改**（服务端还没有这个字段，或它的 `seq` 不大于 `base_seq`）：直接采用新值。
2. **有并发修改，值相同**：不变，不算冲突。值按 JSON 比较，忽略格式和对象键的顺序。
3. **有并发修改，值不同**：编辑时间晚的为准；时间相同的，后到达服务端的为准。落败的值写进冲突记录（`value`）。
4. **字段已从图层删除**：这次修改写进冲突记录（`deleted_field`），其余字段照常处理。

删除和恢复：

5. **删除**：`base_seq` 之后没有任何字段被改过，才删除；否则不删，删除写进冲突记录（`delete_rejected`），提示删除的人。
6. **别人删除了这一行**（删除发生在 `base_seq` 之后），而这次修改改了字段：字段照常合并，这一行恢复，那次删除写进冲突记录（`delete_overridden`），提示删除的人。恢复记在这次修改名下：修改人是提交者，时间是服务端收到请求的时间，序号是这次修改的序号。
7. **恢复**：已删除的行，`delete` 为 `false` 时恢复。

### 6.5 冲突记录

```json
{ "kind": "value", "field": "f1",
  "kept": { "value": "from m2", "by": "m2", "at": "2026-11-25T11:30:00Z", "seq": 9 },
  "lost": { "value": "from m1", "by": "m1", "at": "2026-11-25T11:00:00Z", "seq": 7 } }
```

| `kind` | 什么时候 | `lost` 是 |
|---|---|---|
| `value` | 规则 3 | 落败的值（可能是服务端原来的值，也可能是这次提交的值） |
| `deleted_field` | 规则 4 | 这次提交的值 |
| `delete_rejected` | 规则 5 | 这次提交的删除 |
| `delete_overridden` | 规则 6 | 别人的那次删除 |

- 一次修改产生的冲突，先按字段 ID 排序列出字段冲突，再列删除冲突。
- 有未处理冲突的行标为"有冲突"。组长或当事人可以一键换成另一个值；换值就是一次普通修改，按同样的规则合并。

### 6.6 共用测试样例

合并规则的测试样例在 [`protocol/testdata/merge/cases.json`](../testdata/merge/cases.json)，服务端（`server/internal/merge`）和安卓客户端都必须逐条通过。每条样例给出服务端当前的行、一次修改和期望的结果；服务端当前时间、序号和图层现有字段取文件开头的默认值，个别样例另行指定。

服务端另有随机交错测试：几个时钟不准的客户端交替离线修改、删除、恢复和提交，检查任何一次提交的值要么进了行，要么进了冲突记录。

## 7. 图层与结构变更

### 7.1 图层

图层本身也是一行，属于系统表 `layers`，有全局唯一的 UUID。它的属性分两类：

- **按第 6 节合并的字段**：`name`（名称）、`style`（样式，JSON，见 [ADR 0006](../../docs/adr/0006-rendering-and-styles.md)）、`form`（表单布局，JSON）、`order`（图层顺序，数字）。可以离线改，和普通行的字段一样合并。`style` 和 `form` 各自整体算一个字段：两人同时改了样式的不同部分，也按同一字段处理，落败的那份进冲突记录。
- **结构**：几何类型 `geometry_type`、坐标系 `crs`、字段定义 `fields` 和结构版本 `schema_version`。只能在线改，见 7.3。

| 结构 | 说明 |
|---|---|
| `geometry_type` | `Point`、`LineString`、`Polygon`、`MultiPoint`、`MultiLineString`、`MultiPolygon`，或 `None`（没有几何的表）。创建后不能改 |
| `crs` | 创建时定，`EPSG:代码` 或 WKT2 文本；创建后不能改，要换坐标系就新建图层再导入。几何坐标按这个坐标系，轴顺序一律东、北（经度、纬度） |
| `fields` | 字段定义的列表，见 7.2 |
| `schema_version` | 结构版本，从 1 开始，每次结构变更加 1 |

共享工作区里的图层用 5.6 的接口创建：创建请求带上初始结构，`schema_version` 为 1。连上工作区的工程离线时也可以新建图层：客户端先在本地建好，下次同步时在提交用到它的行之前建到服务端；`id` 是客户端生成的 UUID，同一个 `id`、同一结构重发是安全的。本地工程加入工作区时也这样把图层建上去。

### 7.2 字段

```json
{ "id": "f3k9x2", "name": "岩性", "type": "string", "options": ["花岗岩", "灰岩"] }
```

| 属性 | 说明 |
|---|---|
| `id` | 由新增字段的一方生成，1 至 64 个字符（字母、数字、`_`、`-`），在图层内唯一，删除后也不再使用。行里的字段用它作键（第 6 节）。`geom` 留给几何，不能用 |
| `name` | 显示名，可以改；改名不影响已有数据，也不影响合并。在图层内唯一：去掉首尾空格、不分大小写比较，重名返回 409 `name_taken`（7.3） |
| `type` | 见下表；创建后不能改 |
| `options` | 可选。取值列表，界面上显示成选择框 |

| `type` | JSON 中的值 |
|---|---|
| `string` | 字符串 |
| `integer` | 整数，范围 ±(2^53 − 1)：超出这个范围时很多 JSON 解析器会丢精度，更大的编号请用 `string` |
| `real` | 数字 |
| `boolean` | `true` 或 `false` |
| `date` | 字符串，`2026-11-25` |
| `datetime` | 字符串，RFC 3339，例如 `2026-11-25T11:50:00Z` |
| `json` | 任意 JSON 值 |

任何类型的值都可以是 `null`，表示没有填。`integer`、`real` 的值要写成 JSON 数字；写成带引号的字符串（`"12"`）算值和类型不符，这条修改被拒（`invalid_value`，8.1）。

### 7.3 结构变更

```
POST /api/v1/workspaces/{ws}/layers/{layer}/schema
```

```json
{
  "base_version": 3,
  "ops": [
    { "op": "add_field", "field": { "id": "f7q2m1", "name": "采样编号", "type": "string" } },
    { "op": "rename_field", "id": "f3k9x2", "name": "岩石名称" },
    { "op": "set_options", "id": "f3k9x2", "options": ["花岗岩", "灰岩", "砂岩"] },
    { "op": "delete_field", "id": "f1a8z0" }
  ]
}
```

- `set_options` 带上新的 `options` 替换原来的；不带 `options` 就是去掉选项。
- `rename_field`、`set_options`、`delete_field` 只能在线做：服务端的 `schema_version` 不等于 `base_version` 时返回 409 `stale`，响应的 `layer` 是图层现在的样子（5.6 建图层时结构不同也这样）；客户端更新本地结构后，让用户在新结构上重做，不自动重发。
- 只含 `add_field` 的请求不比对版本，服务端把字段加到现在的结构上。字段 ID 由新增的一方生成，新增和别人同时做的任何结构变更都不冲突，所以连上工作区的工程离线时也可以加字段：客户端先在本地加上，下次同步时这样提交，排在用到它的行之前。
- 重发同一个 `add_field`（ID、名字、类型、选项都相同）不报错，也不改结构；同一个 ID 定义不同，或者被删掉的字段用过这个 ID，返回 409 `id_taken`。
- 新增或改名后的名字和图层里别的字段重名时返回 409 `name_taken`，响应的 `field` 是已经叫这个名字的字段（ID、名字、类型、选项）。
- 一次请求里的操作按顺序执行，要么全部成功，要么一个都不做。结构有变化时 `schema_version` 加 1，响应带新的结构。
- 字段类型、`geometry_type` 和 `crs` 都不能改。要换字段类型，就新增一个字段、迁移数据、再删掉旧字段。
- 删除字段：行里不再返回这个字段，旧值留在服务端的历史里；之后对它的修改进冲突记录（6.4 规则 4）。
- 改结构需要 `edit_schema` 权限，见第 4 节。

### 7.4 离线的客户端

- 离线时可以改数据和 7.1 里按字段合并的属性，也可以新建图层、新增字段（下次同步时提交，见 7.1、7.3）；改字段名、改选项、删字段要在线做。
- 服务端收下新图层、新字段之前，客户端不能提交用到它们的行和值：这些留在本地，标为未提交。同步的顺序是先拉取结构，再建图层、加字段，最后提交行。
- 两人离线各加了一个同名字段，后提交的一方收到 `name_taken`：类型和选项都相同的，客户端改用服务端已有字段的 ID，两人的值进同一个字段；否则给自己的字段换个名字（比如加上"2"）再提交，并告诉用户。
- 新增被拒（比如没有了改结构的权限）时，字段、图层和它们的值原样留在本地，标为未提交，不删除，也不自动重发到冲突记录里。
- 客户端按它知道的结构提交，服务端按当前结构合并：字段改名不影响；客户端不知道的新字段，它自然不会提交；已删除字段上的修改进冲突记录。
- 客户端拉取到更高的 `schema_version` 时，更新本地结构。

## 8. 提交、拉取与冲突处理

### 8.1 提交

```
POST /api/v1/workspaces/{ws}/rows
```

```json
{
  "client_now": "2026-11-25T12:00:00Z",
  "changes": [
    { "id": "c2b1…", "layer": "4f0e…", "row": "8d3c…", "base_seq": 5,
      "set": { "f1": { "value": "D001", "edited_at": "2026-11-25T11:50:00Z" } } }
  ]
}
```

- 每条修改就是 6.2 的格式，再加上客户端生成的修改 ID `id`（UUID）和所在图层 `layer`。`client_now` 写在请求里，对其中所有修改有效。
- 单次最多 `max_push_batch` 条（见 3.3），同一请求里同一行只能出现一次。
- 服务端在一个事务里逐条处理，每条接受的修改分配一个新的 `seq`。响应和请求一一对应：

```json
{
  "results": [
    { "id": "c2b1…", "status": "applied", "seq": 18, "conflicts": [] },
    { "id": "77ab…", "status": "duplicate", "seq": 12 },
    { "id": "5e10…", "status": "rejected", "error": "invalid_value", "message": "f2 must be an integer" }
  ],
  "seq": 18
}
```

| `status` | 含义 | 客户端处理 |
|---|---|---|
| `applied` | 已按第 6 节合并，`conflicts` 列出这次产生的冲突（可能为空） | 标为已同步；有冲突就提示用户 |
| `duplicate` | 这个修改 ID 已经处理过（重试），返回当时的 `seq`。修改 ID 和修改历史保存一样久，客户端不能重复使用 | 标为已同步 |
| `rejected` | 格式或权限不对，这条修改没有生效；`error` 是机器码 | 留在本地，提示用户 |

`rejected` 的机器码：`unknown_layer`（图层不存在）、`invalid_value`（值和字段类型不符，或 `delete` 不是布尔值）、`forbidden`（没有权限）、`archived`（工作区已归档）。不在这里的问题（请求本身格式不对、批次过大）按整个请求出错，返回相应的状态码。

### 8.2 拉取

```
GET /api/v1/workspaces/{ws}/changes?since=17&limit=500
```

返回 `seq > since` 的变化，按 `seq` 升序：

```json
{
  "layers": [ { "id": "4f0e…", "schema_version": 4, "fields": [ … ], "name": { "value": "地质点", "by": "m1", "at": "…", "seq": 20 } } ],
  "rows": [
    { "layer": "4f0e…", "id": "8d3c…", "owner": "m2", "made_at": "2026-11-25T11:50:00Z", "conflicted": true,
      "fields": { "f1": { "value": "D001", "by": "m2", "at": "2026-11-25T11:50:00Z", "seq": 18 } },
      "deleted": null }
  ],
  "conflicts": [
    { "id": "k91…", "layer": "4f0e…", "row": "8d3c…", "seq": 18, "resolved": false,
      "kind": "value", "field": "f1", "kept": { … }, "lost": { … } }
  ],
  "seq": 25,
  "more": false
}
```

- 行和图层都返回当前的完整状态，每个字段带 6.1 的四项信息；一行多次修改只返回最新状态。已删除的行也返回，带 `deleted`。
- 行带 `owner`：建这一行的成员（4.4）。
- 行带 `made_at`：什么时候采的，是建这一行的那条修改里最早的编辑时间，换算到服务端时钟（6.3），以后怎么改都不变。服务端声明了 `stats` 才有；在有它以前就存着的行，按各字段的 `at` 里最早的算。附件行也有。
- 请求人在某个图层上 `view_rows` 为 `own` 时，这个图层上别人建的行、挂在这些行上的附件行，以及它们的冲突都不返回。
- `seq` 是下次请求应传的 `since`；`more` 为 `true` 时立即继续拉取。
- 客户端为每一行记下拉到它时的 `seq`，下次修改这一行就用它作 `base_seq`。这样在它之后别人改过的字段，`seq` 一定更大，服务端能认出是并发修改。
- `base_seq` 只在拉取到这一行的新状态时更新，不能用提交返回的 `seq`：那之前别人可能改过客户端还没拉到的字段，用提交的 `seq` 作基准，这些修改就不再算并发，会被悄悄覆盖。
- 本地还有修改没提交的行，拉取时这些字段保留本地的值，这一行的基准也先不变，等这些修改提交了、下次拉取再更新：要是改成新的 `seq`，别人在这期间改的同一字段就不算并发，会被本地的值悄悄覆盖。
- 例外是客户端自己新建的行：建它的那条修改被收下（`applied` 或 `duplicate`）时，返回的 `seq` 就可以作基准，因为在那之前服务端没有这一行，没有别人改过的字段。不这样做，拉取之前再改这一行，就会和自己新建时的值算成并发，记下一条和自己的冲突，删除也会被拒（6.4 规则 5）。
- `conflicts` 包括新产生的冲突，也包括状态变了（比如被处理了）的冲突。
- 可选参数 `layers=<图层 ID>,<图层 ID>…` 只拉这些图层的行、附件行和冲突，用于权限变化后补拉新看到的图层（10.4）。这样拉到的 `seq` 只用于继续这次补拉，不能当作全局的 `since` 保存。

### 8.3 处理冲突

```
POST /api/v1/workspaces/{ws}/conflicts/{id}/resolve
{ "choose": "lost" }
```

- `choose` 是 `kept`（保留现在的值，只把冲突标为已处理）或 `lost`（换成落败的那个值）。
- 选 `lost` 时，服务端以处理人的名义做一次普通修改，以冲突产生时的 `seq` 作 `base_seq`，按第 6 节合并；这期间如果字段又被别人改过，就会产生新的冲突，不会悄悄覆盖。
- 冲突处理完后，所在行没有其他未处理冲突时，`conflicted` 变为 `false`。
- 谁能处理冲突：组长，以及冲突两边的当事人。这不是一项可以分配的权限：除这三方之外，谁也不能替别人选（第 4 节）。

### 8.4 推荐的客户端同步流程

1. 本地每次修改：记下改了哪个字段、新值和编辑时间，标为"待上传"；同一字段多次修改只保留最后一次。
2. 先上传修改引用的附件缩略图（9.3），再分批提交待上传的修改，每条带上这一行的 `base_seq` 和一个修改 ID；重试时用同一个修改 ID。
3. 从上次保存的 `seq` 开始拉取，直到 `more` 为 `false`，用服务端的状态更新本地；本地仍有待上传修改的字段，保留本地的值。
4. 保存最新的 `seq`，有新冲突就提示用户。

## 9. 附件

照片、草图、录音、视频这些附件分成两部分：登记附件的**附件行**，和附件的**文件**本身。附件行和别的行一样同步、合并（[ADR 0008](../../docs/adr/0008-sync-and-merge.md)）；文件按内容寻址，单独分块上传，可以断点续传。

### 9.1 附件行

附件行属于系统表 `attachments`，有客户端生成的 UUID，按第 6 节合并。字段：

| 字段 | 说明 |
|---|---|
| `target_layer`、`target_row` | 附件挂在哪个图层的哪一行上，创建后不能改：要挪到别的行，就删掉再新建。改这两项的修改被拒（`invalid_value`）。手机上对应 GeoPackage 的关联表（[ADR 0004](../../docs/adr/0004-project-storage.md)） |
| `file` | 原文件的 SHA-256，小写十六进制 |
| `thumb` | 缩略图文件的 SHA-256；没有缩略图（比如录音）时为 `null` |
| `type` | 原文件的 MIME 类型，比如 `image/jpeg`、`audio/mp4` |
| `size` | 原文件的字节数 |
| `name` | 原文件名，只用于显示和导出 |
| `meta` | 其他信息，JSON，比如拍摄方位、时长；整体算一个字段 |

- 提交（8.1）和拉取（8.2）时，附件行外层的 `layer` 写固定的 `attachments`；挂在哪个图层写在 `target_layer` 字段里。
- 删除附件，就是把附件行的 `deleted` 设为 `true`，和删行一样可以恢复。
- 权限跟着它挂的那一行走：新建、修改、删除附件行，按对那一行做 `edit_rows` 判断（4.4）；能看到那个图层和那一行（`view_rows`），才能看到它的附件：拉取时，看不到的行和附件行都不返回。

### 9.2 上传文件

文件按 SHA-256 存放，同一工作区里同样的文件只存一份。

**查询**：

```
HEAD /api/v1/workspaces/{ws}/files/{sha256}
```

规则和下面的下载一样，只是不返回内容：能看到引用它的附件行、文件也已经传上来，返回 `200`，否则 `404`。上传前不用先查，"开始上传"本身会说文件是不是已经有了。

**开始上传**：

```
POST /api/v1/workspaces/{ws}/uploads
{ "sha256": "9f86…", "size": 4718592, "type": "image/jpeg" }
```

```json
{ "upload": "u_3kq…", "offset": 0, "chunk_size": 1048576 }
```

- 返回 `200`。文件已经有了，是 `{ "exists": true }`，不用再传。
- 同一个成员对同一个文件已有没传完的上传，返回那一次的 `upload` 和已经收到的 `offset`，从那里接着传。所以客户端不用自己记 `upload`，应用重启后再调一次就能续上。
- 超过 `max_file_size`（3.3）返回 `413 too_large`。
- 需要在某个图层上有 `edit_rows`（至少 `own`），或者有 `send_messages`（发消息带的文件，11.4），或者有派给自己、没取消的任务（回报带的照片，14.3）。

**传一块**：

```
PUT /api/v1/workspaces/{ws}/uploads/{upload}?offset=1048576
```

请求体是从 `offset` 开始的原始字节，不超过 `chunk_size`，加上之后也不能超过开始时声明的 `size`，否则返回 `400 invalid`，已收到的部分不变。

- `offset` 必须等于服务端已经收到的字节数，否则返回 `409 offset_mismatch`，带上正确的 `offset`，客户端从那里重传。
- 没传完时返回 `200 { "offset": <已收到的字节数> }`。
- 收齐 `size` 字节后，服务端核对哈希：对得上返回 `201 { "sha256": "9f86…" }`；对不上返回 `400 hash_mismatch`，这次上传作废。
- 7 天没有动静的上传，服务端删掉已收到的部分。
- 上传已经完成或者已经作废，再往里传返回 `404 not_found`。比如最后一块的 `201` 响应丢了，客户端重传时就会这样；这时重新调用"开始上传"，文件已经有了就会得到 `exists: true`。

**下载**：

```
GET /api/v1/workspaces/{ws}/files/{sha256}
```

支持 `Range`，可以断点续传；`ETag` 就是哈希，可以长期缓存。返回的类型一律是 `application/octet-stream`，带 `Content-Disposition: attachment`，浏览器不会把它当网页打开；文件本来的类型看附件行的 `type`。只有引用这个文件的附件行里，至少有一条是请求人能看到的，或者请求人能看到的消息里引用了它（11.4），或者请求人能看到的任务回报里带着它（14.3），才返回文件，否则返回 `404 not_found`。已删除的附件行，和挂在已删除的行上的附件行，都不算，和删除了的消息一样（11.4）；恢复以后又能下载。请求人能看到引用它的附件行、但文件还没传上来时，返回 `404 not_uploaded`。共享设置里引用的文件，所有成员都能下载。

### 9.3 先传缩略图

野外信号差，原图可能要很久才传得上去。为了让组里尽早看到照片：

1. 拍照后，客户端生成缩略图：JPEG，长边 640 像素。
2. 先传缩略图，再提交附件行（`file` 写原图的哈希，`thumb` 写缩略图的哈希），然后再慢慢传原图。客户端可以设成只在 Wi-Fi 下传原图。
3. 服务端接受原图还没传上来的附件行。别人拉到这样的附件行，下载原图得到 `404 not_uploaded`，就先显示缩略图，标上"原图未上传"。
4. 附件行引用的文件，包括已删除附件行引用的，服务端都不会当作无用文件清理；共享设置里引用的也一样。

### 9.4 客户端流程

8.4 的第 2 步具体是：先传各条修改引用的缩略图，再提交修改，最后在后台传原图。原图上传失败不影响同步，下次从断点接着传。

## 10. 实时通道

实时通道只做提醒和位置共享：数据本身一律按第 8 节拉取，通道断了也不丢东西。

### 10.1 连接

```
GET /api/v1/workspaces/{ws}/ws
```

- 用 WebSocket 连接，带 `Authorization: Bearer <令牌>`。设不了请求头的客户端（比如浏览器），改用查询参数 `?access_token=<令牌>`；服务端不能把这个参数写进访问日志。
- 消息都是 JSON 文本帧，带 `type` 字段。不认识的 `type` 直接忽略（3.1）。
- 服务端每 30 秒发一次 WebSocket ping 帧。处理不了协议帧的客户端，可以用应用层的 `ping` / `pong` 消息。
- 断线后，客户端隔一段时间重连，间隔逐次加倍，最长 1 分钟，再加一点随机抖动。重连后先拉取一次（8.2），补上断线期间的变化。
- 令牌被吊销或成员被移出时，服务端用关闭码 `4401` 关闭连接，客户端不要重连。`4400`–`4499` 留给协议以后用。

### 10.2 消息

| `type` | 方向 | 内容 |
|---|---|---|
| `hello` | 服务端→客户端 | 连上后的第一条：`{member, seq, access_version, online, positions}`。`seq` 是服务端当前的序号，比本地保存的大就去拉取；`access_version` 是这个成员权限的版本，他的实际权限每变一次就变一次，和本地保存的不同就按 10.4 处理；`online` 是在线成员的 ID；`positions` 是最近 15 分钟里每人最后的位置，只发给有 `view_locations` 的人；`last_device` 是这个成员除了这台以外最后加上的一台设备 `{id, device, created_at}`，没有是 `null`：没连着时错过的 `device_added` 靠它知道 |
| `changes` | 服务端→客户端 | `{seq}`：有新的变化，客户端随后拉取。连续的变化可以合并成一条 |
| `access_changed` | 服务端→客户端 | 收到这条的成员，自己的权限变了（身份、身份的权限或图层覆盖），见 10.4 |
| `members_changed` | 服务端→客户端 | 成员、身份有变化，客户端重新读取成员和身份列表 |
| `settings_changed` | 服务端→客户端 | `{version}`：共享设置变了，客户端重新读取 |
| `workspace_changed` | 服务端→客户端 | `{name, archived_at?}`：工作区改名、归档或重新打开 |
| `transfer_code` | 服务端→客户端 | `{by, expires_at}`：有人生成了这个成员的转移码（5.3），`by` 是生成的人（本人或组长）。只发给这个成员的其他设备，不带码 |
| `device_added` | 服务端→客户端 | `{device: {id, device, created_at}, via}`：这个成员多了一台设备，`via` 是 `transfer_code`（5.3）或 `web_login`（12.1）。只发给这个成员的其他设备，同意登录的那台手机自己知道，也不发。客户端告诉用户，不是本人加的可以马上吊销（5.3） |
| `presence` | 服务端→客户端 | `{member, online}`：成员上线或下线 |
| `position` | 双向 | 见 10.3 |
| `position_stop` | 双向 | 停止共享位置，见 10.3 |
| `ping` / `pong` | 双向 | 保活 |
| `error` | 服务端→客户端 | `{error, message}`：客户端发来的消息有问题，比如 `bad_json`；连接不断 |

### 10.3 位置共享

客户端发：

```json
{ "type": "position", "lon": 116.39, "lat": 39.91, "alt": 52.0, "accuracy": 4.5, "heading": 90, "speed": 1.2, "at": "2026-11-25T12:00:00Z", "client_now": "2026-11-25T12:00:01Z" }
```

- 坐标是 GNSS 给出的 WGS84 经纬度（EPSG:4326），和图层的坐标系无关；`alt` 是椭球高，单位米。
- 开不开位置共享是每个人自己的事，属于安全权利（4.2），任何设置都关不掉，也不能替别人打开。
- 服务端补上 `member`，并像 6.3 那样用 `client_now` 把 `at` 换算到服务端时钟（晚于服务端当前时间的按当前时间），然后转发，只发给有 `view_locations` 的在线成员，发的人自己收不到；没有这项权限的人连别人的位置都收不到。
- 成员刚得到 `view_locations` 时，服务端随 `access_changed` 之后把当前的位置（和 `hello` 里的一样）发给他。
- 关掉位置共享时，客户端发 `{ "type": "position_stop" }`。服务端立即删掉他缓存的位置，并把 `{ "type": "position_stop", "member": … }` 转发给有 `view_locations` 的人，对方从地图上去掉他。断线超过 15 分钟的，缓存的位置也会过期。
- 每个成员每秒最多一条，多出来的直接丢掉；坐标超出范围的也丢掉。
- 位置只在服务端内存里放一会儿，不写进数据，服务端重启就没了。要长期保存，客户端把轨迹作为行提交。

### 10.4 权限变化后

成员的权限变了以后，他能看到的图层和行（`view_layer`、`view_rows`）可能跟着变，而按 `since` 增量拉取不会带回原来就有、只是之前看不到的行。所以收到 `access_changed` 后，或者重连时发现 `hello` 里的 `access_version` 和本地保存的不同，客户端：

1. 重新读取自己的权限。
2. 删掉本地已经看不到的行和附件行：看不到的图层上、以及 `view_rows` 变成 `own` 的图层上，别人建的。其中还有待上传的修改，按 4.6 标为"未能提交"，不删。成员自己建的行留在手机上，看不到了的图层上的也一样。只删本地的，不发删除。
3. 对新看到的图层、`view_rows` 变成 `all` 的图层，带上 `layers` 参数从 `since=0` 补拉（8.2），直到 `more` 为 `false`；平时的增量拉取照旧用原来的 `since`。
   `keep_rows` 变了的，按 4.9 收起或取回：放宽了的，同样从 `since=0` 补拉。
4. 都做完后，保存新的 `access_version`。中途断了，下次连上还会再做一遍。

## 11. 聊天

工作区里的聊天：频道、私信和消息，见 [ADR 0022](../../docs/adr/0022-chat.md)。服务端声明能力 `chat`（3.3）才有这一节。下面的路径同第 5 节，省略了前缀 `/api/v1/workspaces/{ws}`。

### 11.1 频道

- **大厅**：每个工作区建好就有一个大厅，`id` 为 `lobby`，名称"大厅"，所有成员都能看、能说。不能删除；有 `manage_channels` 的人可以改名。
- **频道** `{id, kind, name, view_roles, send_roles, version}`：
  - `kind`：`channel` 是频道，`dm` 是私信（11.2）。
  - `view_roles`：谁能看，身份 ID 的列表；`null` 表示全体。
  - `send_roles`：谁能说；`null` 表示能看的人都能说；空列表 `[]` 表示只有组长能说，就是公告频道。
  - 成员有列表里的任一身份就算有。基础身份 `member` 列进去，等于全体。
  - 组长看得到、能说所有频道；私信不在此列（11.2）。
  - 发言还要有 `send_messages`（4.2）。
- `GET /channels`：我能看的频道和我的私信，`[{id, kind, name, member, can_send, last_seq, read_seq, unread, view_roles, send_roles, version}]`。
  - `member` 只在私信里有，是对方的成员 ID；`name` 只在频道里有。
  - `can_send`：我现在能不能在这里发消息。
  - `last_seq` 是这里最新一条消息的序号；`read_seq` 是我读到的序号（11.5）；`unread` 是 `read_seq` 之后别人发的、没删的消息条数。
  - `view_roles`、`send_roles` 只给有 `manage_channels` 的人。
- `POST /channels` `{id, name, view_roles?, send_roles?}`：建频道，要 `manage_channels`。
  - `id` 是客户端生成的 UUID；同一个 `id` 重发，返回原来的频道。
  - 名字 1 到 32 个字，同一工作区里不能重名（去掉首尾空格，不分大小写），重名返回 `409 name_taken`。
  - 列表里有不存在的身份返回 `400 invalid`。
- `PATCH /channels/{id}` `{name?, view_roles?, send_roles?, base_version}`：改频道，要 `manage_channels`。
  - `base_version` 和当前的 `version` 不同时，返回 `409 stale`，带上当前的频道。
  - 大厅只能改名。
- `DELETE /channels/{id}`：删除频道和它的全部消息，要 `manage_channels`。大厅和私信不能删（`400 invalid`）。
- 删除身份（5.4）时，各频道列表里的这个身份一并去掉。
- 频道建了、改了、删了，服务端在实时通道发 `channels_changed`（11.7）。

### 11.2 私信

- 两个成员之间的私信是一个 `kind` 为 `dm` 的频道，只有这两个人看得到。频道设置、`manage_channels` 都不管私信，组长也看不到别人的私信。
- `POST /dms` `{member}`：我和 `member` 的私信，没有就建，有了就返回原来的；两人之间只有一个。不能和自己私信（`400 invalid`），`member` 不是成员返回 `404 not_found`。
- 工作区设置 `member_dms`（5.1）为 `false` 时，组员之间不能私信：私信的一方必须是组长，或者有 `manage_members` 的人，否则建私信、在私信里发消息都返回 `403 forbidden`。已有的私信照样能看。
- 一方离开或被移出工作区后，私信留给另一方，只能看，不能再发（`can_send` 为 `false`）。
- 在私信里发消息也要 `send_messages`。

### 11.3 消息

消息：

```json
{ "id": "6f1c…", "seq": 128, "channel": "lobby", "author": "m2", "at": "2026-11-29T08:00:00Z",
  "text": "D012 这里有个断层，@m3 过来看看", "mentions": ["m3"],
  "files": [ { "sha256": "9f86…", "type": "audio/mp4", "size": 48213, "name": "语音.m4a", "duration_ms": 6400 } ],
  "ref": { "kind": "feature", "layer": "4f0e…", "row": "8d3c…" },
  "reply_to": "2b7a…", "edited_at": null,
  "reactions": { "👍": ["m1", "m3"] } }
```

- `id` 是客户端生成的 UUID；`seq` 是服务端给的序号，整个工作区的消息共用一个递增序号；`at` 是服务端收到的时间。
- `text`：最多 2000 个字。`mentions` 是消息里 @ 到的成员 ID，都要是看得到这个频道的成员（私信里只能是对方），否则 `400 invalid`。
- `files`：最多 9 个，每个 `{sha256, type, size, name, thumb?, duration_ms?}`，文件先按 9.2 传完（11.4）；`type`、`size` 要和上传时的一样，否则 `400 invalid`。
  - 图片、视频带缩略图的，`thumb` 写缩略图的哈希。
  - **语音**：`type` 为 `audio/mp4`，带 `duration_ms`，最长 2 分钟（120000），超过返回 `400 invalid`。
- `ref`：消息里的位置或要素，`{kind: "place", lon, lat}`（WGS84 经纬度），或 `{kind: "feature", layer, row}`。
  - 看的人看不到那一行时（`view_layer`、`view_rows`，4.4），服务端给他的只有 `{kind: "feature", hidden: true}`。
- `reply_to`：回复的是同一个频道里的哪一条。
- `text`、`files`、`ref` 至少要有一样。
- 删除了的消息只留 `id`、`seq`、`channel`、`author`、`at` 和 `deleted: true`。
- `reactions`：表情回应，每个表情后面是回应的成员。表情只限 👍 ✅ ❓ ❤️。
- `call`：只有紧急求助、点名、外出报备有，见 11.6。

接口：

- `GET /channels/{id}/messages?before=<seq>&after=<seq>&limit=50`：`{messages, more}`，按 `seq` 升序。
  - 带 `before` 取它前面最近的一页，往上翻；带 `after` 取它后面的，补上新的；都不带取最新的一页。
  - `limit` 默认 50，最多 200。`more` 为 `true` 表示这个方向还有。
  - 看不到这个频道返回 `404 not_found`。
- `POST /channels/{id}/messages` `{id, text?, mentions?, files?, ref?, reply_to?}`：发消息，返回这条消息，`201`。
  - 同一个 `id` 重发，返回原来那条，`200`。没信号时排队的消息靠这一点不会重复。
  - 要能看、能说这个频道（11.1、11.2），否则 `403 forbidden`；工作区已归档返回 `409 archived`。
  - 文件还没传完返回 `409 not_uploaded`，带上 `sha256`。
  - 只能带自己传上来的文件，或者自己本来就能下载的文件（9.2、11.4）；别的返回 `403 forbidden`。知道一个文件的哈希，不等于能把它发出去。
- `PATCH /channels/{id}/messages/{message}` `{text}`：改文字，只有作者能改（`403 forbidden`），而且要在发出后 5 分钟内，超过返回 `409 too_late`。服务端记下 `edited_at`。
- `DELETE /channels/{id}/messages/{message}`：作者随时能删；有 `delete_messages` 的人能删频道里别人的；私信里只有作者能删。
- `PUT /channels/{id}/messages/{message}/reactions/{emoji}`：加上我的表情回应；`DELETE` 同一路径去掉。`emoji` 按 URL 编码；不在那几个里返回 `400 invalid`。要能看这个频道。

### 11.4 文件

- 开始上传（9.2）也给有 `send_messages` 的人用：发消息带的图片、视频、语音和文件，和附件走同一套上传，同样按哈希只存一份。
- 下载（9.2）：请求人能看到的消息里引用了这个文件，也能下载。删除了的消息不再算。

### 11.5 已读

- `PUT /channels/{id}/read` `{seq}`：我在这个频道读到了 `seq`。只往前不往后，小于已记下的不变；超过这里最新一条的，按最新一条记。
- 已读位置存在服务端，换手机、用网页端都接得上。`GET /channels` 里的 `read_seq`、`unread` 由它算出。

### 11.6 点名、求助、外出报备

紧急求助、点名、外出报备是大厅里的特殊消息（[ADR 0022](../../docs/adr/0022-chat.md)）：发起时在大厅里多一条消息，谁回应了、结束了没有，都记在这条消息的 `call` 里。服务端声明能力 `calls`（3.3）才有这一节。规则从 v0 第 8 节来，不同的地方是：回应不再各占一条消息，发起后要由人结束。

**这是安全权利（4.2）**：求助、回应、报外出和返回，每个成员都能做，只读的、没有 `send_messages` 的、大厅设成只有组长能说的，也一样。只有发起点名要 `start_rollcall`。工作区已归档时都返回 `409 archived`。

`call` 是第 11.3 节的消息多出来的一项：

```json
{ "id": "77aa…", "seq": 131, "channel": "lobby", "author": "m2", "at": "2026-12-24T08:00:05Z",
  "text": "脚崴了，走不了", "ref": { "kind": "place", "lon": 116.3912, "lat": 39.9071 },
  "edited_at": null, "reactions": {},
  "call": { "kind": "help", "at": "2026-12-24T07:41:30Z", "due": null, "late_at": null,
            "ended_at": null, "ended_by": null,
            "place": { "lon": 116.3912, "lat": 39.9071, "accuracy": 8, "at": "2026-12-24T07:41:28Z" },
            "answers": [ { "member": "m1", "state": "coming", "at": "2026-12-24T08:01:10Z", "text": "二十分钟到" },
                         { "member": "m3", "state": "seen", "at": "2026-12-24T08:00:20Z" } ] } }
```

- `kind`：`help` 紧急求助、`rollcall` 点名、`outing` 外出报备。以后可能有别的，不认识的当普通消息显示。
- `at`：在手机上发起的时间（按 6.3 换算到服务端时钟），没信号时可能比消息的 `at` 早很多。
- `due`：点名是"几点前回"，外出是"几点回来"；求助没有，是 `null`。
- `late_at`：过了 `due` 还没结束，服务端提醒全组的时间；没提醒过是 `null`。
- `ended_at`、`ended_by`：结束的时间和结束它的人。求助结束是脱险了，外出结束是平安回来了，点名结束是不用再回了。
- `place`：发起的人在哪，WGS84 经纬度，没有定位时是 `null`；`accuracy` 是精度（米），`at` 是定到这个位置的时间，两项都可以没有。服务端同时把它写进消息的 `ref`，不认识 `call` 的客户端也能在地图上看。
- `answers`：每个回应过的人一项，按时间升序；`text`、`place` 可以没有。外出没有回应，是空列表。
- `waiting`：只有点名有，还没回的成员 ID：点名时已经在工作区、现在还在的人，发起的人除外。由服务端算，免得各端算得不一样。
- 点名回应里的 `place`，只给回应的人自己、发起的人、组长和有 `view_locations` 的人；求助的位置、外出的出发位置，全组都看得到。

**接口**（都返回那条消息，已按请求人处理）：

- `POST /calls` `{id, kind, text?, due?, place?, at?, client_now?}`：发起，`201`；同一个 `id` 重发返回原来的，`200`，所以没信号时可以一直重试。
  - `text` 最多 2000 个字，可以为空：求助不能因为没写字就发不出去。客户端最好填上一句，旧的客户端只显示 `text`。
  - `due`：点名和外出必须有，在服务端当前时间前后 7 天之内，截到整秒，否则 `400 invalid`；求助不能有。没信号时写下的外出，可能过了时间才传到，这时服务端马上当作超时。
  - `place`、`due` 不对的返回 `400 invalid`。求助的客户端遇到位置不对时，应去掉 `place` 再发，不要卡住。
- `PUT /calls/{id}/place` `{lon, lat, accuracy?, at?, client_now?}`：求助的人更新自己的位置，只有本人能更新自己的求助（`403 forbidden`）；不是求助返回 `400 invalid`。发出去时还没有定位的，定到了再补；人动了也再报。`at` 比已经记下的早，或者已经结束了，不采用，原样返回。
- `PUT /calls/{id}/answer` `{state, text?, place?, at?, client_now?}`：我的回应，每人一项，后来的换掉以前的。
  - 求助：`seen` 看到了、`coming` 正在过去、`cannot` 去不了。`seen` 不盖掉另外两个。求助的人自己不用回（`400 invalid`）；结束以后来的不记，原样返回。
  - 点名：`here` 我在。过了时间、结束了以后来的也记：组长还是要知道人在。
  - 外出没有回应，返回 `400 invalid`。
  - `at`、`client_now` 同 14.3：比已经记下的早 1 分钟以上的不采用。
- `POST /calls/{id}/end` `{at?, client_now?}`：结束。求助由求助的人或组长，点名由发起的人或组长，外出由本人（报平安）或组长（替没带手机的人）；别人 `403 forbidden`。已经结束的原样返回。
- `GET /calls`：`{calls}`，没结束的全部，加上 24 小时内结束的，按 `seq` 从新到旧。更早的在大厅的消息里翻。
- `GET /calls/{id}`：一个；不是这种消息返回 `404 not_found`。

**超时**：没结束的点名和外出过了 `due`，服务端记下 `late_at`，用实时通道的 `call_due`（11.7）告诉全组，每个最多一次；服务端停了再起来也补上。外出超时要全组都看到；点名到时间，客户端列出 `waiting`。

**删除**：没结束的不能删（11.3 的 `DELETE` 返回 `409 open_call`），先结束：不然有 `delete_messages` 的人能把别人的求助删掉。结束了的按 11.3 删。

**客户端**：

- 收到别人没结束的求助（实时通道的 `message`，或者连上时读 `GET /calls`），要盖住屏幕提醒并出声，写明是谁、多远、多久以前，能一下找到在地图上的位置；显示过就回 `seen`，让求助的人知道有人看到了。
- 自己的求助没发出去之前一直重试，并且一直显示还没发出去，不能看起来像发出去了。
- 还没发出去的外出就报了返回，两条都丢掉，不用发。
- 连上、断了重连时、收到 `access_changed` 时，读一次 `GET /calls`：错过的 `message_changed` 不会再发。

### 11.7 实时通道里的聊天

第 10 节的实时通道再加这几种消息：

| `type` | 方向 | 内容 |
|---|---|---|
| `message` | 服务端→客户端 | `{channel, message}`：新消息。只发给能看这个频道的在线成员，私信只发给那两个人；发的人自己的其他设备也收到。`ref` 已按收的人处理（11.3） |
| `message_changed` | 服务端→客户端 | `{channel, message}`：消息改了、删了，或者表情回应变了 |
| `channels_changed` | 服务端→客户端 | 频道建了、改了、删了，或者有了新私信；客户端重新读 `GET /channels` |
| `call_due` | 服务端→客户端 | `{channel, message}`：点名到时间了，或者外出的人过了时间还没报平安（11.6），发给全组。求助、回应、结束用上面的 `message` 和 `message_changed` |

不在线时错过的，下次读 `GET /channels` 比较 `last_seq`，再用 `after` 补上。收到 `access_changed`（10.4）时也要重新读 `GET /channels`：身份变了，能看的频道跟着变。被 @、收到私信时的推送提醒，以后和推送一起写。

## 12. 网页端

服务端自带的网页指挥台（[ADR 0020](../../docs/adr/0020-web-console.md)）也是一个客户端：走同样的接口、同样的权限，只是登录和令牌的存放不同。服务端声明能力 `web` 才有这一节。

### 12.1 在电脑上登录

网页不输密码，由已经在工作区里的手机替它登录，等于给这个成员添一台设备（和转移码一样，5.3）。

1. **网页要一个登录码**：`POST /api/v1/web/logins` `{device}`，不要令牌。
   - `device` 是给人看的设备名，比如"Windows · Chrome"，1 到 64 个字。
   - 返回 `{id, code, expires_at}`：`code` 是 8 位登录码，用的字符和邀请码一样，不区分大小写；`id` 是 32 位十六进制的随机串，只有这个网页知道，用来等结果。
   - 5 分钟内有效，只能用一次。和建工作区、加入一样按来源地址限流（`429 rate_limited`）。
   - 网页同时显示登录码和二维码，二维码的内容是 `geocrew://web-login?server=<URL 编码的根地址>&code=<登录码>`。
2. **手机确认**：`POST /web-logins` `{code}`，带手机自己的令牌，路径前缀同第 5 节。
   - 给请求人添一台新设备，名字是网页报的 `device`，返回 `{device: {id, device, created_at}}`。
   - 登录码不对、过期或用过了，返回 `404 bad_code`。
   - 记进操作日志（`web_login`），并通知这个成员的其他设备（10.2 的 `device_added`）。
   - 手机上确认前要让用户看清设备名，确认的就是"让这台电脑用我的身份"：先用 `GET /web-logins/{code}` 读出 `{device, expires_at}`，不改变什么；码不对、过期或用过了，同样返回 `404 bad_code`。
3. **网页取结果**：`POST /api/v1/web/logins/{id}/claim`，不要令牌。
   - 手机还没确认，返回 `202` `{status: "waiting"}`，网页隔 2 秒再问；过期返回 `404 not_found`。
   - 确认了，返回 `200` `{workspace, member}`，同时设好会话 Cookie（12.2）。只能取一次。

### 12.2 会话 Cookie

- 网页的令牌放在 Cookie `geocrew_session` 里：`HttpOnly`、`SameSite=Strict`、`Path=/`，服务端用 HTTPS 时加 `Secure`。页面脚本读不到令牌。
- 之后网页的请求不带 `Authorization`，服务端从这个 Cookie 认人，和带令牌一样（3.4）。两者都有时以 `Authorization` 为准。
- **防跨站**：
  - 用 Cookie 认人的请求，`GET` 和 `HEAD` 以外的都要带请求头 `X-GeoCrew-Web: 1`，否则 `403 forbidden`。
  - 用 Cookie 连实时通道（10.1）的，请求头 `Origin` 里的主机（带端口）要和请求头 `Host` 一致，否则拒绝升级（`403`）。服务端在反向代理后面时，代理要原样转发 `Host`。
- `GET /api/v1/web/session`：当前会话是谁，`{workspace, member, nickname}`；没登录返回 `401 unauthorized`。
- `POST /api/v1/web/logout`：吊销这台设备（5.3）并清掉 Cookie，返回 `204`。也可以在手机上照常吊销。
- 网页端的设备和其他设备一样出现在设备列表里，可以单独吊销。

### 12.3 不留在电脑上

- `/api/v1/` 下的回应都带 `Cache-Control: no-store`：在线工程（[ADR 0018](../../docs/adr/0018-online-projects.md)）和"不留"的数据（4.9）不能进浏览器的缓存。
- 网页不用浏览器的本地数据库存工作区的数据，每次打开都从服务端读。

## 13. 团队的 AI 模型服务

团队可以在服务端放一个共享的模型服务，组员的 AI 助手经服务端去问它（[ADR 0011](../../docs/adr/0011-ai.md)）。Key 只存在服务端，不下发到手机；每人每月有额度。服务端声明能力 `ai` 才有这一节。下面的路径同第 5 节，省略了前缀 `/api/v1/workspaces/{ws}`。

### 13.1 设置

- 只有组长能设：设置决定组员说的话发给谁，有 `manage_workspace` 也不行。
- `PUT /ai` `{enabled, base_url, model, key?, monthly_tokens, max_tokens?}`：
  - `base_url`：兼容 OpenAI 接口的服务地址，到 `/v1` 这一级，比如 `https://api.example.com/v1`。服务端问的是 `<base_url>/chat/completions`。
  - `key`：服务的 Key。不写就保留原来的，空字符串清掉。
  - `monthly_tokens`：每人每月最多用多少 token，`null` 表示不限。
  - `max_tokens`：一次回答最多多少 token，默认 1024，最多 8192。
  - 地址的限制见 13.4；不合要求、`model` 为空、开启时没有 Key，都返回 `400 invalid`。
  - 返回和 `GET /ai` 一样的内容。记进操作日志（`ai_settings`，带服务的主机名和模型，不带 Key）。
- `PUT /ai/quotas/{member}` `{monthly_tokens}`：给某个成员单独定额度，`null` 表示跟着 `monthly_tokens`，`0` 表示这个人不能用。只有组长能设，记进操作日志（`ai_quota`）。
- `GET /ai`：所有成员都能读，`{enabled, host, model, monthly_tokens, used, logging}`：
  - `host` 是服务的主机名：手机第一次用前要告诉用户，说的话会经团队的服务器发到这里（ADR 0011，境外时数据出境）。
  - `monthly_tokens` 是请求人自己的额度，`used` 是请求人本月用了多少 `{month, requests, tokens}`，`month` 形如 `2026-11`，按服务端的时间（UTC）。
  - `logging` 是 13.3 的对话记录 `{enabled, days, since}`，所有人都看得到：开着时，手机的助手上要一直显示组长能看到对话。
  - 组长看到的还有 `base_url`、`key_set`（有没有设 Key，Key 本身谁也读不到）、`max_tokens`、`team_monthly_tokens`（全组的默认额度，和组长自己的 `monthly_tokens` 可能不同）和 `members: [{member, monthly_tokens, requests, tokens}]`，即每个成员本月的用量和单独的额度。

### 13.2 问模型

- `POST /ai/chat/completions`：请求体和 OpenAI 的 chat completions 一样，服务端只转发 `messages`、`tools`、`tool_choice`、`max_tokens`、`temperature`、`top_p`，`model` 和 Key 由服务端填，`max_tokens` 不超过 13.1 的上限，不支持 `stream`。
  - 成功时原样返回服务的回答（`200`）。
  - 没开、没设好：`409 ai_off`；工作区已归档：`409 archived`。
  - 请求人本月用量已到额度：`429 quota_exceeded`。
  - 服务出错、超时、回答不对：`502 upstream`，`message` 里带服务的状态码，不带 Key。
  - 请求体超过 1 MB 返回 `413 too_large`；服务等 120 秒没回答算出错。
- 成功的回答里有 `usage` 时，把 `prompt_tokens` 和 `completion_tokens` 加进请求人本月的用量；请求次数加 1。没有 `usage` 时只记次数。
- 额度在问之前查：用量没到额度就放行，所以最后一次可能超出一点。

### 13.3 记什么

- 服务端总是记用量：每人每月的请求次数和 token 数。
- 默认不记说了什么、模型回答了什么。组长可以开对话记录（ADR 0011）：
  - `PUT /ai/logging` `{enabled, days}`：只有组长能设。`days` 是保留几天，1 到 30，默认 7，超出范围返回 `400 invalid`；工作区已归档返回 `409 archived`；记进操作日志（`ai_logging`）。返回和 `GET /ai` 一样的内容。
  - 开着时，13.2 每次成功的问答记一条：谁问的、什么时候、发去的 `messages`（和 `tools` 的名字）、模型的回答。没开时问的不补记。
  - 每次回答都带响应头 `X-GeoCrew-AI-Logged: 1`（记了）或 `0`（没记）。手机没收到实时通知时也靠它知道：看到 `1` 而助手上还没显示提示，就先重新读 `GET /ai`、告诉用户。
  - 开、关、改了保留天数，服务端在实时通道（第 10 节）给全组发 `ai_changed`（服务端→客户端，客户端重新读 `GET /ai`）；手机收到后告诉用户，以后用助手时一直显示提示。`since` 是这次从关到开的时间，只改天数不变，关着时为 `null`。
  - 关掉时已经记下的全部删掉；超过保留天数的，服务端至少每小时删一次。
  - `GET /ai/logs?member=&before=&limit=`：只有组长能读，按时间从新到旧，`[{id, member, at, request, reply}]`，`limit` 默认 50、最多 200；`before` 是上一页最后一条的 `id`，找不到（已删掉）时返回空列表；`limit` 超出范围返回 `400 invalid`。
  - 组员不能读别人的记录，也不能读自己的（手机上本来就有）。

### 13.4 地址的限制

- `base_url` 必须是 `https://`；连接时检查服务的地址，本机、私有地址（RFC 1918、RFC 4193）、链路本地地址和运营商共享地址（100.64.0.0/10）一律不连，免得组长借服务端去访问服务端所在的内网。
- 不跟随重定向。
- 运维可以用参数 `-ai-allow-private` 放开：这时也允许 `http://` 和上面这些地址，比如局域网里自己跑的模型（[ADR 0021](../../docs/adr/0021-lan-workspaces.md)）。

## 14. 任务

有 `assign_tasks`（4.2）的人在地图上选一个地方或者一个要素，派给一个或几个成员；被派的人回报做到哪了（[ADR 0020](../../docs/adr/0020-web-console.md) 第 3 节）。服务端声明能力 `tasks`（3.3）才有这一节。下面的路径同第 5 节，省略了前缀 `/api/v1/workspaces/{ws}`。

任务是单独的一种东西：不是图层里的行，不进图层和字段，不随第 8 节的拉取返回，导出图层时也不带。

### 14.1 任务

```json
{ "id": "0b9d…", "seq": 41, "version": 2,
  "by": "m1", "at": "2026-12-24T01:00:00Z", "edited_at": "2026-12-24T02:00:00Z",
  "text": "把这条断层往北追到沟口，拍两张照片", "due": "2026-12-24T09:00:00Z",
  "geometry": { "type": "Point", "coordinates": [116.391, 39.907] },
  "ref": { "kind": "feature", "layer": "4f0e…", "row": "8d3c…" },
  "cancelled_at": null, "can_edit": false,
  "assignees": [
    { "member": "m2", "state": "done", "at": "2026-12-24T05:12:00Z",
      "note": "沟口被滑坡盖住了，追到桥边", "files": [ { "sha256": "9f86…", "type": "image/jpeg", "size": 482133, "name": "1.jpg", "thumb": "2c26…" } ] },
    { "member": "m3", "state": "sent", "at": null }
  ] }
```

- `id` 是客户端生成的 UUID。`seq` 是服务端给的序号，整个工作区的任务共用一个递增序号，任务有任何变化（包括有人回报）就换成新的。`version` 从 1 开始，改任务（14.2）才加 1，回报不加。
- `text`：要做什么，1 到 2000 个字。`due`：截止时间，没有就是 `null`。过了截止时间服务端不做什么，由客户端标出来。
- `geometry`：在哪，GeoJSON 几何对象，**一律是 WGS84 经纬度**（和 10.3 的位置一样，不是图层的坐标系）。`Point`、`LineString`、`Polygon` 和它们的 `Multi…`；要素没有几何时为 `null`，只有带 `ref` 的才可以是 `null`。
- `ref`：派的是哪个要素，写法同 11.3；只是地图上的一个地方时为 `null`。`geometry` 是派的时候要素的样子，要素后来改了不跟着变。
- `state`：每个被派的人做到哪了，`sent` 派给他了（还没看到）、`seen` 看到了、`doing` 正在做、`done` 做完了。`at` 是他最后一次回报的时间，`note`、`files` 是他回报时写的话和带的文件。
- `cancelled_at`：取消的时间，没取消是 `null`。
- `can_edit`：请求人能不能改、取消这个任务（14.2）。

**谁看得到**：

- 派的人、被派的人，以及能改这个任务的人（14.2）。别人读不到，也不知道有这个任务（`404 not_found`）。
- 被派的人看得到这个任务还派给了谁、各做到哪了（`state`、`at`），但别人的 `note` 和 `files` 不给他；派的人和能改的人都看得到。
- 被派的人后来看不到 `ref` 里的那一行了（4.4），给他的 `ref` 是 `{kind: "feature", hidden: true}`，`geometry` 是 `null`。

### 14.2 派、改、取消

- `POST /tasks` `{id, text, due?, geometry, ref?, assignees}`：派一个任务，返回这个任务，`201`；要 `assign_tasks`。
  - 同一个 `id` 重发，返回原来的任务，`200`。
  - `assignees` 是成员 ID 的列表，1 到 100 个，可以有自己；里面有不是成员的返回 `400 invalid`。
  - `ref` 里的行服务端还没有，或者请求人自己看不到，返回 `409 unknown_row`：先把要素同步上去再派。
  - 被派的人里有看不到这一行的（4.4），返回 `409 cannot_see`，`members` 写明是哪几个：派给他，他也不知道去哪。
  - 工作区已归档返回 `409 archived`。
- `PATCH /tasks/{id}` `{text?, due?, geometry?, ref?, assignees?, cancelled?, base_version}`：改任务、取消（`cancelled: true`）、取消了再恢复（`false`）。返回这个任务。
  - 能改的是：组长；派的人自己；有 `assign_tasks`、而且级别（4.5）比派的人高的人。派的人和级别高的人都要还有 `assign_tasks`，否则 `403 forbidden`。
  - `base_version` 和当前的 `version` 不同时返回 `409 stale`，带上当前的 `task`。
  - `due: null` 去掉截止时间。`geometry` 和 `ref` 一起换：带了 `geometry` 没带 `ref`，就不再指着要素；只带 `ref` 返回 `400 invalid`。
  - `assignees` 是新的完整列表。留下的人的回报照旧；去掉的人不再看得到这个任务，他以前的回报服务端留着，再派给他时接着用。
  - `text`、`due`、`geometry` 变了，状态是 `seen` 的人变回 `sent`：改过的他还没看到。`doing`、`done` 的不动。

### 14.3 回报

- `PUT /tasks/{id}/report` `{state, note?, files?, at?, client_now?}`：我做到哪了，只有被派的人能报，返回这个任务。
  - `state` 是 `seen`、`doing` 或 `done`。`seen` 只在还是 `sent` 时有用，已经更往前的不变；`doing`、`done` 可以来回改，点错了"做完了"能改回来。
  - `note` 最多 2000 个字，`files` 最多 9 个，写法和检查同 11.3 的消息（`400 invalid`、`409 not_uploaded`、`403 forbidden`）。每次回报带完整的 `note` 和 `files`，不带就是没有；`seen` 不能带。
  - `at` 是在手机上点的时间，`client_now` 是发请求时手机的时间，按 6.3 换算到服务端时钟；不带就用收到的时间。比已经记下的回报早 1 分钟以上的不采用，原样返回任务：没信号时排队的回报，不会盖掉后来在别的设备上报的。
  - 任务取消以后也收：没信号时做完的，组长还是要知道。已经不派给我了返回 `404 not_found`；工作区已归档返回 `409 archived`。
  - 照片多、信号差时，客户端可以先不带 `files` 报一次，传完再用同一个 `at` 带上 `files` 报一次。
- 回报带的文件和消息带的一样上传、只存一份；看得到这条回报的 `files` 的人能下载。

### 14.4 读任务

- `GET /tasks?after=<seq>&limit=200`：`{tasks, gone, seq, more}`，按 `seq` 升序。
  - `after` 是上次得到的 `seq`，不带就从头读。`limit` 默认 200，最多 500。
  - `tasks` 是这之后变过、我看得到的任务；`gone` 是这之后变过、以前派给过我而现在看不到了的任务的 `id`，客户端把它们去掉。取消了的任务还在 `tasks` 里。
  - `seq` 是下次的 `after`；`more` 为 `true` 时接着读。
- `GET /tasks/{id}`：一个任务。
- 实时通道（第 10 节）加一种消息 `tasks_changed` `{seq}`（服务端→客户端），发给这次变化涉及到的在线成员：客户端用 `after` 读一次。连上、断了重连时也读一次。
- 收到 `access_changed`（10.4）时从头读一遍，不在里面的去掉：身份变了，看得到的任务跟着变。

## 15. 审核

有 `review`（4.2）的人把采来的要素一条条标成"通过"，或者退回去、写上原因；采的人照着改过以后自动变回待审（[ADR 0020](../../docs/adr/0020-web-console.md) 第 3 节）。服务端声明能力 `review`（3.3）才有这一节。下面的路径同第 5 节，省略了前缀 `/api/v1/workspaces/{ws}`。

审核状态是同勘自己的标记：不是图层里的字段，不随第 8 节的拉取返回，不进属性表，导出图层时也不带。审核不锁数据：通过了的照样能改，改了就变回待审。

### 15.1 审核记录

```json
{ "layer": "4f0e…", "row": "8d3c…", "owner": "m2", "seq": 12, "state": "returned",
  "verdict": { "state": "returned", "note": "缺产状，补量一个", "by": "m1", "at": "2026-12-24T03:00:00Z" } }
```

- `owner` 是采这一行的成员（8.2）：手机没打开工程、手上没有这一行时，也认得出退回的是不是自己采的。
- `state` 是现在的状态：`pending` 待审、`passed` 通过、`returned` 退回。
- `verdict` 是最近一次审的结果：谁、什么时候、标成什么、写了什么。改过以后 `state` 变回 `pending`，`verdict` 留着，再审的人看得到上次为什么退回；从来没审过、或者审的人自己收回了，是 `null`。
- `seq` 是服务端给的序号，整个工作区的审核记录共用一个递增序号，状态一变就换成新的。
- **没有记录的行就是待审**：服务端不给每一行都建记录，客户端自己把要审核的图层里没有记录的行当作待审。
- 哪些图层要审核由组长开（15.2）。没开审核的图层，记录留着、照样返回，客户端不显示；再打开时接着用。

**谁看得到**：看得到那一行（4.4）的人都看得到它的审核记录。

**什么时候变回待审**：`passed`、`returned` 的行，服务端收下（`applied`）对这一行的修改、删除、恢复，或者收下对挂在它上面的附件行（9.1）的新建、修改、删除，`state` 就变成 `pending`。不管是谁改的，审的人自己改了也一样。只是冲突标为已处理（8.3 的 `kept`）不算改。

### 15.2 要审核的图层

- `PUT /reviews/layers/{layer}` `{on}`：打开（`true`）或关掉（`false`）一个图层的审核，只有组长能做（`403 forbidden`）。返回 `{layers}`，现在要审核的图层。没有这个图层，或者它已删除，返回 `404 not_found`；工作区已归档返回 `409 archived`。

### 15.3 审

- `POST /reviews` `{state, note?, base_seq, rows}`：把几行标成 `state`，要 `review`，否则 `403 forbidden`。
  - `state` 是 `passed`、`returned`，或者 `pending`：收回刚才标的，`verdict` 变回 `null`。
  - `note` 最多 2000 个字；`returned` 必须写，不写返回 `400 invalid`；`pending` 不能带。
  - `rows` 是 `[{layer, row}]`，1 到 200 个，不能重复。
  - `base_seq` 是审的人拉取到了哪里（8.2 的 `seq`）。在这之后这一行或者它的附件又变过，说明审的不是现在的样子，这一行不收（`changed`），客户端拉取一次再审。
  - 返回 `{reviews, refused, seq}`：`reviews` 是标上了的记录；`refused` 是没收的 `[{layer, row, error}]`，一行不行不影响别的行。`error` 是 `unknown_row`（没有这一行、已删除，或者请求人看不到）、`not_reviewed`（图层没开审核）、`changed`。`seq` 是最新的审核序号，不能当作 15.4 的 `after`：这中间可能有别人的审核还没读到。
  - 已经是这个状态、`note` 也一样时，什么都不变，照样在 `reviews` 里：重发是安全的。
  - 自己采的也能自己审：小队伍里组长也采数据。
  - 工作区已归档返回 `409 archived`。

### 15.4 读审核记录

- `GET /reviews?after=<seq>&limit=500`：`{layers, reviews, seq, more}`，按 `seq` 升序。
  - `layers` 是现在要审核、请求人看得到的图层，每页都是完整的一份。
  - `reviews` 是 `after` 之后变过、请求人看得到的记录。`after` 是上次得到的 `seq`，不带就从头读。`limit` 默认 500，最多 1000。
  - `seq` 是下次的 `after`；`more` 为 `true` 时接着读。
- 实时通道（第 10 节）加一种消息 `reviews_changed` `{seq}`（服务端→客户端），发给所有在线成员：有记录变了，或者要审核的图层变了，客户端用 `after` 读一次。连上、断了重连时也读一次。
- 收到 `access_changed`（10.4）时从头读一遍：看得到的行跟着变。

## 16. 统计

每人每天采了几条、每个图层和类别各有几条、线走了多长。服务端声明能力 `stats`（3.3）才有这一节。只算请求人看得到的（和 8.2 拉取的一样）：看不到的图层不出现，`view_rows` 为 `own` 的图层只有自己采的；删除了的行、附件行不算。

```
GET /api/v1/workspaces/{ws}/stats?tz=Asia/Shanghai&from=2026-12-01&to=2026-12-24
```

```json
{ "tz": "Asia/Shanghai",
  "cells": [ { "day": "2026-12-24", "member": "m2", "layer": "4f0e…", "rows": 12 },
             { "day": "2026-12-24", "member": "m2", "layer": "77aa…", "rows": 2, "metres": 8421.7 } ],
  "unmeasured": 0 }
```

- `cells`：每个成员每天在每个图层上一格，没有的不列；按 `day`、`member`、`layer` 升序。要"每人每天""每个图层""每天"的，客户端自己把格子加起来，几种图的数就一定对得上。
  - `day` 按 `made_at`（8.2）在 `tz` 里是哪一天，`member` 是 `owner`。
  - `rows` 是几条。
  - `metres` 只有线图层（`LineString`、`MultiLineString`）有：这一格里各条线长度的和，单位米，是椭球面上的水平距离，不算高低。没有几何的线按 0 算。
- `unmeasured`：有几条线因为服务端不认识图层的坐标系，长度没有算进 `metres`。认识的有：WGS 84、CGCS2000、西安 80、北京 54 的经纬度，它们的高斯投影带，UTM，Web 墨卡托（EPSG:3857），以及 WKT 里写明是经纬度的，和写明单位是米的投影坐标系（这一种直接按平面坐标算，投影变形有多大就差多大）。不为 0 时要告诉用户。
- `tz`：时区名（IANA，如 `Asia/Shanghai`），或者固定的差（`+08:00`）。不带按 UTC。
- `from`、`to`：从哪天到哪天，两头都算，都可以不带。
- `layer`：只算这一个图层；没有或看不到返回 `404 not_found`。
- `layer` 加 `field`：再按这个字段的值分，每格多一个 `value`：字段的值（字符串、数字或 `true`、`false`），没填的是 `null`。空字符串算没填。
  - 不同的值超过 50 个时，只分条数最多的 50 个（一样多的按值排），其余的合成一格，写 `"other": true`、`"value": null`；回答里 `values` 是一共有多少种不同的值（没填的不算一种）。
  - 图层没有这个字段返回 `404 not_found`；`json` 类型的字段不能分，返回 `400 invalid`。
- `tz`、`from`、`to` 写得不对，只给 `field` 不给 `layer`，返回 `400 invalid`。

## 17. 桌面 GIS 直接连：OGC API – Features

QGIS、ArcGIS、GDAL 这些桌面软件用标准接口直接读团队的数据（[ADR 0020](../../docs/adr/0020-web-console.md) 第 4 节）。只读。服务端声明能力 `ogc`（3.3）才有这一节。

### 17.1 令牌

桌面软件不用手机的令牌：手机的令牌能改数据，丢在电脑的配置文件里不合适。每个连接用一枚单独的只读令牌，由本人建，随时能作废。

- `POST /ogc-tokens` `{name}`：建一枚，`201`，返回 `{id, name, created_at, token}`。`name` 是给人看的，比如"办公室的 QGIS"，1 到 64 个字。`token` 只在这里返回一次，服务端只存哈希。
  - 要有 `export_data`（4.2），否则 `403 forbidden`：接上桌面软件，数据就能存走。
  - 每人最多 20 枚有效的，再建返回 `409 too_many`；工作区已归档返回 `409 archived`。
- `GET /ogc-tokens`：`{tokens: [{id, name, member, created_at, last_used_at}], unread: [图层 id]}`。`tokens` 是没作废的，先建的在前，每个人看到自己的，组长看到全组的；`last_used_at` 是最近用它的时间，精确到分钟，没用过是 `null`。`unread` 是请求人能导出、可是桌面软件里不会出现的图层，因为服务端换算不了它的坐标系（17.4），界面上要说一声。
- `DELETE /ogc-tokens/{id}`：作废，马上生效，`204`。本人和组长可以。别人的、没有的都是 `404 not_found`。
- 令牌是 `XXXXX-XXXXX-XXXXX-XXXXX`，用的字符和邀请码一样：可能要照着手机屏幕敲进电脑，所以不分大小写，空格和 `-` 可有可无。
- 这枚令牌在 `/api/v1/` 下没有用（`401`），手机的令牌在 `/ogc` 下也没有用。成员离开或被移出，他的令牌一起失效。
- 建和作废记进操作日志：`create_ogc_token`、`revoke_ogc_token`，`target` 是令牌的 `id`，`detail` 带 `name` 和 `member`。

### 17.2 怎么连

地址是 `<根地址>/ogc`，所有团队都一样，是哪个团队看令牌。令牌放在请求头里，两种写法都行：

- `Authorization: Bearer <令牌>`；
- HTTP 基本认证，密码填令牌，用户名填什么都行。QGIS 新建连接时选「基本」就是这种。

没带令牌或令牌不对，返回 `401`，带 `WWW-Authenticate: Basic realm="GeoCrew"`。令牌不能写在地址里。

### 17.3 看得到什么

等于这个人此刻能导出的（4.9），每次请求都重新算：

- 没有 `export_data` 的，一律 `403 forbidden`（令牌是有权限时建的，后来收回了也一样）。
- `view_layer`、`view_rows` 照常；在这之上，`keep_rows` 是 `none` 的图层不出现，是 `own`、`team` 的只有自己采的行。组长是全部。
- 看不到的图层和没有的一样，`404`。条数（`numberMatched`）、范围（`extent`）、单个要素都只按看得到的行算，不会漏出别人的。
- 已归档的工作区照常能读。

### 17.4 接口

按 OGC API – Features 第 1 部分（核心，OGC 17-069r4）的 Core、GeoJSON、OpenAPI 3.0 三个一致性类，和第 2 部分（坐标系，OGC 18-058r1）。只给 JSON；可以带 `f=json`，别的格式返回 `400`。

| 路径 | 内容 |
|---|---|
| `/ogc` | 首页：各处的链接 |
| `/ogc/api` | OpenAPI 3.0 文档，按这枚令牌看得到的图层写，桌面软件从里面读每个图层能按哪些属性筛选 |
| `/ogc/conformance` | 符合哪些一致性类 |
| `/ogc/collections` | 看得到的图层，一个图层一个集合 |
| `/ogc/collections/{id}` | 一个集合。`id` 是图层的 UUID，`title` 是图层名，带范围、`crs`、`storageCrs` |
| `/ogc/collections/{id}/schema` | 这个集合的字段和类型（JSON Schema）；集合里用 `describedby` 链接指过来 |
| `/ogc/collections/{id}/items` | 要素 |
| `/ogc/collections/{id}/items/{行 id}` | 一个要素 |

- 要素的 `id` 是行的 UUID，属性名是字段名，值的类型照 7.2。另外多两个属性：`collected_by`（采的人的名字）、`collected_at`（采的时间，`made_at`，8.2，精确到毫秒）。图层自己有同名的字段时，加的这个叫 `collected_by_2`。
- 没有几何的图层也是一个集合，要素的 `geometry` 是 `null`。附件不在里面。
- **坐标系**：默认 `http://www.opengis.net/def/crs/OGC/1.3/CRS84`（经度在前）。`crs=` 可以选 CRS84、`EPSG/0/4326`、`EPSG/0/4490`、`EPSG/0/3857`，以及图层自己的坐标系（`storageCrs`，图层的 `crs` 写成 `EPSG:代码` 时才有）；图层自己的坐标系给出的是存着的原数。坐标顺序按各自的定义：4326、4490 和国内的高斯投影都是北在前。回答带 `Content-Crs` 头。
  - 高程照原样放在第三位。
  - 服务端换算不了图层的坐标系时，这个图层不列出（有一个集合读了报错，GDAL 整批复制就停下来），`/ogc` 和 `/ogc/collections` 的 `description` 里写明是哪几个。换算得了的有：WGS 84、CGCS2000、西安 80、北京 54 的经纬度和它们的高斯投影带，UTM，Web 墨卡托，香港 1980，以及 WKT 写的这几种基准上的经纬度和横轴墨卡托。
- **`items` 的参数**：
  - `limit`：一页最多几个，默认 1000，最多 10000，超过的按 10000 算。要素很大时一页会更少，跟着 `next` 走就是全部。
  - `bbox`：`西,南,东,北`（或者带高程的六个数，高程不看），`bbox-crs` 说是哪个坐标系，默认 CRS84，可以选的和 `crs` 一样，数的顺序也按那个坐标系。西大于东表示跨过 180°。给的是图形真的碰到这个框的，不是外包框碰到就算；没有几何的不给。
  - `datetime`：按 `collected_at`，一个时刻，或者 `开始/结束`，一头可以写 `..`。
  - `字段名=值`：等于这个值的，几个一起带就是都要满足。数字按数比，`boolean` 写 `true`、`false`；`json` 类型的不能筛。也能用 `collected_by`。字段名和上面这些参数重名的不能筛。
  - 不认识的参数、写错的值返回 `400 invalid`。
- **分页**：还有时带 `next` 链接，跟着它读，直到没有。按行的 UUID 排，边读边有人改也不会漏掉或重复没动过的行。第一页在没有筛选时带 `numberMatched`；每页都带 `numberReturned`。
- 回答都带 `Cache-Control: no-store`。出错时的格式同 3.2。
