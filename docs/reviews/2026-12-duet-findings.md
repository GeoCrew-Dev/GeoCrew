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

## 安卓 storage

收尾时又看了 `SyncAccounts.kt`：账号、成员昵称、团队信息的文件名把工程标识里字母数字以外的字符换成下划线。担心过两个中文名工程会挤到同一个文件，查了所有调用处（`SyncActions`、`ChatActions`、`AppGraph.followTeam`），传进去的都是工程 id，不是工程名，没有这个问题。

### 5. 权限变宽以后，新看到的图层和行不补拉，会一直缺

- **位置**：`android/core/sync/src/main/kotlin/org/geocrew/core/sync/Client.kt:548`（`pull` 没有 `layers` 参数）；`ProjectSync.kt:166`–`191`（`pull` 总是从保存的 `since` 往后拉）、`ProjectSync.kt:591`（本机没有的图层，它的行直接跳过）；`SyncActions.kt:1063`–`1074`（`keepTeam` 只重新读权限）
- **依据**：协议 10.4 第 3 步："对新看到的图层、`view_rows` 变成 `all` 的图层，带上 `layers` 参数从 `since=0` 补拉"，因为"按 `since` 增量拉取不会带回原来就有、只是之前看不到的行"。8.2 的 `layers` 参数就是为这个设的。
- **出错的具体场景**：
  1. 组长建了"钻孔"图层，设成只有组长能看（`view_layer` 覆盖为 `none`），在上面记了 30 个孔，这些行的 `seq` 是 100 到 130。
  2. 组员 B 的手机已经拉到 `seq` 500。
  3. 组长把"钻孔"放开给全组。服务端给 B 的 `access_version` 加 1，发 `access_changed`。
  4. B 的手机收到后同步：`keepTeam` 重新读了权限，`pull` 还是从 500 往后拉。30 个孔的 `seq` 都在 500 以前，不会再来。
  5. 结果 B 的手机上"钻孔"一个孔都没有，之后也不会有，只有某个孔被再次修改时那一个才会出现。
  6. `view_rows` 从 `own` 改成 `all`、`keep_rows` 放宽时一样：别人以前记的行拉不回来。
  - 本地的拉取进度只在退出团队、兜底到期或线上关闭（`Projects.kt` 的 `prune()`）和解除关联时清零，这几种情况会顺带全部重拉，平时不会。
- **把握**：高（看代码；没有在真机或测试里跑过）
- **建议**：
  1. `Client.pull` 加 `layers` 参数。
  2. 权限版本变了以后，比较新旧权限，找出新看到的图层和 `view_rows`、`keep_rows` 放宽的图层，用 `layers` 从 `since=0` 补拉，拉到 `more` 为 `false`；这段的 `seq` 不保存成全局的 `since`。
  3. 补拉做完再保存新的权限版本（10.4 第 4 步），中途断了下次重做。
  4. 补一条测试：权限放宽后，旧行出现在本地。

### 6. 关联以后新加、还没同步就删掉的点，照样连照片一起传上去

- **位置**：`android/storage/src/main/kotlin/org/geocrew/storage/Outbox.kt:118`–`124`（`record`）、`Sending.kt:31`–`64`（`prepare`）；`OutboxTest.kt:95`–`104` 也按这个行为写的
- **依据**：没有协议条文直接要求；这里按"没交出去就删掉的东西，不应该出现在服务端"理解。协议 9.1、9.2：附件跟着它挂的行走。
- **出错的具体场景**：
  1. 组员在野外离线，加了一个点，拍了张照片挂上，发现拍错（比如拍到了人脸），马上把这个点删了。
  2. `record` 看到这个点已经分配了服务端行 ID（`known` 不为空），就记一条"删除"，前面的字段修改也还在。`prepare` 不合并，把"新建并删除"的这一行整个发出去。
  3. 回到有信号的地方同步：服务端收到一行已删除的行，带着全部字段；照片的附件行也推上去，照片也上传了。
  4. 全组能看这个图层的人都能拿到这张照片（配合第 3 条，行删了也能下载）。
- **把握**：行和字段会传上去，把握高（`OutboxTest` 就是这样断言的）；照片会不会跟着上传，把握中（没逐行跟到上传队列的出队条件）。
- **建议**：
  1. `prepare` 里，基线为 0（本机新建）且最后是删除的行，整行不发，它的附件行和待上传的文件也一起丢掉。
  2. 如果是有意保留"删过的痕迹"，就在协议里写明，并至少不上传照片。
  3. 改 `OutboxTest.kt:95` 那条的预期。

## 安卓 core/sync

`Merge.kt`、`Permissions.kt`、`Client.kt` 看完，没有找到能写出具体出错场景的问题。看过、但不算问题的几处：

- `Merge.kt` 现在只在测试里用（`SharedCasesTest.kt`），和服务端 `server/internal/merge` 的规则对过，一致。数字按双精度比较，很大的整数会被当成相同；协议 7.2 已经把 `integer` 限在 ±(2^53 − 1) 以内，所以不算问题。
- `Permissions.kt` 和服务端 `server/internal/perm` 用同一批样例（`protocol/testdata/permissions/cases.json`，83 条）检查，本机跑过都通过。
- `Client.kt` 的 `pull` 没有 `layers` 参数，这一点算在第 5 条里。

## server 其他包（收尾时加看）

看了 `internal/blob`、`internal/netguard`、`internal/realtime/v1hub.go`。`blob` 每次写入和合并都核对 SHA-256，路径只接受十六进制，没找到问题；`netguard` 按实际拨号的地址检查，模型服务和推送都不走环境代理、不跟随跳转，没找到问题。

又看了 `internal/backup`、`internal/tlscert`、`internal/mcp`（连同 `api/mcp.go`）：

- `backup` 先写到 `.partial` 再改名，附件只增不删，没找到问题。
- `tlscert` 私钥文件权限 600，先写私钥再写证书，没找到问题。它的说明写着"换了地址不用重新邀请"，但手机上没有改地址的动作，见第 11 条；官网 `server.md` 原来写的"服务器 IP 变了，手机上改地址就行"已经改掉。
- `api/v1_chat.go`：消息里引用的要素按每个读者的权限过滤（看不到的图层、看不到的别人的行都换成“隐藏”），实时推送也是按人逐个过滤再发；删别人的消息要删消息的权限。没找到问题。
- MCP 接口挂在 `/api/v0` 下，v0 和 v1 的成员、令牌是两套表，v1 的令牌在 v0 上认不出来，所以 v1 按图层设的权限不会经 MCP 被绕开。

### 7. 成员被移出或离开后，这个人最后的位置还会发给别人，最长 15 分钟

- **位置**：`server/internal/realtime/v1hub.go:257`（`kick` 只断开连接，不删 `r.positions`）、`:325`（`recentLocked` 把 15 分钟内的位置放进 `hello`）
- **依据**：协议 10.3：关掉位置共享时服务端"立即删掉他缓存的位置，并把 `position_stop` 转发给有 `view_locations` 的人"；10.1 `hello` 的 `positions` 是"最近 15 分钟里每人最后的位置"。移出、离开时怎么处理，协议没写。
- **出错的具体场景**：
  1. 组员 A 开着位置共享，组长把 A 移出团队（或 A 自己退出）。
  2. `kick` 断开 A 的连接，但 A 的位置还留在缓存里；也没有给其他人发 `position_stop`，大家地图上 A 的标记要等各自手机上过期才消失。
  3. 接下来 15 分钟里新连上的组员，`hello` 里照样收到 A 最后的位置，虽然 A 已经不是团队的人。
