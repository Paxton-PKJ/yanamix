# Stage 8 Fix Report: Library Browser Cache Schema

## Background

媒体库分类浏览页新增 `CachedGenre` SQLDelight 表，用于缓存库内类型列表。已有用户本地缓存数据库可能是在该表加入前创建的；如果只依赖全新 schema，旧缓存文件在构造 `YanamixCache` 后访问 `cachedGenreQueries` 时会缺少底层表。

## Changes

- 新增 `CachedGenre.sq`，保存 `server_id`、`library_id`、`genre_id`、`name` 与缓存时间。
- 新增 `SqlDriver.ensureGenreCacheTable()`，Android 与 desktop 的 `CacheDriverFactory` 在创建 SQLDelight driver 后调用。
- 该维护只执行 `CREATE TABLE IF NOT EXISTS CachedGenre (...)`，不删除旧缓存、不迁移业务数据、不改变正常查询成功路径。

## Limit Rationale

这不是超时、长度上限、条数上限或重试上限。它是 additive schema 兼容维护：触发条件是本地缓存 DB 已存在但缺少 `CachedGenre` 表；目的只是在新增目录缓存表后继续读取旧缓存文件。

影响范围仅限本地媒体库类型缓存表。正常新安装会创建同一张表；旧安装会补建空表，随后按 `genres()` 正常从 datasource 拉取并写入缓存。合法内容不会被截断，网络请求失败也不会被伪装成成功。

## Testing

- 已运行：
  ```powershell
  .\gradlew.bat :shared:data:compileKotlinDesktop :shared:data:compileAndroidMain :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。
- 相关功能验证命令中 `:shared:domain:allTests`、`:datasource:datasource-api:allTests`、`:datasource:emby:compileKotlinDesktop`、`:shared:feature:library-browser:compileKotlinDesktop`、`:shared:feature:library:compileKotlinDesktop`、`:shared:app-shell:compileKotlinDesktop` 均已通过。

## Risk

- 旧缓存 DB 补建的是空 `CachedGenre` 表，首次进入类型 tab 会按正常缓存未命中路径请求 datasource。
- 如果后续新增更多 SQLDelight 表，应优先补正式 schema 迁移；本报告只覆盖本次 `CachedGenre` additive 表维护。
