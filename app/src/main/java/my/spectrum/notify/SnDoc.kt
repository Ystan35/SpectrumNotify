package my.spectrum.notify

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * The backup of files you hand in: Documents/sn doc/<course code>/ on the phone, where the Files app shows it.
 * Android 10 and up needs no permission for this; Android 8 and 9 use the storage permission when you gave it, and
 * otherwise the app's own Documents folder (Android/data/…). The app never deletes these copies.
 */
object SnDoc {
    const val ROOT = "sn doc"

    /** Copies [src] into the course's folder as [name] (numbered when taken). Returns where it went, for people. */
    fun save(ctx: Context, course: String, name: String, src: File): String {
        val folder = Assignments.courseFolder(course)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(src.extension.lowercase(Locale.ROOT)) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= 29) {
            val rel = "${Environment.DIRECTORY_DOCUMENTS}/$ROOT/$folder/"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val cr = ctx.contentResolver
            val uri = cr.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("The phone did not make a file in Documents/$ROOT/$folder")
            try {
                (cr.openOutputStream(uri) ?: throw IOException("Could not write to Documents/$ROOT/$folder")).use { o -> src.inputStream().use { it.copyTo(o) } }
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                try { cr.delete(uri, null, null) } catch (_: Exception) { }
                throw e
            }
            // Android numbers a name that is taken ("Lab3 (1).pdf"): say the name it actually kept
            val kept = try {
                cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            } catch (_: Exception) { null } ?: name
            return "Documents/$ROOT/$folder/$kept"
        }
        val shared = ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val base = if (shared) Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            else ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: File(ctx.filesDir, "Documents")
        val dir = File(base, "$ROOT/$folder").apply { mkdirs() }
        val out = File(dir, Assignments.uniqueName(name, dir.list()?.toList().orEmpty()))
        src.copyTo(out)
        return if (shared) "Documents/$ROOT/$folder/${out.name}" else out.absolutePath
    }
}