- **把握**：低（数据只多留 15 分钟；是否算问题看负责人怎么定隐私规则）
- **建议**：移出成员、成员离开时，删掉这个人缓存的位置，并广播一条 `position_stop`；协议 10.3 补一句。

又看了 `internal/console` 和 `internal/update`。管理页：令牌用常数时间比较，Cookie 是 `HttpOnly`、`SameSite=Strict`，更新要从页面本身提交，响应头禁了外部脚本和嵌入，没找到问题。

### 8. 服务端一键更新只靠同一个发布里的 `SHA256SUMS` 核对，没有签名

- **位置**：`server/internal/update/update.go:344`（`Download`：`SHA256SUMS` 和程序从同一个发布下载，只比对哈希）；更新源可用 `-update-url` / `GEOCREW_UPDATE_URL` 换成镜像（`server/internal/config/config.go:144`）
- **依据**：`docs/threat-model.md` 第 2 节没有"发布被冒充或篡改"这一条。安卓的应用内更新除了 `SHA256SUMS`，还核对安装包的签名和已装的是同一个（`docs/backlog.md` 第 348 行），服务端没有对应的一步。
- **出错的具体场景**：
  1. 有人拿到了能改仓库发布的权限（比如泄露的令牌），或者组长按说明配了一个不可靠的镜像。
  2. 这个人把某个 `server-v*` 发布里的程序和 `SHA256SUMS` 一起换掉。
  3. 组长在管理页点"一键更新"，或运行 `admin update apply`：哈希对得上、新程序能报出版本号，于是被换上，拿到服务器上所有团队的数据。
- **把握**：中（不是代码写错，是设计上少了一层；要有人先拿到发布权限或控制镜像，而且要组长手动点更新，不会自动换）
- **建议**：发布时用离线保管的 Ed25519 私钥给 `SHA256SUMS` 签名，公钥编进服务端程序，更新前先验签（Go 标准库就有 `crypto/ed25519`，不用加依赖）；威胁模型补一行。要不要做、密钥怎么管，请负责人定。

## 安卓 core/edit、core/files（收尾时加看）

`core/files/FileActions.kt`：名字检查挡住了斜杠、`.`、`..`，非用户调用只能碰 GeoCrew 文件夹，开着的工程不让改，没找到问题。`core/edit` 看了 `EditBuffer.kt`、`FileJournal.kt`、`EditActions.kt`，记了 1 条。

### 9. 保存到一半手机断电，之后先同步再编辑，没保存的修改会悄悄丢掉

- **位置**：`android/core/edit/src/main/kotlin/org/geocrew/core/edit/EditBuffer.kt:350`（`settleInterruptedSave`：用 `store.lastFid()` 比保存开始时多了几个来判断保存有没有提交）；`android/storage/src/main/kotlin/org/geocrew/storage/SyncActions.kt:1084`（`unsaved()` 只看内存里正在编辑的图层，不看磁盘上的日志）；`android/app/src/main/kotlin/org/geocrew/android/TeamScreen.kt:128`（打开工程，不开始编辑图层）
- **依据**：`EditBuffer.recover` 的注释自己写了前提："That holds while no other program writes the layer"。拉取（`ProjectSync.writeRows`）不经过编辑缓冲，直接往图层里加行，也会让 `lastFid` 变大。地图页打开工程时会先对每个图层"开始编辑"（`MapScreen.kt:499`），所以从地图进来不会出事；从别的页面进来就可能。
- **出错的具体场景**：
  1. 组员在团队工程里改了几个点，点「保存」。`save()` 先在日志里记下 `Saving(lastFid=100)`，事务还没提交，手机没电了。事务回滚，这次保存等于没做。
  2. 屏幕栈是保存下来的（`MainActivity.kt:177`）。再打开同勘时，系统直接回到关机前的团队页，地图页没有建出来，各图层也没有"开始编辑"。
  3. 组员在团队页点「立即同步」。`unsaved()` 只看内存里的编辑缓冲，是空的，于是拉取照常进行，队友新加的 3 个点写进这个图层，`lastFid` 变成 103。
  4. 回到地图，图层"开始编辑"，`recover()` 看到日志里有 `Saving(100)`，现在 `lastFid` 是 103，按"新行已写进去"判断保存成功了，把日志里的修改全部清掉，返回 `SAVED`。
  5. 第 1 步改的那几个点就这样没了，没有任何提示。
- **把握**：低（要同时碰上保存时断电、系统从团队页恢复、先点同步，概率不大；但丢的是野外数据，而且没有提示）
- **建议**：二选一。一是 `unsaved()` 也看磁盘上有没有没清掉的日志，有就不拉取；二是保存时在同一个事务里往工程表写一个保存编号，恢复时看编号判断有没有提交，不靠 `lastFid`。

## 安卓 core/ai（收尾时加看）

`Planner.kt` 只认给出去的工具名，参数不是 JSON 就不跑；助手的步骤用 `Caller.AI` 执行（`AiAssistant.kt:271`），文件类操作出不了 GeoCrew 文件夹。记了 1 条。

### 10. 模型服务填局域网的 `http://` 地址，设置页放行，真连的时候会被系统拦下

- **位置**：`android/app/src/main/kotlin/org/geocrew/android/AiAssistant.kt:548`（`safeAddress`：`http://` 到 `localhost` 和私网 IPv4 放行）；`android/core/ai/src/main/kotlin/org/geocrew/core/ai/ModelClient.kt` 的 `HttpModelTransport` 用 `HttpURLConnection`；`android/app/build.gradle.kts:73`（`targetSdk = 36`）；正式版的清单没有 `networkSecurityConfig` 也没有 `usesCleartextTraffic`，只有调试版的 `android/app/src/debug/AndroidManifest.xml:5` 打开了 `usesCleartextTraffic`
- **依据**：安卓 9 起，目标版本 28 以上的应用默认不允许明文 HTTP，`HttpURLConnection` 遵守这条规定，会抛 `IOException`（"Cleartext HTTP traffic … not permitted"）。手册第 12 章照着 `safeAddress` 写了"只有本机或局域网里的服务可以用 `http://`"。
- **出错的具体场景**：
  1. 组里在驻地电脑上跑了一个本地模型，地址是 `http://192.168.1.20:11434/v1`。
  2. 组员在「AI 模型服务」里填上，设置页认为地址可以，保存成功。
  3. 一问助手就提示「连不上模型服务，看看网络和地址。」（`AiAssistant.kt:259` 把 `IOException` 都算成连不上），组员会以为是网络或地址的问题。
- **把握**：高（调试版专门打开了明文，正式版没有；`docs/backlog.md` 第 302 行也写了"调试版允许 http，正式版只能 https"。待办第 396 行说局域网 http 能用，多半是在调试版上试的。没在真机的正式版上试过）
- **建议**：要么加一个 `network_security_config`，只对本机和私网放开明文（安卓的配置按域名写，私网 IP 段写不进去，可能要换成在代码里判断）；要么 `safeAddress` 不再放行 `http://`，手册改成只能用 `https://`。手册第 12 章已经标了待核实。

