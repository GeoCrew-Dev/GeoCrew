# 同勘 GeoCrew 服务端

同勘 GeoCrew 小组协同功能的自部署服务端参考实现，按主仓库 [`protocol/`](../protocol) 中的协议 v0 实现。单个可执行文件，无外部依赖，数据存在一个 SQLite 文件和一个附件目录里。

> 状态：早期版本。已实现工作区与邀请码、角色（组长 / 成员 / 只读）、要素增量同步与冲突处理、修改历史、附件上传下载、WebSocket 实时位置与变更通知。

## 快速部署

需要一台装有 Docker 的 Linux 服务器：

```bash
git clone https://github.com/GeoCrew-Dev/GeoCrew.git
cd GeoCrew/server
docker compose up -d          # 拉取已发布的镜像；还没有发布版本时加 --build 在本机构建
curl -k https://localhost:8080/api/v1/info
docker compose logs geocrew | grep fingerprint   # 证书的公钥指纹，组员加入时核对
```

数据保存在 Docker 卷 `geocrew-data`（容器内 `/data`）。

安卓客户端只通过 HTTPS 连接服务器（系统默认禁止明文 HTTP）。服务端默认自己说 HTTPS，用的是自签证书（[ADR 0014](../docs/adr/0014-certificates.md)）：第一次启动时生成，存在数据目录的 `tls/` 里，启动日志打印它的公钥指纹（`fingerprint=…`）。手机只认这个公钥，不需要域名和证书机构；IP 变了只要在手机上改地址。`tls/` 丢了会生成新的证书，手机就连不上了，要重新核对指纹；`admin backup 目录` 会把它一起备份，见「备份」。

有域名的，也可以在前面放一层 HTTPS 反向代理，例如 Caddy，这时服务端改用明文（`GEOCREW_TLS=off`）：

```
geo.example.org {
    reverse_proxy localhost:8080
}
```

也可以不要代理，让服务端自己申请，见下面的「正式证书」。

Caddy 会自动申请证书，并原样转发 WebSocket。放在反向代理后面时请设置 `GEOCREW_TRUST_PROXY=true`，否则所有人共用一个限流额度。已经有证书文件（Let's Encrypt 等）的，用 `GEOCREW_TLS=files` 加 `GEOCREW_TLS_CERT`、`GEOCREW_TLS_KEY`；证书只在启动时读取，续期后要重启服务端。

**从旧版本升级**：以前的版本只说明文 HTTP，新版本默认改说 HTTPS。已经放在反向代理后面的，升级前先设 `GEOCREW_TLS=off`，否则代理转发过来的请求都会失败。

### 正式证书

