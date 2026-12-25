package my.spectrum.notify

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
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
 * A file over the limit can be made smaller ([Shrink]); the one you added waits in "originals" beside it.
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

        fun open(ctx: Context, d: Checker.DueItem) = ctx.startActivity(intent(ctx, d))

        /** The screen for [d]; it sends nothing until you press Send there. The Hand in widget opens it too. */
        fun intent(ctx: Context, d: Checker.DueItem): Intent = Intent(ctx, SubmitActivity::class.java)
            // Android tells two intents apart by their data, not their extras: without it another work's open screen came forward
            .setData(Uri.parse("spectrumnotify://submit/${d.eventId}/${d.instance}"))
            .putExtra(EXTRA_NAME, d.name).putExtra(EXTRA_COURSE, d.course).putExtra(EXTRA_INSTANCE, d.instance)
            .putExtra(EXTRA_COURSE_ID, d.courseId).putExtra(EXTRA_URL, d.url).putExtra(EXTRA_DUE, d.ts)

        /** Where an assignment's files wait until they are sent (app storage, shared with nothing). */
        fun staging(ctx: Context, key: String) = File(ctx.filesDir, "submit/$key").apply { mkdirs() }

        // Both outlive the screen, which Android rebuilds on rotation: a send must not be startable twice, and its
        // result goes to whichever screen is showing that assignment when it ends. Main thread only.
        private val working = HashSet<String>()
        private val screens = HashMap<String, SubmitActivity>()

        /** A file being made smaller. Counts are for the main thread; [stop] is read by the worker too. */
        private class Job(val name: String) {
            @Volatile var stop = false
            var done = 0
            var total = 0
            var again = false
        }
        private val jobs = HashMap<String, Job>()
        /** Why a file could not be made smaller, by [noteKey]: a new file or a new limit offers the button again. Main thread only. */
        private val notes = HashMap<String, String>()

        /** A failed call in plain words; never the socket's or the parser's own text. */
        private fun why(e: Exception): String {
            if (e is MoodleException || e is BadReply) return e.message.orEmpty()
            val raw = "${e.javaClass.simpleName}: ${e.message}"
            return Checker.friendly(raw).takeIf { it != raw } ?: "Could not reach Spectrum."
        }

        /** A drafts assignment that is already submitted: the app sends nothing to it. */
        private fun refusesSend(c: Assignments.Config, s: Assignments.Status) = c.drafts && s.state == "submitted"

        /** For reads only: they change nothing, so a dropped connection is worth two more tries. */
        private fun <T> retrying(read: () -> T): T {
            repeat(2) {
                // a timeout already cost 40 seconds: don't make you wait through two more
                try { return read() } catch (e: MoodleException) { throw e } catch (e: java.net.SocketTimeoutException) { throw e }
                catch (_: Exception) { Thread.sleep(700) }
            }
            return read()
        }
    }

    /** What the dialog after Send says, and what Spectrum has ([status] null = couldn't check). */
    private class Report(val title: String, val message: String, val status: Assignments.Status?, val openSpectrum: Boolean = false)

    private lateinit var col: LinearLayout
    private lateinit var statusBox: LinearLayout
    private lateinit var filesBox: LinearLayout
    private lateinit var problemsTv: TextView
    private lateinit var shrinkBox: LinearLayout
    private var progressTv: TextView? = null
    private var progressBar: ProgressBar? = null
    private lateinit var statementBox: LinearLayout
    private lateinit var submitBtn: TextView
    private lateinit var submittedTv: TextView
    private lateinit var dir: File
    private var course = ""
    private var url = ""
    private var cfg: Assignments.Config? = null
    private var status: Assignments.Status? = null
    private var uploadsAllowed: Boolean? = null
    private var siteMax = 0L
    private var key = ""
    private val busy get() = key in working
    /** Set only by your own tick on the statement box; never remembered between visits. */
    private var accepted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifEmpty { "Assignment" }
        course = intent.getStringExtra(EXTRA_COURSE).orEmpty()
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val instance = intent.getLongExtra(EXTRA_INSTANCE, 0L)
        key = if (instance != 0L) "a$instance" else "m${Assignments.cmidOf(url)}"
        screens[key] = this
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

        col.sectionHeading("Files to hand in")
        filesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(filesBox)
        problemsTv = col.label("", Type.CAPTION, Ui.RED, 8)
        shrinkBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(shrinkBox)
        statementBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(statementBox)
        col.btn("Add a file") { pick() }
        col.btn("Scan pages to PDF") { scan() }
        submitBtn = col.btn("Submit to Spectrum", Emphasis.PRIMARY) { submit() }
        submittedTv = col.label("Submit is off because this work is already submitted on Spectrum.", Type.CAPTION, Ui.DIM, 6)
        col.label("Each file you send is also kept in Documents/${SnDoc.ROOT}/${Assignments.courseFolder(course)} on this phone.", Type.CAPTION, Ui.DIM, 6)
        col.btn("Save to ${SnDoc.ROOT} only", Emphasis.TERTIARY) { backupOnly() }

        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE)
        }
        // closed between the two renames of a swap: the original goes back into the list
        if (!busy) File(dir, "originals").listFiles()?.forEach { if (!File(dir, it.name).exists()) it.renameTo(File(dir, it.name)) }
        drawFiles()
        // still sending from before a rotation: check Spectrum when that has finished, not now
        if (busy && key !in jobs) statusBox.label("Still working on your files…", Type.CAPTION, Ui.CYAN, 8) else load()
    }

    override fun onDestroy() {
        if (screens[key] === this) {
            // leaving the screen stops it; a rotation does not
            if (isFinishing) jobs[key]?.stop = true
            screens.remove(key)
        }
        super.onDestroy()
    }

    private fun files(): List<File> = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()

    // ------------------------------------------------------------ what Spectrum says about this assignment

    private fun load() {
        val instance = intent.getLongExtra(EXTRA_INSTANCE, 0L)
        val courseId = intent.getLongExtra(EXTRA_COURSE_ID, 0L)
        val p = Prefs(this)
        val site = p.site
        statusBox.removeAllViews()
        statusBox.label("Checking this assignment on Spectrum…", Type.CAPTION, Ui.DIM, 8)
        Thread {
            var err = ""
            try {
                val token = p.token
                if (token.isEmpty() || site.isEmpty()) throw MoodleException("Log in to Spectrum first (Settings → Account).")
                val api = Moodle(site, token)
                val info = retrying { api.obj("core_webservice_get_site_info") }
                uploadsAllowed = !info.has("uploadfiles") || info.optInt("uploadfiles", 1) == 1
                siteMax = info.optLong("usermaxuploadfilesize", 0L).coerceAtLeast(0L)
                val params = if (courseId != 0L) mapOf("courseids" to listOf(courseId)) else emptyMap()
                val c = Assignments.findAssignment(retrying { api.obj("mod_assign_get_assignments", params) }, instance, Assignments.cmidOf(url))
                    ?: throw MoodleException("Spectrum did not list this assignment for you.")
                cfg = c
                status = null
                status = retrying { Assignments.parseStatus(api.obj("mod_assign_get_submission_status", mapOf("assignid" to c.id))) }
                if (status?.state == "submitted") Work.clearDraft(applicationContext, c.id)
            } catch (e: Exception) {
                err = why(e)
            }
            runOnUiThread { if (!isFinishing && !isDestroyed) drawStatus(err) }
        }.start()
    }

    private fun tryAgain() = statusBox.btn("Try again") { if (!busy) load() }

    private fun drawStatus(err: String) {
        statusBox.removeAllViews()
        val c = cfg
        if (c == null) {
            statusBox.label("Couldn't check this assignment: $err You can still add files and save them to ${SnDoc.ROOT}.", Type.CAPTION, Ui.ORANGE, 8)
            tryAgain()
            drawFiles(); return
        }
        val st = status
        if (st != null) {
            statusBox.label("On Spectrum now: " + st.label, Type.BODY, Ui.TEXT, 8)
            val replaced = if (refusesSend(c, st)) "" else " Sending replaces them with the files below."
            if (st.files.isNotEmpty()) statusBox.label("Files there: " + st.files.joinToString(", ") + "." + replaced, Type.CAPTION, Ui.DIM, 2)
        } else {
            statusBox.label("Couldn't read what Spectrum has for this assignment, so its status is unknown. $err".trim(), Type.CAPTION, Ui.ORANGE, 8)
            tryAgain()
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
        statementBox.addView(this.appCheckBox().apply {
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
            val actions = actionRow()
            fun act(to: LinearLayout, label: String, go: () -> Unit) = to.addView(tv(label, Type.LABEL, Ui.CYAN, true).apply {
                setPadding(0, dp(8), dp(22), dp(4)); minHeight = dp(Ui.touch(48)); gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true; pressRipple(); saysButton(); setOnClickListener { if (!busy) go() }
            })
            act(actions, "Preview") { preview(f) }
            act(actions, "Rename") { rename(f) }
            act(actions, "Remove") { remove(f) }
            row.addView(actions)
            if (original(f).exists()) {
                row.addView(tv("Now ${Assignments.sizeText(f.length())}. Look at it before you hand it in.", Type.BODY, Ui.TEXT).apply { setPadding(0, dp(6), 0, 0) })
                val after = actionRow()
                act(after, "Open") { preview(f) }
                act(after, "Use the original") { useOriginal(f) }
                row.addView(after)
            }
            filesBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        val probs = Assignments.problems(list.map { it.name to it.length() }, cfg, siteMax).filter { list.isNotEmpty() }
        problemsTv.text = probs.joinToString("\n")
        problemsTv.visibility = if (probs.isEmpty()) View.GONE else View.VISIBLE
        drawShrink(list)
        val route = cfg?.let { Assignments.route(it, uploadsAllowed == true) }
        submitBtn.text = when (route) {
            Assignments.Route.DRAFT_THEN_SPECTRUM -> "Save draft on Spectrum"
            Assignments.Route.SPECTRUM_ONLY -> "Save and open Spectrum"
            else -> "Submit to Spectrum"
        }
        val needsTick = route == Assignments.Route.SUBMIT && cfg?.statement == true && cfg?.drafts == true
        val submitted = cfg?.let { c -> status?.let { refusesSend(c, it) } } == true
        submittedTv.visibility = if (submitted) View.VISIBLE else View.GONE
        val canSend = !busy && list.isNotEmpty() && probs.isEmpty() && cfg != null && status?.canEdit != false && !submitted && (!needsTick || accepted)
        submitBtn.isEnabled = canSend
        submitBtn.alpha = if (canSend) 1f else 0.45f
    }

    // ------------------------------------------------------------ making a too-big file smaller

    private fun original(f: File) = File(dir, "originals/${f.name}")
    private fun noteKey(id: String, f: File, limit: Long) = "$id/${f.name}/${f.length()}/$limit"

    /** Under the warning: the progress of the one being made smaller, else a button for each file that can be. */
    private fun drawShrink(list: List<File>) {
        shrinkBox.removeAllViews()
        progressTv = null; progressBar = null
        val job = jobs[key]
        if (job != null) {
            progressTv = shrinkBox.label("", Type.BODY, Ui.TEXT, 8)
            progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                progressTintList = ColorStateList.valueOf(Ui.CYAN)
                indeterminateTintList = ColorStateList.valueOf(Ui.CYAN)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            shrinkBox.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            shrinkBox.btn("Cancel") { job.stop = true; tick(job) }
            tick(job)
            return
        }
        val limit = Assignments.sizeLimit(cfg, siteMax)
        val big = list.filter { limit > 0 && it.length() > limit && Shrink.can(it.name) }
        for (f in big) {
            val why = notes[noteKey(key, f, limit)]
            if (why != null) shrinkBox.label((if (big.size > 1) "${f.name}: " else "") + why, Type.BODY, Ui.ORANGE, 8)
            else shrinkBox.btn(if (big.size > 1) "Make it smaller: ${f.name}" else "Make it smaller") { makeSmaller(f, limit) }
        }
    }

    private fun tick(job: Job) {
        val unit = if (job.name.endsWith(".pdf", true)) "page" else "picture"
        progressTv?.text = when {
            job.stop -> "Stopping…"
            job.total > 1 -> (if (job.again) "Going a bit smaller" else "Making it smaller") + ": $unit ${minOf(job.done + 1, job.total)} of ${job.total}"
            else -> "Making it smaller…"
        }
        progressBar?.apply { isIndeterminate = job.total <= 1; max = job.total; progress = job.done }
    }

    /** [textOk]: you have said yes to a PDF's words becoming pictures. */
    private fun makeSmaller(f: File, limit: Long, textOk: Boolean = false) {
        if (busy) return
        val job = Job(f.name)
        jobs[key] = job
        working += key
        notes.remove(noteKey(key, f, limit))
        drawFiles()
        shrinkBox.announceForAccessibility("Making ${f.name} smaller")
        val cache = File(applicationContext.cacheDir, "shrink")
        val id = key
        // a second try (the limit can drop) starts from your own file again, not from the smaller copy
        val source = original(f).takeIf { it.exists() } ?: f
        Thread {
            // one left by an app that was closed half way
            cache.listFiles()?.filter { it.name.startsWith("$id-") }?.forEach { it.delete() }
            val tmp = File(cache, "$id-${System.nanoTime()}.tmp")
            val kind = if (!textOk && f.name.endsWith(".pdf", true) && Shrink.opens(source)) Shrink.pdfKind(source) else null
            // one with writing on top is not asked about: shrink() turns it down
            val ask = kind == Shrink.Pdf.ASK || kind == Shrink.Pdf.ASK_UNSURE
            val result = if (ask) null else Shrink.shrink(source, tmp, limit, { job.stop }) { done, total ->
                runOnUiThread {
                    val quarter = if (total > 1) done * 4 / total else 0
                    val said = quarter > (if (job.total > 1) job.done * 4 / job.total else 0)
                    if (done < job.done) job.again = true
                    job.done = done; job.total = total
                    screens[id]?.let { it.tick(job); if (said && quarter < 4) it.shrinkBox.announceForAccessibility("${quarter * 25} percent") }
                }
            }
            runOnUiThread {
                jobs.remove(id)
                working -= id
                val said = if (job.stop) null else when (result) {
                    is Shrink.Result.Done -> if (swap(f, tmp)) "Now ${Assignments.sizeText(f.length())}. Look at it before you hand it in."
                        else "Couldn't save the smaller copy. Your file is unchanged.".also { notes[noteKey(id, f, limit)] = it }
                    is Shrink.Result.TooBig -> "Couldn't get it under ${Assignments.sizeText(limit)}. The smallest was ${Assignments.sizeText(result.size)}. Your file is unchanged."
                        .also { notes[noteKey(id, f, limit)] = it }
                    is Shrink.Result.Failed -> result.message.also { notes[noteKey(id, f, limit)] = it }
                    else -> null
                }
                tmp.delete()
                val to = screens[id]?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return@runOnUiThread
                to.drawFiles()
                said?.let { to.shrinkBox.announceForAccessibility(it) }
                if (ask && !job.stop) to.askAboutText(f, limit, kind == Shrink.Pdf.ASK_UNSURE)
            }
        }.start()
    }

    private fun askAboutText(f: File, limit: Long, unsure: Boolean) {
        this.appDialog().setTitle("Make it smaller?")
            .setMessage("The pages will become pictures. The text can no longer be selected, and a similarity check such as Turnitin may not read it." +
                if (unsure) " The app couldn't check this whole file, so writing added on top may disappear." else "")
            .setPositiveButton("Make it smaller") { _, _ -> makeSmaller(f, limit, textOk = true) }
            .setNegativeButton("Cancel", null).show()
    }

    /** The smaller copy takes the file's place in the list; the file itself moves aside, unchanged. */
    private fun swap(f: File, small: File): Boolean {
        val keep = original(f)
        keep.parentFile?.mkdirs()
        small.setLastModified(f.lastModified())
        // already a smaller copy: only that is replaced (a stop in between is put right when the screen opens)
        if (keep.exists()) { f.delete(); return small.renameTo(f).also { if (!it) keep.renameTo(f) } }
        if (!f.renameTo(keep)) return false
        if (small.renameTo(f)) return true
        keep.renameTo(f)
        return false
    }

    private fun useOriginal(f: File) {
        val keep = original(f)
        if (keep.exists()) { f.delete(); keep.renameTo(f) }
        drawFiles()
    }

    /** Side by side; one under another with very large text, where a word would break in two. */
    private fun actionRow() = LinearLayout(this).apply {
        orientation = if (resources.configuration.fontScale * Ui.fontScale >= 1.5f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    }

    private fun preview(f: File) {
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase(Locale.ROOT)) ?: "*/*"
        if (ViewerActivity.reads(f)) { ViewerActivity.open(this, f, mime, Shorts.display(this, course)); return }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open ${f.name} in…"))
        } catch (_: Exception) { Toast.makeText(this, "No app on this phone opens ${f.extension.uppercase(Locale.ROOT)} files.", Toast.LENGTH_LONG).show() }
    }

    /** Asks first: for scanned pages the copy here can be the only one. */
    private fun remove(f: File) {
        val said = if (original(f).exists()) "The copies in the app, the smaller one and the original, are deleted." else "The copy in the app is deleted."
        this.appDialog().setTitle("Remove ${f.name}?").setMessage(said)
            .setPositiveButton("Remove") { _, _ -> if (!busy) { original(f).delete(); f.delete(); drawFiles() } }
            .setNegativeButton("Keep", null).show()
    }

    /** "Save as": the name the file has on Spectrum and in sn doc. The extension stays. */
    private fun rename(f: File) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val et = box.field(f.nameWithoutExtension, "File name")
        box.label("Ends in .${f.extension}", Type.CAPTION, Ui.DIM, 4)
        this.appDialog().setTitle("Save as").setView(box)
            .setPositiveButton("Rename") { _, _ ->
                val clean = Assignments.cleanName(et.text.toString(), f.extension)
                if (clean == f.name) return@setPositiveButton
                val name = Assignments.uniqueName(clean, files().filter { it != f }.map { it.name })
                val keep = original(f)
                val to = File(dir, name)
                if (!f.renameTo(to)) Toast.makeText(this, "Couldn't rename the file.", Toast.LENGTH_SHORT).show()
                else if (keep.exists()) keep.renameTo(original(to))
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
                    val copies = uris.map { copyIn(it, displayName(it)) }
                    runOnUiThread {
                        val failed = copies.count { it == null || list(it) == null }
                        if (failed > 0) Toast.makeText(this, "$failed file(s) could not be read.", Toast.LENGTH_SHORT).show()
                        screens[key]?.drawFiles()
                    }
                }.start()
            }
            REQ_SCAN -> {
                val pdf = try { com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult.fromActivityResultIntent(data)?.pdf?.uri } catch (_: Throwable) { null }
                    ?: return
                val name = "Scan " + SimpleDateFormat("d MMM yyyy HHmm", Locale.ENGLISH).format(Date()) + ".pdf"
                Thread {
                    val copy = copyIn(pdf, name)
                    runOnUiThread {
                        val f = copy?.let { list(it) }
                        val to = screens[key]?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return@runOnUiThread
                        to.drawFiles()
                        if (f != null) to.rename(f) else Toast.makeText(to, "The scan could not be saved.", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            }
        }
    }

    private fun displayName(u: Uri): String = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) { null } ?: u.lastPathSegment?.substringAfterLast('/') ?: "file"

    /**
     * Copies a picked or scanned file to a place that is never listed or sent; [list] moves it in when it is whole.
     * Returns the copy and the name it should have, or null (and no copy) when it can't be read.
     */
    private fun copyIn(u: Uri, name: String): Pair<File, String>? {
        var tmp: File? = null
        return try {
            val ext = name.substringAfterLast('.', "").ifEmpty {
                android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(contentResolver.getType(u) ?: "") ?: ""
            }
            val out = File.createTempFile("incoming", null, File(cacheDir, "incoming").apply { mkdirs() }).also { tmp = it }
            (contentResolver.openInputStream(u) ?: throw java.io.IOException("no stream")).use { i -> out.outputStream().use { i.copyTo(it) } }
            out to Assignments.cleanName(name, ext)
        } catch (_: Exception) { tmp?.delete(); null }
    }

    /** Main thread only, so two files arriving together can't take one name. */
    private fun list(copy: Pair<File, String>): File? {
        // a name whose original is kept aside is taken too, also in the moment the two change places
        val out = File(dir, Assignments.uniqueName(copy.second, files().map { it.name } + File(dir, "originals").list().orEmpty()))
        if (copy.first.renameTo(out)) return out
        copy.first.delete()
        return null
    }

    // ------------------------------------------------------------ sending, and the sn doc backup

    private fun submit() {
        val c = cfg ?: return
        val list = files()
        if (list.isEmpty() || busy) return
        val route = Assignments.route(c, uploadsAllowed == true)
        if (route == Assignments.Route.SPECTRUM_ONLY) { backupOnly(openSpectrum = true); return }
        if (route == Assignments.Route.SUBMIT && c.drafts && c.statement && !accepted) return
        val what = if (route == Assignments.Route.SUBMIT && c.drafts) "submit them for grading" + (if (c.statement) " with the statement you confirmed" else "") else "save them in your submission"
        val replaces = if (status?.let { it.files.isNotEmpty() && !refusesSend(c, it) } == true) " The files already there are replaced." else ""
        this.appDialog().setTitle("Send ${list.size} file${if (list.size == 1) "" else "s"} to Spectrum?")
            .setMessage("This uploads " + list.joinToString(", ") { it.name } + " to \"${intent.getStringExtra(EXTRA_NAME).orEmpty()}\" and will $what.$replaces")
            .setPositiveButton("Send") { _, _ -> send(c, route, list) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun send(c: Assignments.Config, route: Assignments.Route, list: List<File>) {
        if (busy) return
        val p = Prefs(this)
        val site = p.site
        working += key; drawFiles()
        val progress = col.label("Starting…", Type.CAPTION, Ui.CYAN, 8)
        val ticked = accepted
        Thread {
            val report = try {
                handIn(Moodle(site, p.token), c, route, list, ticked) { msg -> runOnUiThread { progress.text = msg } }
            } catch (e: Exception) {
                Report("Couldn't check", "${why(e)}\n\nCheck this assignment on Spectrum before you send again.", null)
            }
            if (report.status?.state == "submitted") Work.clearDraft(applicationContext, c.id)
            runOnUiThread {
                working -= key
                col.removeView(progress)
                screens[key]?.takeIf { !it.isFinishing && !it.isDestroyed }?.show(report)
            }
        }.start()
    }

    /** Runs off the main thread. Never repeats a write; after a failure it says what Spectrum has, not what it hopes. */
    private fun handIn(api: Moodle, c: Assignments.Config, route: Assignments.Route, list: List<File>, ticked: Boolean, progress: (String) -> Unit): Report {
        fun read() = try {
            retrying { Assignments.parseStatus(api.obj("mod_assign_get_submission_status", mapOf("assignid" to c.id))) }
        } catch (_: Exception) { null }
        fun there(s: Assignments.Status) = if (s.files.isEmpty()) "" else "\n\nFiles there: " + s.files.joinToString(", ")

        val before = read() ?: return Report("Couldn't check", "The app couldn't check what Spectrum has, so nothing was sent this time. Your files are still here. Try again in a moment.", null)
        if (refusesSend(c, before))
            return Report("Already submitted", "Spectrum shows this assignment as submitted, so nothing was sent this time." + there(before), before)

        var saving = false
        var submitting = false
        val s = try {
            Assignments.send(api, c, route, list.map { it.name to it }, ticked, { saving = true; if (it) submitting = true }, progress)
        } catch (e: Exception) {
            val said = (if (e is MoodleException) "Spectrum said: " else "") + why(e)
            val after = read() ?: return Report("Couldn't check", "$said\n\nThe app couldn't check what Spectrum has now, so it may or may not have your files. Check on Spectrum before you send again.", null)
            val names = list.map { it.name }
            // the same names were there before: a list of names can't tell the old files from the new ones
            val arrived = saving && after.files.containsAll(names) && !before.files.containsAll(names)
            val handedIn = after.state == "submitted"
            // without Spectrum's own refusal, a step it was asked to do can still finish after this look
            val pending = saving && e !is MoodleException
            val (title, text) = when {
                handedIn && (c.drafts || arrived) -> "Submitted" to "Spectrum shows this assignment as submitted." + there(after)
                arrived && pending && submitting -> "Not confirmed" to "Spectrum has your files as a draft and doesn't show them as submitted yet. It may still be working, so check again before you rely on it." + there(after)
                arrived -> "Draft saved, not submitted" to "Spectrum has your files as a draft. It is NOT submitted for grading." + there(after) +
                    if (route == Assignments.Route.SUBMIT) "\n\nSend again to submit it." else "\n\nConfirm and submit on Spectrum's page."
                after.files.isEmpty() && !handedIn ->
                    // a lost reply can arrive before Spectrum has finished the step
                    if (pending) "Not confirmed" to "Spectrum shows no files for this assignment right now. It may still be working, so check again before you rely on it."
                    else "Not sent" to "Spectrum shows no files for this assignment. Nothing was submitted."
                !saving -> "Not sent" to "Your submission wasn't changed. Spectrum shows: ${after.label}." + there(after)
                else -> "Check on Spectrum" to "Spectrum shows: ${after.label}. The app can't tell whether your new files are the ones there." + there(after)
            }
            return Report(title, "$said\n\n$text\n\nYour files are still here.", after, route == Assignments.Route.DRAFT_THEN_SPECTRUM && arrived)
        }
        val saved = backup(list)
        val now = s.status ?: read()
        val authors = s.authors.values.filter { it.isNotEmpty() }.distinct()
        val head = when {
            route == Assignments.Route.DRAFT_THEN_SPECTRUM -> "Saved on Spectrum as a draft. Confirm the statement and submit on Spectrum's page."
            now?.state == "submitted" -> "Submitted to Spectrum."
            else -> "Saved on Spectrum: " + (now?.label ?: "check the assignment page to be sure.")
        }
        val msg = head + (if (authors.isNotEmpty()) "\nAuthor on Spectrum: " + authors.joinToString(", ") else "") +
            "\n\nBackup: " + saved.joinToString("\n").ifEmpty { "couldn't be saved; the files stay here." }
        return Report("Sent", msg, now, route == Assignments.Route.DRAFT_THEN_SPECTRUM)
    }

    private fun show(r: Report) {
        status = r.status
        // a screen rebuilt during the send has not read the assignment yet
        if (cfg == null) load() else drawStatus("")
        val b = this.appDialog().setTitle(r.title).setMessage(r.message).setPositiveButton("OK", null)
        if (r.openSpectrum && url.isNotEmpty()) b.setNeutralButton("Open Spectrum") { _, _ -> openUrl(url) }
        b.show()
    }

    /**
     * Copies each file to sn doc; a copied file leaves the app's folder. Returns where each went (or why not). The
     * original of a file made smaller goes there too: for scanned pages the app's copy can be the only one.
     */
    private fun backup(list: List<File>): List<String> = list.flatMap { f ->
        val keep = original(f)
        val first = if (!keep.exists()) null else
            try { SnDoc.save(applicationContext, course, "${f.nameWithoutExtension}-original.${f.extension}", keep).also { keep.delete() } }
            catch (e: Exception) { return@flatMap listOf("${f.name}: not saved (${e.message})") }
        listOfNotNull(try { SnDoc.save(applicationContext, course, f.name, f).also { f.delete() } } catch (e: Exception) { "${f.name}: not saved (${e.message})" }, first)
    }

    private fun backupOnly(openSpectrum: Boolean = false) {
        val list = files()
        if (list.isEmpty() || busy) { if (list.isEmpty()) Toast.makeText(this, "Add a file first.", Toast.LENGTH_SHORT).show(); return }
        working += key; drawFiles()
        Thread {
            val saved = backup(list)
            runOnUiThread {
                working -= key
                val to = screens[key]?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return@runOnUiThread
                // a screen rebuilt while the files were copied has not read the assignment yet
                if (to !== this && to.cfg == null) to.load()
                to.showSaved(saved, openSpectrum)
            }
        }.start()
    }

    private fun showSaved(saved: List<String>, openSpectrum: Boolean) {
        drawFiles()
        this.appDialog().setTitle("Saved to ${SnDoc.ROOT}").setMessage(saved.joinToString("\n"))
            .setPositiveButton("OK") { _, _ -> if (openSpectrum && url.isNotEmpty()) openUrl(url) }.show()
    }
}