### 11. 局域网工作区：组长手机的地址变了，队友没有地方改服务器地址

- **位置**：`android/storage/src/main/kotlin/org/geocrew/storage/SyncActions.kt:1122` 起的动作列表里没有改服务器地址的动作；`android/app/src/main/kotlin/org/geocrew/android/LanDialog.kt:41`（组长自己用 `127.0.0.1` 连，所以组长不受影响）
- **依据**：`docs/backlog.md` 第 392 行："组长手机自己用 `https://127.0.0.1:8443` 连（换了地址也不断）"，只说了组长。ADR 0021 没写队友这边怎么办。
- **出错的具体场景**：
  1. 组长用手机热点开了局域网工作区，队友扫码加入，记下的地址是 `https://192.168.x.1:8443`。
  2. 组长重开热点或换到驻地路由器的 Wi-Fi，手机的局域网地址变了。
  3. 队友一直同步失败。手机上找不到改服务器地址的地方；用邀请码重新加入会变成新成员，换机码要旧手机配合，也是同一台手机。
- **把握**：中（热点每次开地址变不变，各品牌不一样，没在真机上看；但只要地址一变，队友就没办法，这一点从代码看得出）
- **建议**：给团队工程加一个"改服务器地址"，只接受同一个证书指纹的服务器（ADR 0014 固定的公钥不变，换地址不降低安全）；或者组长的二维码里带一个"重新连接"的链接。

## server `internal/admin`（收尾时加看）

### 12. `admin copy` 换数据库时，聊天记录和团队的 AI 设置不跟着搬

- **位置**：`server/internal/store/sqldb/copy.go:19`–`23`（`v1Tables`）
- **依据**：`sqlite/sqlite.go` 和 `postgres/postgres.go` 建的协议 v1 表有 22 张，`v1Tables` 只列了 14 张。少了这 8 张：`v1_channels`、`v1_messages`、`v1_reactions`、`v1_reads`（聊天）和 `v1_ai`、`v1_ai_quotas`、`v1_ai_usage`、`v1_ai_logs`（团队的模型服务）。这几张表是聊天（ADR 0022）和 AI 助手加进来的，`copy.go` 没跟着改。`sqlite_test.go:97` 的 `TestCopyTo` 只测了 v0 的数据。
- **出错的具体场景**：
  1. 管服务器的人按 `server/README.md`"使用 PostgreSQL"一节，停服务、建空库，运行 `admin copy "postgres://…"`。
  2. 命令报"已复制"，列出工作组、成员、设备的数目，看起来一切正常。
  3. 换到 PostgreSQL 启动以后：所有频道、私聊和消息都没了；组长设的团队模型服务没了（Key 也没了，要重新填）；每人本月用掉的额度清零，可以再用一个月的量；记下的"大家对 AI 说的话"也没了。
  4. 如果管服务器的人这时已经删掉了旧的 SQLite 文件，这些数据就找不回来了。
- **把握**：高（表名逐张对过；没有实际跑一次复制）
- **建议**：
  1. 把这 8 张表按外键顺序加进 `v1Tables`（`v1_channels` 在 `v1_messages` 前面，`v1_messages` 在 `v1_reactions`、`v1_reads` 前面，`v1_ai` 在另外三张前面）。
  2. 加一个测试：比较 `sqlite_master`（或 `information_schema`）里所有表名和 `tables`、`v1Tables`，漏了就失败，以后加表时不会再漏。
  3. 修好之前，`server/README.md` 的"使用 PostgreSQL"一节先提醒：聊天和团队 AI 设置不会搬过去。

另外看了 `admin` 的其他命令：`admin files`、`admin delete`、`admin members` 这些只认协议 v0 的工作组，协议 v1 的团队在命令行里查不到、也删不了。这不算出错，但 `server/README.md` 的"管理命令"一节没有说明，管服务器的人可能以为能管所有团队。

## 安卓 app 的权限页和工程文件夹（收尾时加看）

同时看了这几处，没找到能写出具体出错场景的问题：

- `Updates.kt`（应用内更新）：先核对 `SHA256SUMS`，再核对安装包的包名、版本号比现在新、签名证书和手机上的一样（支持签名轮换），都对才交给系统安装。
- `Tracks.kt`（记轨迹）：每个点马上追加到文件，进程被杀后轨迹以"暂停、被中断"的样子回来；写到一半的那行读的时候跳过。
- `LanServer.kt`（局域网服务）：`START_NOT_STICKY`，系统停掉服务后不会自己再起来，组长要回到同勘重新开启；手册第 11 章已经写了"关掉服务器大家就同步不了"。
- `Receiving.kt`（别的应用发来的文件）：只收别的应用的 `content://` 和共享存储里、不在 `Android/` 下的 `file://`，同勘自己的文件不会被别的应用借道拷进 `GeoCrew` 文件夹；文件名去掉路径和非法字符，开头的点也去掉。
- `geocrew://web-login`、`geocrew://join` 链接（`MainActivity.kt:91`–`106`）：网页上的链接也能打开它们，但只对同一个服务器上的团队起作用，网页登录还要手机上点「下一步」再点同意，对话框写着"只在你自己的电脑上同意"。别人把自己网页上的登录码做成链接骗组员点同意，这是这种"扫码登录"本身就有的风险，不记成问题；服务器放在公网上的团队，组长可以提醒一句。
- 网页端 `server/web/src`：成员昵称用 `textContent` 显示，二维码在本地生成，没有把服务器给的文字当 HTML 插入的地方。

### 13. 已经在 `GeoCrew` 文件夹里用了一段时间，关掉"所有文件访问"后在权限页点「跳过」，所有工程从主页消失，再授权也回不来

- **位置**：`android/app/src/main/kotlin/org/geocrew/android/PermissionScreen.kt:104`（`leave()` 里没授权文件就 `chooseOwnFolder()`）；`AppGraph.kt:111`–`113`（`needsPermissions`）、`AppGraph.kt:120`–`126`（`root`）；`Settings.kt:73`
- **依据**：`root` 在 `ownFolderChosen` 为真时永远用应用自己的文件夹（`Android/data/…/GeoCrew`），注释说这是为了"选了应用内文件夹的人不会看不见工程"。但 `ownFolderChosen` 不只在第一次打开时设：只要没有"所有文件访问"、又还没设过，启动时就会再出权限页，点「跳过」就设上，而且再也不清掉。
- **出错的具体场景**：
  1. 组员第一次打开时授权了「文件」，工程都在 `/sdcard/GeoCrew` 里，用了几周，有团队工程。
  2. 某天在系统设置里把同勘的"所有文件访问"关了（自己误关，或者手机管家一类的应用收回了；有没有品牌会自动收回，没核实）。
  3. 再打开同勘，又看到「需要几项权限」，点了「跳过」。页底只写着"不授权文件，工程就放在应用内"，没说已有的工程会看不见。
  4. 主页上一个工程都没有了。去系统设置把权限打开，回来还是没有：`ownFolderChosen` 已经是真，`root` 一直指向应用内的文件夹。
  5. 文件其实都还在 `/sdcard/GeoCrew` 里，但应用里没有办法换回去；团队工程也就不再同步。普通用户多半以为数据丢了。
