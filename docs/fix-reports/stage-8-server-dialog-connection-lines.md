# Stage 8 Fix Report: Server Dialog Connection Lines

## Background

用户要求添加 Emby 服务器弹窗改为结构化表单：服务器名称、服务器地址 / 端口、路径、用户名 / 密码；弹窗左下角提供添加备选线路按钮；每条备选线路包含线路名称、服务器地址 / 端口、路径，并在分割线上提供删除按钮。

## Changes

- 添加 `ServerConnectionLine` domain 模型。
- `ServerProfile` 增加 `alternateLines`，`ServerLoginRequest` 增加 `serverName` 与 `alternateLines`。
- `RealServerRepository` 持久化服务器名称和备选线路；旧数据读取时备选线路为空列表。
- 添加服务器弹窗改为四行主表单，并支持动态添加 / 删除备选线路。
- 登录已有服务器时回填已保存的备选线路，避免重新登录覆盖为空。
- 按“未标选填即必填”修正校验：主线路服务器地址、端口、用户名、密码必填；备选线路线路名称、服务器地址、端口必填。
- 必填字段初始不标红；字段失焦一次后仍为空才标红，点击登录时统一标红全部缺失必填项并阻止提交。
- 移除添加服务器弹窗中的独立测试连接按钮；登录时直接校验主线路连接与账号密码。
- 登录成功保存前校验每条备选线路的线路可用性和认证有效性；失败信息保留在添加 / 登录服务器弹窗内展示，不再落到服务器管理页。
- `YanamixTextField` 增加 `placeholder` 参数，用于显示“选填，自动获取”和“选填，无则留空”。

## Scope

本次完成表单、登录请求、登录反馈和持久化。主线路由登录认证判断连接和账号密码是否正确；备选线路在保存前做线路与认证有效性校验。备选线路的手动切换、自动故障重试和诊断展示不在本次范围，已记录到 `docs/stage-follow-ups.md`。

本次校验只按用户表述区分“选填”和必填，不新增字段长度上限、备选线路数量上限、固定超时或重试上限。

## Testing

- 已运行：
  ```powershell
  .\gradlew.bat :shared:data:desktopTest :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

## Risk

- 用户可以先保存已通过登录校验的备选线路，但当前媒体读取、播放信息、图片加载等网络请求不会自动使用它们；后续实现线路切换时需要明确触发条件、错误分类和可观测信息。
- 端口现在按用户规则视为必填；旧服务器如果主 URL 中没有端口，重新登录时需要补填端口后才会提交。
