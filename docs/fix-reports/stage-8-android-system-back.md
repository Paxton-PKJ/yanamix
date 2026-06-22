# Stage 8 Fix Report: Android System Back

## Background

用户反馈：Android 端点击任意页面的返回按钮时应用崩溃。当前本机无连接 Android 设备，无法直接抓取 logcat；代码排查发现 Android 系统返回键没有接入 app-shell 自有 `AppNavigationState` 返回栈，返回事件会绕过应用导航状态。

2026-06-22 后续修正：用户补充 logcat，确认页面内返回按钮和系统返回都会崩在 `AppNavigationState.goBack(AppNavigationState.kt:38)`。反汇编 Android class 后确认 `backStack.removeLast()` 被编译为 `java/util/List.removeLast()`；Android 运行时不保证该较新 Java API 存在，因此会在主线程触发未捕获异常。v1.54 的系统返回接入仍保留，但真实崩溃根因由 v1.55 改为 `removeAt(lastIndex)` 修复。

## Changes

- `AppNavigationState` 新增 `canGoBack`，随 push route、pop route 和顶层 tab 切换同步返回可用状态。
- `YanamixApp` 新增 `systemBackHandler` 可组合槽位，默认 no-op，保持 desktop / preview 路径不引入 Android 依赖。
- Android mobile 与 Android TV 入口通过已有 `androidx.activity.compose.BackHandler` 注入系统返回处理；当 app-shell 存在返回栈时调用 `nav.goBack()`，顶层页面保留 Android 默认退出行为。
- `AppNavigationState.goBack()` 的返回栈弹出从 `removeLast()` 改为 `removeAt(lastIndex)`，避免 Android 字节码调用 `java/util/List.removeLast()`。
- 新增 `AppNavigationStateTest`，覆盖 push 页面返回、返回后状态清空、顶层导航清空返回栈。

## Testing

已运行：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
```

结果：`BUILD SUCCESSFUL`。

后续针对性验证：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:compileAndroidMain
$bytecode = & "C:\Program Files\Android\Android Studio\jbr\bin\javap.exe" -classpath "shared\app-shell\build\classes\kotlin\android\main" -c me.paxton.yanamix.appshell.navigation.AppNavigationState
if ($bytecode -match "java/util/List\.removeLast") { throw "Android bytecode still calls java/util/List.removeLast" } else { "PASS: AppNavigationState.goBack does not call java/util/List.removeLast" }
```

结果：`BUILD SUCCESSFUL`，并输出 `PASS: AppNavigationState.goBack does not call java/util/List.removeLast`。

完整回归：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
```

结果：`BUILD SUCCESSFUL`。

设备状态：`adb devices` 未发现连接设备，因此未能抓取真机 logcat 或执行手动点击复现。

## Risk

- 该修复只在存在 app-shell 返回栈时消费 Android 系统返回键；顶层页面仍由 Android 默认行为退出应用。
- 真机仍需复核 Android push 页面系统返回键行为，尤其是 `Details`、`Player`、`Diagnostics`、`LibraryBrowse` 和 `MediaList`。
- 真机还需复核页面内返回按钮，因为它和系统返回一样进入 `AppNavigationState.goBack()`。
- 未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。