- **把握**：中（代码路径清楚；第 2 步在真机上多常见没核实）
- **建议**：
  1. `leave()` 里，只有 `/sdcard/GeoCrew` 里还没有工程时才 `chooseOwnFolder()`；已经有工程的，跳过只当这次不问。
  2. 或者在"所有文件访问"重新打开、而 `/sdcard/GeoCrew` 里有工程时，提示一次要不要换回去。
  3. 权限页的提醒文字在这种情况下写明"已有的工程会暂时看不到"。

## server `internal/overview`、`internal/metrics`（收尾时加看）

`metrics` 按路由模式（`r.Pattern`）计数，不按实际路径，标签里不会带出工作组号、成员号，路由再多也不会无限增长，没找到问题。`config` 只是读参数和环境变量，略看。`export` 包（各种导出）只挂在 `/api/v0/workspaces/{ws}/export.*` 下，协议 v1 的团队没有服务器端导出，所以不会绕过 v1 按图层设的权限或团队的"不许带出应用"，没细看导出格式本身。

### 14. 管理页的概览和 `/metrics` 只数协议 v0 的工作组，手机现在建的团队都不在里面

- **位置**：`server/internal/overview/overview.go:80`（`st.Workspaces`）；`server/internal/api/metrics.go:33`–`40`（`geocrew_workspaces`）；`server/internal/store/sqldb/store.go:125`（`wsSelect` 读的是 `workspaces` 表）
- **依据**：`Workspaces` 只查 v0 的 `workspaces` 表，成员、记录也是按 v0 读的。手机共享工程、加入团队走的是 `/api/v1/workspaces`、`/api/v1/join`（`android/core/sync/.../Client.kt:202`、`214`），存在 `v1_workspaces` 等表里。
- **出错的具体场景**：
  1. 管服务器的人按 `server/README.md` 开了管理页，组长在手机上共享了工程，组员加入、同步了一周。
  2. 打开管理页看概览：工作组一个都没有，成员 0、记录 0、附件 0（附件也是按 v0 工作组逐个数的）。
  3. 管服务器的人以为数据没传上来，或者以为服务器出了问题，可能去重装、清数据。用 Prometheus 盯 `geocrew_workspaces` 的，看到的也一直是 0。
- **把握**：高（表名和调用对过；没有实际开管理页看）
- **建议**：
  1. 概览和 `geocrew_workspaces` 改成同时数 v1 的团队（成员按 `v1_members`，记录按 v1 的行，附件按 v1 的附件），或者分开两栏写"旧版工作组""团队"。
  2. 修好之前，`server/README.md` 的"管理页"一节先写明：概览只显示旧版（v0）的工作组。

## 安卓 storage 的每日备份（收尾时加看）

`Project.snapshot` 用 SQLite 的 `VACUUM INTO` 先写到临时文件再改名，只留最新 7 份；在线工程不留备份（ADR 0018）。原地恢复前先把现在的文件另存成 `恢复前-时间.gpkg`。这些没找到问题。

### 15. 团队工程「另存为新工程」，新工程里的照片和文件都没有

- **位置**：`android/storage/src/main/kotlin/org/geocrew/storage/Projects.kt:155`–`164`（`fromSnapshot`）；`Projects.kt:1173`–`1174`（`snapshot` 的说明：附件不拷）
- **依据**：每日备份只有 `.gpkg`，附件按设计不拷，因为原地恢复时 `附件/` 里的文件还在。但 `fromSnapshot` 把备份拷进一个**新的**工程文件夹，只拷了 `.gpkg`，没拷原工程的 `附件/`。新工程的附件表里还记着那些照片，`AttachmentFiles.fileOf(project.attachments, …)` 却要到新工程自己的 `附件/` 里找。新工程又已经和团队断开（`detach`），也不会从服务器补下载。`SyncPushTest` 里测"另存为新工程"的那条没带附件。
- **出错的具体场景**：
  1. 团队工程里有带照片的点。某个队友误改了一批数据，组长想看前天的样子，在「每日备份」里点「另存为新工程」。
  2. 新工程「北山调查 2026-11-30」打开了，点和属性都在，但点开带照片的点，照片显示不出来。
  3. 组长把这个工程导出成 KMZ 交给别人，里面也没有照片（`Kml.kt:86` 按同一个路径找文件）。
- **把握**：中（拷贝和查找的路径对过；没在真机上看缺照片时界面怎么显示）
- **建议**：
  1. `fromSnapshot` 里把备份那天附件表里提到的文件从原工程的 `附件/` 拷过去（附件文件不会被编辑改掉，原工程里一定还有，除非被手动删了）。
  2. 补一条测试：带附件的团队工程另存为新工程后，附件文件都在。
  3. 修之前，手册第 2 章写了提醒（已写，标了待核实）。

## 安卓 app 的测产状（收尾时加看）

`ClinometerScreen.kt` 读旋转矢量传感器，取最近一段的平均，稳住时才更新"最后一次稳住的读数"，点「记下」用它；水平面不填倾向。`Measure.kt` 用世界磁场模型（`GeomagneticField`）把方位换成真北。这些没找到问题。

### 16. 点没有位置、手机十分钟内也没定到位置时，测的倾向按磁北记下，没有任何提示

- **位置**：`android/app/src/main/kotlin/org/geocrew/android/FeatureForm.kt:221`–`227`（`declinationHere` 两样都没有时 `return 0f`）；`MapScreen.kt:2211`–`2212`（菜单里的"测产状"同样 `?: 0f`）；`ClinometerScreen.kt` 没有显示用了多少磁偏角
- **依据**：磁偏角为 0 时 `attitudeOf` 不做校正，倾向就是磁北方位，但字段里看不出区别，页面上也没有提示。
- **出错的具体场景**：
  1. 队员在深沟里、或者刚开机，手机一直没定到位置，手动加了一个点（只填了属性，坐标打算回去再补）。
  2. 在表单里测产状，「记下」，倾向填进去了。
  3. 这个倾向比真北方位差一个当地磁偏角，和同一张图上别的点不一致；事后补了坐标，倾向也不会重算。
- **把握**：中（代码路径清楚；"没有位置的点上测产状"在野外多常见没核实）
- **建议**：
  1. 拿不到磁偏角时，在测产状页上写一句"没有位置，倾向按磁北"，或者让人手填磁偏角。
  2. 或者在字段旁记一下这个倾向没校正，补坐标时提醒。
  3. 手册第 4 章已经写了"先定位、再测产状"。

## 安卓 AI 助手发给模型的内容（收尾时加看）

`AiAssistant.kt:224`–`228` 只把工程名和图层名放进上下文，`Planner.plan` 一问一答，模型的调用只认提供了的动作，确认后才执行。发出去的内容和手册第 12 章写的一致。

### 17. 助手不知道已有要素的编号，"改 D012 的岩性"这类话做不对，确认卡上的 fid 只是一个光秃秃的数字

