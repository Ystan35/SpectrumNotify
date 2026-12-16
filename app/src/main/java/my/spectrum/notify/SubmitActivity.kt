package my.spectrum.notify

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One assignment's files (opened from a deadline's sheet): attach files or scan pages to a PDF, name each file
 * ("Save as"), look at it, then send them to Spectrum. Every file sent is also kept in Documents/sn doc/<course>.
 * Files wait in the app (not shared) until they are sent; nothing goes anywhere but your own Spectrum site.
 */
class SubmitActivity : BaseActivity() {
    companion object {
        const val EXTRA_NAME = "name"
        const val EXTRA_COURSE = "course"
        const val EXTRA_INSTANCE = "instance"
        const val EXTRA_COURSE_ID = "courseId"
        const val EXTRA_URL = "url"
        const val EXTRA_DUE = "due"
        private const val REQ_PICK = 41
        private const val REQ_SCAN = 42
        private const val REQ_STORAGE = 43

        fun open(ctx: Context, d: Checker.DueItem) = ctx.startActivity(Intent(ctx, SubmitActivity::class.java)
            .putExtra(EXTRA_NAME, d.name).putExtra(EXTRA_COURSE, d.course).putExtra(EXTRA_INSTANCE, d.instance)
            .putExtra(EXTRA_COURSE_ID, d.courseId).putExtra(EXTRA_URL, d.url).putExtra(EXTRA_DUE, d.ts))

        /** Where an assignment's files wait until they are sent (app storage, shared with nothing). */
        fun staging(ctx: Context, key: String) = File(ctx.filesDir, "submit/$key").apply { mkdirs() }
    }

    private lateinit var col: LinearLayout
    private lateinit var statusBox: LinearLayout
    private lateinit var filesBox: LinearLayout
    private lateinit var problemsTv: TextView
    private lateinit var statementBox: LinearLayout
    private lateinit var submitBtn: TextView
    private lateinit var dir: File
    private var course = ""
    private var url = ""
    private var cfg: Assignments.Config? = null
    private var status: Assignments.Status? = null
    private var uploadsAllowed: Boolean? = null
    private var siteMax = 0L
    private var busy = false
    /** Set only by your own tick on the statement box; never remembered between visits. */
    private var accepted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifEmpty { "Assignment" }
        course = intent.getStringExtra(EXTRA_COURSE).orEmpty()
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val instance = intent.getLongExtra(EXTRA_INSTANCE, 0L)
        val key = if (instance != 0L) "a$instance" else "m${Assignments.cmidOf(url)}"
        dir = staging(this, key)

