# 同勘 GeoCrew 用户手册

同勘 GeoCrew 的用户手册和教程。

> 状态：中文手册的初稿在 [zh/README.md](zh/README.md)，各章都标着"实验"，还没在真机上逐项核对。
>
> 英文手册在 [en/README.md](en/README.md)，是照中文译的，按钮和菜单的名字照应用里的英文写。两边不一样时以中文为准。

- 用 Markdown 编写，一份源文件同时生成网站上的完整文档和打包进安卓应用的离线帮助。离线帮助和应用版本一一对应，野外没网也能查。
- 文中的截图由界面走查（ADR 0016）自动拍。要放图的地方先写成注释 `<!-- 截图 名字：说明 -->`，名字对应哪一段走查写在 [pictures.tsv](pictures.tsv)；CI 的安卓检查跑完以后，一条命令下载、缩小、放进两种语言的手册：`python3 manual/pictures.py --run 运行编号`（要装好并登录 `gh`，还要 `pip install pillow`）。界面改了就再跑一次。提交前每张都看一遍。
- 截图多的教程、视频和插件开发文档只放在网上。
- 网站通过 GitHub Pages 发布在 `https://geocrew-dev.github.io/GeoCrew/`。
- 协议与插件规范见 `../protocol/`。

本目录的内容采用 CC BY 4.0。
