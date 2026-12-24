package org.geocrew.core.files.manual

/**
 * What a page's "?" opens: the section of the manual about that page, by its [chapter] and its heading in the Chinese
 * manual. The English one has the same sections in the same order (ManualTest holds both to it), so its is found by place.
 * A new page gets a line of its own here, and its section in both manuals.
 */
enum class Help(val chapter: Int, val heading: String) {
    PERMISSIONS(1, "权限页"),
    UPDATES(1, "检查更新"),
    SETTINGS(1, "外观和语言"),
    ABOUT(1, "关于"),
    HOME(2, "主页的工程卡片"),
    PROJECT_SETTINGS(2, "工程设置"),
    MAP(3, "地图页上有什么"),
    MENU(3, "菜单"),
    BASEMAP(3, "换底图"),
    POSITION(3, "我的位置"),
    SATELLITES(3, "卫星状态"),
    MEASURING(3, "测量"),
    CONVERT(3, "坐标换算"),
    CRS(3, "坐标系选择器"),
    ANALYSIS(3, "分析工具（实验）"),
    PROFILE(3, "剖面图"),
    BOOKMARKS(3, "书签"),
    PDF(3, "导出 PDF 地图"),
    TOOLBAR(3, "编辑工具栏"),
    FORM(4, "点的表单"),
    ATTITUDE(4, "测产状"),
    LINEATION(4, "测线理"),
    DRAWING(5, "画线、画面"),
    LAYERS(6, "每一行图层"),
    STYLE(6, "样式"),
    TABLE(7, "看表"),
    FILES(8, "文件管理器"),
    EXPORT(8, "导出"),
    TEAM(9, "团队页"),
    CONFLICTS(9, "处理冲突"),
    REJECTED(9, "服务器没收下的修改"),
    MEMBERS(9, "成员和身份"),
    SERVER_MOVED(9, "服务器换了地址"),
    SAME_NAMES(9, "点名重号"),
    TASKS(9, "任务"),
    REVIEWS(9, "审核"),
    STATS(9, "统计"),
    DESKTOP(9, "在 QGIS 里打开"),
    CALLS(9, "紧急求助、点名、外出报备"),
    CHAT(10, "打开聊天"),
    CONVERSATION(10, "发消息"),
    LAN(11, "组长：开启"),
    ASSISTANT(12, "用助手"),
    ;

    /** Which section of its chapter, from the headings of the Chinese manual's [chapters]. */
    fun section(chapters: Manual): Int = chapters.chapter(chapter)?.sections?.indexOfFirst { it.title == heading } ?: -1
}
