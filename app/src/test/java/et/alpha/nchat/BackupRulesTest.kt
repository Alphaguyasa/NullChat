package et.alpha.nchat

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

/**
 * What may leave the phone in a backup.
 *
 * A backup is invisible until a restore, so nothing else would notice chats
 * creeping back into it, and a restore after a panic wipe is the worst moment
 * to find out.
 */
class BackupRulesTest {

    private val onlySettings = listOf("include sharedpref settings.xml")

    @Test
    fun `cloud backup holds the settings file and nothing else`() {
        assertEquals(onlySettings, rules("data_extraction_rules.xml", "cloud-backup"))
    }

    @Test
    fun `older phones follow the same rule`() {
        assertEquals(onlySettings, rules("backup_rules.xml", "full-backup-content"))
    }

    @Test
    fun `the identity keys do not move to another phone`() {
        assertEquals(
            listOf("exclude sharedpref mesh_keys.xml", "exclude sharedpref mesh_identity.xml"),
            rules("data_extraction_rules.xml", "device-transfer"),
        )
    }

    // settings.xml is the one file that is backed up, so whatever is stored in
    // it goes to the user's Google account. Which stores use it is part of the rule.
    @Test
    fun `only the phone's own settings are stored in the backed-up file`() {
        val stores = mainDirectory().resolve("java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { "val PREFERENCES = \"settings\"" in it.readText() }
            .map { it.name }
            .sorted()
            .toList()

        assertEquals(
            listOf("AppLockStore.kt", "BatteryModeStore.kt", "DisplayNameStore.kt", "MeshEnabledStore.kt"),
            stores,
            "Nothing about contacts or messages belongs in settings.xml: it is backed up to the cloud.",
        )
    }

    private fun rules(file: String, section: String): List<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(mainDirectory().resolve("res/xml/$file"))
        val parent = document.getElementsByTagName(section).item(0) as Element
        return (0 until parent.childNodes.length)
            .mapNotNull { parent.childNodes.item(it) as? Element }
            .map { "${it.tagName} ${it.getAttribute("domain")} ${it.getAttribute("path")}" }
    }

    /** Unit tests may run from the module or the project directory. */
    private fun mainDirectory(): File =
        generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .flatMap { sequenceOf(it.resolve("src/main"), it.resolve("app/src/main")) }
            .firstOrNull { it.resolve("AndroidManifest.xml").isFile }
            ?: error("could not locate src/main from ${System.getProperty("user.dir")}")
}