- **位置**：`android/app/src/main/kotlin/org/geocrew/android/AiAssistant.kt:224`–`228`（上下文只有工程名、图层名）；`android/core/ai/src/main/kotlin/org/geocrew/core/ai/Planner.kt:43`–`58`（只调一次模型，读取类动作的结果不会再交给模型）；`android/core/edit/.../EditActions.kt:115`（`feature.values` 要 `fid`）；`AiAssistant.kt:543`（参数只显示值，不显示名字）
- **依据**：改属性、删除、移动、改形状都要 `fid`。模型看不到任何要素，也没法先查再改（`layer.features` 能列要素，但结果不会回到模型那里）。系统提示要求"不要编造 id"，守规矩的模型只能反问；不守规矩的会填一个数。手册原来还拿"把 D012 的岩性改成灰岩"当例子，已经删掉并加了提醒。
- **出错的具体场景**：
  1. 队员说"把 D012 的岩性改成灰岩"。
  2. 模型填了 `fid: 12`（以为 D012 就是 12），确认卡上写「改属性」，下面小字「野外点 · 12 · {"岩性":"灰岩"}」。
  3. 队员看到"12"和"灰岩"，以为对了，点「照做」，再「保存」。实际改的是第 12 号要素，可能是 D007；D012 没变。
- **把握**：中（代码路径清楚；常见模型实际是反问还是猜，没试过）
- **建议**：
  1. 先查后改：让助手能先调读取类动作（按字段值找要素），把结果交回模型再出确认卡；或者在上下文里给当前选中的要素。
  2. 确认卡上把 fid 换成要素的名称字段（"D012"），参数带上名字（"图层：野外点"）。
  3. 在 `feature.values` 一类动作的说明里写明"fid 只能来自上下文"，模型拿不到时直接反问。

## 网页登录和设备（收尾时加看）

### 18. 网页登录以后，手机上没有地方让那台电脑退出，提示语却说"可以在团队的设备列表里让它退出"

- **位置**：`android/app/src/main/res/values-zh/strings.xml:781`（`web_login_warning`）；服务端 `server/internal/api/v1_members.go:23`–`24`（`GET …/members/{member}/devices`、`DELETE …/devices/{device}` 都有）；安卓 `core/sync/Client.kt` 里没有调这两个接口，`strings.xml` 里除了这句也没有"设备"两个字；网页端 `server/web/src` 只有给自己的「退出登录」
- **依据**：协议 v1 第 266、267 行定了查设备、吊销设备，服务端做了，但手机和网页都没有界面。
- **出错的具体场景**：
  1. 组员在单位的公用电脑上用网页看了团队数据，走的时候忘了点「退出登录」。或者被人骗着同意了别人网页上的码（见上面 `geocrew://web-login` 那条）。
  2. 想起来以后，照着确认框的说法去找"团队的设备列表"，手机上找不到。
  3. 那台电脑一直能用这个组员的身份看团队的数据，直到组长把这个组员整个移出团队（移出会吊销这个组员的所有设备，`v1_members.go:155`），组员再用邀请码重新加入，变成一个新成员。
- **把握**：高（接口和界面都对过）
- **建议**：
  1. 团队页加"我的设备"：列出 `GET …/members/{自己的成员号}/devices`，每台能「退出」；组长在成员页也能看某人的设备。
  2. 做好之前，把确认框里那半句去掉，改成"用完记得在网页上退出登录"。
  3. 手册第 9 章已经按现在的样子写了。

## 服务端合并、权限和推送（收尾时加看）

`server/internal/perm` 对着协议 4.3、4.4、5.5 看过：基础身份的覆盖先替换、其他身份的覆盖（含 `layer_defaults`）取最高一档再替换，和协议一致，没有新问题（`view_layer` 能不能授出，见前面"权限样例"）。

`api/v1_rows.go` 只是把请求转给存储层（存储层见第 1 到 3 条），没有自己的判断。`api/v1_ai.go`：Key 只在服务端，读设置时谁也拿不到（组长只看到"有没有设"）；模型服务的地址只收 `https://`（服务器开了 `AIAllowPrivate` 才收 `http://`），连接时按实际地址挡掉内网，不跟随跳转；额度在问之前查，没有 `usage` 时只记次数，和协议 13.2 写的一样。没找到问题。同一个人同时发很多个请求，都在查额度时放行，可能超出不止"一点"；协议写了"最后一次可能超出一点"，没记成问题。

### 19. 别人删了这一行，这次修改只改了已经从图层删掉的字段，这一行也会被恢复

- **位置**：`server/internal/merge/merge.go:147`（`case deleted && concurrent(*out.Deleted) && len(ch.Set) > 0`）；安卓 `core/sync/Merge.kt:113` 写法一样
- **依据**：协议 6.4 规则 6："别人删除了这一行……而这次修改改了字段：字段照常合并，这一行恢复"。规则 4：改的是已删字段时，"这次修改写进冲突记录（`deleted_field`）"。两条碰到一起时，算不算"改了字段"，协议没说；`protocol/testdata/merge/cases.json` 的 24 条样例里也没有这种情况。
- **出错的具体场景**：
  1. 组长把图层里的"备注"字段删了。
  2. 同一段时间，组员 A 离线改了点 P 的"备注"，组员 B 把点 P 删了。
  3. A 联网同步。服务端把"备注"的修改记成 `deleted_field` 冲突，什么也没改进这一行，但 `len(ch.Set) > 0`，点 P 还是被恢复了，B 收到 `delete_overridden` 提示。
  4. B 看到的是"你删的点被 A 的修改恢复了"，打开却看不出 A 改了什么。
- **把握**：低。服务端和安卓两边写法一致，不会两边对不上；只是结果可能不是想要的。
- **建议**：负责人定规则 6 的"改了字段"指不指"改了图层上还有的字段"。定了以后在协议里写一句，并在 `cases.json` 加一条样例，两边按样例改（或者按现在的写法补样例）。

### 20. 推送：一个工作组的所有通知共用 30 秒，前面几台推不到的手机会让后面的人收不到

- **位置**：`server/internal/push/push.go` 的 `deliver`（整组共用 `context.WithTimeout(…, 30*time.Second)`，逐个发送）；单次请求的超时 10 秒、连接超时 5 秒
- **依据**：代码本身。推送只在协议 v0 的接口里调用（`server/internal/api/push.go`、`outings.go`、`workspaces.go`），v1 的手机端不走这里。
- **出错的具体场景**：
  1. 一个 v0 工作组里有几个人的推送地址已经连不上（连接一直挂到超时，不是马上返回错误）。
  2. 有人发了紧急消息（`alert`）。服务端按顺序推，每个挂住的地址耗 5 到 10 秒。
  3. 30 秒用完后，后面的人都推不出去，日志里是一串"push delivery failed"。紧急消息、点名也一样。
- **把握**：低。只影响还在用 v0 网页推送的工作组；需要好几个地址同时挂住。
- **建议**：每个地址单独给超时，或者几个地址并发推；紧急消息、点名、逾期把 `Urgency` 设成 `high`（现在一律 `normal`）。v0 要是不再维护，可以不改，在 `server/README.md` 写明推送只用于 v0。

## 服务端管理命令（收尾时加看）

### 21. 组长丢了手机时，协议说"由服务端管理员用命令行转让"，但管理命令只认旧版（v0）的工作组

