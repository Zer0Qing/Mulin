# 模型清单生成

Mulin 从 `app/src/main/assets/model-catalog.json` 和云端目录读取模型能力，JSON 使用 `ModelCatalog` 的 schema 1。主键是供应商 ID 与 API 实际使用的模型 ID。带前缀、后缀、服务档位或版本号的 ID 分开维护。目录使用 UTF-8。

| 字段 | 含义 |
| --- | --- |
| `context` | 供应商在该线路声明的上下文窗口 |
| `maxInput` | 供应商单独声明的最大输入 token 数 |
| `maxOutput` | 供应商单独声明的最大生成 token 数 |
| `image`、`video`、`audio` | 是否接受相应输入 |
| `inputModalities`、`outputModalities` | 供应商公布的输入与输出模态 |
| `reasoning`、`thinkingLevels`、`toolUse` | 推理、推理档位、函数调用及回传规格 |

缺失表示未知，`false` 表示该线路明确不支持。上下文、最大输入和最大输出分别取证。若同一公开模型 ID 的多个可选端点值不同，或有端点未公布上限，目录省略该通用上限。音视频输入和音视频生成分别由方向明确的模态字段描述。已发布客户端会忽略新增的非 schema 1 类型字段，能力缺失时仍可回退到其预设或本地注册表。

## 数据维护

`route_overrides.json` 收录按精确线路核对的字段，记录来源和必要的线路说明。覆盖文件中的字段值为 `null` 时，生成器从该条目移除旧值。字段未在覆盖文件出现时，生成器保留基线值。路由表可新增模型，新增模型有核实过的显示名时可提供 `name`。确认了协议与模型都支持调用后，再写工具方言。

生成器保留基线里的模型 ID 与现有字段，并按书写顺序合并多份基线。若存在 `--hana`，只导入新模型的供应商 ID、模型 ID 和显示名；可选 `--modelsdev` 只在同一供应商与模型 ID 下补显示名。核实的能力从路由表应用，生成过程不会按裸名、模型系列或其他供应商继承限制。

```bash
python tools/model-catalog/build_catalog.py --out app/src/main/assets/model-catalog.json
python tools/model-catalog/build_catalog.py --check app/src/main/assets/model-catalog.json
```

`--base` 可以重复指定。首份基线保有同名条目优先权。省略时使用仓库内置目录。发布用当前 UTC 时间生成，`--published-at` 可用于按同一个时间戳复现候选文件。

## 发布

内置目录随 APK 分发。已发布客户端在启动时从 [云端目录](https://getmulin.com/api/model-catalog.json) 检查更新，按 `publishedAt` 判断内容是否变更，拉取失败时使用已缓存目录或内置目录。

发布前核对远端现有文件、候选文件以及回滚副本的 SHA-256。使用生产目录的同级临时文件校验并原子替换，随后从 HTTPS 回读并比对字节哈希与代表性线路字段。生产目录由网站 API 静态位置提供。
