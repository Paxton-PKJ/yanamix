# Android 应用身份、版本来源与测试依赖边界

<!-- agent-docs {"kind":"decision","status":"accepted","id":"81a5ba7b-dc75-47bc-a419-18e6a8413311","scope":["build/conventions","app/android","app-shell/composition"],"sources":["docs/history/archive.md","docs/architecture/modules.md","gradle/libs.versions.toml","app/android-mobile/build.gradle.kts","app/android-tv/build.gradle.kts","app/desktop/build.gradle.kts","shared/data-testing/build.gradle.kts","tools/ci/check_build_model.py"],"archived_sources":["docs/work/ef69e2a0-6f1c-4623-97ed-edcbbb3fb978-diagnostics-build-cleanup/record.md"]} -->

## 背景与批准依据

手机和 TV 原来共用应用标识，安装其中一个版本会占用另一个版本的安装位置。Android 展示版本、桌面包版本和应用运行时的版本来源也不一致。2026-12-29 用户确认分开两个应用标识，接受 TV 以新应用身份安装及重新登录。保留既有诊断和实验代码，继续关闭 R8。

## 决定与影响

- 手机保留 `me.paxton.yanamix`，TV 使用 `me.paxton.yanamix.tv`。两者的 Android namespace 仍是 `me.paxton.yanamix`，Application、Activity 和 JNI 类路径不因安装标识改变。继续使用两个应用模块。
- TV 旧版使用原标识，不能直接升级成新标识。新安装拥有独立的设置、凭据与数据目录。原应用数据不自动复制或删除。保留旧安装时要注意，它与手机版仍是同一个安装身份。版本回退不能合并两份数据。
- Android `versionName`、桌面 `packageVersion`、关于页和 Emby 请求版本使用版本目录的 `yanamix-app`。Android 安装序号使用独立整数 `yanamix-android-versionCode`，本次由 1 提升为 2，发布时按安装升级要求显式递增。
- 多平台库由约定插件提供 compileSdk、minSdk 和默认 namespace。路径不能精确推导历史包名的模块显式覆盖。桌面 Compose JUnit 测试坐标由选择该依赖的模块通过独立插件引入。
- 应用入口选择具体的数据、平台和播放器模块。数据替身位于 `:shared:data-testing`，平台替身与模拟播放器装配在 app-shell 的测试源集。数据测试可以依赖测试支撑模块的主变体，该模块只依赖生产数据主变体。生产配置不依赖测试支撑模块。诊断展示的既有文字保留，真实绑定以 Koin 定义和装配测试为准。

## 验证边界

在 Windows Actions 记录 Gradle 求值后的模块属性与直接依赖，核对合并后的 debug 清单、应用入口和版本信息。此检查不能代替实体设备并存安装、升级和登录测试，也没有启用混淆或运行发行包构建。具体证据见[工作记录（归档索引）](../history/archive.md#source-8104787a8363448885d825de1b14681b134441d2)。
