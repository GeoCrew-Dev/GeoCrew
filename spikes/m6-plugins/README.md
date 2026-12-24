# m6-plugins

只为回答 [`docs/spikes/m6-plugins.md`](../../docs/spikes/m6-plugins.md) 里的问题，不进应用。要 Node 22 以上。

```sh
npm ci
npm test                                   # 无界面宿主：权限、死循环、内存、示例插件
npm run engines                            # QuickJS、QuickJS-ng（WASM）：快慢、上限、中途停
node engines.mjs v8                        # V8，有编译器
node --jitless engines.mjs v8              # V8，只解释执行
node host.mjs sample check_attitudes '{"layer":"地质点"}'
```

`manifest.schema.json` 是清单的草案，`sample/` 是示例插件（产状检查），`work.js` 是每个引擎跑的同一段活。
