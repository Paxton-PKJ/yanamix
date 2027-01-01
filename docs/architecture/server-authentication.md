# 服务器认证与会话边界

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["architecture/authentication","data/server-session"],"sources":["docs/adr/0010-stage-4-server-auth-contract.md","docs/history/legacy/adr/0065-auth-blocked-inline-login-snackbar.md","docs/architecture/sync-center.md","docs/stages/stage-4-emby-minimum-mainline-plan.md","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/StoredSessionReader.kt","docs/adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md"]} -->

承接建设期 Stage 4 §4.3 和 [认证编排决定](../adr/0010-stage-4-server-auth-contract.md)，按 `bd5d41e2` 静态源码校准。本文维护认证边界，不接管 Emby 端点表、用户态同步或服务器管理全部交互；旧阶段完成记录不等于当前真实登录验收。

## 分层与秘密数据

- feature 调用 domain 的 ServerRepository；data 组合 MediaDatasource、SettingsStore 与 TokenStore。feature 不直接使用 Ktor、Emby 实现或平台存储；正式 DI 选择见 [模块边界](modules.md)。
- DatasourceAuthSession 是 datasource-api 的显式认证上下文，媒体读取由 data 传入 session，不让具体 datasource 按 serverId 自行反查平台秘密存储。domain 的 AuthenticatedUser/AuthSessionRef 不携带 access token。
- server profile/session metadata 与 last active server 保存在 SettingsStore；token 经 TokenStore 单独保存，不写进普通 settings、UI 展示或日志。具体系统安全存储见 [平台能力](platform-capabilities.md)。
- 会话标识 `sessionId` 可缺：服务器未返回时为 null，不得以 access token 冒充。2026-11-04 起 Emby 映射不再回退为 token；此前版本在缺 `SessionInfo` 时存入 token 的旧记录，读取时与当前 token 相同即视为缺失，成功恢复会话时随写回清除，领域 `AuthSessionRef` 同样不携带它。
- 当前 `readStoredSession` 为媒体/播放等消费者提供共同的本地读取入口，组合服务器记录、session 和 token；它不执行远端认证，也不证明 token 有效。旧 ADR-0010 中“以后收敛读取组件”的建议不能当作该组件仍不存在。
- `emby.servers` 的键名、DTO 与 Json 配置只在 `ServerRecordStore` 定义（2026-11-06）。服务器仓储、`readStoredSession`、图片 token 解析和选轨都经它读取，字段契约与写入方一致：缺 `name`、`type` 或 `session.userName` 的记录，在每个读取方都解码失败。此前图片解析与选轨各用一套宽松 DTO，会照常解析仓储判为损坏的记录，并交出 token。它只做编解码，并发写的串行化与回滚仍由服务器仓储的存储锁负责。
- Emby 登录、恢复与登出端点及版本核对归 [协议索引](../protocols/emby.md)。连接测试不等于认证成功，公共系统信息的匿名可用性不能凭名称假定。协议索引仍混有历史阶段范围与过时增量同步段落，不能由本批认证提取推导其全文已经校准。

## 登录与恢复

