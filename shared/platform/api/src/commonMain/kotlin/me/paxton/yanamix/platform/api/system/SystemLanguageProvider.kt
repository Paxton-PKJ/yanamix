package me.paxton.yanamix.platform.api.system

interface SystemLanguageProvider {
    fun currentLanguageTag(): String?
}
