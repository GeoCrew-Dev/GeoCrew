// The page's language, Chinese or English, as the browser says (ADR 0023).
const chinese = (globalThis.navigator?.language || '').toLowerCase().startsWith('zh')

export const appLanguage = () => (chinese ? 'zh-CN' : 'en')