- 登录要求 datasource 返回 accessToken；缺 token 显式返回 Unauthorized。持久化顺序为 token、服务器/session 记录、last active server；记录或 active 写入失败时尝试恢复旧值，并携带回滚失败信息。此多存储流程不是跨文件/系统凭证的数据库原子事务，不宣称任意异常、取消或断电下都可完整回滚。
- 重新登录保留既有自定义图标、标签、参与聚合标记及钉选状态；新登录不自动钉选。认证状态、当前服务器、侧栏成员与聚合参与是不同维度，不因登录成功自动重置用户选择。
- 登录的服务器 ID：已有同一地址（与 ID 规则同口径，大小写不敏感）的记录时沿用其 ID；否则用 URL 字符变换的结果，若该 ID 已被另一地址占用，追加 `-2`、`-3`… 直到未占用。已有 ID 不重算（缓存、队列、选轨与 token 以它为键）。此前已经撞车并被覆盖的记录无法自动拆分。
- `currentUser` 先组合本地记录与 token，再调用 datasource.restoreSession；缺本地 session/token 返回成功的空用户，远端 InvalidSession/AuthenticationFailed 同样返回空用户，其他 datasource 失败映射为 DomainError。空用户表示要求重新登录，不是已有有效会话。
- 成功登录/恢复持久化之后才调用 `onSessionUpdated`。生产 DataModule 先通知 PendingOperationSynchronizer，再触发 CachingMediaRepository 成员同步；不能因为登录返回就声称分页成员同步已完成。
- 同步器在阻塞临界区内更新 session generation，清除该服务器的 SQL Blocked 标记与全部用户的内存阻塞键并唤醒队列，以阻止旧 session 的在途 401 再次阻塞新会话。队列就绪与本地成员规则见 [本地成员](../development/data/local-membership.md)。
- 会话恢复在网络等待后重新比较 session/token 快照（与登出同一做法）：不一致说明期间已有另一次登录，放弃写回、不触发会话钩子，返回当前记录表达的登录身份。
- 持久化后的会话钩子使用最小 NonCancellable 区间，完成后 ensureActive；不把整个网络登录/恢复包成不可取消。请求提交权与旧结果失效规则归 [请求生命周期](../development/data/request-cache-lifecycle.md)。

## 登出与删除不是同一动作

| 动作 | 当前边界 |
|---|---|
| 登出 | 有 session/token 时先在锁外尽力请求远端撤销，远端返回错误不阻塞本地登出（协程取消仍向上传播并保留本地会话）。随后撤销在途缓存提交权，在校验 session/token 快照一致后清除本地 token/session，保留服务器记录、磁盘缓存与待同步队列。 |
| 删除服务器 | 先撤销在途提交权；本地段清缓存、经同步器丢弃该服务器所有用户的队列并清除其内存阻塞键（同时推进会话代际，删除前已发出的迟到 401 不能重新阻塞），更新 active/pins/records/token；本地成功并释放锁后再请求远端登出。远端返回失败不撤销本地删除。 |

- 登出网络等待后重新比较 session/token，不用旧快照复活已删除服务器或覆盖新认证信息。
- 删除的本地不可取消区间不包括远端网络；存储失败后的账号字段回滚不恢复已经清除的缓存与待同步意图。不要把函数名或代码注释中的“事务”理解为对全部副作用的原子承诺。
- active key 缺失保留旧安装的首台服务器兼容行为；显式空值表示无当前服务器，不能自动跳到下一台。它与用户的手动钉选顺序不同。
- 本批不执行上述任何真实动作，也不对已有取消/回滚测试作重新通过的声明。

## 认证阻塞与页面反馈

2026-10-02 在 `b17c7d92` 补核 P4d/P4f 与页面内登录任务：旧 P4f 的全局 SyncAttentionIndicator、跳转服务器管理登录及“动作点不告警”已被 [ADR-0068 P4f 替代说明](../history/legacy/adr/0068-local-first-write-queue-and-overlay.md)和页面内登录决定取代；之后 Snackbar 的“查看”动作又归入同步中心。保留这些版本差别，不恢复旧任务的执行顺序或 UI。

当前队列行状态为 Pending/InFlight/Failed；Blocked 不是额外的持久行状态。同步器按 (serverId, userId) 维护阻塞键：401、缺已存会话或会话用户与行不符只阻塞该用户在该服务器上的桶，403 不阻塞（只让该操作失败）。对外的 blocked server 集合只含「当前登录（或无登录）受阻」的服务器，旧用户的残留行不拦当前登录用户；每次排空按持久会话重算。SQL `markBlocked` 将受阻 InFlight 行退回 Pending 并记录 Blocked 原因（同键已有 Pending 后继时删除被取代行并把原因交给后继），启动时从持久队列原因恢复阻塞键。网络在线只唤醒排空，不解除鉴权阻塞；只有成功持久化会话后的 onSessionUpdated 清除对应服务器的标记并唤醒。决定与取舍见 [按用户阻塞决定](../adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md)，它部分替代 legacy ADR-0068 §8 的「401/403 整服务器 Blocked」；2026-11-04 红绿与变异见分支 work record，仍不当作真实服务器上的 401/403、并发登录或进程重启已全面验收。

