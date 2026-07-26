# 播放器退出与详情返回刷新修复报告

## 覆盖问题

- 10：长时间停留播放器后返回详情会出现整页加载，且可能看不到页面退出动画。
- 同时改善问题 12 中“左上角返回极不流畅”的会话关闭阻塞部分。

## 事件链与根因

1. 周期进度或 session close 成功后发送 `PlaybackProgressChanged`。
2. 被播放器覆盖的 `DetailsStateHolder` 仍存活，只把自身标成 dirty。
3. 旧 `onVisible()` 执行 `load()`，立即把 Content 改为 Loading。
4. 播放器内部退出按钮还会在 `onExit` 之前等待 `eventBridge.close()` 的服务端 IO。
5. route 清空后退出容器颜色与详情页背景相同；即使横向 slide 正在执行，也难以分辨。

## 修复

- dirty Content 返回时使用既有 `preserveOnError` 刷新路径：旧内容保持可见，`isRefreshing` 明确反映后台重读。
- `exitPlayer()` 立即导航；session close/release 继续在 `NonCancellable finally` 完成。
- 退出阶段容器改成黑色滑出块，活动窗口态/全屏态颜色语义不变。

## 错误与降级边界

- 详情刷新失败保留旧内容并结束 refreshing，沿用 ADR-0041 的既有显式策略；没有新增静默成功。
- session close / player release 失败由 `PlayerRoute` 写入 `AppLogger` Warning；没有跳过 stop 上报或吞掉错误。
- 未新增超时、重试上限、截断或基于停留时长的特殊分支。

## 验证

```text
:shared:feature:details:desktopTest
:shared:app-shell:desktopTest
:shared:feature:player:desktopTest
:shared:app-shell:compileAndroidMain
:shared:feature:details:compileAndroidMain
:shared:feature:player:compileAndroidMain
:app:desktop:compileKotlin
```

新增测试分别断言返回刷新期间保持 Content，以及退出阶段使用可见黑色滑出块；上述定向测试与编译均通过。
