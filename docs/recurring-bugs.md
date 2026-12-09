# Recurring bugs and their guards

Bug families that came back across versions and tickets, and the check that now stops each one. When a ticket
is one of these, add its case to the named test before fixing it. A test that fails first shows the fix is real.

Tickets are in the private SpectrumNotify-feedback repo. Version numbers point to entries in `CHANGELOG.md`.

| Family | Seen in | Guarded by |
|---|---|---|
| **Screens disagree on a class's time.** One screen read Spectrum's session, another your timetable or your correction. | 0.29 (old time after a correction), 0.31 (class shown twice), SN-H4XVU, SN-E3KP4 | `ClassTimesAgreeTest`: the Timetable, Home and widget, Oli and the AI tools, the alarms and the alerts actually sent must agree |
| **Screens disagree on online or in person, and on the room.** | SN-4GXEY, SN-FWFY6, SN-CYR94, SN-HCTRV, SN-XMK44 | `ClassTimesAgreeTest` venue cases: `Timetable.venueOf` (Timetable) and `Timetable.venueAt` (Home, widget) |
| **Another Occ's class treated as yours.** | SN-J6ACW, and in 0.38.1 its Timetable half: another Occ's session was learned as your class and got "sign your attendance" alerts | `NotificationRulesTest.anotherOccsSessionSendsNothingAndIsNotShown` |
| **Alerts repeat, come late or never come.** The start alert was cancelled, a removed class still alerted, alerts came in quiet hours. | 0.29, 0.30, 0.34 | `NotificationRulesTest` |
| **One bad entry stops everything.** A failing step crashed an alarm or boot before the next alarms were set. | 0.33 (alarms after a restart) | `Guard` around every background entry point; `RobustnessTest` |
| **Bad or old saved data crashes a screen.** | 0.38.1 (broken events list in a settings file) | `RobustnessTest`, `SettingsBackupTest` |
| **Android's org.json reads JSON null as the text "null".** | 0.38.1 (AI replies) | `AiCalendarTest`, `AiToolsTest` |
| **App changes shipped under an old version number.** "Check for update" said "latest". | 0.25, the 0.38.0 review fixes | `tools/release_guard.sh`: fails Build APK on `main`, a warning in Checks |

## Where to look when a ticket comes in

- **Bug tickets from 0.38.1 on** end with "Recent errors": the app's last failures, with the step, the error type
  and the app file and line (`Guard.summary`). An error's text is never sent, because it can hold a login token.
- **One rule per question.** Don't read a class from Spectrum's calendar directly:

  | Question | Ask |
  |---|---|
  | When is the class? | `Alerts.classTimes` |
  | Which classes are on a day? | `Checker.classItems` (Home) or `Timetable.on` (Timetable) |
  | Where is it? | `Timetable.venueAt` and `Timetable.venueOf` |
  | Which links? | `Links.linksForCourse` |

  A new screen that reads `timestart` itself brings the first family back.
