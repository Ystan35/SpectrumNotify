package my.spectrum.notify

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File

/** The Materials list's rows. */
class MaterialRowsTest : AppFixture() {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun file(n: String) = JSONObject().put("n", n).put("u", "https://moodle.example.edu/f/$n").put("m", "application/pdf").put("s", 2000)
    private fun module(name: String, mod: String, files: List<JSONObject>) =
        JSONObject().put("sec", 1).put("sn", "Week 1").put("n", name).put("mod", mod).put("u", "https://moodle.example.edu/x").put("f", JSONArray(files))

    private fun materials(items: List<JSONObject>): MaterialsActivity {
        File(ctx.filesDir, "state.json").writeText(JSONObject().put("materials", JSONObject().put("152", JSONArray(items))).toString())
        Ui.setup(ctx)
        return Robolectric.buildActivity(MaterialsActivity::class.java, Intent().putExtra(MaterialsActivity.EXTRA_ID, 152L)).setup().get().also { idle() }
    }

    private fun row(a: MaterialsActivity, start: String) = all(a.window.decorView).single { it.isClickable && it.contentDescription?.startsWith(start) == true }

    @Test fun aFolderRowHasAnArrowAndSaysOpenOrClosed() {
        val a = materials(listOf(module("Labs", "folder", listOf(file("a.pdf"), file("b.pdf"))), module("Notes", "resource", listOf(file("n.pdf")))))
        val folder = row(a, "Labs") as ViewGroup
        fun arrow() = shadowOf((folder.getChildAt(folder.childCount - 1) as ImageView).drawable).createdFromResId
        assertEquals("Labs, 2 files, closed", folder.contentDescription.toString())
        assertEquals(R.drawable.ic_chevron_right, arrow())
        folder.performClick()
        assertEquals("Labs, 2 files, open", folder.contentDescription.toString())
        assertEquals(R.drawable.ic_expand_more, arrow())
        folder.performClick()
        assertEquals("Labs, 2 files, closed", folder.contentDescription.toString())
        // a single file is not a folder
        assertTrue("open" !in row(a, "Notes").contentDescription && "closed" !in row(a, "Notes").contentDescription)
    }

    @Test fun aCheckThatFindsNothingNewLeavesTheFoldersOpen() {
        val a = materials(listOf(module("Labs", "folder", listOf(file("a.pdf"), file("b.pdf")))))
        val pull = findPull(a.window.decorView)!!
        row(a, "Labs").performClick()
        pull.onChange(); pull.onChange()   // the check started, and ended
        assertEquals("Labs, 2 files, open", row(a, "Labs").contentDescription.toString())
        pull.onChange()
        File(ctx.filesDir, "state.json").apply { writeText(readText().replace("b.pdf", "c.pdf")); setLastModified(lastModified() + 5000) }
        pull.onChange(); idle()
        assertEquals("Labs, 2 files, closed", row(a, "Labs").contentDescription.toString())
    }

    @Test fun oneSortButtonListsEveryChoice() {
        val a = materials(listOf(module("Notes", "resource", listOf(file("n.pdf")))))
        fun open(): android.widget.ListView {
            row(a, "Sort by").performClick(); idle()
            return (org.robolectric.shadows.ShadowDialog.getLatestDialog() as android.app.AlertDialog).listView
        }
        var list = open()
        assertEquals("one course: page, name, type, size", 4, list.adapter.count)
        assertEquals(0, list.checkedItemPosition)
        list.performItemClick(list.getChildAt(3), 3, 3L); idle()
        assertEquals("Sort by Size. Double tap to choose.", row(a, "Sort by").contentDescription.toString())
        assertEquals(MaterialSearch.Sort.SIZE.ordinal, ctx.getSharedPreferences("ui", 0).getInt("materialsSort", -1))
        assertEquals("kept when opened again", 3, open().checkedItemPosition)
    }

    private fun rows(a: MaterialsActivity) = all(a.window.decorView).count { it.isClickable && it.contentDescription?.matches(Regex("d\\d+\\.pdf,.*")) == true }
    private fun render(a: MaterialsActivity) = MaterialsActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(a)

    private fun manySorted(): MaterialsActivity {
        ctx.getSharedPreferences("ui", 0).edit().putInt("materialsSort", MaterialSearch.Sort.NAME.ordinal).commit()
        return materials((0 until 300).map { module("Doc $it", "resource", listOf(file("d$it.pdf"))) })
    }

    @Test fun aLongSortedListComesInPartsAndARedrawDropsTheOldParts() {
        val a = manySorted()
        assertEquals(300, rows(a))
        render(a)
        assertEquals(60, rows(a))
        render(a)   // while the first redraw's rows are still coming
        idle()
        assertEquals(300, rows(a))
    }

    @Test fun aRedrawOfAScrolledListBuildsDownToWhereYouAre() {
        val a = manySorted()
        val scroll = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first()
        scroll.scrollTo(0, 200 * (56 * ctx.resources.displayMetrics.density).toInt())
        val at = scroll.scrollY
        assertTrue("scrolled", at > 0)
        render(a)
        assertTrue("${rows(a)}", rows(a) * 56 * ctx.resources.displayMetrics.density >= at)
    }

    @Test fun openingTheTypePanelLeavesTheListAlone() {
        val a = manySorted()
        val first = row(a, "d0.pdf")
        MaterialsActivity::class.java.getDeclaredMethod("typeSheet").apply { isAccessible = true }.invoke(a)
        idle()
        assertTrue(first === row(a, "d0.pdf"))
    }
}
