package my.spectrum.notify

import android.os.Bundle
import android.widget.LinearLayout

/** Settings → Data resources: where the app's information comes from and what leaves the phone ([DataSources]). */
class DataActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = screen("Data resources")
        col.label(DataSources.NOT_OFFICIAL, Type.BODY_L, Ui.TEXT, 4).bold()
        col.label("Tap a source for details. Anything downloaded or sent shows the other side your phone's internet address, as any website does.",
            Type.CAPTION, Ui.DIM, 6)
        for (group in DataGroup.values()) {
            col.sectionHeading(group.title)
            for (s in DataSources.all.filter { it.group == group }) {
                col.sheetRow(group.icon, s.name, s.tag.words + "\n" + s.line) { details(s) }
                // the row is read as one item, tag included
                val row = col.getChildAt(col.childCount - 1) as LinearLayout
                row.getChildAt(0).contentDescription = "${s.name}. ${s.tag.words}. ${s.line}"
                if (s.credit.isNotEmpty()) col.label(s.credit, Type.CAPTION, Ui.DIM, 2)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
    }

    private fun details(s: DataSource) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(sectionLabel(s.name))
        col.label(s.tag.words, Type.LABEL, Ui.TEXT, 2).bold()
        fun part(title: String, text: String) {
            col.label(title, Type.LABEL, Ui.TEXT, 12).bold()
            col.label(text, Type.LABEL, Ui.DIM, 2)
        }
        part("Used for", s.line)
        part("What is sent and when", s.sent)
        for (point in s.points) col.label("• $point", Type.LABEL, Ui.DIM, 6)
        part("Licence and credit", listOf(s.licence, s.credit).filter { it.isNotEmpty() }.joinToString("\n"))
        s.date?.let { d -> try { part("Date of the copy", d(this)) } catch (_: Exception) { } }
        if (s.url.isNotEmpty()) col.btn("Open source") { openUrl(s.url) }
        showSheet(col)
    }
}
