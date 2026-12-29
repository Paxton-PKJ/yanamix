package me.paxton.yanamix.danmaku.source.dandanplay

// Some responses omit success. Absence alone is not a business failure;
// explicit failure, a nonzero error code or an error message must remain visible.
internal interface DandanplayResponse {
    val success: Boolean?
    val errorCode: Int
    val errorMessage: String
}

internal fun DandanplayResponse.businessError(): String? {
    if (success != false && errorCode == 0 && errorMessage.isBlank()) return null
    return buildString {
        append("success=").append(success).append("; errorCode=").append(errorCode)
        if (errorMessage.isNotBlank()) append("; errorMessage=").append(errorMessage)
    }
}