        col = screen("Submit files")
        col.addView(tv(name, Type.HEADLINE, Ui.TEXT, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        val due = intent.getLongExtra(EXTRA_DUE, 0L)
        val sub = listOfNotNull(course.ifEmpty { null }?.let { Shorts.display(this, it) }, if (due > 0) "Due " + dayLabel(due) + ", " + hhmm(due) else null)
        if (sub.isNotEmpty()) col.label(sub.joinToString(" · "), Type.LABEL, Ui.DIM, 4)
        val author = Prefs(this).userName
        col.label("Author: " + author.ifEmpty { "your Spectrum name" } + " (Spectrum sets it from your account)", Type.CAPTION, Ui.DIM, 8)

        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(statusBox)
        statusBox.label("Checking this assignment on Spectrum…", Type.CAPTION, Ui.DIM, 8)

        col.sectionHeading("Files to hand in")
        filesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(filesBox)
        problemsTv = col.label("", Type.CAPTION, Ui.RED, 8)
        statementBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(statementBox)
        col.btn("Add a file") { pick() }
        col.btn("Scan pages to PDF") { scan() }
        submitBtn = col.btn("Submit to Spectrum", Emphasis.PRIMARY) { submit() }
        col.label("Each file you send is also kept in Documents/${SnDoc.ROOT}/${Assignments.courseFolder(course)} on this phone.", Type.CAPTION, Ui.DIM, 6)
        col.btn("Save to ${SnDoc.ROOT} only", Emphasis.TERTIARY) { backupOnly() }

        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE)
        }
        drawFiles()
        load(instance, intent.getLongExtra(EXTRA_COURSE_ID, 0L))
    }

    private fun files(): List<File> = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()

    // ------------------------------------------------------------ what Spectrum says about this assignment

    private fun load(instance: Long, courseId: Long) {
        val p = Prefs(this)
        val site = p.site
        Thread {
            var err = ""
            try {
                val token = p.token
                if (token.isEmpty() || site.isEmpty()) throw MoodleException("Log in to Spectrum first (Settings → Account).")
                val api = Moodle(site, token)
                val info = api.obj("core_webservice_get_site_info")
                uploadsAllowed = !info.has("uploadfiles") || info.optInt("uploadfiles", 1) == 1
                siteMax = info.optLong("usermaxuploadfilesize", 0L).coerceAtLeast(0L)
                val params = if (courseId != 0L) mapOf("courseids" to listOf(courseId)) else emptyMap()
                val c = Assignments.findAssignment(api.obj("mod_assign_get_assignments", params), instance, Assignments.cmidOf(url))
                    ?: throw MoodleException("Spectrum did not list this assignment for you.")
                cfg = c
                status = Assignments.parseStatus(api.obj("mod_assign_get_submission_status", mapOf("assignid" to c.id)))
            } catch (e: Exception) {
                err = e.message ?: "Could not reach Spectrum."
            }
            runOnUiThread { if (!isFinishing && !isDestroyed) drawStatus(err) }
        }.start()
    }

    private fun drawStatus(err: String) {
        statusBox.removeAllViews()
        val c = cfg
        if (c == null) {
            statusBox.label("Couldn't check this assignment: $err You can still add files and save them to ${SnDoc.ROOT}.", Type.CAPTION, Ui.ORANGE, 8)
            drawFiles(); return
        }
        val st = status
        if (st != null) {
            statusBox.label("On Spectrum now: " + st.label, Type.BODY, Ui.TEXT, 8)
            if (st.files.isNotEmpty()) statusBox.label("Files there: " + st.files.joinToString(", ") + ". Sending replaces them with the files below.", Type.CAPTION, Ui.DIM, 2)
        }
        val limits = listOfNotNull(
            c.maxFiles.takeIf { it > 0 }?.let { "up to $it file${if (it == 1) "" else "s"}" },
            Assignments.sizeLimit(c, siteMax).takeIf { it > 0 }?.let { "${Assignments.sizeText(it)} each" },
            c.types.takeIf { it.isNotEmpty() }?.joinToString(", "),
        )
        if (limits.isNotEmpty()) statusBox.label("Spectrum takes " + limits.joinToString(" · "), Type.CAPTION, Ui.DIM, 2)
        when (Assignments.route(c, uploadsAllowed == true)) {
            Assignments.Route.SUBMIT -> {}
            Assignments.Route.DRAFT_THEN_SPECTRUM -> statusBox.label("This assignment asks you to confirm the work is your own, but Spectrum didn't send the statement's wording. The app saves your files on Spectrum as a draft; you confirm and submit on Spectrum's page.", Type.CAPTION, Ui.ORANGE, 6)
            Assignments.Route.SPECTRUM_ONLY -> statusBox.label(
                if (uploadsAllowed != true) "Spectrum doesn't take uploads from apps, so the files are saved to ${SnDoc.ROOT} and Spectrum's page opens for you to upload them."
                else if (!c.fileSubmissions) "This assignment doesn't take files on Spectrum."
                else "This assignment asks you to confirm the work is your own when you hand in, so the files are saved to ${SnDoc.ROOT} and Spectrum's page opens for you to upload them.",
                Type.CAPTION, Ui.ORANGE, 6,
            )
        }
        if (st != null && !st.canEdit) statusBox.label("Spectrum doesn't allow changes to this submission now (closed or already graded).", Type.CAPTION, Ui.RED, 6)
        drawStatement(c)
        drawFiles()
    }

    /** Spectrum's own-work statement with an unticked box. Submitting waits until you tick it yourself. */
    private fun drawStatement(c: Assignments.Config) {
        statementBox.removeAllViews()
        accepted = false
        if (!c.statement || Assignments.route(c, uploadsAllowed == true) != Assignments.Route.SUBMIT) return
        statementBox.label("Spectrum asks you to confirm this before you submit:", Type.CAPTION, Ui.DIM, 10)
        statementBox.label(c.statementText, Type.BODY, Ui.TEXT, 4)
        statementBox.addView(android.widget.CheckBox(this).apply {
            text = "I confirm this statement"
            textSize = Type.BODY * Ui.fontScale
            setTextColor(Ui.TEXT)
            minHeight = dp(Ui.touch(48))
            isChecked = false
            setOnCheckedChangeListener { _, on -> accepted = on; drawFiles() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    // ------------------------------------------------------------ the files

    private fun drawFiles() {
        filesBox.removeAllViews()
        val list = files()
        if (list.isEmpty()) filesBox.label("No files yet. Add a file or scan pages.", Type.CAPTION, Ui.DIM, 6)
        for (f in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = roundBg(Ui.BAR, Ui.BORDER, this@SubmitActivity, Radius.MD)
            }
            row.addView(tv(f.name, Type.BODY_L, Ui.TEXT, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE })
            row.addView(tv(Assignments.sizeText(f.length()) + " · " + f.extension.uppercase(Locale.ROOT), Type.CAPTION, Ui.DIM))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun act(label: String, go: () -> Unit) = actions.addView(tv(label, Type.LABEL, Ui.CYAN, true).apply {
                setPadding(0, dp(8), dp(22), dp(4)); minHeight = dp(Ui.touch(48)); gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true; pressRipple(); setOnClickListener { if (!busy) go() }
            })
            act("Preview") { preview(f) }
            act("Rename") { rename(f) }
            act("Remove") { f.delete(); drawFiles() }
            row.addView(actions)
            filesBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        val probs = Assignments.problems(list.map { it.name to it.length() }, cfg, siteMax).filter { list.isNotEmpty() }
        problemsTv.text = probs.joinToString("\n")
        problemsTv.visibility = if (probs.isEmpty()) View.GONE else View.VISIBLE
        val route = cfg?.let { Assignments.route(it, uploadsAllowed == true) }
        submitBtn.text = when (route) {
            Assignments.Route.DRAFT_THEN_SPECTRUM -> "Save draft on Spectrum"
            Assignments.Route.SPECTRUM_ONLY -> "Save and open Spectrum"
            else -> "Submit to Spectrum"
        }
        val needsTick = route == Assignments.Route.SUBMIT && cfg?.statement == true && cfg?.drafts == true
        val canSend = !busy && list.isNotEmpty() && probs.isEmpty() && cfg != null && status?.canEdit != false && (!needsTick || accepted)
        submitBtn.isEnabled = canSend
        submitBtn.alpha = if (canSend) 1f else 0.45f
    }

    private fun preview(f: File) {
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase(Locale.ROOT)) ?: "*/*"
        if (ViewerActivity.reads(f)) { ViewerActivity.open(this, f, mime, Shorts.display(this, course)); return }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open ${f.name} in…"))
        } catch (_: Exception) { Toast.makeText(this, "No app on this phone opens ${f.extension.uppercase(Locale.ROOT)} files.", Toast.LENGTH_LONG).show() }
    }

    /** "Save as": the name the file has on Spectrum and in sn doc. The extension stays. */
    private fun rename(f: File) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val et = box.field(f.nameWithoutExtension, "File name")
        box.label("Ends in .${f.extension}", Type.CAPTION, Ui.DIM, 4)
        AlertDialog.Builder(this, Ui.dialogTheme).setTitle("Save as").setView(box)
            .setPositiveButton("Rename") { _, _ ->
                val clean = Assignments.cleanName(et.text.toString(), f.extension)
                if (clean == f.name) return@setPositiveButton
                val name = Assignments.uniqueName(clean, files().filter { it != f }.map { it.name })
                if (!f.renameTo(File(dir, name))) Toast.makeText(this, "Couldn't rename the file.", Toast.LENGTH_SHORT).show()
                drawFiles()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------ adding: a file, or scanned pages

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_PICK) } catch (_: Exception) { Toast.makeText(this, "No app to pick a file from.", Toast.LENGTH_SHORT).show() }
    }

    /** Google's document scanner (on the phone, through Google Play services): find the page edges, crop, PDF. */
    private fun scan() {
        val opts = com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        try {
            com.google.mlkit.vision.documentscanner.GmsDocumentScanning.getClient(opts).getStartScanIntent(this)
                .addOnSuccessListener { sender -> try { startIntentSenderForResult(sender, REQ_SCAN, null, 0, 0, 0) } catch (_: Exception) { scanFailed() } }
                .addOnFailureListener { scanFailed() }
        } catch (_: Throwable) { scanFailed() }
    }

    private fun scanFailed() = Toast.makeText(this, "Scanning needs Google Play services, which isn't ready on this phone. Add a PDF or photos instead.", Toast.LENGTH_LONG).show()

    @Deprecated("Activity result API; this app uses plain Activities")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_PICK -> {
                val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
                Thread {
                    var failed = 0
                    for (u in uris) if (copyIn(u, displayName(u)) == null) failed++
                    runOnUiThread { if (failed > 0) Toast.makeText(this, "$failed file(s) could not be read.", Toast.LENGTH_SHORT).show(); drawFiles() }
                }.start()
            }
            REQ_SCAN -> {
                val pdf = try { com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult.fromActivityResultIntent(data)?.pdf?.uri } catch (_: Throwable) { null }
                    ?: return
                val name = "Scan " + SimpleDateFormat("d MMM yyyy HHmm", Locale.ENGLISH).format(Date()) + ".pdf"
                Thread {
                    val f = copyIn(pdf, name)
                    runOnUiThread { drawFiles(); if (f != null) rename(f) else Toast.makeText(this, "The scan could not be saved.", Toast.LENGTH_SHORT).show() }
                }.start()
            }
        }
    }

    private fun displayName(u: Uri): String = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) { null } ?: u.lastPathSegment?.substringAfterLast('/') ?: "file"

    /** Copies a picked or scanned file into this assignment's folder in the app; null when it can't be read. */
    private fun copyIn(u: Uri, name: String): File? = try {
        val ext = name.substringAfterLast('.', "").ifEmpty {
            android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(contentResolver.getType(u) ?: "") ?: ""
        }
        val clean = Assignments.cleanName(name, ext)
        val out = File(dir, Assignments.uniqueName(clean, files().map { it.name }))
        (contentResolver.openInputStream(u) ?: throw java.io.IOException("no stream")).use { i -> out.outputStream().use { i.copyTo(it) } }
        out
    } catch (_: Exception) { null }

    // ------------------------------------------------------------ sending, and the sn doc backup

    private fun submit() {
        val c = cfg ?: return
        val list = files()
        if (list.isEmpty() || busy) return
        val route = Assignments.route(c, uploadsAllowed == true)
        if (route == Assignments.Route.SPECTRUM_ONLY) { backupOnly(openSpectrum = true); return }
        if (route == Assignments.Route.SUBMIT && c.drafts && c.statement && !accepted) return
        val what = if (route == Assignments.Route.SUBMIT && c.drafts) "submit them for grading" + (if (c.statement) " with the statement you confirmed" else "") else "save them in your submission"
        val replaces = if (status?.files.orEmpty().isNotEmpty()) " The files already there are replaced." else ""
        AlertDialog.Builder(this, Ui.dialogTheme).setTitle("Send ${list.size} file${if (list.size == 1) "" else "s"} to Spectrum?")
            .setMessage("This uploads " + list.joinToString(", ") { it.name } + " to \"${intent.getStringExtra(EXTRA_NAME).orEmpty()}\" and will $what.$replaces")
            .setPositiveButton("Send") { _, _ -> send(c, route, list) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun send(c: Assignments.Config, route: Assignments.Route, list: List<File>) {
        val p = Prefs(this)
        val site = p.site
        busy = true; drawFiles()
        val progress = col.label("Starting…", Type.CAPTION, Ui.CYAN, 8)
        Thread {
            var err = ""
            var sent: Assignments.Sent? = null
            try {
                sent = Assignments.send(Moodle(site, p.token), c, route, list.map { it.name to it }, accepted) { msg -> runOnUiThread { progress.text = msg } }
            } catch (e: Exception) { err = e.message ?: "Spectrum didn't take the files." }
            val saved = if (sent != null) backup(list) else emptyList()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                col.removeView(progress)
                val s = sent
                if (s == null) {
                    AlertDialog.Builder(this, Ui.dialogTheme).setTitle("Not sent")
                        .setMessage("Spectrum said: $err\n\nYour files are still here. Nothing was submitted.")
                        .setPositiveButton("OK", null).show()
                    drawFiles(); return@runOnUiThread
                }
                if (s.status != null) status = s.status
                drawStatus("")
                val authors = s.authors.values.filter { it.isNotEmpty() }.distinct()
                val head = when {
                    route == Assignments.Route.DRAFT_THEN_SPECTRUM -> "Saved on Spectrum as a draft. Confirm the statement and submit on Spectrum's page."
                    s.status?.state == "submitted" -> "Submitted to Spectrum."
                    else -> "Saved on Spectrum: " + (s.status?.label ?: "check the assignment page to be sure.")
                }
                val msg = head + (if (authors.isNotEmpty()) "\nAuthor on Spectrum: " + authors.joinToString(", ") else "") +
                    "\n\nBackup: " + saved.joinToString("\n").ifEmpty { "couldn't be saved; the files stay here." }
                val b = AlertDialog.Builder(this, Ui.dialogTheme).setTitle("Sent").setMessage(msg).setPositiveButton("OK", null)
                if (route == Assignments.Route.DRAFT_THEN_SPECTRUM && url.isNotEmpty()) b.setNeutralButton("Open Spectrum") { _, _ -> openUrl(url) }
                b.show()
            }
        }.start()
    }

    /** Copies each file to sn doc; a copied file leaves the app's folder. Returns where each went (or why not). */
    private fun backup(list: List<File>): List<String> = list.map { f ->
        try { SnDoc.save(this, course, f.name, f).also { f.delete() } } catch (e: Exception) { "${f.name}: not saved (${e.message})" }
    }

    private fun backupOnly(openSpectrum: Boolean = false) {
        val list = files()
        if (list.isEmpty() || busy) { if (list.isEmpty()) Toast.makeText(this, "Add a file first.", Toast.LENGTH_SHORT).show(); return }
        busy = true; drawFiles()
        Thread {
            val saved = backup(list)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false; drawFiles()
                AlertDialog.Builder(this, Ui.dialogTheme).setTitle("Saved to ${SnDoc.ROOT}").setMessage(saved.joinToString("\n"))
                    .setPositiveButton("OK") { _, _ -> if (openSpectrum && url.isNotEmpty()) openUrl(url) }.show()
            }
        }.start()
    }
}
