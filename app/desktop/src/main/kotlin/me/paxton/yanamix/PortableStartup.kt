package me.paxton.yanamix

import java.util.UUID
import javax.swing.JOptionPane
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.desktop.DesktopAppPaths
import me.paxton.yanamix.platform.desktop.DesktopPortableProfile
import me.paxton.yanamix.platform.desktop.PortableProfileException

/** Resolve portable identity and acquire its lock before any database, settings or log service. */
internal fun prepareDesktopStorage() {
    try {
        DesktopAppPaths()
    } catch (failure: PortableProfileException) {
        failure.printStackTrace(System.err)
        JOptionPane.showMessageDialog(
            null,
            portableStartupFailureMessage(AppLanguageSettings.lockedDisplayLanguage, failure.location?.toString()),
            "Yanamix",
            JOptionPane.ERROR_MESSAGE,
        )
        throw failure
    }
}

internal fun portableStartupFailureMessage(language: AppDisplayLanguage, path: String?): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese ->
        "无法打开便携版数据。请检查 portable.json、data/profile.json 的格式与渠道、目录写入权限，以及是否已有程序使用此目录。原有数据已保留；请勿删除身份文件来尝试恢复。\n位置：${path.orEmpty()}"
    AppDisplayLanguage.TraditionalChinese ->
        "無法開啟可攜版資料。請檢查 portable.json、data/profile.json 的格式與頻道、目錄寫入權限，以及是否已有程式使用此目錄。原有資料已保留；請勿刪除身分檔案來嘗試復原。\n位置：${path.orEmpty()}"
    else ->
        "Cannot open portable data. Check the format and channel in portable.json and data/profile.json, directory write permissions, and whether another process is using this directory. Existing data is preserved; do not delete the identity file to recover.\nLocation: ${path.orEmpty()}"
}

internal fun portableMaintenanceRequested(args: Array<String>): Boolean {
    if (args.firstOrNull() != "--portable-manage") return false
    require(args.size == 1) { "Portable maintenance does not accept scripting arguments" }
    return true
}

internal fun matchesCleanupIdentity(input: String?, expected: UUID) = input == expected.toString()

internal data class PortableMaintenanceText(
    val prompt: String,
    val options: Array<String>,
    val confirmClear: String,
    val completed: String,
)

internal fun portableMaintenanceText(language: AppDisplayLanguage, path: String, id: UUID) = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> PortableMaintenanceText(
        "数据目录：$path\n实例：$id\n为副本换用新身份会保留本地资料，需重新登录。其他副本保留原凭据。",
        arrayOf("取消", "为此副本生成新身份", "清除数据和凭据…"),
        "将永久清除 $path 下的设置、数据库、下载等资料和本机凭据，仅保留身份文件。\n" +
            "请确认其他副本已分离，且你已备份需要的文件。输入以下实例编号确认：\n$id",
        "操作完成。请重新启动便携版。",
    )
    AppDisplayLanguage.TraditionalChinese -> PortableMaintenanceText(
        "資料目錄：$path\n執行個體：$id\n為副本更換身分會保留本機資料，需重新登入。其他副本保留原認證。",
        arrayOf("取消", "為此副本建立新身分", "清除資料和認證…"),
        "將永久清除 $path 下的設定、資料庫、下載等資料和本機認證，只保留身分檔案。\n" +
            "請確認其他副本已分離，且你已備份需要的檔案。輸入以下編號確認：\n$id",
        "操作完成，請重新啟動可攜版。",
    )
    else -> PortableMaintenanceText(
        "Data: $path\nInstance: $id\nA new identity keeps local data and requires a new login. Other copies retain their credentials.",
        arrayOf("Cancel", "Create a new identity for this copy", "Clear data and credentials…"),
        "Permanently remove settings, database, downloads and other files under $path and this instance's credentials. " +
            "Only the identity file stays.\nConfirm other copies are detached and backups are complete by typing this ID:\n$id",
        "Done. Restart the portable application.",
    )
}

/** Offline only. No application services or real media sessions are started. */
internal fun managePortableProfile() {
    val language = AppLanguageSettings.lockedDisplayLanguage
    try {
        val profile = requireNotNull(DesktopPortableProfile.open()) { "Not a portable installation" }
        profile.use {
            val confirmation = it.cleanupConfirmation()
            val id = confirmation.identity.uuid
            val text = portableMaintenanceText(language, it.dataDirectory.toString(), id)
            when (JOptionPane.showOptionDialog(null, text.prompt, "Yanamix", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, text.options, text.options.first())) {
                1 -> it.createIndependentIdentity(confirmation.identity)
                2 -> {
                    val input = JOptionPane.showInputDialog(null, text.confirmClear, "Yanamix", JOptionPane.WARNING_MESSAGE)
                    if (!matchesCleanupIdentity(input, id)) return
                    it.clearCurrentInstance(confirmation.confirmExclusiveIdentity(requireNotNull(input)))
                }
                else -> return
            }
            JOptionPane.showMessageDialog(null, text.completed, "Yanamix", JOptionPane.INFORMATION_MESSAGE)
        }
    } catch (failure: Exception) {
        val message = when (language) {
            AppDisplayLanguage.SimplifiedChinese -> "便携版维护未完成，请检查便携标记、目录权限及凭据状态。"
            AppDisplayLanguage.TraditionalChinese -> "可攜版維護未完成，請檢查可攜標記、目錄權限與認證狀態。"
            else -> "Portable maintenance incomplete. Check the marker, directory permissions and credentials."
        }
        JOptionPane.showMessageDialog(null, message, "Yanamix", JOptionPane.ERROR_MESSAGE)
        throw failure
    }
}
