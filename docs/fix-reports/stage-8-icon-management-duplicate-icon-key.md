# Stage 8 Fix Report: Icon Management Duplicate Icon Key

## Background

用户反馈图标管理中添加图标包时，如果两个图标包存在同名图标，会触发 Compose LazyGrid duplicate key 崩溃：

```text
Key "Emby" was already used. If you are using Lazy Column/Row please make sure you provide a unique key for each item.
```

排查后定位到 `IconManagementScreen` 的图标网格 item key 只使用 `IconPackIcon.name`。图标名称是展示字段，不是跨图标包唯一身份；ADR-0026 已允许不同来源 URL 的图标包共存，因此不同图标包中出现同名图标是合法场景。

## Fix

- 将图标网格 item key 从 `icon.name` 改为结构化 key：`packId + name + remoteUrl`。
- 新增 `IconManagementScreenTest.iconGridKeyDistinguishesSameIconNameFromDifferentPacks`，覆盖两个不同图标包中同名 `Emby` 图标生成不同 key。

## Verification

Windows Gradle 命令：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:feature:icon-management:allTests --rerun-tasks
```

结果：

- 修复前：新增测试失败，证明旧 key 只按名称生成会冲突。
- 修复后：`BUILD SUCCESSFUL`。

## Risk

- 本次只改变 UI LazyGrid item 身份，不改变图标包导入、缓存、选择、服务器自定义图标持久化格式或导航契约。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。
- 如果同一个图标包内存在完全相同的 `name + remoteUrl` 重复记录，它们仍代表同一图标身份；当前修复目标是不同图标包中同名图标的合法共存场景。