[页面内登录决定](../history/legacy/adr/0065-auth-blocked-inline-login-snackbar.md) 保留以下目标：持久 Blocked 归数据层，Snackbar 只是瞬时提示；只有明确用户主动操作触发登录 gate，后台刷新、图片、预取或同步请求不能抢焦点弹登录。

- 当前 app-shell 按 blocked server 集合差集发提示；manager 仅在相同 key 排队/可见期间去重，不是持久的“终身只提示一次”。解除后再次阻塞、重建 app-shell 与进程重启须按各自生命周期理解。
- Snackbar“查看”打开 [同步中心](sync-center.md)，分组头提供重新登录；这是后续决定，不恢复旧 Snackbar 直接登录动作。用户在 Blocked 期间主动写入/播放所触发的直接登录是另一条路径，仍保留。
- app-shell 用 `inlineLoginServerId` 查服务器管理 Content 中的目标，复用 ServerLoginDialog 和 holder.login；成功后关闭弹窗并刷新相关 app 状态。没有查到 Content/目标时不会仅凭一个 id 渲染完整登录表单。
- 原操作的 gate 当前只决定是否执行；被阻塞后未把 action 存为登录后重放任务。不要承诺登录成功会自动重试原播放/写入。本轮仅核对详情写入/播放及播放器切集等已读取接线，不声称所有主动操作入口覆盖完备。

## 明确保留的差异与验证边界

- [页面内登录 ADR-0065](../history/legacy/adr/0065-auth-blocked-inline-login-snackbar.md) 要求消息保存本地化键和参数；当前 AppSnackbarMessage 持有已本地化 String，调用方先从语言分支取文本。这是目标/实现差异，不等于当前文字全部硬编码，也不在本批擅自裁定键模型已被批准废弃。
- 同一旧任务的 design 要求键/参数，而 implement 明写“调用侧本地化”；这两份历史材料自身也有差异，不能用 implement 的勾选证明 ADR 目标已实现或已获准取消。旧 PRD 提及更广页面入口，本批仅复核 app-shell 的现有 gate/提示路径，不宣布全部入口覆盖。
- [页面内登录 ADR-0065](../history/legacy/adr/0065-auth-blocked-inline-login-snackbar.md) 写“离开当前页面后不保留”；当前 manager 在 app-shell 作用域 remember，读取的代码未见按导航切换清空队列。路由切换、语言切换及 host 取消后的消息/去重状态行为仍待明确验证，不能据“瞬时”二字保证页面级销毁。
- （2026-11-04 更正）restore 路径已与 logout 一样比较最初 token/session 快照，交错登录有可控挂起回归；服务器 ID 仍由 URL 字符变换产生、不是 UUID，撞车时按上文「登录与恢复」追加后缀消歧。原句「未比较快照」「不证明无碰撞身份」描述的是 `61a1f934` 之前的实现。
- `resolveServerInfo` 对 datasource 失败返回空信息并使用名称后备；它不是登录认证失败。现有错误处理与存储补偿的完整性仍须按具体失败路径验证，不能由规范原则推出代码没有缺口。

证据：完整读取 RealServerRepository、StoredSessionReader、ServerRepository、AppSnackbar，以及两份认证 ADR；定向读取 app-shell 接线、DataModule/同步器钩子和 Stage 4 §4.3。仅枚举 RealServerRepositoryTest 的测试入口，未执行这些业务测试、真实 401/登录/登出、凭证读写或真机视觉验收。Stage 4 其他段落与 ADR-0010 的 watched/playback 增量仍由后续专题裁定，本批不标记整份旧计划完成迁出。
