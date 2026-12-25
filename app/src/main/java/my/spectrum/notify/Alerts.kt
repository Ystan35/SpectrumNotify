package my.spectrum.notify

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock

/** The alerts and summaries sent from the saved data (no network): class links, attendance, leave-by, umbrella, morning and afternoon. */
object Alerts {
    private const val TAG = "SpectrumNotify"

    /**
     * A class event's start/end (epoch seconds) with your Time Override from the class editor applied.
     * The editor saves under "course|day|start|end" (Timetable's slot key), so derive the same key here.
     * For a course picked from the UM timetable list, the UM class the event overlaps gives the time
     * ([Timetable.umClassFor]), as on the Timetable.
     * Home, the widget, the 10-minute alarm and the alert all use this, so they agree on the time: never time a
     * class event from its "timestart" anywhere else (ClassTimesAgreeTest checks the screens agree).
     */
    fun classTimes(ctx: Context, e: JSONObject): Pair<Long, Long> {
        val start = e.optLong("timestart")
        val dur = e.optLong("timeduration")
        val z = localDt(start)
        val startMin = z.hour * 60 + z.minute
        val endMin = minOf(24 * 60, startMin + (if (dur > 0L) (dur / 60).toInt() else 60))
        val code = Timetable.courseCode(e.optJSONObject("course"))
        // your correction of this Spectrum class first, then the UM-list class it is (the Timetable's own time)
        val o = Timetable.timeOverride(ctx, "$code|${z.dayOfWeek.value}|$startMin|$endMin")
            ?: Timetable.umClassFor(ctx, code, z.toLocalDate(), startMin, endMin)?.let { Pair(it.start, it.end) }
            ?: return Pair(start, start + (if (dur > 0) dur else 3600L))
        val midnight = start - startMin * 60L
        return Pair(midnight + o.first * 60L, midnight + o.second * 60L)
    }

