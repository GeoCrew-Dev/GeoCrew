// The console's words, in Chinese or English as the browser's language says (ADR 0023).
const zh = {
  title: '同勘网页端',
  loginTitle: '在电脑上登录',
  loginStep1: '在手机上打开团队的工程',
  loginStep2: '地图菜单里点"工程"，再点"在电脑上登录"',
  loginStep3: '扫这个二维码，或者输入下面的码',
  loginWaiting: '等手机确认…',
  loginExpired: '码过期了，已换一个新的',
  loginFailed: '连不上服务器，稍后会再试',
  signedInAs: '已登录：{name}',
  logout: '退出登录',
  licenses: '开源许可',
  layers: '图层',
  members: '成员',
  me: '我',
  rows: '{n} 条',
  table: '属性表',
  close: '关闭',
  loading: '正在读取…',
  noLayers: '还没有图层',
  unnamed: '未命名',
  notDrawn: '坐标系 {crs} 的图层网页上还画不出来',
  collectedBy: '采集人',
  offline: '连不上服务器，正在重试',
}
const en = {
  title: 'GeoCrew web',
  loginTitle: 'Sign in on this computer',
  loginStep1: 'Open the team project on your phone',
  loginStep2: 'In the map menu, tap Project, then Sign in on a computer',
  loginStep3: 'Scan this code, or type the code below',
  loginWaiting: 'Waiting for your phone…',
  loginExpired: 'The code ran out; here is a new one',
  loginFailed: 'Cannot reach the server; trying again soon',
  signedInAs: 'Signed in as {name}',
  logout: 'Sign out',
  licenses: 'Open-source licenses',
  layers: 'Layers',
  members: 'Members',
  me: 'me',
  rows: '{n} rows',
  table: 'Table',
  close: 'Close',
  loading: 'Loading…',
  noLayers: 'No layers yet',
  unnamed: 'Unnamed',
  notDrawn: 'Layers in {crs} cannot be drawn on the web map yet',
  collectedBy: 'Collected by',
  offline: 'Cannot reach the server; trying again',
}

const words = (navigator.language || '').toLowerCase().startsWith('zh') ? zh : en

export function t(key, args = {}) {
  return (words[key] || key).replace(/\{(\w+)\}/g, (_, k) => args[k] ?? '')
}
