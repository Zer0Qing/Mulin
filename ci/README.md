# Android 验证

在仓库根用 PowerShell 7，Python 3.11+。涉及 JS 时需要 Node.js 22+，Android 任务使用 JDK 21 和项目的 SDK。

```powershell
pwsh ./ci/run_ci_checks.ps1 -Plan
pwsh ./ci/run_ci_checks.ps1 -Offline
pwsh ./ci/run_ci_checks.ps1 -Lane lanes -Source Worktree
pwsh ./ci/run_ci_checks.ps1 -Lane lanes -Full
pwsh ./ci/run_ci_checks.ps1 -Lane ci-scripts
pwsh ./ci/run_ci_checks.ps1 -Lane all -Source Commit
```

默认 `affected` 在工作树运行，合并暂存、未暂存、未跟踪和移动两端的路径，检查磁盘最终内容。暂存与磁盘不同时，结果只代表磁盘。可用 `-WorktreeBase HEAD^` 改基准。前后指纹变化、冲突或输入读取失败时结果不完整。`-Plan` 只打印选择，`-Offline` 给 Gradle 加离线参数。

普通文档（含 ci/README.md 和计算节点协议说明）跑卫生、硬编码和工程纪律。字符串资源按变化的资源目录检查语言、格式参数、Kotlin 调用并组装 Debug。复数优先核相同 quantity，额外类别使用 other 的参数类型。app 另查业务域和已发布语言。全量覆盖 app、miniphone、accessibility、accessibility-provider 和 virtual-display-server 五个资源根，前四个严格核英文，最后一个以英文为默认并严格核中文。内置文档按打包资产处理。Kotlin/Java 变更覆盖九模块单测与组装，计算节点两份文件还核对一致性和行为。未知、构建和 CI 输入扩大到全量。设备操作不在本地脚本内，仪器验证另选已获准的隔离环境。

| 入口 | 内容 |
| --- | --- |
| `-Lane ci-scripts` | 先校验必检清单，再逐文件启动 CI 自测，自动并入新测试 |
| `-Lane lanes` | 工作树按影响选独立脚本，`-Full` 跑全部 lanes 脚本。单独执行此项不调用 Gradle |
| `-Lane static` | detekt、ktlint 两条路径、lint、Kover 和配套检查 |
| `-Lane unit` | app、memory、ai、common、accessibility、material3、miniphone、conversation-core、virtual-display-server |
| `-Lane debug` | assembleDebug |
| `-Lane all` | 完整五类，合并同轮 Gradle 任务。正式发行还须另核干净来源、版本、签名、ABI、资产、摘要和升级 |

`-Source Commit` 要求干净检出，使用 PR 基准或 origin/main，标签及与基准同提交时用 HEAD^。缺少历史时先补齐本地引用。`-ChangedScopes` 仅给提交态分流追加范围。手动工作流预检和执行使用同一计划摘要，APK 上传看本轮实际组装结果。执行命令使用 `-Lane workflow -Source Commit`，无 PR 基准执行全量，单项结论见 Actions 摘要。运行时清单和原生库核验、隔离仪器作业各自保留。

计算节点改动或全脚本检查会运行 `node --test compute-node/test/*.test.mjs`。这组测试包含 POSIX 文件权限和 Linux 文件操作断言。请在已批准的 Linux 原生文件系统上用同一份源码运行。Windows 的 mode 可能读回 0666，失败保留。无法提供 POSIX 环境时，标明这条契约未验证。

九模块保留 `:virtual-display-server:test` 聚合入口，XML 核对实际 `testDebugUnitTest`。指定验收目标可用 `-Lane unit -ExpectTest 'virtual-display-server=io.zer0.muse.vdserver.ShellCommandTest#emptyOutputWithNonzeroExitIsAFailure'`。可省略 `#方法` 只验类，也可直接在 PowerShell 中传字符串数组。这个参数只校验本轮 XML，不缩小执行集合。目标缺项、仅缓存或跳过按证据不完整处理。

每轮在 `build/ci/` 新建目录，可用 `-LogDir` 改父目录。`result.json` 记录输入、命令、原始退出码、任务状态及 XML 计数，逐项日志保留明细。语言默认只展开变更键缺失、严格包及类型和参数错误，完整记录见 `localizations*-full.log` 及对应 `check_localizations*.log`。缓存、跳过和未执行不计入本轮实跑，缺失、陈旧、损坏的本轮 XML 记为证据不完整。需要强制重跑时加 `-RerunTasks`。

`-Compare <上次运行目录>` 在同规则、同基线下对照文案、触区、行宽和组件的全部已记录命中。`*.delta.json` 标出新增、删除及疑似移动或上下文变化。匹配使用函数、源行和邻近上下文，不依赖绝对行号。重复命中分别计数。缺少完整证据显示 UNKNOWN，未匹配项需要复核。比较不豁免原始失败。

旧入口 `pwsh ./run-all-tests.ps1` 转到九模块 unit。旧六模块均保留。`-Fast` 仍强制重跑并警告，`-NoReport` 省略文本汇总，`-SkipAndroidTest` 兼容保留，任何调用都不查找设备。`-Gates` 另跑独立脚本集合并保留每个红灯，缺发布正文的专项检查明确跳过。此命令不能证明五类检查或发行验收通过。
