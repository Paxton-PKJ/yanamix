package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain

internal class EmbyDatasourceRuntime(
    private val clientProfile: EmbyClientProfile,
    val logger: AppLogger?,
    private val clientFactory: (String, EmbyClientProfile, AppLogger?) -> EmbyHttpClient,
) {
    fun client(serverUrl: String): EmbyHttpClient = clientFactory(serverUrl, clientProfile, logger)
}

internal inline fun <T> withEmbyAuth(
    session: DatasourceAuthSession,
    action: (EmbyAuthContext) -> DatasourceResult<T>,
): DatasourceResult<T> {
    val token = session.accessToken
        ?: return DatasourceResult.Failure(DatasourceError.InvalidSession("Missing Emby access token."))
    return action(
        EmbyAuthContext(
            userId = session.user.id,
            accessToken = token,
        ),
    )
}

// 统一构造业务日志上下文：domain 由调用方按操作性质给出（服务器/媒体库/搜索/播放，见 ADR-0048），
// 发出方类名不再进 context——它已在 LogEntry.tag（embyLogTag）里，日志查看器以弱化次位展示。
// session 携带服务器名时写入 EXTRA_SERVER_NAME extras（日志查看器操作节点折叠态展示服务器名）。
// 服务器名来自本地服务器记录（由数据层 readStoredSession 填入 session.serverInfo），比服务器
// 自报名更稳定、更早可得。连接/认证类操作发生在 session 建立之前，此时无服务器名可取，
// 传 session=null → extras 省略，折叠态不显示服务器名（与「拿不到就不显示」一致，不引入占位兜底）。
internal fun embyLogContext(
    domain: LogDomain,
    operation: String,
    session: DatasourceAuthSession? = null,
): LogContext = LogContext(
    domain = domain,
    operation = operation,
    extras = session?.serverInfo?.serverName
        ?.takeIf { it.isNotBlank() }
        ?.let { mapOf(LogContext.EXTRA_SERVER_NAME to it) },
)


internal fun MutableList<EmbyQueryParameter>.addTotalRecordCountParameter(query: MediaQuery) {
    // P7.5：minDateLastSaved* 增量参数与「增量必须带类型」守卫已随 P5p.2 清单化删除
    //（仓储零写入方）；此处只剩分页终止依赖的 EnableTotalRecordCount（fetchMembershipItems）。
    if (query.enableTotalRecordCount) add(EmbyQueryParameter("EnableTotalRecordCount", "true"))
}


internal fun Set<me.paxton.yanamix.domain.media.MediaType>.toIncludeItemTypes(): String? =
    mapNotNull { type ->
        when (type) {
            me.paxton.yanamix.domain.media.MediaType.Movie -> "Movie"
            me.paxton.yanamix.domain.media.MediaType.Series -> "Series"
            me.paxton.yanamix.domain.media.MediaType.Season -> "Season"
            me.paxton.yanamix.domain.media.MediaType.Episode -> "Episode"
            me.paxton.yanamix.domain.media.MediaType.Collection -> "BoxSet"
            me.paxton.yanamix.domain.media.MediaType.Folder,
            me.paxton.yanamix.domain.media.MediaType.Unknown -> null
        }
    }.takeIf { it.isNotEmpty() }?.joinToString(",")


internal const val embyLogTag = "EmbyDatasource"
internal const val embyImageTypes = "Primary,Backdrop,Logo,Thumb,Banner"
internal const val embyPrimaryImageType = "Primary"
