# 2026-12 代码审阅记录（duet）

这份记录只读代码，没有改代码。每一条都写了会在什么情况下出错；拿不准的写在"把握"里。行号按分支 `duet/2026-12` 当时的代码。

审阅范围：

- `server/internal/store/`
- `server/internal/api/`
- 安卓 `storage` 里的 `ProjectSync.kt`、`Outbox.kt`、`SyncActions.kt`、`SharedSchema.kt`
- 安卓 `core/sync` 里的 `Merge.kt`、`Permissions.kt`、`Client.kt`

## server/internal/store/

### 1. 只改身份的图层默认覆盖时，成员的权限版本不加 1

- **位置**：`server/internal/store/sqldb/v1_roles.go:376`（`accessSignature`）、`:403`（`bumpChanged`）
- **依据**：协议 5.7："实际权限因此变了的成员，`access_version` 加 1，并收到 `access_changed`"。协议 4.4：`layer_defaults` 对所有图层都生效，没有覆盖的图层也算。
- **出错的具体场景**：
  1. `accessSignature` 只比较级别、全局权限，以及"前后两份里有覆盖的图层"上的权限。`layer_defaults` 不影响全局权限，只在算某个图层时起作用。
  2. 工作区里一个图层覆盖都没有。组长把身份"只读"的 `layer_defaults` 改成 `{edit_rows: "none"}`。
  3. 前后两份签名一样，`access_version` 不加 1。
  4. 安卓端 `SyncActions.kt:1066` 只在 `access_version` 变了时才重新拉 `/access`，所以手机一直按旧权限判断，离线时照样让人编辑，`keep_rows`、`view_rows` 的变化也不会按 4.9、10.4 收起。
  5. 另一种情形：给一个已经是采样员（位置 20）的人再加上"只读"（位置 3），级别不变、全局权限不变，也不加 1。
  - 本机用一个临时测试验证过：改前改后在任意图层上的 `edit_rows` 从 `all` 变成 `none`，签名却相同（测试没有提交）。
- **把握**：高
- **建议**：比较签名时，除了有覆盖的图层，再多算一个"没有任何覆盖的图层"（比如一个不存在的图层 ID），这样 `layer_defaults` 的变化也算进去。补一条存储契约测试。

### 2. 归档期间还能改名、改兜底天数、改私信开关

- **位置**：`server/internal/store/sqldb/v1_members.go:56`（`UpdateWorkspace`）
- **依据**：协议 5.1："归档期间……提交、上传、改设置、发言都返回 `409 archived`"。
- **出错的具体场景**：工作区已归档，有 `manage_workspace` 的人发 `PATCH /workspaces/{ws}` `{"member_dms": false}` 或 `{"keep_lease_days": 0}`，服务端照改并返回 200，而不是 409。`api/v1.go:303` 也没有另外拦。
- **把握**：低。协议里的"改设置"可能只指 `manage_settings` 管的共享设置，不包括工作区本身的这几项；这一点要负责人定。
- **建议**：先在协议 5.1 写清楚归档时哪些项能改。如果只许"重新打开"，`UpdateWorkspace` 在 `ArchivedAt != nil` 时，除了 `archived: false` 以外都返回 `ErrArchived`。

### 3. 附件行删掉以后，文件还能下载

- **位置**：`server/internal/store/sqldb/v1_chat.go:936`（`fileVisible`）、`server/internal/store/sqldb/v1_files.go:196`（`FileAccess`）
- **依据**：协议 9.1、9.2：附件跟着它挂的行走，看得到那一行才能下载文件。
- **出错的具体场景**：
  1. 组员 A 给一行加了一张照片，后来发现拍到了不该拍的，把这条附件删了（附件行记为已删除）。
  2. `fileVisible` 查 `v1_rows` 时没看附件行的 `deleted` 列，也没看它挂的那一行是不是已经删了。
  3. 能看到那一行的其他成员，只要手里还有这张照片的 SHA-256（比如删除前已经同步过附件行），照样能下载。
- **把握**：中。删掉附件后还要不要让人下载，协议没有明说；按"删了就不给"理解，这是漏洞。
- **建议**：`fileVisible` 跳过 `deleted` 为真的附件行，和目标行已删除的情况；协议 9.2 补一句删除后的规则。

## server/internal/api/

### 4. 下载附件时按内容猜类型，网页文件会在服务器的网址下运行

- **位置**：`server/internal/api/v1_files.go:144`–`148`（`v1GetFile`）；相关的有 `server/internal/api/v1.go:250`（`v1Auth` 接受浏览器的会话 Cookie）
- **依据**：协议 12.2 让网页端用 Cookie 登录，改东西的请求只要带上 `X-GeoCrew-Web: 1`。`v1GetFile` 没有设 `Content-Type`，`http.ServeContent` 就按文件开头猜；开头是 `<html`、`<script` 之类时，猜成 `text/html`。也没有 `X-Content-Type-Options: nosniff` 和 `Content-Disposition: attachment`。
- **出错的具体场景**：
  1. 一个能发消息或能编辑的组员，上传一个开头是 `<html><script>…` 的文件，挂成附件或在聊天里发出去，再把 `/api/v1/workspaces/{ws}/files/{sha}` 这个网址发到群里。
  2. 组长在网页端登录着，点开这个网址。同一个站点内跳转，浏览器带上会话 Cookie，`v1Auth` 认可。
  3. 服务器把这个文件当网页返回，里面的脚本在服务器自己的网址下运行。脚本能读到同源接口，也能自己加上 `X-GeoCrew-Web: 1`，于是能以组长的身份发任何请求，比如给组长生成转移码（5.3），把组长身份拿走。
- **把握**：中。猜类型这一步是确定的；要组长在网页端点开这个链接才会出事。
- **建议**：
  1. `v1GetFile` 固定加 `X-Content-Type-Options: nosniff`。
  2. 只对图片等安全的类型直接显示，其余一律 `Content-Type: application/octet-stream` 加 `Content-Disposition: attachment`。
  3. 再加 `Content-Security-Policy: sandbox`，即使被当成网页也不能运行脚本。
  4. 补一条测试：上传 HTML 内容后下载，响应头里没有 `text/html`。