- **位置**：`server/internal/admin/admin.go`（`workspaces`、`members`、`invite`、`role`、`revoke`、`archive`、`files`、`delete` 都通过 `store.Store`，读写的是 v0 的 `workspaces` 等表；整个文件只有 `copy` 的统计提到 v1）；`v1.TransferLeader`（`server/internal/store/sqldb/v1_members.go:171`）只被接口 `POST /leader` 调用，要求调用的人就是组长
- **依据**：协议 v1 第 153 行"组长丢了手机时，由服务端管理员用命令行转给别人"，第 262 行同样写了。手机上共享、加入的团队都是 v1 的。
- **出错的具体场景**：
  1. 组长手机丢了、坏了，没来得及「换手机」记下换机码。
  2. 换机码只有本人和组长能生成（协议第 268 行），组长本人生成不了，也没有别人能代生成。
  3. 管服务器的人照 `server/README.md` 用 `admin workspaces` 找这个团队，列表里没有它（只列 v0 的）；`admin role … leader` 也用不上。
  4. 这个团队从此没有组长：没人能加人、改身份、转让组长、解散。组员还能照常采集同步。
- **把握**：高（命令和存储层都对过，没有找到别的入口）
- **建议**：
  1. 加 v1 的管理命令，至少能列出 v1 团队和成员、把组长转给某个成员（记进操作日志）、给某个成员生成换机码。
  2. 做好之前，手册第 9 章提醒组长：换手机、出门前先记下换机码，或者先把组长转给信得过的副手；`server/README.md` 写明管理命令只管 v0 的工作组。

## 服务端和安卓的实时通道、位置共享（收尾时加看）

对照协议 v1 第 10 节看了 `server/internal/realtime/v1hub.go`、`server/internal/api/v1_live.go` 和安卓 `MapScreen.kt` 里收位置的部分。每人每秒最多一条、坐标超范围丢掉、时间换算到服务端时钟、`hello` 和新得到 `view_locations` 时才给位置、吊销设备和移出成员用 `4401` 断开，都和协议一致。

### 22. 成员被移出或自己退出后，这个人最后的位置还会发给队友，最长 15 分钟；手机上的点要等下次重连才消失

- **位置**：`server/internal/realtime/v1hub.go` 的 `Kick`、`KickDevice`（只断开连接，不删 `r.positions` 里这个成员的位置）；`recentLocked`（`Join` 和 `Refresh` 时把 15 分钟内的位置都发出去）；安卓 `MapScreen.kt` 第 1553 到 1567 行（只在 `hello` 时清空 `teammates`，平时只认 `position_stop`）
- **依据**：协议 v1 第 10.3 节：位置只发给"有 `view_locations` 的在线成员"，关掉共享时服务端"立即删掉他缓存的位置"并转发 `position_stop`；第 5.2 节：移出成员、退出工作组。协议没有直接写移出时位置怎么办，这里按"不再是成员的人，位置不该再发出去"理解。
- **出错的具体场景**：
  1. 组员 A 开着位置共享，组长把 A 移出团队（或者 A 自己退出）。
  2. 服务端断开 A 的连接，但 A 最后的位置还留在内存里。
  3. 接下来 15 分钟内，队友 B 打开地图连上实时通道，`hello` 里还带着 A 的位置，B 的地图上出现一个已经不在团队里的人。
  4. 本来就在线的队友 C 没收到 `position_stop`，A 的点一直留在 C 的地图上（5 分钟后变灰），直到 C 重连。
- **把握**：中（服务端代码对过；安卓那边只看了收消息的分支，没在真机上看）。影响只是地图上多一个点，位置本身是 A 之前愿意共享的。
- **建议**：`Kick` 时顺便删掉这个成员的位置，并向有 `view_locations` 的人发 `{"type":"position_stop","member":…}`（`KickDevice` 只在这个成员没有别的设备在线时才这样做）。安卓收到 `members_changed` 后，把已经不在成员列表里的人的点去掉。协议 10.3 补一句"成员被移出或退出时，服务端同样删掉这个人的位置并发 `position_stop`"。

## 安卓团队权限在手机上的执行（收尾时加看）

### 23. 手机上不按团队权限挡编辑：只读的组员照样能加点、改值、保存，到同步时才被拒

- **位置**：安卓 `core/sync/.../Permissions.kt:95` 的 `canTouchRow`（没有任何地方调用）；`storage/.../VectorLayerStore.kt:48`（图层能不能改只看文件本身的 `capabilities`）；`core/edit/.../EditActions.kt:182`（「这个图层只能看，不能改」只在文件不让删要素时出现）
- **依据**：ADR 0009 第 27 行"只读……由服务端执行"、协议 4.6（被拒的修改留在手机上标为"未能提交"）。服务端把关没有问题；问题在手机上不提前说。手册第 6、7 章原来写"组员改了会提示「这个图层只能看，不能改」"，和代码不符，这次已经改掉。
- **出错的具体场景**：
  1. 组长把"岩性点"图层设成只读，或者把某个组员设成只读。
  2. 这个组员在野外没信号，在这个图层上照常定点、填表、拍照、保存，手机上一切正常。
  3. 回到有信号的地方同步，提示服务器没收下 n 处修改，这一天记的点都在「服务器没收下的修改」里，只留在这个组员自己的手机上。
  4. 这个组员只能找组长临时放开权限再「再发一次」，或者另存、导出给组长。
- **把握**：中高（手机端找了编辑、移动、属性表、AI 助手几条路，都没有按权限挡的地方；没在真机上试）
- **建议**：编辑动作在团队工程里先按 `MyAccess` 和行的创建人算一遍 `canTouchRow`（`edit_rows`、`delete_rows`；加要素看图层上的 `edit_rows` 是不是 `none`），不允许时直接失败，用已有的「这个图层只能看，不能改」提示；图层页给只读图层加个锁的标记。服务端照旧把关，手机上只是提前说。

## 服务端附件上传和聊天带文件（收尾时加看）

对照协议 v1 第 9.2、11.3、11.4 节看了 `server/internal/api/v1_files.go`、`server/internal/blob/blob.go`、`server/internal/store/sqldb/v1_files.go` 和 `v1_chat.go` 里带文件的检查。分块大小、`offset` 对不上返回 `409`、重启后续传、收齐后核对哈希、7 天没动静删掉、下载按能不能看到附件行或消息判断，都和协议一致。

### 24. 同一个文件别人已经传过，再发到聊天里会被拒（`403`），手机上一直是「没能发出」

- **位置**：`server/internal/store/sqldb/v1_files.go` 的 `StartUpload`（工作组里已有这个哈希就回 `exists: true`，不再建上传）；`server/internal/store/sqldb/v1_chat.go` 第 735 到 755 行（发消息带的文件，要么 `v1_files.created_by` 是发的人，要么发的人本来就能下载，否则 `ErrForbidden`）
- **依据**：协议 v1 第 9.2 节"文件已经有了，是 `{ "exists": true }`，不用再传"；第 11.3 节"只能带自己传上来的文件，或者自己本来就能下载的文件"。两条放在一起，照第一条做的人过不了第二条。
- **出错的具体场景**（用临时测试在服务端跑过，测试没提交）：
  1. 组员甲把一份通知 PDF 发在一个乙不在的频道，或者私信给组长。
  2. 组员乙手里也有同一份文件（比如都是从微信收到的），在大厅里发它。
  3. 乙的手机开始上传，服务端回 `exists: true`，手机不再传。
  4. 乙的消息提交时服务端回 `403 forbidden`，错误里还写着 `send_messages is required`（乙其实有这个权限）。消息在乙手机上是「没能发出」，再发也一样，除非改动文件内容。
