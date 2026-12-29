package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.feature.servermanagement.ServerDisplayMode
import me.paxton.yanamix.feature.servermanagement.ServerIconPresentation

internal const val ServerIconPresentationBackgroundKey = "serverManagement.iconPresentation.background"
internal const val ServerDisplayModeKey = "serverManagement.displayMode"
internal const val ServerUsernameVisibilityKey = "serverManagement.usernameVisibleServerIds"
internal const val ServerLastPlayedVisibilityKey = "serverManagement.lastPlayedVisibleServerIds"
private const val ServerVisibilityEncodingVersion = "v1"

internal fun encodeUsernameVisibleServerIds(serverIds: Set<ServerId>): String =
    encodeServerVisibilityIds(serverIds)

internal fun decodeUsernameVisibleServerIds(encoded: String?): Set<ServerId> =
    decodeServerVisibilityIds(encoded, settingName = "username")

internal fun encodeLastPlayedVisibleServerIds(serverIds: Set<ServerId>): String =
    encodeServerVisibilityIds(serverIds)

internal fun decodeLastPlayedVisibleServerIds(encoded: String?): Set<ServerId> =
    decodeServerVisibilityIds(encoded, settingName = "last-played")

private fun encodeServerVisibilityIds(serverIds: Set<ServerId>): String = buildString {
    append(ServerVisibilityEncodingVersion)
    serverIds.map { it.value }.sorted().forEach { value ->
        append('|')
        append(value.length)
        append(':')
        append(value)
    }
}

private fun decodeServerVisibilityIds(encoded: String?, settingName: String): Set<ServerId> {
    if (encoded == null) return emptySet()
    if (!encoded.startsWith(ServerVisibilityEncodingVersion)) {
        corruptedServerVisibilitySetting(settingName, "unsupported encoding version")
    }
    var cursor = ServerVisibilityEncodingVersion.length
    val decoded = linkedSetOf<ServerId>()
    while (cursor < encoded.length) {
        if (encoded[cursor] != '|') corruptedServerVisibilitySetting(settingName, "missing entry separator")
        val lengthStart = cursor + 1
        val colon = encoded.indexOf(':', startIndex = lengthStart)
        if (colon < 0 || colon == lengthStart) corruptedServerVisibilitySetting(settingName, "missing entry length")
        val lengthText = encoded.substring(lengthStart, colon)
        if (lengthText.any { !it.isDigit() }) corruptedServerVisibilitySetting(settingName, "invalid entry length")
        val valueLength = lengthText.toIntOrNull()
            ?: corruptedServerVisibilitySetting(settingName, "entry length is out of range")
        val valueStart = colon + 1
        if (valueLength > encoded.length - valueStart) {
            corruptedServerVisibilitySetting(settingName, "entry content is truncated")
        }
        val valueEnd = valueStart + valueLength
        val serverId = ServerId(encoded.substring(valueStart, valueEnd))
        if (!decoded.add(serverId)) corruptedServerVisibilitySetting(settingName, "duplicate server id")
        cursor = valueEnd
    }
    return decoded
}

private fun corruptedServerVisibilitySetting(settingName: String, reason: String): Nothing =
    throw IllegalArgumentException("Corrupted server-management $settingName visibility setting: $reason")

internal fun Boolean?.toServerIconPresentation(): ServerIconPresentation =
    if (this == true) ServerIconPresentation.Background else ServerIconPresentation.Leading

internal fun String?.toServerDisplayMode(): ServerDisplayMode =
    when (this?.lowercase()) {
        "grid" -> ServerDisplayMode.Grid
        "list" -> ServerDisplayMode.List
        else -> ServerDisplayMode.List
    }