手机不需要正式证书。要用浏览器打开网页端又不想看到警告、要接 AI 工具或 QGIS 的，可以让服务端自己向 [Let's Encrypt](https://letsencrypt.org/) 申请，免费，到期前自动续（实验：还没连过真的 Let's Encrypt）：

```bash
geocrew-server -addr :443 -data /var/lib/geocrew -tls acme -acme-hosts 203.0.113.5,geo.example.org -acme-agree
```

- `-acme-hosts` 写这台服务器的**公网 IP 或域名**，几个用逗号隔开，不带 `https://` 和端口。`192.168.…` 这类内网地址申请不到，接着用默认的自签证书。
- `-acme-agree` 是你同意 Let's Encrypt 的[用户协议](https://letsencrypt.org/repository/)。域名和 IP 会登记在公开的证书记录里，别人查得到。
- **80 端口要从外面打得开**：云主机的安全组、防火墙都要放行，也不能被别的程序占着。只在申请的那一会儿用它，平时不听。80 不行、443 可以的，加 `-acme-http ""`，并让服务端就在 443 上（`-addr :443`）。
- 端口可以不是 443，手机和网页照样写 `https://203.0.113.5:8080`。
- **组员的手机什么都不用做**：用的还是 `tls/` 里那把密钥，指纹不变。没申请到时先用自签证书顶着，大家照样能同步。
- 给 IP 的证书只有约 6 天，过一半就续，所以服务器要能一直连外网。
- 成没成看日志（`certificate from the authority` 或 `no certificate from the authority`，后面有原因和下次什么时候再试），管理页的概览里也有到期时间；续不上时那里是红的，写着上次为什么没成。**过期以后浏览器、AI 工具、QGIS 都连不上**，没固定过指纹的手机（加入时服务器已经有正式证书的）也连不上，所以隔几天看一眼。
- Docker：在 `docker-compose.yml` 里加上 `"80:80"` 这个端口，和 `GEOCREW_TLS: "acme"`、`GEOCREW_ACME_HOSTS`、`GEOCREW_ACME_AGREE: "true"`。用 `-acme-http ""` 的写 `GEOCREW_ACME_HTTP: ""` 和 `"443:8080"`。
- 单位有自己的证书机构、支持 ACME 的，用 `-acme-directory` 写它的目录地址；它的根证书要先装进这台机器。

## 不用 Docker

从主仓库的 [Releases](https://github.com/GeoCrew-Dev/GeoCrew/releases)（标签以 `server-v` 开头的）下载对应平台的程序（`geocrew-server-linux-amd64` 等），先核对 `SHA256SUMS`：

```bash
sha256sum -c SHA256SUMS --ignore-missing
chmod +x geocrew-server-linux-amd64 && mv geocrew-server-linux-amd64 /usr/local/bin/geocrew-server
geocrew-server -addr :8080 -data /var/lib/geocrew
```

或者自己编译：`go build -o geocrew-server ./cmd/geocrew-server`。用 systemd 托管时建议 `Restart=on-failure`，程序文件所在目录要让服务用户可写，才能在管理页一键更新。

## 更新

每次发布都附带各平台程序、`SHA256SUMS` 和更新说明（按提交记录自动生成）。服务端每天查一次有没有新版本，有就在日志里提示一行；不想联网检查可以设 `GEOCREW_UPDATE_CHECK=false`，用自己的镜像源可以设 `GEOCREW_UPDATE_URL`（GitHub 接口格式：发布列表，或者单个版本）。默认读主仓库的发布列表，只认标签以 `server-v` 开头的版本，规则见 [`protocol/docs/releases.md`](../protocol/docs/releases.md)。

**管理页**：设 `GEOCREW_ADMIN_ADDR=127.0.0.1:9181` 后，在这个地址另开一个管理页，显示当前版本、数据库、最新版本和更新说明，以及概览：各工作组的组长、成员数、记录数、附件占用和最近活动，数据库大小、剩余磁盘空间和定时备份（`/api/overview` 给出同样内容的 JSON，带令牌访问）。令牌用 `GEOCREW_ADMIN_TOKEN` 指定（至少 16 位），不指定就在数据目录生成 `admin-token` 文件（只有服务用户可读）。管理页能替换程序，请只监听本机，用 `ssh -L 9181:127.0.0.1:9181 服务器` 访问，不要通过反向代理公开。

**一键更新（单文件部署）**：在管理页点「更新到 x.y.z」，或者运行 `geocrew-server -data /var/lib/geocrew admin update apply`。过程是：

1. 下载本平台程序，按 `SHA256SUMS` 校验，校验不符直接丢弃；
2. SQLite 先备份数据库到 `数据目录/update/`（保留最近 3 份），再用新程序在副本上跑一遍数据库升级，失败就不换；PostgreSQL 不会自动备份，请先 `pg_dump`；
3. 旧程序改名为 `geocrew-server.prev`，新程序放到原位置；
4. 管理页触发的更新会自动重启进新版本（Linux、macOS）；命令行更新需要再 `systemctl restart geocrew-server`；
5. 新版本启动后 60 秒内要通过自己的健康检查，否则自动换回旧程序、恢复更新前的数据库并重启（这一分钟里收到的改动会丢失，所以尽量挑没人同步的时候更新）。启动后崩溃退出的，下次启动直接回滚。

`admin update` 只查看、`admin update status` 看上次更新结果、`admin update rollback` 在更新成功之后手动换回旧程序（不动数据库）。开发版本（自己编译、版本号是 dev）不会被更新替换。

**Docker**：容器里的程序随镜像更新，管理页会给出命令：

```bash
docker compose pull && docker compose up -d
```

想全自动的话可以加 [Watchtower](https://containrrr.dev/watchtower/) 这类工具定时拉新镜像。数据在数据卷里，换镜像不影响；建议先 `admin backup` 一份。固定版本用 `GEOCREW_TAG=0.2.0 docker compose up -d`。

**发布新版本**（维护者）：在主仓库打 `server-v0.2.0` 这样的标签并推送，根目录的 `server-release.yml` 工作流会跑测试，编译 linux/amd64、linux/arm64、darwin/amd64、darwin/arm64、windows/amd64 程序（不再提供 32 位版本），生成 `SHA256SUMS` 和更新说明（只收 `server/` 下的提交），推送 `ghcr.io/geocrew-dev/geocrew-server` 多架构镜像（`0.2.0` 和 `latest`）。带 `-rc.1` 这类后缀的标签发成预发布，不会推 `latest`。

## 配置

命令行参数优先于环境变量。

| 参数 | 环境变量 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `-addr` | `GEOCREW_ADDR` | `:8080` | 监听地址 |
| `-tls` | `GEOCREW_TLS` | `self` | `self`：自签证书，第一次启动时生成在数据目录的 `tls/`，手机固定它的公钥；`files`：用下面两个文件；`acme`：自己申请正式证书，见「正式证书」；`off`：明文 HTTP，只用于 HTTPS 反向代理后面或本机测试 |
| `-tls-cert` | `GEOCREW_TLS_CERT` | 空 | `-tls files` 时的证书链（PEM） |
| `-tls-key` | `GEOCREW_TLS_KEY` | 空 | `-tls files` 时的私钥（PEM） |
| `-acme-hosts` | `GEOCREW_ACME_HOSTS` | 空 | `-tls acme` 时必填：公网 IP 或域名，逗号隔开 |
| `-acme-agree` | `GEOCREW_ACME_AGREE` | `false` | `-tls acme` 时必填：同意证书机构的条款 |
| `-acme-email` | `GEOCREW_ACME_EMAIL` | 空 | 证书机构联系你用的邮箱，可以不填 |
| `-acme-http` | `GEOCREW_ACME_HTTP` | `:80` | 证书机构来核对时在这里回答，外面看必须是 80 端口；设成空就在 `-addr` 上回答，外面看必须是 443 端口 |
| `-acme-directory` | `GEOCREW_ACME_DIRECTORY` | Let's Encrypt | 证书机构的 ACME 目录地址 |
| `-name` | `GEOCREW_NAME` | `GeoCrew Server` | 服务器显示名称 |
| `-data` | `GEOCREW_DATA_DIR` | `./data`（镜像内 `/data`） | 数据库与附件目录 |
| `-database` | `GEOCREW_DATABASE_URL` | 空 | PostgreSQL 连接地址（`postgres://…`）；留空用数据目录里的 SQLite，见下文 |
| `-max-upload-mb` | `GEOCREW_MAX_UPLOAD_MB` | `1024` | 单个附件上限（MiB），手机上共享、加入的团队和旧版的工作组都按它。手机上超过的文件不会传，团队页写着有几个、上限是多少；调大以后下次同步再传。以前这个参数默认 32、管不到手机上的团队，旧的 `docker-compose.yml` 里写着 `GEOCREW_MAX_UPLOAD_MB: "32"` 的，升级前先删掉这一行，不然手机上大于 32 MB 的视频传不上来 |
| `-log-level` | `GEOCREW_LOG_LEVEL` | `info` | `debug` / `info` / `warn` / `error` |
| `-log-format` | `GEOCREW_LOG_FORMAT` | `text` | `text` 或 `json` |
| `-disable-create` | `GEOCREW_DISABLE_CREATE` | `false` | 不再接受新建工作组（自己的组建好后可打开） |
| `-trust-proxy` | `GEOCREW_TRUST_PROXY` | `false` | 在反向代理后面时打开，按 `X-Forwarded-For` 识别客户端 |
| `-join-per-minute` | `GEOCREW_JOIN_PER_MINUTE` | `10` | 每个客户端地址每分钟可尝试新建 / 加入的次数，防止猜测邀请码 |
| `-push` | `GEOCREW_PUSH` | `true` | 向组员登记的推送地址发通知（UnifiedPush） |
| `-push-allow-private` | `GEOCREW_PUSH_ALLOW_PRIVATE` | `false` | 允许推送地址在内网、本机或用 http（推送分发器和服务端在同一局域网时打开） |
| `-ai-allow-private` | `GEOCREW_AI_ALLOW_PRIVATE` | `false` | 允许团队的模型服务在内网、本机或用 http（局域网里自己跑模型时打开），见协议 v1 13.4 |
| `-lan-only` | `GEOCREW_LAN_ONLY` | `false` | 只回答本机、私有地址和链路本地地址的请求（组长手机当服务端时用，ADR 0021） |
| `-backup-dir` | `GEOCREW_BACKUP_DIR` | 空 | 定时备份放到这个目录（只用于 SQLite），空表示不定时备份 |
| `-backup-every` | `GEOCREW_BACKUP_EVERY` | `24h` | 定时备份间隔，至少 `10m` |
| `-backup-keep` | `GEOCREW_BACKUP_KEEP` | `7` | 保留最近几份数据库快照 |
| `-metrics-addr` | `GEOCREW_METRICS_ADDR` | 空 | 在这个地址另开一个端口提供 `/metrics`（Prometheus 文本格式），如 `127.0.0.1:9180`；空表示不提供 |
| `-admin-addr` | `GEOCREW_ADMIN_ADDR` | 空 | 管理页地址（版本、更新说明、一键更新、工作组与备份概览），如 `127.0.0.1:9181`；空表示不开 |
| `-admin-token` | `GEOCREW_ADMIN_TOKEN` | 空 | 管理页令牌，至少 16 位；空则生成在数据目录的 `admin-token` |
| `-update-check` | `GEOCREW_UPDATE_CHECK` | `true` | 每天检查一次新版本并写日志 |
| `-update-url` | `GEOCREW_UPDATE_URL` | GitHub Releases | 版本检查地址（GitHub 接口格式，自建镜像或分叉时改） |
| `-healthcheck` | 无 | 空 | 探一下这个地址的 `/healthz` 就退出，Docker 镜像的健康检查用它 |
| `-version` | 无 | | 打印版本号后退出 |

### 使用 PostgreSQL

默认的 SQLite 单文件对一般野外小组足够，不需要改。已经有 PostgreSQL（12 及以上），或者想在几台机器上跑多个服务端进程共用一个库时，可以改用它：

```bash
createdb geocrew
geocrew-server -data /var/lib/geocrew -database "postgres://geocrew:密码@localhost/geocrew"
```

首次启动自动建表；多个进程同时启动时用咨询锁保证只迁移一次。附件仍放在 `-data` 目录的 `files/` 下，多台机器时需要共享这个目录（NFS 等）。两种数据库存的内容完全相同（时间和 GeoJSON 都按原文保存），不需要 PostGIS。已有的 SQLite 数据可以原样搬过去（成员令牌、邀请码、记录序号、讨论和修改历史都保留，组员手机不用重新加入）：先停掉服务，建好空库，再运行

```bash
geocrew-server -data /var/lib/geocrew admin copy "postgres://geocrew:密码@localhost/geocrew"
```

然后加上 `-database` 启动。目标库里已有工作组时会拒绝复制；复制在一个事务里完成，失败不会留下半套数据。反方向也可以：`admin copy /path/new.db` 把 PostgreSQL 的数据复制成一个 SQLite 文件。备份改用 `pg_dump`，`admin backup` 只用于 SQLite。

## 管理命令

同一个可执行文件带有运维命令，直接读写数据目录，服务运行时也可以用：

```bash
geocrew-server -data /var/lib/geocrew admin workspaces          # 列出工作组
geocrew-server -data /var/lib/geocrew admin members 3f9a        # 成员与当前邀请码
geocrew-server -data /var/lib/geocrew admin invite 3f9a         # 更换邀请码
geocrew-server -data /var/lib/geocrew admin role 3f9a 7c21 leader
geocrew-server -data /var/lib/geocrew admin revoke 3f9a 7c21
geocrew-server -data /var/lib/geocrew admin archive 3f9a        # 归档（reopen 重新打开）
geocrew-server -data /var/lib/geocrew admin update              # 有没有新版本（apply 安装，见「更新」）
# Docker：docker compose exec geocrew geocrew-server admin workspaces
```

上面这些只管旧版（协议 v1 以前）的工作组。手机上现在共享、加入的团队用这几条：

```bash
geocrew-server -data /var/lib/geocrew admin teams               # 列出团队
geocrew-server -data /var/lib/geocrew admin team-members 5b2e   # 团队现在的成员
geocrew-server -data /var/lib/geocrew admin team-leader 5b2e 9d40   # 把组长转给这个成员
geocrew-server -data /var/lib/geocrew admin team-reopen 5b2e        # 重新打开已解散的团队
```

工作组、团队和成员可以只写 ID 的开头几位。团队的组长丢了手机、没来得及记下换机码时：先 `team-members` 找到要接手的队友，再 `team-leader` 把组长转给这个人；这一步记进团队的操作日志（"由谁做的"一栏是空的，表示管服务器的人做的）。新组长在手机上同步一次就能管理团队，再给原组长生成换机码。

`team-reopen` 重新打开组长在手机上解散的团队。组长的手机还在的，不用这条：在手机上那个工程的团队页点「重新打开原来的团队」就行。手机丢了、换了的才用，打开以后组长还是原来那个人，没人能管理：接着用 `team-leader` 把组长转给还在用的队友。

旧版工作组的组长换了手机、旧设备找不回来时：用 `invite` 拿到新邀请码，在新手机上加入，再用 `role` 把新设备设为组长，最后 `revoke` 掉旧设备。

## 监控

设了 `GEOCREW_METRICS_ADDR` 后，服务端在这个地址另开一个端口，`GET /metrics` 返回 Prometheus 文本格式的指标，Prometheus、VictoriaMetrics、Grafana Agent 都能直接抓取，`curl` 也能看：

- `geocrew_http_requests_total`：按方法、路由模板（如 `GET /api/v0/workspaces/{ws}/features`，不含具体 ID）和状态码计数
- `geocrew_http_request_duration_seconds`：按路由模板的耗时直方图
- `geocrew_realtime_connections`：实时通道连接数，分组员设备和网页查看（手机现在建的团队，连接都算组员设备）
- `geocrew_realtime_workspaces`、`geocrew_workspaces`：有人在线的工作组数、服务器上的工作组总数（都连同手机现在建的团队一起数）
- `geocrew_uptime_seconds`：运行时长

这个端口不做鉴权，请只监听本机或内网地址，不要通过反向代理公开。

## 备份

```bash
geocrew-server -data /var/lib/geocrew admin backup /backups/        # 一个目录：数据库、附件、服务器密钥都在里面
```

服务运行时也能备份，数据库是一致的副本。目录里有三样东西：

- `geocrew-年月日-时分秒.db`（UTC 时间）：数据库，每备份一次多一份；
- `files/`：照片、录音等附件，只复制新的；
- `tls/`：**服务器的密钥**。手机靠它认这台服务器，丢了以后每个人都要重新核对「服务器身份码」。别人拿到它就能冒充这台服务器，备份目录不要给别人看，也不要放进公开的网盘。

也可以让服务端自己定时备份：设 `GEOCREW_BACKUP_DIR`（最好在另一块盘或挂载的网络存储上），启动约一分钟后备份一次，之后每隔 `GEOCREW_BACKUP_EVERY` 一次，内容和上面一样，数据库只保留最近 `GEOCREW_BACKUP_KEEP` 份。服务器上清理掉的附件在备份里保留，因为较早的数据库可能还引用它们。失败只记日志，下一次照常重试。

目标写成一个文件名（`admin backup /backups/x.db`）时只备份数据库，附件和密钥要另外复制。每个工作组目录下的 `.uploads/` 放的是还没传完的附件，不用备份。

用 PostgreSQL 时数据库用 `pg_dump`，`files/` 和 `tls/` 自己复制，定时备份的设置会被忽略。

### 换一台机器，或者从备份恢复

组员的手机不用重新加入：令牌、身份、数据都在备份里。

1. **旧机器还在**：先停掉服务端（`docker compose stop` 或 `systemctl stop geocrew-server`），再备份一次，这样最后传上来的也在里面。
2. 把备份目录拷到新机器，装好同一个版本（或更新）的程序，数据目录要是空的：

   ```bash
   geocrew-server -data /var/lib/geocrew admin restore /backups/
   ```

   用的是目录里最新的一份；要用较早的，写那个 `.db` 文件的路径。旧机器只剩一块硬盘的，直接写它的整个数据目录也行。
3. 看它打印的团队数、人数、附件数对不对，「服务器密钥」是不是「和原来的一样」，再启动服务端。
4. **地址变了的**：每个组员在手机的团队页点「服务器」，填新地址，点「换过去」。有域名的，把域名指到新机器就行，手机上什么都不用改。
5. 确认大家都连得上以后，再处理旧机器。**旧的那台不要再启动**，不然有人传到旧的、有人传到新的，两边合不到一起。

备份以后、坏掉以前才传上来的修改，新服务器上没有。它们只在传过、拉过它们的手机上，**而且手机上的那份也不安全**：

- 手机以为已经传过了，不会自己再传一遍，新加入的人看不到；
- 恢复以后只要有人改了其中一条，这一条里备份以后改过的别的字段，在每台手机上都会退回备份时的值，没有提示；
- 备份以后新加的一条，恢复以后再改它，传上去的只有改的那个字段，没有位置。

所以用较早的备份恢复时，**启动新服务端之前**，先让每台手机不联网打开工程，把整个工程导出成 GeoPackage 留一份（「菜单」→「数据」→「导出」）；恢复以后照着这份把缺的补上。定时备份隔得越短，要补的越少。让手机自己补的办法记在[待办](../docs/backlog.md)里。

**要用 `admin restore`，不要自己把 `.db` 改名放进去**：手机记着服务器给过的编号，恢复出来的旧数据库会把同样的编号再发一遍，手机就以为新的修改自己都看过了，漏掉不拉，还会不提醒就盖掉别人的。`restore` 会让编号跳过去。已经手工放好的、或者用 `pg_restore` 恢复的，启动之前运行一次 `geocrew-server -data /var/lib/geocrew admin restored`（PostgreSQL 加上 `-database`）。

### 清理附件

```bash
geocrew-server -data /var/lib/geocrew admin files 3f9a          # 只统计
geocrew-server -data /var/lib/geocrew admin files 3f9a prune    # 删除没有记录引用的附件
```

组员删掉照片或删掉记录后，原图仍留在服务器上。`files` 列出工作组附件占用的空间、被记录引用的数量、没有任何记录引用的数量，以及记录引用了但服务器上还没有的数量（通常是组员还没联网上传）。`prune` 只删除没有引用、而且上传超过 1 天的附件：记录任何一个历史版本里出现过的照片和录音都算有引用，因为「修改历史」可以把它恢复回来；组长共享的叠加图（共享设置的 `overlays`）也算有引用；应用总是先传照片再传记录，所以新传的附件会保留。建议先备份再清理。

### 删除工作组

```bash
geocrew-server -data /var/lib/geocrew admin delete 3f9a           # 只列出将删除的内容
geocrew-server -data /var/lib/geocrew admin delete 3f9a confirm   # 真的删除
```

项目结束但数据还要留着看时，先让组长在应用里「归档」工作组（`PATCH /api/v0/workspaces/{id}`，`{"archived": true}`，也可以顺便改名）：归档后记录、设置、讨论和附件都只能读不能改，邀请码不能再加入，`admin workspaces` 在名称后标「已归档」，组长随时可以重新打开；运维也可以用 `admin archive` / `admin reopen`。确实不再需要时，`delete` 永久删除整个工作组：成员和令牌（查看链接一并失效）、全部记录和修改历史、讨论、推送登记和附件目录。不加 `confirm` 只显示工作组名称、成员数、记录数和附件占用的空间。删除不可恢复，请先 `backup`；组员手机上的数据不受影响，仍可以导出。定时备份的快照里还会留着它，按保留份数逐渐淘汰，备份目录里的附件需要手动删除。

## 导出数据

```bash
geocrew-server -data /var/lib/geocrew admin export 3f9a /tmp/北山填图.geojson
```

把工作组当前的全部记录（不含已删除的）导出成一个 GeoJSON，QGIS、ArcGIS 可以直接打开，属性原样保留。组员也可以带着自己的令牌请求 `GET /api/v0/workspaces/{id}/export.geojson` 下载同样的文件。

目标文件以 `.zip` 结尾时导出为**工程包**（和安卓端「导出工程包」同一种格式）：

```bash
geocrew-server -data /var/lib/geocrew admin export 3f9a /tmp/北山填图.zip
```

包里有全部记录、记录引用的照片和录音（`audio/` 目录）以及工作组的记录表单，安卓端在工程列表右上角「导入」即可打开为一个新工程（不绑定工作组），适合季末归档或交给不在组里的人。组员同样可以请求 `GET /api/v0/workspaces/{id}/export.geocrew.zip` 下载。

目标文件以 `.csv` 结尾时导出**样品清单**：每件样品一行（编号、类型、所在记录、坐标、岩性、采样时间、备注），按编号自然排序，和安卓端「样品清单」同样的列，可直接改成送样单；样品带化验结果（协议 §6.4 `results`）时，每个分析项在后面多一列。组员请求 `GET /api/v0/workspaces/{id}/export.samples.csv?tz_offset=480` 也能下载（`tz_offset` 是采样时间所用时区，单位分钟，默认 UTC）；以 `=`、`+`、`@` 开头的单元格会加上 `'`，防止表格软件当成公式执行。

目标文件以 `.sections.csv` 结尾时导出**实测剖面分层表**：每个剖面的每一层一行（剖面、层号、起止斜距、岩性、产状及来源、真厚度、备注），厚度按协议第 6.5 节由导线和产状算出，没有实测产状的层借用最近一层并注明「借用」。组员请求 `GET /api/v0/workspaces/{id}/export.sections.csv` 也能下载。

目标文件以 `.boreholes.csv` 结尾时导出**钻孔分层表**：每个钻孔的每一层一行（孔号、孔口经纬度和高程、终孔深度、水位埋深、层号、层顶和层底深度、厚度、岩性、描述），层顶取上一层的层底，规则见协议第 6.11 节，列与安卓端的「钻孔分层表」一致。组员请求 `GET /api/v0/workspaces/{id}/export.boreholes.csv` 也能下载。

目标文件以 `.structures.csv` 结尾时导出**产状表**：每条面状产状（倾向、倾角、走向，断层和地质界线注明线型）和线状构造（倾伏向、倾伏角、线理或擦痕等类型，协议第 6.12 节）各一行，带位置和岩性；同一条记录两种都有就占两行。角度列是纯数字，可直接粘进赤平投影软件。列与安卓端的「产状表」一致，组员请求 `GET /api/v0/workspaces/{id}/export.structures.csv` 也能下载。

目标文件以 `.workload.csv` 结尾时导出**工作量统计**：每天每个组员一行，列出新建记录、其中的地质点、修改次数、样品、照片和轨迹里程，每人最后有一行合计。记录的创建人和创建日按它最早的一个版本算；样品和照片按采样、拍摄时间计到记录创建人名下（多人共用一条记录时会偏向创建人）；已离开工作组的人显示为「已离开的组员」。按服务器所在时区分天。组员请求 `GET /api/v0/workspaces/{id}/export.workload.csv?tz_offset=480`（本地时区比 UTC 快的分钟数）也能下载，网页查看页的按钮会带上浏览器时区。

目标文件以 `.routes.csv` 结尾时导出**地质路线记录表**：每条路线一个目的行、按走过的顺序每个点一行（点号、类型、坐标、海拔、岩性、产状、点上描述、至下一点描述）和一个小结行，路线按日期和路线号排序，格式与安卓端「地质路线记录表」相同（协议第 6.6 节）。组员请求 `GET /api/v0/workspaces/{id}/export.routes.csv` 也能下载（能力名 `routes`）。

**记录核对**：`GET /api/v0/workspaces/{id}/checks` 列出值得再看一眼的记录：编号重复、样品编号重复、没有位置、定位精度差（默认超过 ±30 米）、位置离群（离其他记录 50 千米以上）、路线点已删除，规则与安卓端「待核对」相同（能力名 `checks`）。网页查看页有「待核对」按钮，把这些记录和原因列出来。

目标文件以 `.kml` 结尾时导出 **KML**：每条有位置的记录一个地标，名称、备注、其余属性（ExtendedData）都带上，颜色按记录自带的 simplestyle 或组长设的共享图例（协议 §2.2 `legend`），在奥维互动地图、Google Earth 里打开即是同一套配色。组员请求 `GET /api/v0/workspaces/{id}/export.kml` 也能下载（能力名 `kml`）。轨迹写成 KML 的时间范围（开始、结束时间），Google Earth 的时间滑块可用；逐点时间 `times_s` 不列进属性。

目标文件以 `.gpx` 结尾时导出 **GPX 1.1**：点成为航点，轨迹成为航迹（记录带逐点时间 `times_s` 时每个点都有时间，协议 §6.13），其他线（地质界线、路线、剖面线）成为航线，面没有 GPX 形式不导出。可导入 GPS 手持机、两步路、奥维等户外软件。组员请求 `GET /api/v0/workspaces/{id}/export.gpx` 也能下载（能力名 `gpx`）。

目标文件以 `.gpkg` 结尾时导出 **GeoPackage**：QGIS、ArcGIS 等桌面 GIS 直接打开的单文件数据库，点、线、面各一张表（「点记录」「线记录」「面记录」，经纬度 EPSG:4326），每条记录一行：记录 id、类型、名称、备注、岩性、产状、线型、集合时间、颜色（自带的或共享图例的）、最后修改人和时间，以及全部属性的 JSON。组员请求 `GET /api/v0/workspaces/{id}/export.gpkg` 也能下载（能力名 `gpkg`），网页查看页有「下载 GeoPackage」按钮。

## 在 QGIS 里直接打开团队的数据

新版（协议 v1）的团队可以在 QGIS、ArcGIS、GDAL 里直接打开，用的是标准接口 OGC API – Features（协议 v1 第 17 节，能力名 `ogc`）：只读，手机上新采的同步上来以后，刷新就看得到。QGIS 4.4.1、GDAL 3.13.3 接过（实验）。

1. **建令牌**：手机上团队页「在 QGIS 里打开」→「新建令牌」，记下地址和令牌。令牌只显示一次，只能读，随时能作废，和手机的令牌不通用；要有导出权限。
2. **QGIS**：「图层」→「添加图层」→「添加 WFS / OGC API – Features 图层」→「新建」。
   - 「URL」填 `https://服务器地址:端口/ogc`，所有团队都是这一个地址，是哪个团队看令牌；
   - 「身份验证」选「基本」，用户名随便填，密码填令牌（大小写、横线都不计较）；
   - 「版本」选「OGC API - Features」，确定，再点「连接」，选图层，「添加」。
3. **定时刷新**：图层属性 →「渲染」→「按间隔刷新图层」，填 60 秒，就是准实时。
4. **命令行**：`GDAL_HTTP_USERPWD="qgis:令牌" ogr2ogr 团队.gpkg OAPIF:https://服务器地址:端口/ogc` 把看得到的图层都存成一个 GeoPackage。

- **自签证书**（默认就是）：QGIS 第一次连接时弹出 SSL 错误，点「保存 SSL 服务器例外」以后只认这张证书。窗口里的指纹和手机上的身份码不是同一种算法，不能拿来对，所以第一次请在信得过的网络（单位内网）里连。GDAL 要设 `GDAL_HTTP_UNSAFESSL=YES`，这样每次都不核对服务器是谁，只在信得过的网络里用。有正式证书的两样都不用。
- **看得到什么**：和这个人能导出的一样。组员离队以后不能留的数据，QGIS 里也没有。组长看得到全部。
- **坐标系**：用图层自己的坐标系，数和手机上存的一样。服务器换算不了的坐标系（比如 WKT 写的兰勃特投影），那个图层不列出来。
- **还没有要素的图层**，QGIS 不知道它是点是线，会当成没有图形的表：等有了数据再添加。
- 照片和录音不在里面。
- **反向代理**：要原样转发 `Host`，并带上 `X-Forwarded-Proto: https`（Caddy 默认都做了），不然给 QGIS 的下一页地址会是 `http://`。

## 电脑端查看

（旧版工作组，协议 v0）组长可以在手机上生成一个**查看链接**（`POST /api/v0/workspaces/{id}/view-links`，有效期 1 到 24 小时，默认 24 小时；拿到链接的人不用登录就能看，所以只有组长能生成，也不能更长），在电脑浏览器打开服务端的 `/view/` 页面，就能看到工作组的全部记录、照片、录音、组员的实时位置和最近半小时的足迹、组长设的岩性 / 地层图例配色、每人今天的记录 / 样品 / 轨迹、组内消息和记录下的讨论（组内公告、最近 6 小时的紧急消息、最近一次点名的回应情况、在外的人（超时标红）和下一次集合置顶，谁求助、谁还没回应一眼可见）、产状符号（断层等线上的产状画在线的中点）和地质界线 / 断层线型（右上角可开山体阴影，看地形起伏；组长共享了底图或叠加图时，左上角可选共享底图，图例里可开关叠加图；列表上方可按组员和日期筛选，地图同步只显示筛出的记录；轨迹带逐点时间时，地图下方可拖动或播放回放，看当时每人走到了哪里，点开轨迹可看起止时间、行进时间与平均速度和停留处），并下载 GeoJSON、KML、GPX、工程包、样品清单、剖面分层表、钻孔分层表、产状表或工作量统计（钻孔记录在地图上点开可看孔深、水位和分层）。适合组长在驻地或办公室里看全组进度。

链接只能读：不能改记录、不能留言或发紧急消息、不能上报位置，打开网页也不会让这名组长显示为「在线」。令牌放在网址的 `#` 后面，浏览器不会把它发给服务端，所以不会出现在访问日志里。`DELETE /api/v0/workspaces/{id}/view-links` 撤销自己生成的全部链接，生成的人被移出时链接一并失效。

页面用 MapLibre GL（从 unpkg 加载，带完整性校验）和 OpenStreetMap 底图，在服务端没有其他依赖。共享底图直接从图源加载，所以只有 https 地址的图源能在这个页面上显示（浏览器会拦下 https 页面里的 http 请求），手机上不受这个限制。如果部署在内网、电脑上不了外网，这个页面打不开地图，其余接口不受影响。

## 接入 AI 工具（MCP）

协议 v1 的团队：登录网页，在「管理」的「接入 AI 工具」里建一个链接，得到地址（`/api/v1/workspaces/{id}/mcp`）和请求头，填到 AI 工具里。能查图层、要素、统计、任务；组长打开以后还能派任务。看得到多少按建链接的人算，不能导出的不给。详见协议 v1 第 18 节。用自签证书的服务器，多数 AI 工具不肯连，要换成正式证书，或者放在反向代理后面。

下面是旧协议（v0）的：

`POST /api/v0/workspaces/{id}/mcp` 是一个只读的 [MCP](https://modelcontextprotocol.io) 服务端，支持 MCP 的聊天客户端或编辑器接上后，可以直接问「今天谁采了哪些样」「找一下片麻岩的点」「还有哪些记录要补」。在应用的工作组页点「接入 AI 工具」，选好有效期，就会得到地址和一个只读令牌（已打开的电脑查看页上也有「接入 AI 工具」按钮，用的是这个查看链接的令牌）；在 AI 客户端里添加一个远程（Streamable HTTP）MCP 服务器，地址填它，请求头加 `Authorization: Bearer 令牌`。

令牌就是一个查看链接的令牌：只能读、到期失效，「撤销我生成的全部链接」随时收回。工具有九个：工作组概况、找记录（按词、种类、修改人、日期、某处附近）、看一条记录的全部内容、待核对清单、查组长共享的参考图层（某处在哪个图斑、附近有哪些断层）、每天每人的工作量、最近的组内消息、组员最近共享的实时位置、任务指派，改动仍在手机应用里做。详见协议第 11 节。

想让 AI 工具也能动手，组员可以 `POST /api/v0/workspaces/{id}/ai-links`（可带 `{"hours": 1–24}`，默认 8 小时）拿一个 `a_` 开头的 AI 写入令牌：它只在 MCP 地址上有效，按生成者本人的身份和角色写入，多出两个工具：留言（全组或某条记录下）和改任务状态。组长在 `ai_limits` 里禁止的类别（如 `send`、`edit`）会被拒绝，归档的工作组不能写。「撤销我生成的全部链接」同样收回它。应用里还没有生成按钮。

## 推送通知

组员可以登记一个推送地址（`PUT /api/v0/workspaces/{id}/push`），之后有新的组内消息、有人在记录下留言、或者有记录被指派给自己时，服务端会向这个地址 POST 一条很短的 JSON。组员发出的**紧急消息**（求助或集合，`urgent: true`）会发给其他所有登记了地址的组员，不受订阅类型限制；只读成员不能发普通消息，但可以发紧急消息。组长可以发起**点名**（`roll_call: true`，例如收工前让大家报平安），通知发给全组，组员的回应（`answer_to` 指向点名）只通知发起的组长，同样不受订阅类型限制，只读成员也能回应。组员单独出去前可以**报外出**（`back_by` 写预计返回时间，正文写去向），回来报**已返回**（`back_from` 指向那条外出，本人或组长都能报）；过了时间还没报返回，服务端每分钟检查一次，给全组发一条 `overdue` 推送，每条外出只发一次。组长在共享设置里发了新的**组内公告**（`notice` 键）时，其他组员收到一条 `notice` 推送；只改别的设置或撤下公告不推送。这和 [UnifiedPush](https://unifiedpush.org/) 的做法一致：手机上装一个分发器（如 ntfy），由它把通知唤醒到同勘，不依赖谷歌服务，分发器也可以自己部署。

通知里只有类型、工作组、记录 ID、发送者 ID 和序号，不含消息正文或记录内容，因为分发器常常是第三方运营的；应用被唤醒后再通过有身份验证的接口取详情。登记时带上设备的 Web Push 密钥（`keys: {p256dh, auth}`）后，通知还会按 RFC 8291（aes128gcm）加密，分发器只能看到密文；实现用 RFC 附录的示例数据做了校验。为防止服务端被用来探测自己所在的内网，默认只向公网 https 地址投递，连接时还会检查解析出的 IP；分发器在局域网内时打开 `-push-allow-private`。分发器回复 404 / 410 时登记会被自动删除，组员被移出时登记一并删除。

## 代码结构

| 目录 | 内容 |
| --- | --- |
| `cmd/geocrew-server` | 入口、优雅退出、健康检查 |
| `internal/api` | HTTP 与 WebSocket 接口 |
| `internal/mcp` | MCP（JSON-RPC 2.0）协议层，工具由 `internal/api` 按工作组提供 |
| `internal/store` | 存储接口（与具体数据库无关） |
| `internal/store/sqldb` | 基于 `database/sql` 的通用实现：全部查询写一次，引擎差异（占位符、行锁、迁移记录、备份）放在 `Dialect` 里 |
| `internal/store/sqlite` | 默认 SQLite 方言（纯 Go，无 CGO）与迁移 |
| `internal/store/postgres` | PostgreSQL 方言与迁移（pgx 驱动） |
| `internal/store/storetest` | 每种存储都要通过的契约测试（含并发推送） |
| `internal/blob` | 附件按 SHA-256 存储在本地磁盘 |
| `internal/realtime` | 实时消息分发（位置、在线状态、变更通知） |
| `internal/push` | 推送通知投递（UnifiedPush 风格，内容最少、防内网探测） |
| `internal/ogc` | OGC API – Features 里和数据库、HTTP 无关的部分：图形、范围、坐标系、查询参数 |
| `internal/geodesy` | 椭球面上的长度，国内常用坐标系换算到经纬度 |
| `internal/export` | 导出为 GeoJSON 和工程包 |
| `internal/config` | 参数与环境变量 |
| `internal/admin` | 运维命令（列出、恢复组长、备份、导出、清理附件、删除工作组） |
| `internal/backup` | 定时备份：数据库快照、附件增量镜像、按份数清理 |

再加一种 SQL 数据库只需写一个 `Dialect` 和它的建表语句，并让测试调用 `storetest.Run`；非 SQL 的存储直接实现 `store.Store` 接口。改表结构时，在 `sqlite` 和 `postgres` 两个包的迁移列表末尾各追加一条。

## 本地开发

```bash
go test -race ./...
go run ./cmd/geocrew-server
# PostgreSQL 的契约测试需要一个可用的库（不设置时跳过）：
GEOCREW_TEST_POSTGRES="postgres://postgres:postgres@localhost:5432/postgres?sslmode=disable" go test ./internal/store/...
```

改了接口后，可以用 `protocol/conformance` 的一致性检查从外部跑一遍（CI 每次改动 `server/` 或 `protocol/` 也会跑）：

```bash
go run ./cmd/geocrew-server -data /tmp/geocrew-check -tls=off &
(cd ../protocol/conformance && go run . -server http://localhost:8080)
```

部署到服务器后想快速确认它能用，跑 `scripts/smoke.sh https://你的域名`（要 curl 和 jq）：查版本、建一个临时工作组、推一条记录再拉回来、生成查看链接、调 MCP 工具，每步打一行 ok。它会留下一个名为 smoke-test-… 的工作组，最后一行给出删除它的命令。

## 许可

Apache-2.0