- **把握**：中高（服务端跑过；手机上的显示按第 10 章和代码推断，没在真机上看）。照片、录音几乎不会撞上，同一份文档、同一张截图会。
- **建议**：二选一，协议和服务端一起改：
  1. 回 `exists: true` 时，记下"这个成员证明过自己有这个文件"（比如再记一条上传人），发消息时也算"自己传上来的"。代价是知道哈希、大小就能"认领"别人的文件，所以只对上传前声明的大小、类型都对得上的才算；这和协议"知道一个文件的哈希，不等于能把它发出去"的本意有冲突，要负责人定。
  2. 对看不到这个文件的人，"开始上传"不回 `exists: true`，照样让这个人传一遍，收齐核对哈希后记为这个人传过（文件本身还是只存一份）。更稳妥，也顺带堵住"用 `exists` 探测别人私信里有没有某个文件"的口子，代价是重复传一次。
  另外，这种 `403` 的错误说明不该写 `send_messages`，应当写成"不能带这个文件"之类。

## 服务端网页端登录和缓存（收尾时加看）

对照协议 v1 第 12 节看了 `server/internal/api/v1_web.go`、`v1.go` 的 `v1Auth` 和 `server.go` 的 `noStore`，以及安卓 `WebLogin.kt`。登录码 8 位、5 分钟、只能用一次，手机先读设备名再确认，确认记进操作日志 `web_login`，Cookie 是 `HttpOnly`、`SameSite=Strict`，用 Cookie 改东西要带 `X-GeoCrew-Web: 1`，用 Cookie 连实时通道要同源，都和协议一致。

### 25. 下载附件文件的回应写着"缓存一年"，和协议 12.3"`/api/v1/` 下都不进缓存"打架

- **位置**：`server/internal/api/v1_files.go` 第 146 行 `Cache-Control: private, max-age=31536000, immutable`，盖掉了 `server.go` 里 `noStore` 先设的 `no-store`
- **依据**：协议 v1 第 12.3 节"`/api/v1/` 下的回应都带 `Cache-Control: no-store`：在线工程和'不留'的数据不能进浏览器的缓存"；第 9.2 节又写"`ETag` 就是哈希，可以长期缓存"。协议自己两处说法不一样，服务端照的是 9.2。
- **出错的具体场景**：
  1. 保密团队（在线工程，ADR 0018）的组员在网吧或别人的电脑上登录网页端。
  2. 以后网页端能看照片时，照片按这条回应存进浏览器的磁盘缓存，一年内有效。
  3. 退出登录、关掉浏览器以后，照片还留在那台电脑上。
- **把握**：说法不一致是高；现在的影响低：v1 的网页端（`server/web/src`）还不下载附件，安卓用的 `HttpURLConnection` 没装缓存，所以眼下不会真的留下。等网页端加看照片的时候就会碰上。
- **建议**：协议 9.2 改成"手机自己按哈希长期保存；服务端回应仍是 `no-store`"，服务端去掉这行（或者只对不是在线工程、也没有"不留"规则的团队这样写）。手机不靠 HTTP 缓存，所以对手机没影响。

另外记一处小事，不单列：手机点了「同意」以后，网页要在登录码的 5 分钟内取走结果。电脑那边要是刚好过了 5 分钟、或者已经关了网页，这台"电脑"照样已经加成了这个成员的一台设备，只是没人拿到它的令牌。它不会被谁用上，但会一直留在设备列表里（手机上现在也没有设备列表能把它去掉）。可以让服务端在 `claim` 过期时把这种没被取走的设备一起删掉。

## 安卓上传附件文件（收尾时加看）

对照协议 v1 第 9.2 到 9.4 节看了安卓 `core/sync/.../Uploads.kt`（`sendFile`、`receiveFile`）和 `storage/.../ProjectSync.kt` 的 `push`、`sendFiles`。先传缩略图、再提交修改、再传原图，`offset_mismatch` 从服务端说的位置接着传，最后一块的回应丢了重新"开始上传"，下载断了从 `.part` 接着下、收齐核对哈希，都和协议一致。

### 26. 一个超过 1 GB 的附件会把后面所有原图都堵住，永远传不上去

- **位置**：安卓 `storage/.../ProjectSync.kt` 的 `sendFiles`（遇到任何 `ServerError` 就 `return`，这个文件留在队列里）；`storage/.../Outbox.kt` 的 `uploads`（按 `rowid` 从旧到新取）；手机上没有地方按 `/info` 的 `max_file_size` 先挡（`Client.kt` 读了 `maxFileSize`，没人用）
- **依据**：协议 v1 第 9.2 节"超过 `max_file_size`（3.3）返回 `413 too_large`"，服务端现在是 1 GB（`server/internal/store/v1/v1.go` 的 `MaxFileSize`）；第 9.4 节"原图上传失败不影响同步，下次从断点接着传"。`sendFiles` 里的注释说拒收是"成员什么都不能改、工作区归档了"这种对所有文件都一样的情况，所以停下等；`too_large` 只对这一个文件，却也这样处理。
- **出错的具体场景**：
  1. 组员在要素表单里点「添加」从相册选了一段很长的视频（比如 4K 拍了几分钟，超过 1 GB）挂到一个点上，保存、同步。
  2. 先传缩略图、提交修改都正常；轮到传原图时，这段视频排在前面，服务端回 `413 too_large`，`sendFiles` 直接停下。
  3. 下一次同步，还是先轮到它，还是停下。之后再拍的照片原图一张也传不上去，队友那边一直是「队友还没上传原图」。
  4. 团队页「立即同步」下面"还有几个文件待上传"只增不减，看不出是哪个文件卡住。
- **把握**：中高（代码对过；没在真机上传过这么大的文件）。相册里 1 GB 以上的视频不算少见。
- **建议**：`sendFiles` 里把 `too_large`（以及其他只关这一个文件的拒收）当作"这个文件传不了"：从队列里拿掉或者挪到最后，接着传别的，并告诉用户哪个附件太大、传不上去。更好的是在添加附件时就按 `max_file_size` 提示"超过团队服务器能收的大小，队友只能看到缩略图"。

### 27. 服务器的"单个附件上限"参数管不到手机上的团队，管服务器的人没法调小

- **位置**：`server/internal/config/config.go` 的 `-max-upload-mb`（默认 32）只用在 `blob.Disk.MaxSize`，而它只在协议 v0 的 `Put` 里用；协议 v1 的上传用常量 `server/internal/store/v1/v1.go` 的 `MaxFileSize`（1 GiB），`/api/v1/info` 报的也是这个常量
- **依据**：`server/README.md` 和官网 `server.md` 原来都写"单个附件上限 32 MiB"，没说只管 v0。手机上共享、加入的都是 v1 团队。这次已把两处说明改成"只管旧版的工作组，手机上的团队固定 1 GiB"。
- **出错的具体场景**：
  1. 管服务器的人用一台硬盘不大的小机器，按说明以为每个附件最多 32 MB。
  2. 组员挂了几段几百 MB 的视频，全都传上去了（v1 只看 1 GiB），硬盘很快满了。
  3. 想调小上限，改 `-max-upload-mb` 没有用。
