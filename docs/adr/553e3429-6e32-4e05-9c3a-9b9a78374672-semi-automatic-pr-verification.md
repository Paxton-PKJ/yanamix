# PR 自动轻检与按当前版本请求完整验证

<!-- agent-docs {"kind":"decision","id":"553e3429-6e32-4e05-9c3a-9b9a78374672","status":"accepted","scope":["development/ci","github-actions/verification"],"sources":[".github/workflows/verify.yml",".github/workflows/_verify.yml",".github/workflows/build.yml","tools/ci/fetch_baseline.py","tools/ci/README.md","docs/development/build.md"]} -->

2026-12-31，维护者同意采用半自动模式，本次交付限定为创建 PR 并验证，不合并、不修改仓库规则。此前[CI 专项记录](../work/8c72ca9c-b5fa-482b-a762-028f0f23774c-ci-optimization/record.md)中正式代码 PR 每次更新均跑双端回归的做法由本决定替代。旧记录只解释对应版本。

## 决定

自动执行 CI 工具、国际化、提交对象及文档检查。正式代码 PR 只在新增 `ci:full` 标签的事件上请求完整验证。读取事件中的新增标签，不靠标签列表持续授权。默认保留只读权限，使用 `pull_request` 合并提交，禁止以受信任的写权限执行 PR 代码。

正式代码的完整检查和文档白名单豁免共用 `verify`。轻检、草稿和手动分支运行使用不同名称，避免成功或跳过的轻检满足合并条件。打包路径判断沿用原范围，使用同一 Git 差异的增删路径。匹配时由完整验证调用原打包流程并核对结果。手动打包、dev 推送、发布和专项诊断仍有独立入口。

## 边界

AI 在提交更新后必须重新确认最新 head SHA 与本次 PR 的检查，合并需要用户授权。旧分支的说明不自动切换已存在的工作流。检查名和操作约定本身不限制 GitHub 合并权限，启用服务器端强制检查需另行授权。触发、失败处理及交付说明见 [CI 说明](../../tools/ci/README.md)。
