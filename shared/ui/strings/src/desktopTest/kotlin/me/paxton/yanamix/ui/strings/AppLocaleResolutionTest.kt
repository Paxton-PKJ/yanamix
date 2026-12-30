package me.paxton.yanamix.ui.strings

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AppLocaleResolutionTest {
    @Test
    fun switchesLocaleDynamicallyAcrossSimplifiedTraditionalEnglishAndFallback() = runComposeUiTest {
        var language by mutableStateOf(AppDisplayLanguage.SimplifiedChinese)

        setContent {
            ProvideAppLocale(language) {
                Text(stringResource(Res.string.common_back))
                Text(pluralStringResource(Res.plurals.shell_sync_failed_summary, 1, 1))
                Text(pluralStringResource(Res.plurals.shell_sync_failed_summary, 3, 3))
            }
        }

        onNodeWithText("返回").assertIsDisplayed()
        onNodeWithText("有 1 条同步失败记录").assertIsDisplayed()
        onNodeWithText("有 3 条同步失败记录").assertIsDisplayed()

        language = AppDisplayLanguage.TraditionalChinese
        waitForIdle()
        onNodeWithText("有 1 條同步失敗記錄").assertIsDisplayed()
        onNodeWithText("有 3 條同步失敗記錄").assertIsDisplayed()

        language = AppDisplayLanguage.English
        waitForIdle()
        onNodeWithText("Back").assertIsDisplayed()
        onNodeWithText("1 sync failure").assertIsDisplayed()
        onNodeWithText("3 sync failures").assertIsDisplayed()

        language = AppDisplayLanguage.Japanese
        waitForIdle()
        onNodeWithText("Back").assertIsDisplayed()
        // Japanese CLDR plural rules only have the 'other' category, so fallback selects 'other'.
        onNodeWithText("1 sync failures").assertIsDisplayed()
    }

    @Test
    fun allElevenLocaleCatalogsExistAndCoreCatalogsHaveKeyParity() {
        val resourcesDir = File("src/commonMain/composeResources")
        assertTrue(resourcesDir.isDirectory, "Expected composeResources at ${resourcesDir.absolutePath}")

        val expectedFolders = listOf(
            "values",
            "values-zh-rCN",
            "values-zh-rTW",
            "values-ja",
            "values-ko",
            "values-fr",
            "values-de",
            "values-es",
            "values-pt",
            "values-ru",
            "values-it",
        )
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        fun parseKeys(folder: String): Pair<Set<String>, Set<String>> {
            val file = File(resourcesDir, "$folder/strings.xml")
            assertTrue(file.isFile, "Missing locale catalog: ${file.absolutePath}")
            val doc = builder.parse(file)
            val strings = doc.getElementsByTagName("string")
            val plurals = doc.getElementsByTagName("plurals")
            val stringKeys = (0 until strings.length).map { strings.item(it).attributes.getNamedItem("name").nodeValue }.toSet()
            val pluralKeys = (0 until plurals.length).map { plurals.item(it).attributes.getNamedItem("name").nodeValue }.toSet()
            return stringKeys to pluralKeys
        }

        expectedFolders.forEach { folder -> parseKeys(folder) }

        val (enStrings, enPlurals) = parseKeys("values")
        val (cnStrings, cnPlurals) = parseKeys("values-zh-rCN")
        val (twStrings, twPlurals) = parseKeys("values-zh-rTW")

        assertTrue(enStrings.isNotEmpty(), "Default English string catalog must not be empty")
        assertTrue(enPlurals.isNotEmpty(), "Default English plural catalog must not be empty")
        assertEquals(enStrings, cnStrings, "values-zh-rCN string keys must match values/strings.xml")
        assertEquals(enStrings, twStrings, "values-zh-rTW string keys must match values/strings.xml")
        assertEquals(enPlurals, cnPlurals, "values-zh-rCN plural keys must match values/strings.xml")
        assertEquals(enPlurals, twPlurals, "values-zh-rTW plural keys must match values/strings.xml")
    }
}
