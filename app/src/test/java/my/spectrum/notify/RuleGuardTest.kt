package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Keeps the look in its one home: dialogs and pickers in Controls.kt, corners from Radius, the app's own bold. */
class RuleGuardTest {
    private val src = File("src/main/java/my/spectrum/notify").let { if (it.isDirectory) it else File("app/src/main/java/my/spectrum/notify") }

    private fun hits(pattern: String, allowed: String = ""): List<String> {
        val files = src.walk().filter { it.extension == "kt" && it.name != allowed }.toList()
        check(files.size > 20) { "sources not found at $src" }
        val re = Regex(pattern)
        return files.flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (re.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }
    }

    @Test fun everyDialogAndPickerGoesThroughTheHelper() {
        assertEquals(emptyList<String>(), hits("""AlertDialog\.Builder|(Date|Time)PickerDialog\(""", "Controls.kt"))
    }

    @Test fun everyCornerIsOneOfTheRadiusSteps() {
        // 0 is allowed: square sheet cells
        assertEquals(emptyList<String>(), hits("""cornerRadius\s*=\s*[\w.]*dp\([1-9]|(roundBg|rippleBg)\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*,\s*[1-9]\d*\)|pressRipple\([1-9]"""))
    }

    // a dialog with a message shows no list: put the words in the view instead
    @Test fun noDialogHasBothAMessageAndAList() {
        val bad = src.walk().filter { it.extension == "kt" && it.name != "Controls.kt" }.flatMap { f ->
            f.readText().split("appDialog()").drop(1).filter { chain ->
                val one = chain.split(Regex("""\.(create|show)\(\)\s*\r?\n"""))[0]
                "setMessage(" in one && Regex("""set(Items|SingleChoiceItems|MultiChoiceItems|Adapter)\(""").containsMatchIn(one)
            }.map { f.name }
        }.toList()
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun boldKeepsTheAppsFont() {
        assertEquals(emptyList<String>(), hits("""setTypeface\(null"""))
    }
}
