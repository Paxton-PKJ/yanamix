package me.paxton.yanamix.videoplayer.backend.mpv

internal fun Map<String, String>.toMpvHttpHeaderFields(): String =
    entries.joinToString(",") { (name, value) ->
        "$name: $value".escapeMpvStringListItem()
    }

private fun String.escapeMpvStringListItem(): String = buildString {
    this@escapeMpvStringListItem.forEach { char ->
        if (char == '\\' || char == ',') append('\\')
        append(char)
    }
}
