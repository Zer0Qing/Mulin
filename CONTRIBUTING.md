# Mulin 贡献指南

## 欢迎贡献！

感谢您对 Mulin 的关注！无论是报告 Bug、提交功能建议、改进文档还是提交代码，我们都欢迎。

## 行为准则

本项目采用贡献者契约行为准则。请保持尊重、包容的沟通氛围。

## 如何贡献

### 报告 Bug
1. 在 [Issues](https://github.com/Zer0Qing/Mulin/issues) 搜索是否已有相同报告
2. 若无，[创建 Issue](https://github.com/Zer0Qing/Mulin/issues/new/choose) 并附上：
   - 设备型号与 Android 版本
   - 复现步骤（期望行为 vs 实际行为）
   - 已脱敏的截图或日志。移除凭据、账号、私密内容和真实用户数据，优先使用合成样本

### 提交功能建议
1. 先在 [Discussions](https://github.com/Zer0Qing/Mulin/discussions) 搜索已有话题
2. 在 [Issue](https://github.com/Zer0Qing/Mulin/issues/new/choose) 中清晰描述使用场景和期望结果

### 提交 Pull Request

1. Fork 本仓库并创建您的分支
2. 遵循 `.editorconfig` 声明的代码风格（这是唯一真源，IDE 与 ktlint 共用）
3. 新功能请包含单元测试
4. 确保 `./ci/run_ci_checks.ps1 -Lane static` 通过（detekt、ktlint、lint 和覆盖率门禁）
5. 确保 `./ci/run_ci_checks.ps1 -Lane unit` 全部通过
6. 更新相关文档（README.md / release_notes.md 等根目录显性文档）
7. 向 main 提交 PR，说明修改、验证结果和未测范围。维护者审查后在本地 squash，以维护者身份提交，并在 [CONTRIBUTORS.md](CONTRIBUTORS.md)、发布说明与致谢中署名。

### 本地开发环境
- 支持项目 Android Gradle Plugin 的 Android Studio，AGP 版本见 `gradle/libs.versions.toml`
- JDK 21
- Android SDK 36，以 `app/build.gradle.kts` 的 `compileSdk` 为准
- Gradle 9.4.1 (wrapper 已包含)

### 测试

- 统一入口为 [ci/run_ci_checks.ps1](ci/run_ci_checks.ps1)，日常先核工作树范围、实际入口与失败路径，提交后复核提交差异。按影响扩大到相关模块、兼容路径和共享调用。保留上面的 PR 要求。
- 各项检查与结果判读见 [Android 验证说明](ci/README.md)。改 `strings*.xml` 必须完成 `:app:assembleDebug`。Release 另需明确版本、签名与发布授权。
- 同一工作区串行运行 Gradle。核本次 XML 的时间、类、方法、失败和跳过，缺项或中断要注明。并发构建可能留下旧 XML 或不完整的 `classes.jar`。遇到 `MissingType` 或 `NoClassDefFoundError`，先核产物和编译输入。
- `UP-TO-DATE` 与缓存命中单列。需要实编时检查对应 class 与任务状态，可对目标任务用 `--rerun`。PowerShell 测试过滤优先传全限定类名或包名，核实 Gradle 收到的选择器。保留原错误，勿放宽断言或基线。

## 代码规范

- 界面改动按需查[设计系统](DESIGN.md)或[组件与语言规范](UI组件库维护规范.md)。设置搜索「组件画廊」可查看控件。
- 外部投稿的提交信息可用中文或英文，清楚说明改动。

## 文档

对外文档位于仓库根目录（README.md / README_EN.md / release_notes.md / 用户手册.md 等）。修改代码后请同步更新对应的 .md 文件；内部设计文档不随仓库维护。

## 许可证

通过贡献代码，您同意您的贡献将在 GPL v3 许可下授权。
