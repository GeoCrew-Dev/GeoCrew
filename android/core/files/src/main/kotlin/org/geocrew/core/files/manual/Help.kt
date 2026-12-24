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
    MAPTILER(3, "用 MapTiler 的底图"),
    MAP_SERVICE(3, "从地图服务里选"),
    SEARCH(3, "搜索：地名、坐标、书签、要素"),
    POSITION(3, "我的位置"),
    SATELLITES(3, "卫星状态"),
    RECEIVER(3, "外接 RTK 接收机"),
    SUN(3, "太阳和磁偏角"),
    MEASURING(3, "测量"),
    CONVERT(3, "坐标换算"),
    CRS(3, "坐标系选择器"),
    ANALYSIS(3, "分析工具（实验）"),
    PROFILE(3, "剖面图"),
    BOOKMARKS(3, "书签"),
    PDF(3, "导出 PDF 地图"),
    TOOLBAR(3, "编辑工具栏"),
    FORM(4, "点的表单"),
    AVERAGE(4, "站着测平均位置"),
    PHOTOS(4, "照片变成点"),
    ATTITUDE(4, "测产状"),
    LINEATION(4, "测线理"),
    DRAWING(5, "画线、画面"),
    TRACK(5, "结束并保存"),
    WALK(5, "沿一条线走"),
    LAYERS(6, "每一行图层"),
    STYLE(6, "样式"),
    TABLE(7, "看表"),
    FILES(8, "文件管理器"),
    EXPORT(8, "导出"),
    TEAM(9, "团队页"),
    CONFLICTS(9, "处理冲突"),
    REJECTED(9, "服务器没收下的修改"),
    MEMBERS(9, "成员和身份"),
    CHAT(10, "打开聊天"),
    CONVERSATION(10, "发消息"),
    LAN(11, "组长：开启"),
    ASSISTANT(12, "用助手"),
    ;

    /** Which section of its chapter, from the headings of the Chinese manual's [chapters]. */
    fun section(chapters: Manual): Int = chapters.chapter(chapter)?.sections?.indexOfFirst { it.title == heading } ?: -1
}
