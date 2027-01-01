package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.AppBanner
import me.paxton.yanamix.ui.foundation.component.AppBannerDensity
import me.paxton.yanamix.ui.foundation.component.AppBannerSeverity
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.theme.ColorSuccess
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

internal const val ServerLoginStatusLiveRegionTag = "server-login-status-live-region"

@Composable
fun ServerLoginDialog(
    title: String,
    initialServerUrl: String,
    initialServerName: String,
    initialAlternateLines: List<ServerConnectionLine> = emptyList(),
    operation: ServerManagementOperation,
    message: ServerManagementDialogMessage?,
    confirmText: String,
    onDismiss: () -> Unit,
    onDialogMessageCleared: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, List<ServerConnectionLine>, String, String) -> Unit,
) {
    val initialEndpoint = remember(initialServerUrl) {
        ServerEndpointDraft.fromUrl(initialServerUrl)
    }
    var serverName by remember(initialServerName) { mutableStateOf(initialServerName) }
    var serverAddress by remember(initialEndpoint.address) { mutableStateOf(initialEndpoint.address) }
    var serverPort by remember(initialEndpoint.address, initialEndpoint.port) {
        mutableStateOf(initialEndpoint.port.ifBlank { defaultPortForAddress(initialEndpoint.address).orEmpty() })
    }
    var serverPath by remember(initialEndpoint.path) { mutableStateOf(initialEndpoint.path) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var serverAddressTouched by remember { mutableStateOf(false) }
    var serverPortTouched by remember { mutableStateOf(false) }
    var usernameTouched by remember { mutableStateOf(false) }
    var passwordTouched by remember { mutableStateOf(false) }
    var submitAttempted by remember { mutableStateOf(false) }
    val initialAlternateLineDrafts = remember(initialAlternateLines) {
        initialAlternateLines.mapIndexed { index, line ->
            ServerEndpointDraft.fromConnectionLine(index, line)
        }
    }
    var nextAlternateLineId by remember(initialAlternateLineDrafts) { mutableStateOf(initialAlternateLineDrafts.size) }
    val alternateLines = remember(initialAlternateLineDrafts) {
        mutableStateListOf<ServerEndpointDraft>().apply {
            addAll(initialAlternateLineDrafts)
        }
    }
    val busy = operation != ServerManagementOperation.Idle
    val primaryServerUrl = buildServerUrl(
        address = serverAddress,
        port = serverPort,
        path = serverPath,
    )
    val hasMissingRequiredFields =
        serverAddress.isBlank() ||
            serverPort.isBlank() ||
            username.isBlank() ||
            password.isBlank() ||
            alternateLines.any { it.hasMissingRequiredFields() }

    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YanamixTextButton(
                    text = appStringResource(AppStrings.server_login_add_alternate_line),
                    onClick = {
                        alternateLines += ServerEndpointDraft(id = nextAlternateLineId)
                        nextAlternateLineId += 1
                    },
                    enabled = !busy,
                )
                YanamixTextButton(
                    text = appStringResource(AppStrings.common_cancel),
                    onClick = onDismiss,
                    enabled = !busy,
                )
            }
        },
        confirmButton = {
            YanamixButton(
                text = confirmText,
                onClick = {
                    submitAttempted = true
                    if (hasMissingRequiredFields) {
                        onDialogMessageCleared()
                        return@YanamixButton
                    }
                    onLogin(
                        serverName,
                        primaryServerUrl,
                        alternateLines.map { line ->
                            ServerConnectionLine(
                                name = line.name,
                                baseUrl = buildServerUrl(
                                    address = line.address,
                                    port = line.port,
                                    path = line.path,
                                ),
                            )
                        },
                        username,
                        password,
                    )
                },
                enabled = !busy,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val statusMessage = when {
                operation == ServerManagementOperation.TestingConnection -> appStringResource(AppStrings.server_login_testing_connection)
                operation == ServerManagementOperation.LoggingIn -> appStringResource(AppStrings.server_login_logging_in)
                message != null -> message.text
                else -> null
            }
            // Keep the live-region container mounted in place alongside ServerEndpointFields inside a
            // non-spaced Column so status updates announce cleanly without adding an extra 8.dp gap
            // when statusMessage is null.
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(ServerLoginStatusLiveRegionTag)
                        .statusLiveRegion(StatusLiveRegionRole.Status, mergeDescendants = true),
                ) {
                    statusMessage?.let {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            AppBanner(
                                message = it,
                                severity = when {
                                    operation == ServerManagementOperation.LoggingIn ||
                                        operation == ServerManagementOperation.TestingConnection -> AppBannerSeverity.Info
                                    message?.type == ServerManagementDialogMessageType.Success -> AppBannerSeverity.Success
                                    else -> AppBannerSeverity.Error
                                },
                                density = AppBannerDensity.Compact,
                                announceLiveRegion = false,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
                ServerEndpointFields(
                    nameLabel = appStringResource(AppStrings.server_login_name_label),
                    name = serverName,
                    onNameChange = { serverName = it },
                    namePlaceholder = appStringResource(AppStrings.server_login_name_placeholder),
                    address = serverAddress,
                    onAddressChange = { value ->
                        serverAddress = value
                        serverPort = defaultPortForAddressChange(serverPort, value)
                    },
                    addressTouched = serverAddressTouched,
                    onAddressBlur = { serverAddressTouched = true },
                    port = serverPort,
                    onPortChange = { serverPort = it },
                    portTouched = serverPortTouched,
                    onPortBlur = { serverPortTouched = true },
                    path = serverPath,
                    onPathChange = { serverPath = it },
                    submitAttempted = submitAttempted,
                    showTestButton = true,
                    testButtonEnabled = !busy &&
                        serverAddress.isNotBlank() &&
                        serverPort.isNotBlank(),
                    onTestConnection = {
                        onDialogMessageCleared()
                        onTestConnection(primaryServerUrl)
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RequiredServerTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = appStringResource(AppStrings.server_login_username_label),
                    touched = usernameTouched,
                    onBlur = { usernameTouched = true },
                    submitAttempted = submitAttempted,
                    modifier = Modifier.weight(1f),
                )
                RequiredServerTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = appStringResource(AppStrings.server_login_password_label),
                    touched = passwordTouched,
                    onBlur = { passwordTouched = true },
                    submitAttempted = submitAttempted,
                    modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }

            alternateLines.forEachIndexed { index, line ->
                key(line.id) {
                    AlternateLineDivider(
                        onDelete = { alternateLines.removeAt(index) },
                    )
                    val alternateUrl = buildServerUrl(
                        address = line.address,
                        port = line.port,
                        path = line.path,
                    )
                    ServerEndpointFields(
                        nameLabel = appStringResource(AppStrings.server_login_line_name_label),
                        name = line.name,
                        onNameChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(name = value)
                        },
                        nameRequired = true,
                        nameTouched = line.nameTouched,
                        onNameBlur = {
                            alternateLines[index] = alternateLines[index].copy(nameTouched = true)
                        },
                        address = line.address,
                        onAddressChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(
                                address = value,
                                port = defaultPortForAddressChange(line.port, value),
                            )
                        },
                        addressTouched = line.addressTouched,
                        onAddressBlur = {
                            alternateLines[index] = alternateLines[index].copy(addressTouched = true)
                        },
                        port = line.port,
                        onPortChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(port = value)
                        },
                        portTouched = line.portTouched,
                        onPortBlur = {
                            alternateLines[index] = alternateLines[index].copy(portTouched = true)
                        },
                        path = line.path,
                        onPathChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(path = value)
                        },
                        submitAttempted = submitAttempted,
                        showTestButton = true,
                        testButtonEnabled = !busy &&
                            line.address.isNotBlank() &&
                            line.port.isNotBlank(),
                        onTestConnection = {
                            onDialogMessageCleared()
                            onTestConnection(alternateUrl)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerEndpointFields(
    nameLabel: String,
    name: String,
    onNameChange: (String) -> Unit,
    address: String,
    onAddressChange: (String) -> Unit,
    addressTouched: Boolean,
    onAddressBlur: () -> Unit,
    port: String,
    onPortChange: (String) -> Unit,
    portTouched: Boolean,
    onPortBlur: () -> Unit,
    path: String,
    onPathChange: (String) -> Unit,
    submitAttempted: Boolean,
    modifier: Modifier = Modifier,
    namePlaceholder: String? = null,
    nameRequired: Boolean = false,
    nameTouched: Boolean = false,
    onNameBlur: () -> Unit = {},
    showTestButton: Boolean = false,
    testButtonEnabled: Boolean = false,
    onTestConnection: () -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (nameRequired) {
            RequiredServerTextField(
                value = name,
                onValueChange = onNameChange,
                label = nameLabel,
                touched = nameTouched,
                onBlur = onNameBlur,
                submitAttempted = submitAttempted,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            YanamixTextField(
                value = name,
                onValueChange = onNameChange,
                label = nameLabel,
                placeholder = namePlaceholder,
                modifier = Modifier.fillMaxWidth().lockGrownHeight(),
            )
        }
        val defaultPort = defaultPortForAddress(address)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RequiredServerTextField(
                value = address,
                onValueChange = onAddressChange,
                label = appStringResource(AppStrings.server_login_address_label),
                touched = addressTouched,
                onBlur = onAddressBlur,
                submitAttempted = submitAttempted,
                // 默认端口提示复用地址框恒定保留的 supporting text 槽位（见 RequiredServerTextField 注释），
                // 因此识别到 http / https 时提示只是在既有间隙里出现 / 消失，不会新增一行把弹窗撑高。
                supportingHint = defaultPort?.let { appStringResource(AppStrings.server_login_default_port_hint, it) },
                modifier = Modifier.weight(1f),
            )
            RequiredServerTextField(
                value = port,
                onValueChange = onPortChange,
                label = appStringResource(AppStrings.server_login_port_label),
                touched = portTouched,
                onBlur = onPortBlur,
                placeholder = defaultPort,
                submitAttempted = submitAttempted,
                modifier = Modifier.weight(0.48f),
            )
        }
        YanamixTextField(
            value = path,
            onValueChange = onPathChange,
            label = appStringResource(AppStrings.server_login_path_label),
            placeholder = appStringResource(AppStrings.server_login_path_placeholder),
            modifier = Modifier.fillMaxWidth().lockGrownHeight(),
        )
        if (showTestButton) {
            YanamixButton(
                text = appStringResource(AppStrings.server_login_test_connection),
                onClick = onTestConnection,
                enabled = testButtonEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun RequiredServerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    touched: Boolean,
    onBlur: () -> Unit,
    submitAttempted: Boolean,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingHint: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    var hasFocused by remember { mutableStateOf(false) }
    val showError = value.isBlank() && (touched || submitAttempted)

    YanamixTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier
            .onFocusChanged { focusState ->
                if (hasFocused && !focusState.isFocused) {
                    onBlur()
                }
                if (focusState.isFocused) {
                    hasFocused = true
                }
            }
            .lockGrownHeight(),
        placeholder = placeholder,
        // 必填错误文本出现 / 消失会改变 OutlinedTextField 高度，导致聚焦切换时弹窗抖动、报错时弹窗被撑高。
        // 这里无论是否报错都恒定保留一行 supporting text 高度（报错显示“必填”，其次显示调用方传入的
        // supportingHint，两者都没有时用占位空行顶住），使弹窗高度不随报错切换、失焦或提示出现 / 消失变化；
        // 尺寸变化只来自显式增删备选线路。
        supportingText = when {
            showError -> appStringResource(AppStrings.server_login_required)
            !supportingHint.isNullOrBlank() -> supportingHint
            else -> " "
        },
        isError = showError,
        visualTransformation = visualTransformation,
    )
}

// 锁定输入框高度只增不减。根因：OutlinedTextField 在“空输入框聚焦 / 失焦时标签的上浮 / 下沉动画”
// 期间，以及必填提示文本出现 / 消失时，测量高度会有细微变化；在弹窗里两个输入框切换聚焦时，这会让
// 聚焦框以下的元素在标签动画时长内出现一次高度方向的微小弹跳（用户反馈的现象）。
// 这里记录字段出现过的最大高度，并用 heightIn(min) 把高度钉在该最大值上：字段只会增大、不会在聚焦 /
// 失焦 / 报错切换时回缩，因此动画期间布局不再变化。字体放大等导致内容更高的合法情况仍可继续增大、
// 不会裁剪内容。仅用于添加 / 编辑服务器弹窗内的输入框，不改变其它页面的默认行为。
@Composable
private fun Modifier.lockGrownHeight(): Modifier {
    var maxHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    return this
        .onSizeChanged { size ->
            if (size.height > maxHeightPx) {
                maxHeightPx = size.height
            }
        }
        .then(
            if (maxHeightPx > 0) {
                Modifier.heightIn(min = with(density) { maxHeightPx.toDp() })
            } else {
                Modifier
            },
        )
}

@Composable
private fun AlternateLineDivider(
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f))
        YanamixTextButton(
            text = appStringResource(AppStrings.server_login_remove_alternate_line),
            onClick = onDelete,
        )
    }
}

private data class ServerEndpointDraft(
    val id: Int,
    val name: String = "",
    val address: String = "",
    val port: String = "",
    val path: String = "",
    val nameTouched: Boolean = false,
    val addressTouched: Boolean = false,
    val portTouched: Boolean = false,
) {
    fun hasMissingRequiredFields(): Boolean =
        name.isBlank() || address.isBlank() || port.isBlank()

    companion object {
        fun fromUrl(url: String): ServerEndpointDraft {
            val trimmed = url.trim()
            if (trimmed.isBlank()) {
                return ServerEndpointDraft(id = 0)
            }
            val baseAndPath = splitBaseAndPath(trimmed)
            val portSeparator = findPortSeparator(baseAndPath.base)
            return if (portSeparator >= 0) {
                val address = baseAndPath.base.take(portSeparator)
                val port = baseAndPath.base.drop(portSeparator + 1)
                ServerEndpointDraft(
                    id = 0,
                    address = address,
                    port = port,
                    path = baseAndPath.path,
                )
            } else {
                val defaultPort = defaultPortForAddress(baseAndPath.base).orEmpty()
                ServerEndpointDraft(
                    id = 0,
                    address = baseAndPath.base,
                    port = defaultPort,
                    path = baseAndPath.path,
                )
            }
        }

        fun fromConnectionLine(id: Int, line: ServerConnectionLine): ServerEndpointDraft =
            fromUrl(line.baseUrl).copy(id = id, name = line.name)
    }
}

private data class BaseAndPath(
    val base: String,
    val path: String,
)

// 按地址里的协议给出默认端口。地址是逐字符输入的，所以除了写完的 "https://host" 之外，
// 还要认「正在敲的 scheme 中间态」：从 "http" 敲到 "http://" 的每一步（"http:"、"http:/"…）
// 都应稳定给出同一个默认端口，否则提示与端口会在中间态闪一下再回来。
// 只从第 4 个字符（凑齐 "http"）起才判定，避免刚敲下 "h" 就把 "home.lan" 这类主机名误判成协议。
internal fun defaultPortForAddress(address: String): String? {
    val normalized = address.trim().lowercase()
    return when {
        normalized.startsWith("https://") -> "443"
        normalized.startsWith("http://") -> "80"
        // "http" / "http:" / "http:/" 归 80；"https" / "https:" / "https:/" 归 443。
        // http 分支在前，保证只敲到 "http" 时与改动前一致给 80；继续敲出 "s" 会自动切到 443。
        normalized.isSchemePrefixOf("http://") -> "80"
        normalized.isSchemePrefixOf("https://") -> "443"
        else -> null
    }
}

private fun String.isSchemePrefixOf(scheme: String): Boolean =
    length >= "http".length && scheme.startsWith(this)

internal fun defaultPortForAddressChange(
    currentPort: String,
    address: String,
): String {
    val defaultPort = defaultPortForAddress(address)
    return if (defaultPort != null && (currentPort.isBlank() || currentPort == "80" || currentPort == "443")) {
        defaultPort
    } else {
        currentPort
    }
}

private fun buildServerUrl(
    address: String,
    port: String,
    path: String,
): String {
    val trimmedAddress = address.trim().trimEnd('/')
    if (trimmedAddress.isBlank()) {
        return ""
    }
    val baseAndPath = splitBaseAndPath(trimmedAddress)
    val baseWithPort = applyPort(baseAndPath.base, port.trim())
    val explicitPath = path.trim().trim('/')
    val embeddedPath = baseAndPath.path.trim().trim('/')
    val resolvedPath = explicitPath.ifBlank { embeddedPath }
    return if (resolvedPath.isBlank()) {
        baseWithPort
    } else {
        "$baseWithPort/$resolvedPath"
    }
}

private fun splitBaseAndPath(url: String): BaseAndPath {
    val schemeEnd = url.indexOf("://")
    val pathSearchStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
    val pathStart = url.indexOf('/', startIndex = pathSearchStart)
    return if (pathStart >= 0) {
        BaseAndPath(
            base = url.take(pathStart),
            path = url.drop(pathStart + 1),
        )
    } else {
        BaseAndPath(base = url, path = "")
    }
}

private fun applyPort(base: String, port: String): String {
    if (port.isBlank()) {
        return base
    }
    val portSeparator = findPortSeparator(base)
    return if (portSeparator >= 0) {
        "${base.take(portSeparator)}:$port"
    } else {
        "$base:$port"
    }
}

private fun findPortSeparator(base: String): Int {
    val schemeEnd = base.indexOf("://")
    val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
    if (authorityStart >= base.length) {
        return -1
    }
    if (base[authorityStart] == '[') {
        val bracketEnd = base.indexOf(']', startIndex = authorityStart)
        val separator = bracketEnd + 1
        return if (bracketEnd >= 0 && separator < base.length && base[separator] == ':') {
            separator
        } else {
            -1
        }
    }
    val firstColon = base.indexOf(':', startIndex = authorityStart)
    val lastColon = base.lastIndexOf(':')
    return if (firstColon >= 0 && firstColon == lastColon) firstColon else -1
}
