# 示例团队

浏览器走查（`e2e/*.spec.js`）和本机试网页端用的一组假数据，经协议 v1 的接口造出来，和手机做的一样：每个成员一枚令牌，改动、照片、聊天都走正式的接口。只用 Node 自带的东西，不用装依赖。

## 里面有什么

工作区「西山填图 2026」，地点在北纬 40.0°、东经 115.9° 附近，时间铺在今天往前的七天里。

| 部分 | 内容 |
|---|---|
| `people.mjs` | 组长王队（`leader`），组员李工（`li`）、小张（`zhang`）、老赵（`zhao`），和一个名字很长、还没采过数据的（`guest`） |
| `layers.mjs` | 地质点（分类样式，60 个整齐的点）、地层界线（线）、岩性分区（分级样式，带洞、分两块）、没有几何的表、一个空图层；还有故意难看的：0°, 0° 的点、没有位置的行、没有值的格子、分类里没有的岩性、带尖括号和换行的文字、删掉的行 |
| `projected.mjs` | 投影坐标系的图层：CGCS2000 三度带的采样点、西安 80 的勘探线、自己定中央经线的矿权范围（WKT）；一个网页认不出的坐标系；坐标填反了的点 |
| `styled.mjs` | 每一种样式一个图层；不在平时的团队里，走查样式时用 `makeSample(url, { parts: [people, styled] })` 单独造 |
| `many.mjs` | 一个十万个点的图层；只在滚大表的走查里用 |
| `photos.mjs` | 9 个点上的 10 张照片，其中一张原图没传上来，一个点有三张；一段视频（`clip.mp4`，两秒的测试图案）和一段录音：`s.media.video`、`s.media.sound` |
| `chat.mjs` | 大厅、「采样组」频道、一条私信：@ 人、要素卡片、回复、照片、语音（`voice.m4a`，三秒的单音）、文件、位置、表情回应 |
| `tasks.mjs` | 六个任务（协议 v1 第 14 节）：`s.tasks` 按名字存着。点（两人，一个正在做一个看到了）、线（做完，带话和照片）、面（过了截止时间）、派给组长的、指着要素的、取消了的 |

## 本机试

```bash
cd server
(cd web && npm ci && npm run build)
go run ./cmd/geocrew-server -addr 127.0.0.1:18200 -data /tmp/geocrew-sample -tls=off -push=false -join-per-minute 100000
# 另一个终端：造一个团队，打印邀请码和每个人的令牌
node web/e2e/sample/run.mjs http://127.0.0.1:18200
```

浏览器打开 `http://127.0.0.1:18200/`，把页面上的登录码接在上面那条命令后面，就以组长的身份登录进一个新造的团队。

## 往里加东西

新功能的数据写成自己的一个文件，导出一个函数，排进 `index.mjs` 的 `PARTS`（放在它要用到的部分后面）：

```js
export async function tasks(s) {
  const { leader, li } = s.people // 每个人是一台"手机"（phone.mjs）
  await leader.call('POST', '/tasks', { id: s.id('task:north'), … }) // 工作区下的任何接口
  await li.push([{ layer: s.layers.points.id, row: s.id('point:0'), base_seq: 1e9, set: { note: '…' }, at: s.at(-1, 15) }])
}
```

- `s.id('名字')`：给东西起个自己的名字，每次问都是同一个 UUID。地质点是 `point:0` 到 `point:59`，照片是 `photo:0` 起，消息是 `message:名字`。
- `s.at(天, 点钟)`：从今天数的时间，`-1` 是昨天，按东八区；推数据时当作编辑时间。
- `s.places['point:3']`：整齐的点在哪儿（经度、纬度）。
- `addLayer(s, 'key', 图层)`（`layers.mjs`）：加一个图层，之后用 `s.layers.key.id`。
- `await 手机.online({ lon, lat })`：上线并共享位置，返回的 `moveTo`、`stopSharing`、`close` 接着用。
- 已经在的东西别改、别删，走查里数着条数；会改数据的走查自己 `makeSample(baseURL)` 造一个新团队。