- **把握**：高（参数和常量的用处都对过）
- **建议**：让 v1 也用这个参数（`max_file_size` 报它，`StartUpload` 按它拒），默认值另定（32 MB 对视频太小，可以默认 1 GiB）；或者另设一个 v1 的参数。再考虑每个团队的总容量上限。

## 安卓"手机上留什么、能不能导出"（收尾时加看）

对照协议 v1 第 4.9 节和 ADR 0018、0019 看了安卓 `storage/.../Keeping.kt`、`SyncAccounts.kt` 的 `online`、`Workspace.kt` 的导出动作和 `MapScreen.kt` 的菜单。有一个图层不是 `all` 就放进应用自己的目录、组长不算、导出按图层的 `keep_rows` 和 `export_data` 判断、菜单里不能导出时藏起「导出」，四种团队类型下都和协议一致。

### 28. 每个图层都"全留"、但身份没有 `export_data` 的成员，手机上照样能导出

- **位置**：安卓 `storage/.../Workspace.kt` 第 188 到 194 行（只在 `projects.isOnline` 时查 `export_data`）；`SyncAccounts.kt:175`（只有 `keep_rows` 不是 `all` 才算在线工程）；`Workspace.kt:64` 的 `exportable` 同样只看在线工程
- **依据**：协议 v1 第 4.9 节"没有 `export_data` 的都不能导出"。
- **出错的具体场景**：
  1. 组长在网页端或用接口给某个身份设了 `keep_rows: all`、`export_data: none`（四种团队类型里没有这种组合，只有自定义身份会这样；手机上现在也设不了）。
  2. 这个身份的组员打开团队工程，工程放在手机存储的 `GeoCrew` 文件夹里（因为每个图层都是"全留"），菜单里有「导出」，导出也成功。
  3. 组长以为这个人不能把数据带出去，实际上能。就算挡住导出，`GeoCrew` 文件夹里的 `.gpkg` 用数据线也能拷走。
- **把握**：中（代码对过；眼下只有自定义身份碰得到，影响小）
- **建议**：要么手机上把"没有 `export_data`"也当成要放进应用目录的条件（协议 4.9 补一句），要么协议写明"`keep_rows` 为 `all` 时 `export_data` 只是提醒，挡不住"，并在设身份的界面上提示组长。

## 安卓实时连接对照协议 v1 第 10 节（收尾时加看）

对照协议 v1 第 10.2 到 10.4 节和服务端 `internal/realtime/v1hub.go`，看了安卓 `SyncActions.followTeam`、`MapScreen.kt`、`MembersScreen.kt`、`ChatScreen.kt`、`TeamPositions.kt`。`changes`、`access_changed`、`workspace_changed` 都触发一次安静的同步，`hello` 后补同步，`4401` 关闭后不再重连，位置每 10 秒发一次、带 `client_now`，关掉共享时发 `position_stop`，这些和协议一致。

另外两点不算问题，记在这里：

- 协议 10.2 列了 `settings_changed`，第 4.3 节有 `manage_settings`、`post_announcements`，第 9.2 节说"共享设置里引用的文件"，但 v1 还没有读写共享设置的接口，服务端也从来不发 `settings_changed`（`docs/backlog.md` 的 M3 一项里已经记着"v1 的共享设置"）。看协议的人容易以为已经有了，建议在这几处标"（还没实现）"。
- 协议 13.3 的 `ai_changed`，手机没有处理，靠回答里的 `X-GeoCrew-AI-Logged` 头和每次打开助手时重读 `GET /ai` 补上，用户照样会被告知（手册第 12 章写的就是这样）。

### 29. 地图开着时，队友的位置点只会变灰、不会消失；失去"看组员位置"权限后也还在

- **位置**：安卓 `MapScreen.kt` 第 1552 到 1567 行（`teammates` 只在 `hello`、`position_stop` 和工程不再是团队的时候清掉）；`TeamPositions.kt` 的 `STALE_MS`（5 分钟变灰，不删）
- **依据**：协议 10.3"断线超过 15 分钟的，缓存的位置也会过期"、"没有这项权限的人连别人的位置都收不到"。服务端过期以后不会再发什么，手机也不按时间删。
- **出错的具体场景**：
  1. 队友开着位置共享，退出了地图（手机放兜里、回主页），没有关共享，所以不发 `position_stop`。
  2. 你一直开着地图。队友的点 5 分钟后变灰，之后几小时都停在原地，看着像人还在那里。
  3. 组长把你的身份改成没有 `view_locations`。服务端收到权限变化后不再给你发位置，但你地图上已经有的点不会消失，直到你退出地图再进来（重连时 `hello` 里没有位置，才清空）。
- **把握**：中高（代码对过；没在真机上等过这么久）。第 2 步对野外找人可能有误导，第 3 步影响小。
- **建议**：手机上超过 15 分钟（和服务端一样）的位置直接从地图上去掉，或者在名字旁边写"多久以前"；收到 `access_changed` 后重新读自己的权限，没有 `view_locations` 就清空 `teammates`。

## 服务端定时备份对照 README（收尾时加看）

对照 `server/README.md` 的"备份"一节看了 `server/internal/backup/backup.go` 和 `internal/blob/blob.go`。快照先写 `.partial` 再改名、按份数清理、附件增量复制、PostgreSQL 时不做，这些和说明一致。

### 30. 定时备份把没传完的附件也复制进备份目录，而且永远不删

- **位置**：`server/internal/backup/backup.go` 第 164 行：`Mirror` 只跳过"名字以点开头的文件"，没有跳过名字以点开头的目录；协议 v1 的分块上传把没传完的部分放在 `files/<工作组>/.uploads/<上传号>`（`internal/blob/blob.go` 第 82 行），目录名以点开头、里面的文件名不以点开头，于是照样复制。
- **依据**：那一行的注释写着"uploads in progress"，本意是跳过还没传完的文件；那是给协议 v0 的 `.upload-*` 临时文件写的，v1 的上传目录后来才加。这次用一个临时测试确认过（建 `w1/.uploads/u1`，`Mirror` 以后备份目录里有它），测试没有提交。
- **出错的具体场景**：
  1. 组员在挂一段 800 MB 的视频，传到一半时正好到了定时备份。
  2. 备份目录的 `files/` 里多了一份 400 MB 的半截文件；下一次备份时它变大了（大小不同就重新复制），又整份复制一遍。
  3. 传完以后，正式文件也复制一份；那份半截的 `.uploads/…` 留在备份目录里，按 README 的说法备份目录里的附件不会被清理，就一直在。
  4. 协议 9.2 说"7 天没有动静的上传，服务端删掉已收到的部分"，这个清理还没做（`docs/backlog.md` 记着），所以没传完就放弃的上传在服务器上和备份里都越积越多。
- **把握**：高（代码对过，临时测试确认）。备份盘小的服务器会被占满。
- **建议**：`Mirror` 里遇到名字以点开头的目录返回 `filepath.SkipDir`；顺便把 v1 上传的 7 天清理做掉。已经复制进备份目录的 `.uploads/` 可以整个删掉，恢复时用不到。
