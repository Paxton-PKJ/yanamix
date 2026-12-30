# Windows 弹幕正式图集绘制与复用制备缓冲

<!-- agent-docs {"kind":"decision","status":"accepted","id":"b7d12e45-a432-4a42-9753-ae3b9574c76f","scope":["feature/danmaku","desktop/atlas-rendering"],"sources":["docs/history/archive.md","docs/architecture/danmaku.md","docs/adr/e214d108-f600-42f9-9c66-2fed220d1f18-default-danmaku-pacing.md","shared/danmaku/danmaku-ui/src/desktopMain/cpp/skia/upstream.json","shared/danmaku/danmaku-ui/src/desktopMain/kotlin/me/paxton/yanamix/danmaku/ui/atlas/DesktopAtlasTextRenderer.kt"],"archived_sources":["docs/work/10f1025c-e098-4b5d-951f-82bb227adcf3-danmaku-atlas-integration/record.md"]} -->

2026-10-18用户明确要求将现有图集及缓冲复用转入正式播放，并在验证后默认启用；范围先锁定Windows MediaMP，不继续追加渲染方案研发。本决定在该授权范围内落实普通入口、默认选择与资源装配，自动化验证已完成，具体结果及残余问题由work记录。accepted不表示真实用户片源、所有设备或全部卡顿已验收，也不表示已合并dev。

## 实现决定

1. 共用Compose Host继续拥有弹幕数据、时钟、几何、过滤、测宽和paint layout。最终文字经internal平台绘制接口；Windows x64缺省选择atlas，Android及其他desktop文字实现保持Compose。MediaMP同窗是此次实际验收范围，不增加classic mpv兼容任务。
2. 从真实已shape的Compose/Skia Paragraph克隆Font/Paint及glyph位置，不自行重排文字。UI只捕获独立资源；单CPU worker复用Surface/Bitmap/readback缓冲，制备水平四相位资产。冷态/pending帧沿完整原绘制，ready后以当前几何重放图集；这属于明确的正常制备状态，不是异常降级。
3. 栅格尺寸由真实glyph/paint边界和透明边框决定，触边时增长；没有128×128产品上限。超平台纹理页尺寸的mask分块，保留全部字形。单色页采用ALPHA_8和经实际Direct3D像素验证的预乘8-bit tint；彩色页采用RGBA8888并声明sRGB，保留原始RGBA。其他色彩空间/HDR/任意祖先变换不在本轮像素证明范围。
4. Host的renderCache身份划分数据、measurer、font/bold等世代；实际绘制scale变化使旧资产退役。布局缓存和精确运动时钟的既有语义保留。图集位置只遵循实际native glyph的mask相位取整，不对弹幕运动坐标增加整数吸附。
5. ready资源原子发布。播放中由显示时钟驱动下一次绘制，不因资产ready另写绘制状态；暂停时ready触发UI重绘。暂停条件只在UI回调读取，worker不读HostState。真实制备异常始终显式暴露，不自动切Compose冒充成功。
6. 可见布局退出、字体/数据世代变化和关闭都退役自身资产。未开始任务可移出队列并释放捕获资源；在途任务结束后自行释放，不再发布已退役资产。UI关闭不join worker；工作区由worker在自身线程关闭，native picture持有自己的Skia资源引用。逻辑resident为0不等于GPU显存为0。
7. 保留 `yanamix.experiment.danmakuTextRenderer=compose|atlas` 作为启动期诊断对照；不添加业务UI、持久配置或静默回退。普通启动不要求该参数，也不启用JFR/agent/PresentMon。可选renderer probe默认为null，无观察者时不创建逐帧诊断快照。

## Native ABI、许可证与装配

native桥只面向Windows x64，固定Skiko `0.150.1`、Skia `m150-1f14f1166a`／完整commit `1f14f1166a847cb0e148f981600bf1e3e6ca6e46`。加载时先检查运行时版本；私有Paragraph访问不匹配时显式失败。头文件、来源SHA和Skia BSD许可证随源收录；Font/Paint/Blob的clone和释放仍调用实际已加载Skiko DLL的导出，不跨CRT delete外部Skia对象，不取得/新建/关闭GPU context。

Windows Gradle的 `buildWindowsDanmakuAtlas` 使用已安装MSVC x64工具链、Windows SDK和实际Windows Java JNI头文件构建DLL，接入desktopProcessResources。DLL与许可证随danmaku-ui模块JAR装配，运行时提取本模块资源；不依赖docs原型、历史归档、init script或用户机器上的旧实验DLL。发行程序不需要安装MSVC；源码构建前提见构建规范。升级Skiko/Compose/native工具链时须重新核ABI、字形和生命周期，不能只删掉版本检查。

## 验证依据与未关闭范围

实际Direct3D的48组混合文字/彩色字体RGBA对照、CPU原生mask/RGBA制备、可增长工作区、非阻塞关闭、真实Host默认红绿和世代/尺寸变化均有带版本证据。旧RGBA单色页的两轮180秒对照出现显示回归；paused-only通知修正没有根治长测问题。改为A8页后48组像素仍零差异，正反顺序各180秒最终对照共用1,120项冻结源码，旧失败全部保留。

两组最终观察合并原始样本后，Compose／Atlas的native draw wall p99为3.414944／1.156713ms，显示保持p99为11.214390／10.832943ms，超过各轮两倍中位显示周期为176／80次，平均进程CPU为0.698861／0.684488核。单轮显示p99方向不同，不能宣称每轮或每设备显示改善；GC总暂停295.7637／504.4636ms是明确增加的资源代价。此取舍支持先完成默认接入、保留残余卡顿调查，不把GC增加写成优化，也不以合并值抹去较差单轮。最终受影响回归645项JVM／18项Python全部通过，Android四模块仅作为兼容编译通过，命令、源码和新XML见接入记录。

不把原生draw wall time当GPU时长，不将图集内部96%分配改善扩成整个应用收益；GC/CPU/RSS/显存分别表达。偶发首用长帧、真实用户播放、多屏/物理DPI变化和未测设备继续开放；不以此次接入宣称所有卡顿根治。
