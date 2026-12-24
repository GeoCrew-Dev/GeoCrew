// The console's words, in Chinese or English as the browser's language says (ADR 0023).
export const zh = {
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
  notDrawn: '网页不认识它的坐标系（{crs}），地图上不画；手机上能看',
  offEarth: '{n} 条的位置不在地球上，地图上没有画：多半是坐标填错了',
  collectedBy: '采集人',
  offline: '连不上服务器，正在重试',
}
export const en = {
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
  rows_one: '{n} row',
  table: 'Table',
  close: 'Close',
  loading: 'Loading…',
  noLayers: 'No layers yet',
  unnamed: 'Unnamed',
  notDrawn: 'Its coordinate system ({crs}) is not known here, so the map leaves it out; the phone shows it',
  offEarth: '{n} rows are not on the earth, so the map leaves them out: their coordinates are probably wrong',
  offEarth_one: '{n} row is not on the earth, so the map leaves it out: its coordinates are probably wrong',
  collectedBy: 'Collected by',
  offline: 'Cannot reach the server; trying again',
}

const chinese = (globalThis.navigator?.language || '').toLowerCase().startsWith('zh')
const words = chinese ? zh : en

// The page's language, for the browser's fonts and for screen readers.
export const LANG = chinese ? 'zh-CN' : 'en'

// The words for [key]; English has its own for one of something, under [key]_one.
export function t(key, args = {}) {
  const text = (args.n === 1 && words[`${key}_one`]) || words[key] || key
  return text.replace(/\{(\w+)\}/g, (_, k) => args[k] ?? '')
}
