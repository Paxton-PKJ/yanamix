# Windows MediaMP 优先开发、视频截图与全页锁定

<!-- agent-docs {"kind":"decision","status":"accepted","id":"b715d8c3-bf24-47cb-97b8-c07098493c16","scope":["architecture/player-backends","player/windows-interaction"],"sources":["docs/architecture/player-backends.md","docs/architecture/playback.md","docs/history/archive.md"],"archived_sources":["docs/work/324fd01a-c6d8-4ff4-81a5-e5eb85fd8214-mediamp-0-5-1/windows-features-plan.md","docs/work/324fd01a-c6d8-4ff4-81a5-e5eb85fd8214-mediamp-0-5-1/windows-features-review.md"]} -->

## 背景与授权

2026-10-09 用户明确播放器开发以 Windows MediaMP 为主线，经典 libmpv 本轮只需编译兼容，继续使用 docs/external/Paxton-PKJ/libmpv 已有制品，移除后续处理；其他平台暂不测试。已有许可页文本不改，SAR/旋转显示尺寸接线继续延期。用户新增视频截图和开启锁定后全页UI隐藏、只保留解除按钮的需求，并授权每轮主审通过代码提交，合并由用户另行下令。2026-10-10 主审按最终源码与验证裁定本次代码交付。

## 决定

1. 截图通过可选 PlayerScreenshotSupport，返回完整PNG字节与实际解码尺寸，不扩大所有后端必实现接口和播放能力声明。MediaMP公开截图API丢弃底层Boolean，因此必须以本次唯一临时文件、PNG签名与实际解码确认成功。截图失败局部返回，不转换为播放器错误或中断播放。
2. 用户点击时先捕获，再使用Windows原生另存为选择位置；取消不报失败，文件写入与窗口生命周期分离。同目录临时文件写完后以ATOMIC_MOVE提交替换，不支持则明确失败。提交前可取消，提交后不承诺回滚。默认文件名不含媒体标题/URI/凭据，既有用户文件只有在用户选择目标并确认后才替换。
3. 锁态为页面会话状态，由app-shell和PlayerRoute共享；原地换集和全屏保持，退出重进复位。锁定不改变OS窗口placement。视频与原生字幕保留，弹幕只停止绘制，常规控制/错误/加载/菜单/标题栏/导航/提示全部不呈现，客户区无chrome让位，唯一解除按钮持续可见。
4. 应用根按键门控与真实解除焦点关联；Tab回到解除按钮，Enter/Space在KeyUp解除并消费整对按键，底层激活键不穿透。保留Alt+F4窗口关闭。页面错误不夺走解除路径，锁定时已有surface维持同一调用点。
5. 原生统计需要可选PlayerStatsOverlayVisibilitySupport：锁前先抑制正文，保留用户请求、字号和字幕配置；失败不置锁。解锁先恢复UI再恢复统计，失败局部提示。native操作串行，epoch拒绝旧结果，退出/恢复及迟到finally不影响新锁定请求。截图在锁定、前置及退出期均不可重启。
6. 许可页、本地经典运行时和E撤回保持本轮用户裁定；没有遗漏可直接接入的Windows新增公共API。bufferedPosition仍不替代多岛缓存，旧宽高比/音量/章节/预览API不因本次授权自动扩成新交互。

## 验证与代价

S已提交307d7142。L最终基于L-R2完整397/0/0/10和L-R3控制器18/0/0/0；两份最后改动之外837份冻结源码一致，最后两份与定向测试快照一致。不拼成一轮全部零跳过验收。默认D3D/OpenGL截图均有真实PNG，外挂SRT入图已实测；ASS/PGS/HDR和原生保存对话框体验留集中人工清单。

键盘/几何/错误分支等由生产组件离屏与事件注入测试覆盖，不称完整真实服务器验收。Ready/Paused与force-window时序观察未解决；重复测试中失败原样保留，后跑绿不证明因果无关。实际执行中有早期Android编译和超出限定的重复验证，记录为执行偏离，不据此改变用户后续只测Windows的要求。

所有代码提交只表示通过本轮主审；不构成合并、推送、安装、发布或完整分发许可材料验收。恢复路径、各轮失败和人工验收见工作记录。

## 后续修订（2026-10-11）

用户本轮人工反馈后，[Windows 截图直存系统图片目录、入口移至右侧中部与锁定抑制互斥解耦](78bff6cf-bdcb-49f0-a8b5-cd06210406b2-mediamp-windows-screenshot-direct-save-and-side-actions.md) **部分替代**本 ADR：§2 的「Windows 原生另存为」被「直接写入系统图片目录 `/Yanamix/` 且不覆盖」取代，§5 的统计抑制实现细节（抑制与命令路径共用一把锁）被「独立 statsOverlayMutex + 关闭门」取代，并新增「锁定/截图两个入口移至播放器右侧中部」条款。本 ADR 其余条款继续有效，本节不宣布本 ADR 整份失效；上文按 2026-10-09 时点原样保留。

**T8 再修订（2026-10-11，用户授权）**：用户对随后一包再次反馈后，[78bff6cf](78bff6cf-bdcb-49f0-a8b5-cd06210406b2-mediamp-windows-screenshot-direct-save-and-side-actions.md) 的「后续修订」§7/§8 进一步**部分修订**本 ADR 的 **§3 末句「唯一解除按钮持续可见」**：解除按钮改为与锁定按钮**同一外观、同一位置（同一列上槽）的一体两态**，并随鼠标静止**自动隐藏**（3 秒静止 + 300ms 淡出），静止/隐藏不再违反「不困住用户」——因为指移即重现、透明遮罩始终吞键吞点击、Tab 经 `requestUnlockFocus` 的显现回调可把按钮找回并聚焦。本 ADR §3 的其余语义（锁态为页面会话状态、退出重进复位、锁定不改 OS placement、视频与原生字幕保留、弹幕只停绘、错误不夺走解除路径）与 §4 键盘成对消费/Alt+F4 全部不变。上文按 2026-10-09 时点原样保留，本节只更新 §3 那一句。
