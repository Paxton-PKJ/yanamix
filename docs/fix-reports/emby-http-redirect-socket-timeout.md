# Emby 307 重定向后 socket read timeout 修复

## 背景与根因

实机日志确认，一批 Emby API 与图片请求先由入口域名立即返回 `307`，随后跳转到跨域 CDN；CDN 首字节超过 10 秒时，请求稳定在重定向后的约第 10 秒抛出 `SocketTimeoutException`。代表性时间线为：

- `15:19:07.256` 收到入口的 `307`。
- `15:19:17.270` 在 CDN 跳转请求上发生 socket timeout。

API 客户端与 Coil 图片客户端此前都没有安装 Ktor `HttpTimeout`，因此实际使用 OkHttp 引擎默认的 10 秒 read timeout。该隐式默认值会把慢首字节误判为网络故障；媒体库并发请求会一起触发，表现为分区与图片成片失败。

排查同时确认：认证 token 与缓存身份按原始 URL 解析，Ktor 跟随重定向时保留已有请求 header。此前关于“跨域重定向导致 token 或缓存身份丢失”的判断不成立，本修复不改变认证与缓存身份逻辑。

## 决策

API 与图片客户端统一显式安装 `HttpTimeout`：

- `connectTimeoutMillis = 15_000`：TCP 连接建立连续 15 秒未完成时失败。
- `socketTimeoutMillis = 60_000`：连接建立后，socket 连续 60 秒没有任何字节时失败。
- 不设置 `requestTimeoutMillis`：持续有数据的长响应可以继续，不因总耗时较长被中断。

图片客户端同时显式安装 `HttpRedirect`。图片请求均为 GET，默认本来就会跟随重定向，因此该项不改变成功路径；其作用是消除对隐式插件装配的依赖。API 客户端继续使用既有 `checkHttpMethod = false`，使 307/308 后的 POST 保持方法与请求体。

## 限制依据

这两个超时不是通用兜底，而是替换已被真实故障证明不适用的引擎默认值：

- 15 秒只约束连接建立，目的是让地址错误、端口不通等真正无法连接的故障显式结束。
- 60 秒只约束 socket 读空闲，目的是容纳跨域 CDN 冷启动或回源的慢首字节。
- 客观证据只证明默认 10 秒不足；60 秒是用户明确授权的可调估计值，不代表协议或平台硬上限。
- 两个数值均集中为单点常量，后续可依据真实链路测量调整。

正常成功路径不变。本修复没有新增重试、静默降级、错误吞噬、内容截断或总请求时限。

## 影响范围

- `datasource:emby` 的 Emby API 请求。
- `shared:app-shell` 为 Coil 提供的 Emby 图片网络客户端。
- API 和图片请求的传输失败仍沿用原有显式错误/日志链路。
- 协程取消直接重新抛出，不记录为“请求失败”网络告警；取消与真实传输失败保持可区分。
- 不修改 domain、repository、UI 状态、缓存键或认证 token 解析规则。

## 验证

2026-08-28 使用 Windows Android Studio JBR 与 `gradlew.bat` 执行：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :datasource:emby:allTests :shared:app-shell:allTests `
  :datasource:emby:compileAndroidMain :shared:app-shell:compileAndroidMain `
  --rerun-tasks
```

结果：

- `:datasource:emby:allTests` 通过。
- `:datasource:emby:compileAndroidMain` 通过。
- `:shared:app-shell:compileAndroidMain` 与 `compileKotlinDesktop` 通过。
- 合并质量检查补充确认：`HttpSend` 失败日志在 `CancellationException` 前显式分流，取消不会被误记为网络 Warning。
- 全量 `:shared:app-shell:allTests` 的 65 个测试中 64 个通过；唯一失败为既有的 `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`，该陈旧导航断言已在 Stage 8 follow-up 登记，与本次网络改动无关。
- 另行定向执行 `:shared:app-shell:desktopTest --tests "*EmbyImageInterceptorTest"`，构建成功。

未验证：没有在本轮重新构造“307 后首字节介于 10 到 60 秒”的真实慢 CDN 链路，因此尚无运行时证据证明该特定服务器已恢复成功；当前证据覆盖根因时间线、Ktor 装配编译和受影响模块回归测试。

## 风险与调整

- CDN 连续 60 秒没有任何字节时仍会显式失败。
- TCP 建连超过 15 秒时会比无限等待更早失败。
- 不设总 request timeout 意味着持续有数据的长响应可继续运行，这是刻意保留的正常行为。
- API 与图片客户端各自持有同值常量；后续调整必须同步，避免同一服务器在两条链路上出现不一致故障表现。

回滚方式是移除两处 `HttpTimeout` 装配，但会恢复已证实不适用的 OkHttp 默认 10 秒 read timeout，因此只有在新配置造成可复现回归并有替代数值或策略时才应回滚。
