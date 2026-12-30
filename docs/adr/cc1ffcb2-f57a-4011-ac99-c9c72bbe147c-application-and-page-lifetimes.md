# 应用容器、后台资源与导航页面的生命周期

<!-- agent-docs {"kind":"decision","status":"accepted","id":"cc1ffcb2-f57a-4011-ac99-c9c72bbe147c","scope":["architecture/modules","architecture/navigation","platform/lifecycle"],"sources":["docs/architecture/navigation.md","docs/architecture/modules.md","docs/architecture/platform-capabilities.md","docs/history/archive.md"],"archived_sources":["docs/work/386758c9-6b79-4832-8210-6caae0aaea0f-app-lifecycle-ownership/record.md"]} -->

## 背景与依据

用户于 2026-12-29 确认按推荐处理进程容器、根页故障隔离和独立访问身份，并沿用已有退场等待。旧组合入口会在重组时触发 eager 创建。相同路由作为 Holder 表的唯一键时，两个不同的访问会共享作用域，旧访问的延迟清理会取消后一次访问。

## 决定

- Android 手机与 TV 由 Application 持有容器，Activity 不持有进程资源的关闭权。桌面由入口创建，在组合结束后关闭。预览和独立组合记忆自己的容器并在离开或放弃时关闭。容器创建失败须清理已取得的资源，保留原错误。
- 同一模块定义可供多个独立容器使用。Koin 4.0.3 把 singleton 值放在模块工厂上，因此装配时为每个容器重建工厂，沿用绑定关系、回调及 eager 定义。该适配使用版本相关的 Koin API，升级时须重验别名、作用域、初始化与关闭。不要把外部已创建的实例假定为可复制或可接管。
- 数据工作者先取消并等待清理，再关闭自建数据库驱动。日志资源完成已接收的写入后关闭磁盘队列。网络与外观监听在所属平台资源关闭时注销。Android 系统杀进程没有可靠退出回调，不能承诺该场景也能排空。
- 根页 Holder 按服务器、登录状态或实际构造依赖变化更换作用域。未捕获异常终止出错的根页任务，完整异常交给日志器并显示提示，其他页面和导航仍可运行。取消保持取消语义。实际持久化字段以[日志规范](../development/logging.md)为准。
- 每次进入子页面有独立的条目身份和可保存的字符串键。退出、替换与清栈仅回收对应条目。沿用 400 ms 的退场等待以维持现有动画行为，时长不代表系统已经报告动画完成。标签切换保留原栈，进程死亡后不新增导航栈恢复。

## 验证边界

共享入口、生产数据装配、真实 NavDisplay、并发关闭、重复访问和错误隔离由自动化回归覆盖。设备实际配置变化、系统回收和真实网络请求的收尾需另有设备证据。执行结果见[工作记录（归档索引）](../history/archive.md#source-1aab1c35b49429d2d4d4905a06c2997cdbd98a65)。
