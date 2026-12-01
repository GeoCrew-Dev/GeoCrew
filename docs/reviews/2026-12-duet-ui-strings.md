# 2026-12 安卓界面文字检查（duet）

只看代码和 `strings.xml`，没有改代码，也没有在真机上看。范围是 `android/app`。

## 结论

没有发现界面上会显示英文或显示错的地方。下面是查过的项目和几处小问题。

## 查过的项目

1. **中英两份是否一一对应**：`values/strings.xml` 和 `values-zh/strings.xml` 的条目一致。英文多出的 11 条（格式名 KML、GeoPackage 等，语言名"中文""English"）都标了 `translatable="false"`，本来就不用翻译。
2. **占位符是否对得上**：两份里同名条目的 `%1$s`、`%d` 这类占位符完全相同，不会出现替换错位或缺参数崩溃。
3. **代码里有没有写死的界面文字**：`android/app/src/main/kotlin` 里没有写死的中文或英文提示。只有 `https://` 占位、`…`、`•` 和显示服务器地址这几处，不需要翻译。
4. **出错提示会不会露出英文原因**：失败提示统一经过 `MapSupport.kt` 的 `Failures` 和 `TeamDialogs.kt` 的 `SyncTexts`，按错误码换成中文，原因只写进日志；没认出的错误码显示通用的"没有成功，请再试一次"（`action_failed`）。

## 小问题

1. **4 条文字没有用到**：`fields_count`、`lan_running_here`、`layer_crs_value`、`legend`。不影响使用，只是多余；`./gradlew lintDebug` 的 `UnusedResources` 可能会提示。建议确认不再需要后删掉。
2. **"工作区"和"团队"混用**：界面其他地方都叫"团队"，局域网这一块叫"局域网工作区"。`lan_other_team` 一句里两个词都有："这个工程已经在别的团队里。打开一个自己的工程，再开局域网工作区。" 组员可能以为这是两种东西。手册第 11 章也沿用了"局域网工作区"。是否统一成"局域网团队"，要负责人定。
