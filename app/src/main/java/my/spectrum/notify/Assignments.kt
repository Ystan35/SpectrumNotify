package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Handing in an assignment's files to Spectrum, the way Moodle's own app does: each file goes to your draft area
 * (webservice/upload.php), mod_assign_save_submission puts the draft area into your submission, and
 * mod_assign_submit_for_grading sends it when the assignment has a Submit button. Spectrum sets each file's author
 * itself, from your Spectrum name, and the licence stays its default (All rights reserved).
 *
 * The app never accepts a "this is my own work" statement on its own: when an assignment asks for one, the app shows
 * Spectrum's wording and sends acceptsubmissionstatement=1 only after you tick the box yourself. Without Spectrum's
 * wording, the files are saved as a draft (or left to Spectrum's page) for you to confirm there.
 */
object Assignments {

    /** One assignment's settings, from mod_assign_get_assignments. Sizes in bytes; 0 = no limit set. */
    data class Config(
        val id: Long,
        val cmid: Long,
        val courseId: Long,
        val name: String,
        val dueDate: Long,
        val fileSubmissions: Boolean,
        val maxFiles: Int,
        val maxBytes: Long,
        val types: List<String>,
        /** "Require students to click the submit button": saving keeps a draft until submit_for_grading. */
        val drafts: Boolean,
        /** "Require that students accept the submission statement". */
        val statement: Boolean,
        /** The statement's wording as Spectrum sends it (plain text); empty when Spectrum sent none. */
        val statementText: String = "",
    )

    /** Your submission as Spectrum has it now, from mod_assign_get_submission_status. */
    data class Status(val state: String, val canEdit: Boolean, val files: List<String>, /** Group work: teammates still to submit. */ val waiting: Int = 0) {
        val label: String get() = when (state) {
            "submitted" -> "Submitted"
            "draft" -> "Draft on Spectrum (not submitted for grading)"
            "reopened" -> "Reopened: you can hand in again"
            "new", "" -> "Not handed in yet"
            else -> state.replaceFirstChar { it.uppercase() }
        }
    }

    /** What pressing Submit does for this assignment. */
    enum class Route {
        /** Upload, save, and submit for grading when the assignment has a Submit button. */
        SUBMIT,
        /** Upload and save as a draft; you confirm the statement and submit on Spectrum. */
        DRAFT_THEN_SPECTRUM,
        /** No upload from the app: keep the backup and open Spectrum's page. */
        SPECTRUM_ONLY,
    }

    fun route(cfg: Config, uploadsAllowed: Boolean): Route = when {
        !uploadsAllowed || !cfg.fileSubmissions -> Route.SPECTRUM_ONLY
        // without a Submit button, saving IS handing in: Spectrum's form asks for the statement at that point
        cfg.statement && !cfg.drafts -> Route.SPECTRUM_ONLY
        // you can only confirm wording you can read, so without Spectrum's wording it stays a draft
        cfg.statement && cfg.statementText.isBlank() -> Route.DRAFT_THEN_SPECTRUM
        else -> Route.SUBMIT
    }

    fun parseAssignment(a: JSONObject, courseId: Long): Config {
        var enabled = false
        var maxFiles = 0
        var maxBytes = 0L
        var types = emptyList<String>()
        for (c in (a.optJSONArray("configs") ?: JSONArray()).objs()) {
            if (c.str("plugin") != "file" || c.str("subtype") != "assignsubmission") continue
            val v = c.str("value")
            when (c.str("name")) {
                "enabled" -> enabled = v == "1"
                "maxfilesubmissions" -> maxFiles = v.toIntOrNull() ?: 0
                "maxsubmissionsizebytes" -> maxBytes = v.toLongOrNull() ?: 0L
                "filetypeslist" -> types = v.split(',', ';', ' ').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
            }
        }
        return Config(
            a.optLong("id"), a.optLong("cmid"), a.optLong("course", courseId).takeIf { it != 0L } ?: courseId,
            unesc(a.str("name")), a.optLong("duedate"), enabled, maxFiles, maxBytes, types,
            a.optInt("submissiondrafts") == 1, a.optInt("requiresubmissionstatement") == 1,
            plainText(a.str("submissionstatement")),
        )
    }

    /** The assignment in a mod_assign_get_assignments reply: by its id (a deadline's "instance") or its page id. */
    fun findAssignment(resp: JSONObject, instance: Long, cmid: Long): Config? {
        for (c in (resp.optJSONArray("courses") ?: JSONArray()).objs()) for (a in (c.optJSONArray("assignments") ?: JSONArray()).objs()) {
            if ((instance != 0L && a.optLong("id") == instance) || (cmid != 0L && a.optLong("cmid") == cmid)) return parseAssignment(a, c.optLong("id"))
        }
        return null
    }

    /** Spectrum's formatted text (HTML) as plain text: paragraphs and line breaks kept, tags dropped. */
    fun plainText(html: String): String = unesc(
        html.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>"), "\n").replace(Regex("<[^>]*>"), ""),
    ).lines().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    fun parseStatus(resp: JSONObject): Status {
        val last = resp.optJSONObject("lastattempt") ?: JSONObject()
        // group work: the group's record is the real one; your own often stays "new"
        val sub = last.optJSONObject("teamsubmission") ?: last.optJSONObject("submission") ?: JSONObject()
        val files = ArrayList<String>()
        for (p in (sub.optJSONArray("plugins") ?: JSONArray()).objs()) {
            if (p.str("type") != "file") continue
            for (area in (p.optJSONArray("fileareas") ?: JSONArray()).objs())
                for (f in (area.optJSONArray("files") ?: JSONArray()).objs()) f.str("filename").takeIf { it.isNotEmpty() && it != "." }?.let { files += it }
        }
        return Status(sub.str("status"), last.optBoolean("canedit", true), files, last.optJSONArray("submissiongroupmemberswhoneedtosubmit")?.length() ?: 0)
    }

    /** The first page id (?id=…) in an assignment link, 0 when there is none. */
    fun cmidOf(url: String): Long = Regex("""[?&]id=(\d+)""").find(url)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    // ------------------------------------------------------------ names and limits

    private val FORBIDDEN = Regex("""[/\\:*?"<>|\u0000-\u001F]""")

    /**
     * A file name you typed, made safe for Spectrum and the phone: no / \ : * ? " < > |, no leading dots, at most
     * 120 characters before the extension, and always ending in the file's own extension [ext].
     */
    fun cleanName(input: String, ext: String): String {
        val e = ext.trim().trimStart('.').lowercase(Locale.ROOT)
        var base = input.trim()
        if (e.isNotEmpty() && base.lowercase(Locale.ROOT).endsWith(".$e")) base = base.dropLast(e.length + 1)
        base = base.replace(FORBIDDEN, " ").replace(Regex("""\s+"""), " ").trim().trimStart('.').trim()
        if (base.length > 120) base = base.take(120).trim()
        if (base.isEmpty()) base = "file"
        return if (e.isEmpty()) base else "$base.$e"
    }

    /** [name], or "name (2).ext", "name (3).ext"… when [taken] (compared without case) already has it. */
    fun uniqueName(name: String, taken: Collection<String>): String {
        val low = taken.map { it.lowercase(Locale.ROOT) }.toSet()
        if (name.lowercase(Locale.ROOT) !in low) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot); val ext = name.substring(dot)
        var n = 2
        while ("$base ($n)$ext".lowercase(Locale.ROOT) in low) n++
        return "$base ($n)$ext"
    }

    /** The folder under "sn doc" for a course: its code (WIX1003), else its short name made safe, else "Other". */
    fun courseFolder(shortname: String): String {
        Regex("""\b[A-Z]{2,4}\d{3,4}[A-Z]?\b""").find(shortname.uppercase(Locale.ROOT))?.let { return it.value }
        return shortname.replace(FORBIDDEN, " ").replace(Regex("""\s+"""), " ").trim().trimStart('.').take(60).ifEmpty { "Other" }
    }

    /** The smallest of the limits that apply (assignment, site), 0 when none is known. */
    fun sizeLimit(cfg: Config?, siteMax: Long): Long = listOfNotNull(cfg?.maxBytes, siteMax).filter { it > 0 }.minOrNull() ?: 0L

    /** Why Spectrum would refuse these files (name to size in bytes), in plain words; empty when they fit. */
    fun problems(files: List<Pair<String, Long>>, cfg: Config?, siteMax: Long): List<String> {
        val out = ArrayList<String>()
        if (files.isEmpty()) out += "Add at least one file."
        if (cfg != null && cfg.maxFiles > 0 && files.size > cfg.maxFiles) out += "This assignment takes at most ${cfg.maxFiles} file${if (cfg.maxFiles == 1) "" else "s"}; you have ${files.size}."
        val limit = sizeLimit(cfg, siteMax)
        for ((n, size) in files) {
            if (size <= 0) out += "$n is empty."
            else if (limit > 0 && size > limit) out += "$n is ${sizeText(size)}; the limit is ${sizeText(limit)}."
        }
        // only plain extensions can be checked here; groups such as "document" are left to Spectrum
        val exts = cfg?.types.orEmpty()
        if (exts.isNotEmpty() && exts.all { it.startsWith(".") } && "*" !in exts) {
            for ((n, _) in files) {
                val e = "." + n.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (e !in exts) out += "$n: this assignment takes ${exts.joinToString(", ")} only."
            }
        }
        return out
    }

    fun sizeText(b: Long): String = when {
        b >= 1024L * 1024 -> if (b % (1024L * 1024) == 0L) "${b / (1024 * 1024)} MB" else "%.1f MB".format(Locale.ROOT, b / 1048576.0)
        else -> "${maxOf(1L, b / 1024)} KB"
    }

    // ------------------------------------------------------------ sending

    /** What came back from Spectrum after a send. [authors] = the author Spectrum stored for each file. */
    data class Sent(val route: Route, val status: Status?, val authors: Map<String, String>)

    /**
     * Sends [files] (name to file) for [cfg] along [route] (SUBMIT or DRAFT_THEN_SPECTRUM). Spectrum replaces the
     * files in your submission with these. Throws MoodleException with Spectrum's message when a step is refused.
     * [accepted] is true only when you ticked the statement box yourself; an assignment that asks for the statement is
     * not submitted without it (nothing is uploaded).
     */
    fun send(
        api: Moodle, cfg: Config, route: Route, files: List<Pair<String, File>>, accepted: Boolean = false,
        /** Called just before each step that changes your submission (true = submit for grading). */
        writing: (submit: Boolean) -> Unit = {}, progress: (String) -> Unit = {},
    ): Sent {
        require(route != Route.SPECTRUM_ONLY) { "nothing to send on this route" }
        require(!(route == Route.SUBMIT && cfg.drafts && cfg.statement && !accepted)) { "tick the statement before submitting" }
        var itemid = 0L
        val authors = LinkedHashMap<String, String>()
        files.forEachIndexed { i, (name, f) ->
            progress("Uploading ${i + 1} of ${files.size}: $name")
            val reply = api.upload(f, name, itemid)
            val first = reply.objs().firstOrNull() ?: throw MoodleException("upload: Spectrum sent no file details back")
            itemid = first.optLong("itemid")
            authors[name] = first.str("author")
        }
        progress("Saving to your submission")
        writing(false)
        warnings("save", api.call("mod_assign_save_submission", mapOf(
            "assignmentid" to cfg.id,
            "plugindata[files_filemanager]" to itemid,
        ), write = true))
        if (route == Route.SUBMIT && cfg.drafts) {
            progress("Submitting for grading")
            writing(true)
            warnings("submit", api.call("mod_assign_submit_for_grading", mapOf("assignmentid" to cfg.id, "acceptsubmissionstatement" to if (cfg.statement && accepted) 1 else 0), write = true))
        }
        val status = try { parseStatus(api.obj("mod_assign_get_submission_status", mapOf("assignid" to cfg.id))) } catch (_: Exception) { null }
        return Sent(route, status, authors)
    }

    /** Spectrum answers these steps with a list of warnings; any warning means the step did not go through. */
    private fun warnings(step: String, reply: Any) {
        val list = when (reply) {
            is JSONArray -> reply.objs()
            is JSONObject -> (reply.optJSONArray("warnings") ?: JSONArray()).objs()
            else -> emptyList()
        }
        if (list.isNotEmpty()) throw MoodleException("$step: " + list.joinToString("; ") { unesc(it.str("message")).ifEmpty { it.str("warningcode") } })
    }
}