    /** The kind of a class event: your timetable's class at that time, else what its name says. */
    fun kindOf(ctx: Context, e: JSONObject): SlotKind {
        val (start, end) = classTimes(ctx, e)
        val z = localDt(start)
        val from = z.hour * 60 + z.minute
        val to = from + ((end - start) / 60).toInt()
        val code = Timetable.courseCode(e.optJSONObject("course"))
        val date = z.toLocalDate()
        return Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, date)), date)
            .filter { it.course.equals(code, true) && it.start < to && from < it.end }
            .minByOrNull { kotlin.math.abs(it.start - from) }?.kind
            ?: Timetable.detectKind(e.str("name"))
    }

    /** How long before class its reminder is due; 0 = none. Signing by itself needs more than Cancel's 5 minutes. */
    fun leadSecs(ctx: Context, course: String, kind: SlotKind): Long {
        val min = ClassRemind.lead(ctx, course, kind)
        return if (min == 0) 0L else maxOf(min * 60L, if (Attendance.autoOn(ctx, course)) 360L else 0L)
    }

    /**
     * When to set off for a class event (epoch seconds) and how: by shuttle or on foot (Shuttle.tripFor), from
     * your corrected class time. Null when there is nothing to plan or a walk's length is not known.
     */
    fun leaveBy(ctx: Context, e: JSONObject): Pair<Long, Shuttle.TripInfo>? {
        val start = classTimes(ctx, e).first
        val z = localDt(start)
        val t = Shuttle.tripFor(ctx, Timetable.courseCode(e.optJSONObject("course")), z.toLocalDate(), z.hour * 60 + z.minute)
            ?: return null
        val leave = t.leaveAt ?: return null
        val midnight = z.toLocalDate().atStartOfDay(z.zone).toEpochSecond()
        return Pair(midnight + leave * 60L, t)
    }

    /**
     * Leave-by alert, [Shuttle.leadMin] minutes before you must set off for a class: "Leave by 9:31 for WIX1003",
     * with the bus or the walk. Off when the lead is 0 (Settings → UM shuttle).
     */
    private fun checkLeaveBy(ctx: Context, st: State, p: Prefs, cal: List<JSONObject>, now: Long) {
        val lead = Shuttle.leadMin(ctx)
        if (lead <= 0) return
        val sent = st.strings("leaveby_sent")
        for (e in cal) {
            if (!Checker.isAttEvent(e)) continue
            // you never leave after the class starts, nor a week before it: only then is the trip worth planning
            val start = classTimes(ctx, e).first
            if (start < now || start > now + lead * 60L + 7 * 86_400L) continue
            val (leave, t) = leaveBy(ctx, e) ?: continue
            // the alarm can fire a little early; never after the moment to leave
            if (now < leave - lead * 60L - 60 || now > leave) continue
            val key = "leaveby:${e.optLong("id")}:$leave"
            if (key in sent) continue
            val code = Timetable.courseCode(e.optJSONObject("course"))
            val buttons = ArrayList<Pair<String, String>>()
            Shuttle.walkUrl(t)?.let { buttons.add(Pair(if (((t.plan as? ShuttleModel.Plan.Walk)?.minutes ?: 0) > 45) "Directions" else "Walking route", it)) }
            // rain from setting off to the end of the class: say so (once, with this alert)
            val day = localDt(leave).toLocalDate()
            val endZ = localDt(classTimes(ctx, e).second)
            val rain = if (!p.umbrellaAlert) null else Weather.rainBetween(ctx, day,
                localDt(leave).let { it.hour * 60 + it.minute }, if (endZ.toLocalDate() == day) endZ.hour * 60 + endZ.minute else 24 * 60)
            Notifier.push(
                ctx, "Leave by ${hhmm(leave)} for ${Shorts.display(ctx, code)}",
                (Shuttle.line(ctx, t) ?: "") + "\nClass starts ${ShuttleModel.fmt(t.arriveBy)}." +
                    (if (rain != null) "\n${rain.line()}: take an umbrella.\n\n${Weather.CREDIT}" else ""),
                true, buttons,
            )
            sent.add(key)
        }
        st.putStrings("leaveby_sent", sent.toList().takeLast(200))
    }

    /**
     * When a class starts (your corrected time), one alert so you do not forget to sign attendance:
     * Attendance and Join class buttons. Skipped for courses where the lecturer takes attendance in class or
     * attendance is by Teams recording, and when turned off in Settings → Your classes.
     */
    private fun checkAttendanceStart(ctx: Context, st: State, p: Prefs, cal: List<JSONObject>, now: Long) {
        AttendanceMark.missed(ctx, now)
        val sent = st.strings("att_sent")
        val links = Links.linksFromJson(st.j.optJSONObject("links") ?: JSONObject())
        val sameRun = HashSet<String>()   // Spectrum lists one event per group: same course, name and start = one alert
        for (e in cal) {
            if (!Checker.isAttEvent(e)) continue
            val (start, end) = classTimes(ctx, e)
            // signing only works during class: once when it starts, and a last chance 10 minutes before it ends
            // (not for a class of 25 minutes or less, where the two would come almost together)
            val atStart = now >= start && now <= minOf(end, start + 15 * 60)
            val lastChance = end - start > 25 * 60 && now >= end - 10 * 60 - 60 && now < end
            if (!atStart && !lastChance) continue
            val key = (if (atStart) "attstart:" else "attend:") + "${e.optLong("id")}:$start"
            if (key in sent) continue
            val c = e.optJSONObject("course")
            val code = Timetable.courseCode(c)
            // reminders off: what you tapped for beforehand is still signed
            val remind = ClassRemind.sign(ctx, code, kindOf(ctx, e))
            if (Attendance.marked(ctx, code, start)) continue   // signed through this app
            if (Timetable.attMode(ctx, code) == "manual" || Checker.isManual(e, p)) { sent.add(key); continue }
            // an attendance page for another Occ ("Attendance OCC13, 15"): not yours, so no alert (ticket SN-J6ACW)
            // (only when the Occ was set or confirmed: a guessed Occ list also holds the other groups' numbers)
            if (Groups.isForeign(e.str("name"), Groups.mineSure(p, code))) continue
            val name = unesc(e.str("name"))
            val z = localDt(start)
            val (_, att, coursePage) = Links.linksForCourse(
                ctx, code, Links.courseId(e), Links.groupTokens(name), Checker.preferLecOf(name) ?: Timetable.preferLecAt(ctx, code, start),
                day = z.dayOfWeek.value, startMin = z.hour * 60 + z.minute, endMin = localDt(end).let { it.hour * 60 + it.minute },
            )
            val meeting = Links.linksForEvent(ctx, e, cal, links).firstOrNull { Links.linkIsMeeting(it.first) }?.first ?: ""
            // the page the Attendance button uses everywhere: yours or the app's pick, else the calendar entry's own
            val ask = AttendanceMark.ask(ctx, code, Links.courseId(e), att.ifEmpty { e.str("url") }, start, end)
            val twin = "$code:$start:${atStart}:${e.str("name").lowercase()}"
            if (atStart && AttendanceMark.atStart(ctx, ask, code, start, AttendanceMark.ownGroup(p, code, e.str("name")))) {
                sent.add(key)
                sameRun.add(twin)
                continue
            }
            // said for its twin, now or by signing: the next run must not say it again
            if (twin in sameRun) { sent.add(key); continue }
            if (!remind || Timetable.cancelledAt(ctx, code, start)) continue
            sameRun.add(twin)
            val buttons = ArrayList<Pair<String, String>>()
            // beside Mark me present, "Sign attendance" would sound like the same thing
            att.ifEmpty { coursePage }.takeIf { it.isNotEmpty() }?.let { buttons.add(Pair(if (ask == null) "Sign attendance" else "Open Spectrum page", it)) }
            if (meeting.isNotEmpty()) buttons.add(Pair("Join class", meeting))
            // the page button opens the attendance screen for a known class, switch or not
            val page = att.ifEmpty { e.str("url") }
            val screen = AttendanceScreen.intent(ctx.applicationContext, AttendanceMark.of(code, Links.courseId(e), page, start, end))
            if (atStart && ask != null) AttendanceMark.prompt(ctx, ask, name, buttons)
            else Notifier.push(
                ctx, if (atStart) "${Shorts.display(ctx, code)} has started: sign your attendance"
                    else "${Shorts.display(ctx, code)}: signed your attendance?",
                if (atStart) "$name\nStarted ${hhmm(start)}. Open the attendance page and mark yourself present (until ${hhmm(end)})."
                    else "$name\nClass ends at ${hhmm(end)}. If you have not signed yet, do it now; it may close when class ends.",
                true, buttons, actions = AttendanceMark.actions(ctx, ask), id = ask?.id, join = ask, openWith = screen,
            )
            sent.add(key)
        }
        // classes on your timetable that Spectrum's calendar has no attendance entry for get the same alerts
        val today = localDt(now).toLocalDate()
        for (s in slotsWithoutAttEvent(ctx, p, cal, today)) {
            val start = today.atTime(s.start / 60, s.start % 60).atZone(zone()).toEpochSecond()
            val end = today.atTime(s.end / 60, s.end % 60).atZone(zone()).toEpochSecond()
            val atStart = now >= start && now <= minOf(end, start + 15 * 60)
            val lastChance = end - start > 25 * 60 && now >= end - 10 * 60 - 60 && now < end
            if (!atStart && !lastChance) continue
            val key = (if (atStart) "attstart:" else "attend:") + "${s.key}:$start"
            if (key in sent) continue
            if (Attendance.marked(ctx, s.course, start)) continue
            val remind = ClassRemind.sign(ctx, s.course, s.kind)
            val cid = Courses.all(ctx).firstOrNull { it.code.equals(s.course, true) }?.id ?: 0L
            val (meeting, att, coursePage) = Links.linksForCourse(
                ctx, s.course, cid, Links.groupTokens(s.title), Checker.preferLecOf(s.title),
                day = s.day, startMin = s.start, endMin = s.end,
                online = Timetable.classMode(ctx, s.key, today) == "online",
            )
            val ask = AttendanceMark.ask(ctx, s.course, cid, att, start, end)
            val away = Timetable.awayAt(ctx, s.course, start)
            // a class learned from Spectrum can carry another group's name; your own entries are yours
            val ours = s.grp.isNotEmpty() || AttendanceMark.ownGroup(p, s.course, s.title)
            if (atStart && AttendanceMark.atStart(ctx, ask, s.course, start, ours)) { sent.add(key); continue }
            if (!remind || Timetable.cancelledAt(ctx, s.course, start)) continue
            val buttons = ArrayList<Pair<String, String>>()
            // beside Mark me present, "Sign attendance" would sound like the same thing
            att.ifEmpty { coursePage }.takeIf { it.isNotEmpty() }?.let { buttons.add(Pair(if (ask == null) "Sign attendance" else "Open Spectrum page", it)) }
            if (meeting.isNotEmpty() && !away) buttons.add(Pair("Join class", meeting))
            val screen = AttendanceScreen.intent(ctx.applicationContext, AttendanceMark.of(s.course, cid, att, start, end))
            if (atStart && ask != null) AttendanceMark.prompt(ctx, ask, s.title, buttons)
            else Notifier.push(
                ctx, if (atStart) "${Shorts.display(ctx, s.course)} has started: sign your attendance"
                    else "${Shorts.display(ctx, s.course)}: signed your attendance?",
                if (atStart) "${s.title}\nStarted ${hhmm(start)}. Open the attendance page and mark yourself present (until ${hhmm(end)})."
                    else "${s.title}\nClass ends at ${hhmm(end)}. If you have not signed yet, do it now; it may close when class ends.",
                true, buttons, actions = AttendanceMark.actions(ctx, ask), id = ask?.id, join = ask, openWith = screen,
            )
            sent.add(key)
        }
        // your own entry near a Spectrum one is on the screens, so it can be tapped, but is in neither list above
        if (Attendance.planned(ctx)) for (c in Checker.classItems(ctx, st, p)) {
            val code = c.code.ifEmpty { c.course }
            if (now >= c.start && now <= minOf(c.end, c.start + 15 * 60))
                AttendanceMark.atStart(ctx, AttendanceMark.forClass(ctx, c), code, c.start, c.own || AttendanceMark.ownGroup(p, code, c.name))
        }
        st.putStrings("att_sent", sent.toList().takeLast(200))
    }

    /**
     * Your timetable's classes on [date] with no attendance entry on Spectrum's calendar at about that time (some
     * lecturers never add one), leaving out courses where attendance is taken in class. The window is wide because
     * Spectrum's time can be off from the real class ("Attendance Tutorial 11-1pm" listed at 10:00).
     */
    fun slotsWithoutAttEvent(ctx: Context, p: Prefs, cal: List<JSONObject>, date: java.time.LocalDate): List<Slot> =
        slotsNotListed(ctx, p, cal, date).filter { signable(ctx, p, it) }

    /** False where attendance is taken in class. */
    fun signable(ctx: Context, p: Prefs, s: Slot) =
        Timetable.attMode(ctx, s.course) != "manual" && p.manualList.none { s.course.lowercase().contains(it) }

    /** The same with every course: they can still have a reminder before class. */
    fun slotsNotListed(ctx: Context, p: Prefs, cal: List<JSONObject>, date: java.time.LocalDate): List<Slot> {
        if (!AcademicCalendar.inTeaching(ctx, date)) return emptyList()
        return Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, date)), date).filter { s ->
                cal.none { e ->
                    if (!Checker.isAttEvent(e) || !Timetable.courseCode(e.optJSONObject("course")).equals(s.course, true)) return@none false
                    // another Occ's attendance event is not yours, so it must not hide your own slot's alert
                    if (Groups.isForeign(e.str("name"), Groups.mineSure(p, s.course))) return@none false
                    val z = localDt(classTimes(ctx, e).first)
                    z.toLocalDate() == date && kotlin.math.abs(z.hour * 60 + z.minute - s.start) <= 120
                }
        }
    }

    /** The class of the Spectrum event [e], when a tap before or during it may sign; null = switch off or nothing to sign. */
    private fun askFor(ctx: Context, p: Prefs, e: JSONObject, code: String, start: Long, end: Long): AttendanceMark.Ask? {
        if (!Attendance.on(ctx, code) || Checker.isManual(e, p)) return null
        val name = unesc(e.str("name"))
        val z = localDt(start)
        val att = Links.linksForCourse(
            ctx, code, Links.courseId(e), Links.groupTokens(name), Checker.preferLecOf(name) ?: Timetable.preferLecAt(ctx, code, start),
            day = z.dayOfWeek.value, startMin = z.hour * 60 + z.minute, endMin = localDt(end).let { it.hour * 60 + it.minute },
        ).second
        return AttendanceMark.ask(ctx, code, Links.courseId(e), att.ifEmpty { e.str("url") }, start, end)
    }

    private const val CONFIRM_OCC = "The app signs by itself once your Occ is confirmed in Settings."

    private fun unlessCancelled(start: Long) = "Attendance will be signed at ${hhmm(start)} unless you cancel.\n" +
        "It stays on until you tap Cancel signing, also if you swipe this away.\n"

    private fun checkClassLinks(ctx: Context, st: State, p: Prefs, cal: List<JSONObject>, links: Map<String, List<Links.Link>>, now: Long) {
        val sent = st.strings("links_sent")
        for (e in cal) {
            if (!Checker.isAttEvent(e)) continue
            val start = classTimes(ctx, e).first   // your corrected time, not Spectrum's
            if (now < start - 3600 || now > start + 300) continue
            val kind = kindOf(ctx, e)
            val lead = leadSecs(ctx, Timetable.courseCode(e.optJSONObject("course")), kind)
            if (lead == 0L || now < start - lead) continue
            val eid = e.optLong("id")
            val kok = "linkok:$eid:$start"
            val kno = "linkno:$eid:$start"
            if (kok in sent) continue
            val c = e.optJSONObject("course")
            val cname = Shorts.display(ctx, Timetable.courseCode(c))
            val name = unesc(e.str("name"))
            val mins = maxOf(0L, Math.round((start - now) / 60.0))
            val whenS = fmtTime(start)
            // "Upcoming class" is over once it starts; one sent late (the class has begun) stays, for its link
            val untilStart = (start - now) * 1000
            val note = if (Checker.isManual(e, p)) "\nAttendance for this class is via Teams record." else ""
            val code = Timetable.courseCode(c)
            // the same trusted rule as every screen
            val venue = Timetable.venueAt(ctx, code, start)
            if (venue == Timetable.NO_CLASS) continue
            // attendance can only be signed in class time: the notice says when, the sign alerts come then
            val classEnd = classTimes(ctx, e).second
            val ask = askFor(ctx, p, e, code, start, classEnd)
            // before the start, a class that can be signed offers "I'm going", or takes it back
            val going = ask?.takeIf { now < start && !Attendance.marked(ctx, code, start) }
            // a course that signs by itself: only with this notice really up and time left to cancel
            val unsure = going != null && Attendance.autoOn(ctx, code) && !AttendanceMark.ownGroup(p, code, e.str("name"))
            val fresh = !unsure && going != null && AttendanceMark.canPlanItself(ctx, going, now)
            val plan = going?.let { Attendance.plan(ctx, code, start) }
            val byItself = fresh || plan == Attendance.AUTO && Attendance.autoOn(ctx, code)
            val planned = byItself || plan == Attendance.TAP
            // cancelled at these hours under another start time: that still holds, so say so
            val off = plan == Attendance.NO ||
                plan == null && going != null && Attendance.autoOn(ctx, code) && Attendance.cancelled(ctx, code, start, classEnd)
            val head = when {
                byItself -> unlessCancelled(start)
                planned -> "Attendance will be signed at ${hhmm(start)}.\n"
                off -> "Attendance will not be signed for this class.\n"
                else -> ""
            }
            // once it is on the phone, this notice is what plans the signing
            fun shown(posted: Boolean) { if (posted && fresh) going?.let { AttendanceMark.reminded(ctx, it, now) } }
            fun goingActions(meeting: String) = if (going == null) emptyList() else listOf(
                AttendanceMark.goingAction(ctx, going, !planned, meeting, if (planned) "Cancel signing" else "I'm going"),
            )
            val signLine = (if (head.isNotEmpty() || !ClassRemind.sign(ctx, code, kind) || Checker.isManual(e, p) || Timetable.attMode(ctx, code) == "manual") ""
                else "\nAttendance: sign from ${hhmm(start)} to ${hhmm(classEnd)}. You'll get a reminder when class starts.") +
                if (unsure && plan == null) "\n$CONFIRM_OCC" else ""
            // in person: a plain notice with the room (no attendance button: signing opens when class starts).
            // Recorded: the same notice, saying so, with the attendance line and buttons.
            if (venue.isNotEmpty() && venue != "Online") {
                val recorded = venue == Timetable.RECORDED
                val room = venue.takeIf { Timetable.isRoom(it) && it != "In person" }.orEmpty()
                val cid = Links.courseId(e)
                val buttons = ArrayList<Pair<String, String>>()
                if (cid != 0L) buttons.add(Pair("Course page", "${p.site}/course/view.php?id=$cid"))
                val title = if (recorded) "Recorded class today: $cname" else "Upcoming class in ~$mins min: $cname · in person"
                shown(Notifier.push(ctx, title,
                    head + "$name\n" + (if (recorded) "Class time $whenS" else "Starts $whenS") +
                        (if (room.isNotEmpty()) " · $room" else "") + ".$note" + signLine, true, buttons,
                    goesAfterMs = untilStart, actions = goingActions(""), id = going?.id, ignoreQuiet = byItself))
                sent.add(kok)
                sent.add(kno)
                continue
            }
            val ls = Links.linksForEvent(ctx, e, cal, links)
            if (ls.isNotEmpty()) {
                val body = head + "$name\nStarts $whenS.$note$signLine\n\nOnline link:" +
                    ls.take(3).joinToString("") { "\n  ${it.first}  (${it.second})" }
                val buttons = ls.take(3).mapIndexed { i, l -> Pair(if (i == 0) "Join class" else "Link ${i + 1}", l.first) }
                val title = if (kno in sent) "Online link posted: $cname" else "Upcoming class in ~$mins min: $cname"
                shown(Notifier.push(ctx, title, body, true, buttons, goesAfterMs = if (kno in sent) 0L else untilStart,
                    actions = goingActions(ls[0].first), id = going?.id, join = ask, ignoreQuiet = byItself))
                sent.add(kok)
                sent.add(kno)
            } else if (kno !in sent) {
                val cid = Links.courseId(e)
                val courseUrl = if (cid != 0L) "${p.site}/course/view.php?id=$cid" else p.site
                val body = head + "$name\nStarts $whenS.$note$signLine\n\nNo online link found yet in the calendar event, " +
                    "course page or announcements. It may be in person, or not posted yet. " +
                    "I'll keep checking until the class starts.\n  $courseUrl"
                shown(Notifier.push(ctx, "Upcoming class in ~$mins min: $cname (no link yet)", body, true, listOf(Pair("Open course", courseUrl)),
                    goesAfterMs = untilStart, actions = goingActions(""), id = going?.id, ignoreQuiet = byItself))
                sent.add(kno)
            }
        }
        // a class only on the timetable gets no notice above: a course that signs by itself gets one, to cancel from,
        // and so does a class you chose a reminder for
        val today = localDt(now).toLocalDate()
        for (s in slotsNotListed(ctx, p, cal, today)) {
            val own = (ClassRemind.ownLead(ctx, s.course, s.kind) ?: 0) > 0
            val auto = signable(ctx, p, s) && Attendance.autoOn(ctx, s.course)
            if (!auto && !own) continue
            val start = today.atTime(s.start / 60, s.start % 60).atZone(zone()).toEpochSecond()
            val key = "linkauto:${s.key}:$start"
            val lead = leadSecs(ctx, s.course, s.kind)
            if (lead == 0L || now < start - lead || key in sent) continue
            val end = today.atTime(s.end / 60, s.end % 60).atZone(zone()).toEpochSecond()
            val cid = Courses.all(ctx).firstOrNull { it.code.equals(s.course, true) }?.id ?: 0L
            val (meeting, att, _) = Links.linksForCourse(
                ctx, s.course, cid, Links.groupTokens(s.title), Checker.preferLecOf(s.title),
                day = s.day, startMin = s.start, endMin = s.end, online = Timetable.classMode(ctx, s.key, today) == "online",
            )
            val ask = if (auto) AttendanceMark.ask(ctx, s.course, cid, att, start, end)?.takeIf { AttendanceMark.canPlanItself(ctx, it, now) } else null
            // the plain reminder has a mark of its own: the notice to cancel from still comes once the page is found
            val plain = "linkown:${s.key}:$start"
            if (ask == null && (!own || now >= start || plain in sent)) continue
            val mins = Math.round((start - now) / 60.0)
            val ours = s.grp.isNotEmpty() || AttendanceMark.ownGroup(p, s.course, s.title)
            val venue = Timetable.venueAt(ctx, s.course, start)
            if (venue == Timetable.NO_CLASS) continue
            val name = Shorts.display(ctx, s.course)
            val title = if (venue == Timetable.RECORDED) "Recorded class today: $name" else "Upcoming class in ~$mins min: $name"
            if (ask == null) {
                val room = venue.takeIf { Timetable.isRoom(it) }.orEmpty()
                Notifier.push(ctx, title,
                    "${s.title}\n${if (venue == Timetable.RECORDED) "Class time" else "Starts"} ${fmtTime(start)}${if (room.isEmpty()) "" else " · $room"}.", true,
                    if (meeting.isEmpty() || Timetable.away(venue)) emptyList() else listOf(Pair("Join class", meeting)),
                    goesAfterMs = (start - now) * 1000)
                sent.add(plain)
                continue
            }
            val posted = Notifier.push(
                ctx, title,
                (if (ours) unlessCancelled(start) else "$CONFIRM_OCC\n") +
                    "${s.title}\n${if (venue == Timetable.RECORDED) "Class time" else "Starts"} ${fmtTime(start)}.", true,
                if (meeting.isEmpty() || Timetable.away(venue)) emptyList() else listOf(Pair("Join class", meeting)), ignoreQuiet = ours,
                actions = listOf(AttendanceMark.goingAction(ctx, ask, !ours, meeting, if (ours) "Cancel signing" else "I'm going")),
                id = ask.id, goesAfterMs = (start - now) * 1000, join = ask,
            )
            if (posted) {
                if (ours) AttendanceMark.reminded(ctx, ask, now)
                sent.add(key)
            }
        }
        st.putStrings("links_sent", sent.toList().takeLast(300))
    }

    /** [date]'s classes that are not recorded or cancelled. */
    private fun classesToGoTo(ctx: Context, st: State, p: Prefs, date: java.time.LocalDate) = Checker.classItems(ctx, st, p)
        .filter { localDt(it.start).toLocalDate() == date && !Timetable.awayAt(ctx, it.code.ifEmpty { it.course }, it.start) }

    /**
     * Rain (Weather) from an hour before your first class of [date] (getting there) to the end of the last,
     * or null: no classes, no rain, or no forecast.
     */
    private fun rainAroundClasses(ctx: Context, st: State, p: Prefs, date: java.time.LocalDate): Weather.Rain? {
        val day = classesToGoTo(ctx, st, p, date)
        if (day.isEmpty()) return null
        fun minuteOf(ts: Long) = localDt(ts).let { it.hour * 60 + it.minute }
        val endMin = day.maxOf { c -> if (localDt(c.end).toLocalDate() == date) minuteOf(c.end) else 24 * 60 }
        return Weather.rainBetween(ctx, date, day.minOf { minuteOf(it.start) } - 60, endMin)
    }

    /**
     * "Bring an umbrella": at most ONE per day (whatever the forecast does later), from the morning-summary
     * time (07:00 when that is off) until your last class starts, once the forecast shows rain around them.
     */
    private fun sendUmbrella(ctx: Context, st: State, p: Prefs, now: ZonedDateTime) {
        if (!p.umbrellaAlert) return
        val today = now.toLocalDate()
        if (st.j.optString("umbrella_date") == today.toString()) return
        val hm = parseHm(p.summaryTime) ?: Pair(7, 0)
        if (now.isBefore(now.withHour(hm.first).withMinute(hm.second).withSecond(0).withNano(0))) return
        val day = classesToGoTo(ctx, st, p, today)
        if (day.isEmpty() || now.toEpochSecond() > day.maxOf { it.start }) return
        val rain = rainAroundClasses(ctx, st, p, today) ?: return
        st.j.put("umbrella_date", today.toString())
        Notifier.push(ctx, "Bring an umbrella",
            "${rain.line()} at UM today, while you have classes (${hhmm(day.minOf { it.start })} – ${hhmm(day.maxOf { it.end })}).\n\n${Weather.CREDIT}")
    }

    private fun sendMorningSummary(ctx: Context, st: State, p: Prefs, cal: List<JSONObject>, deadlines: List<JSONObject>, now: ZonedDateTime) {
        if (p.summaryTime.isBlank()) return
        val today = now.toLocalDate().toString()
        if (st.j.optString("summary_date") == today) return
        val hm = parseHm(p.summaryTime) ?: return
        val target = now.withHour(hm.first).withMinute(hm.second).withSecond(0).withNano(0)
        if (now.isBefore(target)) return
        if (now.hour >= 12) return  // started late in the day: no "good morning"

        val nowS = now.toEpochSecond()
        // an activity's due/close date in the calendar that is not on your to-do list (deadlines): Moodle took it off
        // because you submitted, finished or completed it, so it is not due for you any more
        // (only once the to-do list has been fetched: before that, nothing counts as done)
        val todo = deadlines.map { it.optLong("id") }.toSet()
        val todoKnown = st.j.has("deadlines")
        fun doneOnSpectrum(e: JSONObject) = todoKnown &&
            e.str("modulename").isNotEmpty() && e.str("eventtype") in setOf("due", "close") && e.optLong("id") !in todo
        // today's classes as Home shows them (your corrected times, your own entries, none you removed),
        // then the day's other calendar events (not hidden or done tasks), in time order
        val todays = ArrayList<Pair<Long, String>>()
        val buttons = ArrayList<Pair<String, String>>()
        for (c in Checker.classItems(ctx, st, p).filter { localDt(it.start).toLocalDate() == now.toLocalDate() }.take(10)) {
            val t = hhmm(c.start)
            val venue = Timetable.venueAt(ctx, c.code.ifEmpty { c.course }, c.start)
            val off = venue == Timetable.NO_CLASS
            val url = if (c.manual || off) "" else c.attUrl
            todays.add(Pair(c.start,
                "$t  ${Shorts.display(ctx, c.code.ifEmpty { c.course })}: ${c.name}" +
                    (if (Timetable.away(venue)) " · $venue" else "") +
                    (if (url.isNotEmpty()) "\n  $url" else "") +
                    (if (c.manual && !off) "\n  (attendance via Teams record)" else "")))
            if (url.isNotEmpty() && buttons.size < 3 && c.start >= nowS - 3600) buttons.add(Pair("Attendance $t", url))
        }
        for (e in cal) {
            val ts = e.optLong("timestart")
            if (Checker.isAttEvent(e) || localDt(ts).toLocalDate() != now.toLocalDate()) continue
            val name = unesc(e.str("name"))
            if (Checker.isHiddenDeadline(ctx, e) || Checker.isTaskDone(ctx, name, e.optLong("id"), ts) || doneOnSpectrum(e)) continue
            val code = Timetable.courseCode(e.optJSONObject("course"))
            todays.add(Pair(ts, "${hhmm(ts)}  " + (if (e.optJSONObject("course") != null) "${Shorts.display(ctx, code)}: " else "") + name))
        }
        val rain = if (p.umbrellaAlert) rainAroundClasses(ctx, st, p, now.toLocalDate()) else null
        val lines = arrayListOf<String>()
        if (rain != null) lines.addAll(listOf("UMBRELLA: ${rain.line()} around your classes.", ""))
        lines.add("TODAY")
        if (todays.isNotEmpty()) todays.sortedBy { it.first }.forEach { lines.add(it.second) }
        else lines.add("No classes or events today.")

        val horizon = nowS + 7 * 86400
        val pool = ArrayList<Pair<Long, JSONObject>>()
        val seen = HashSet<Long>()
        for (e in deadlines) {
            val t = e.optLong("timesort")
            if (t > nowS && t <= horizon) { pool.add(Pair(t, e)); seen.add(e.optLong("id")) }
        }
        for (e in cal) {
            val t = e.optLong("timestart")
            if (e.str("eventtype") in setOf("due", "close") && t in nowS..horizon && e.optLong("id") !in seen && !Checker.isHiddenDeadline(ctx, e) &&
                !doneOnSpectrum(e)) {
                pool.add(Pair(t, e)); seen.add(e.optLong("id"))
            }
        }
        // tasks you marked done are not due any more
        pool.removeAll { (t, e) -> Checker.isTaskDone(ctx, unesc(e.str("name")), e.optLong("id"), t) }
        pool.sortBy { it.first }
        lines.add("")
        lines.add("DUE THIS WEEK")
        if (pool.isNotEmpty()) {
            for ((t, e) in pool.take(8)) {
                val c = e.optJSONObject("course")?.let { Shorts.display(ctx, Timetable.courseCode(it)) } ?: ""
                val url = e.str("url").ifEmpty { e.optJSONObject("action")?.str("url") ?: "" }
                lines.add(
                    "${fmtTime(t)}  ${unesc(e.str("name")).ifEmpty { "Deadline" }}" +
                        (if (c.isNotEmpty()) " ($c)" else "") + (if (url.isNotEmpty()) "\n  $url" else "")
                )
            }
        } else {
            lines.add("Nothing due.")
        }
        if (rain != null) lines.addAll(listOf("", Weather.CREDIT))
        if (buttons.size < 3) buttons.add(Pair("Open Spectrum", "${p.site}/my/"))
        val title = "Good morning - " + now.format(java.time.format.DateTimeFormatter.ofPattern("EEE dd MMM", java.util.Locale.ENGLISH))
        Notifier.push(ctx, title, lines.joinToString("\n"), false, buttons)
        st.j.put("summary_date", today)
    }

    private val OPENERS = listOf(
        "Dear you, you're almost done with today's classes.",
        "Hey, you're doing really well today.",
        "Take a deep breath, you're closer to the finish line than you think.",
        "Good job making it this far today.",
    )

    private val DONE_OPENERS = listOf(
        "You did it, all your classes are done for today.",
        "Well done, that was your last class for today.",
        "Classes are over for today, and you showed up. Proud of you.",
    )

    private val CARE = listOf(
        "Take plenty of rest and drink more water.",
        "Sip some water, stretch a little and rest your eyes for a moment.",
        "Be kind to yourself, rest when you can and keep hydrated.",
        "Remember to eat something and drink water, you deserve a little break.",
    )

    private fun sendAfternoon(ctx: Context, st: State, p: Prefs, now: ZonedDateTime) {
        if (p.afternoonTime.isBlank()) return
        val today = now.toLocalDate().toString()
        if (st.j.optString("afternoon_date") == today) return
        val hm = parseHm(p.afternoonTime) ?: return
        val target = now.withHour(hm.first).withMinute(hm.second).withSecond(0).withNano(0)
        if (now.isBefore(target)) return
        if (now.hour >= 18) return  // started too late in the day
        st.j.put("afternoon_date", today)

        val nowS = now.toEpochSecond()
        // today's classes as Home shows them: your corrected times and your own entries too
        val classes = Checker.classItems(ctx, st, p).filter {
            localDt(it.start).toLocalDate() == now.toLocalDate() && !Timetable.cancelledAt(ctx, it.code.ifEmpty { it.course }, it.start)
        }
        if (classes.isEmpty()) return
        val left = classes.filter { it.start > nowS }
        val n = left.size
        val title: String
        val head: String
        val status: String
        when (n) {
            0 -> {
                title = "Classes done for today"
                head = DONE_OPENERS.random()
                status = listOf("Go enjoy your evening.", "Time to relax, you earned it.").random()
            }
            1 -> {
                title = "One class to go"
                head = OPENERS.random()
                status = listOf("Just one class left for this afternoon.", "Only one more class to go.", "One last class and you're free.").random()
            }
            2 -> {
                title = "Two classes to go"
                head = OPENERS.random()
                status = listOf("Two classes left, take them one at a time.", "Just two more to go this afternoon.").random()
            }
            else -> {
                title = "$n classes to go"
                head = OPENERS.random()
                status = listOf("$n classes left today, a steady pace is fine.", "$n more to go. Take it one class at a time.").random()
            }
        }
        val lines = arrayListOf(head, status, "", CARE.random())
        val buttons = ArrayList<Pair<String, String>>()
        if (left.isNotEmpty()) {
            lines.add("")
            lines.add("NEXT UP")
            for (c in left.take(6)) {
                val t = hhmm(c.start)
                val manual = c.manual
                val url = if (manual) "" else c.attUrl
                lines.add(
                    "$t  ${Shorts.display(ctx, c.code.ifEmpty { c.course })}: ${c.name}" +
                        (if (Timetable.awayAt(ctx, c.code.ifEmpty { c.course }, c.start)) " · ${Timetable.RECORDED}" else "") +
                        (if (url.isNotEmpty()) "\n  $url" else "") +
                        (if (manual) "\n  (attendance via Teams record)" else "")
                )
                if (url.isNotEmpty() && buttons.size < 3) buttons.add(Pair("Attendance $t", url))
            }
        }
        Notifier.push(ctx, title, lines.joinToString("\n"), false, buttons)
    }

    /** Uses the cached calendar/links, so it also works from an alarm with no network. */
    internal fun sendDue(ctx: Context, st: State, p: Prefs, now: ZonedDateTime = ZonedDateTime.now(zone())) {
        val cal = Checker.activeCalendar(ctx, st, p)
        val dl = (st.j.optJSONArray("deadlines") ?: JSONArray()).objs().filter { !Checker.isHiddenDeadline(ctx, it) }
        val links = Links.linksFromJson(st.j.optJSONObject("links") ?: JSONObject())
        Guard.step(ctx, "class links") { checkClassLinks(ctx, st, p, cal, links, now.toEpochSecond()) }
        Guard.step(ctx, "summary") { sendMorningSummary(ctx, st, p, cal, dl, now) }
        Guard.step(ctx, "afternoon") { sendAfternoon(ctx, st, p, now) }
        Guard.step(ctx, "umbrella") { sendUmbrella(ctx, st, p, now) }
        Guard.step(ctx, "attendance start") { checkAttendanceStart(ctx, st, p, cal, now.toEpochSecond()) }
        Guard.step(ctx, "leave by") { checkLeaveBy(ctx, st, p, cal, now.toEpochSecond()) }
        Guard.step(ctx, "evening") { Notes.evening(ctx, st, p, now) }
    }
}
