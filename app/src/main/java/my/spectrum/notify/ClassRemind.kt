package my.spectrum.notify

import android.content.Context
import java.util.Locale

/**
 * The reminders of a class: how long before it starts, and whether the sign attendance alerts come.
 * One default for every class, and a value of its own per course and kind (lecture, tutorial, lab); none = the default.
 */
object ClassRemind {
    /** Minutes before class to choose from; 0 = no reminder. */
    val CHOICES = listOf(0, 5, 10, 15, 30, 60)
    const val FIRST = 10

    private fun sp(ctx: Context) = ctx.getSharedPreferences("timetable", Context.MODE_PRIVATE)
    private fun id(course: String, kind: SlotKind) = course.trim().uppercase(Locale.ROOT) + ":" + kind.name

    fun defaultLead(ctx: Context): Int = sp(ctx).getInt("rlead", FIRST)
    fun setDefaultLead(ctx: Context, min: Int) = sp(ctx).edit().putInt("rlead", min).apply()

    /** The class's own choice; null = it follows the default. */
    fun ownLead(ctx: Context, course: String, kind: SlotKind): Int? = sp(ctx).getInt("rlead:" + id(course, kind), -1).takeIf { it >= 0 }
    fun setLead(ctx: Context, course: String, kind: SlotKind, min: Int?) =
        sp(ctx).edit().apply { if (min == null) remove("rlead:" + id(course, kind)) else putInt("rlead:" + id(course, kind), min) }.apply()
    fun lead(ctx: Context, course: String, kind: SlotKind): Int = ownLead(ctx, course, kind) ?: defaultLead(ctx)

    /** Sign attendance alerts; the default is Prefs.attStartAlert. */
    fun ownSign(ctx: Context, course: String, kind: SlotKind): Boolean? =
        ("rsign:" + id(course, kind)).let { k -> if (sp(ctx).contains(k)) sp(ctx).getBoolean(k, true) else null }
    fun setSign(ctx: Context, course: String, kind: SlotKind, on: Boolean?) =
        sp(ctx).edit().apply { if (on == null) remove("rsign:" + id(course, kind)) else putBoolean("rsign:" + id(course, kind), on) }.apply()
    fun sign(ctx: Context, course: String, kind: SlotKind): Boolean = ownSign(ctx, course, kind) ?: Prefs(ctx).attStartAlert
}
