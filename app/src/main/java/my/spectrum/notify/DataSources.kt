package my.spectrum.notify

import android.content.Context

/**
 * Every data source the app uses: the one list behind Settings → Data resources. A new web address in the app needs a
 * row here ([DataSource.hosts]), or DataSourcesTest fails.
 */
enum class DataGroup(val title: String, val icon: Int) {
    UNIVERSITY("Your university", R.drawable.lk_school),
    MAPS("Maps and places", R.drawable.lk_map),
    TRANSPORT("Transport", R.drawable.lk_bus),
    WEATHER("Weather", R.drawable.lk_cloud),
    PHONE("On your phone", R.drawable.lk_home),
    OPTIONAL("Optional services", R.drawable.lk_link),
    BUILT_IN("Built into the app", R.drawable.ic_settings),
}

enum class DataTag(val words: String) { STAYS("Stays on phone"), DOWNLOAD("Download only"), SENDS("Sends data") }

class DataSource(
    val group: DataGroup,
    val name: String,
    /** One line on what it is for. */
    val line: String,
    val tag: DataTag,
    /** What is sent and when. */
    val sent: String,
    val licence: String,
    /** A credit the page shows in full, under the row. */
    val credit: String = "",
    /** The provider's own page, for "Open source"; "" = none. Never shown as text. */
    val url: String = "",
    /** Web hosts the app's code names for this source. */
    val hosts: List<String> = emptyList(),
    /** More about it in the details, as a list. */
    val points: List<String> = emptyList(),
    /** The date of the copy in use, where there is one. */
    val date: ((Context) -> String)? = null,
)

object DataSources {
    const val NOT_OFFICIAL = "SpectrumNotify is not an official UM app."
    const val UM_CREDIT = "Data from Universiti Malaya, fetched only for your own use. Not for outside use, changing or selling. " +
        "It stays on your phone, and leaves the app only to the AI helper, within the limits below."
    private const val OSM = "© OpenStreetMap contributors"
    private const val PRASARANA = "Prasarana, via data.gov.my"

    private val busDate: (Context) -> String = { Shuttle.data(it).generatedAt }

    /** What the AI helper may be sent and do (Ai.kt, AiTools.kt, Assistant.aiFallback): change these together. */
    private val AI_LIMITS = listOf(
        "Off until you add your own key. The key goes only to the provider you set, over https, with no redirects. Changing the provider's address needs the key typed again.",
        "Used when Oli's on-device answer doesn't fit your question, when you tap Ask AI again, and when you reply to an AI answer. Saving or checking the key sends a short test message.",
        "Sent: your question, today's date, and up to six recent chat messages, yours and Oli's, with anything they mention (such as classes or attendance). Links in earlier messages and attendance links are taken out first.",
        "Also sent: the answers to the read-only lookups the AI asks for: your reminders, to-do list, Spectrum deadlines, classes, next class, shuttle and train trips (places you name, and stop names, which can include your saved home stop), weather at UM, names and dates of course files and pages, and the academic calendar.",
        "The lookups do not include your Spectrum sign-in, attendance records, file contents or your location.",
        "Each lookup answer is cut at 2,000 characters and each earlier message at 1,500. At most 4 rounds per question, and no new round after 30 seconds.",
        "The AI can't change anything: reminders, alarms, calendar entries, to-do items and ticking things off are only proposals, and nothing happens until you tap Yes.",
        "Its replies are labelled \"AI answer, not from your app data\".",
    )

    val all: List<DataSource> = listOf(
        DataSource(
            DataGroup.UNIVERSITY, "UM Spectrum", "Sign-in, courses, materials, announcements, marks, attendance and handing in.", DataTag.SENDS,
            "Your sign-in goes to your Spectrum site with each request, also in the background checks. A file is sent when you hand it in. " +
                "Attendance is signed when you tap, or by itself only for a course where you turned on \"Sign by itself when class starts\", after a reminder was shown.",
            "UM data", UM_CREDIT, "https://spectrum.um.edu.my/", listOf("spectrum.um.edu.my"),
        ),
        DataSource(
            DataGroup.UNIVERSITY, "UM timetable (TimeEdit)", "The class list you pick your classes from.", DataTag.DOWNLOAD,
            "A copy is built into the app, and a newer one is downloaded from the app's GitHub during the background checks. The app does not contact TimeEdit.",
            "UM data", UM_CREDIT, "https://cloud.timeedit.net/my_um/web/students/", listOf("cloud.timeedit.net"),
            date = { Catalog.load(it); "${Catalog.semester}, made ${Catalog.generatedAt}" },
        ),
        DataSource(
            DataGroup.UNIVERSITY, "UM academic calendar", "Teaching weeks, breaks and exam dates.", DataTag.STAYS,
            "Built into the app (bachelor calendar); your corrections stay on the phone.",
            "UM data", UM_CREDIT,
            "https://aasd.um.edu.my/website_doc/academic-calendar/2026/Attachment%20D%20Academic%20Calendar%20Bachelor%20Degree%202026-2027%20Academic%20Session_July%202026.pdf",
            listOf("aasd.um.edu.my"), date = { "Senate-amended 22 Jul 2026" },
        ),
        DataSource(
            DataGroup.UNIVERSITY, "UM shuttle", "Shuttle times and stops.", DataTag.DOWNLOAD,
            "Times are from the JPPHB schedule (Oct 2024) and stops from the UM shuttle app. A newer copy is downloaded from the app's GitHub while the shuttle is switched on.",
            "UM / JPPHB data", UM_CREDIT, "https://jpphb.um.edu.my/transport", listOf("jpphb.um.edu.my"), date = busDate,
        ),

        DataSource(
            DataGroup.MAPS, "Map (OpenStreetMap)", "The map you see.", DataTag.SENDS,
            "Pictures of the area you look at are fetched from OpenStreetMap, so it can tell which area that is.",
            "Open Database License (ODbL); OpenStreetMap tile usage policy", OSM, "https://www.openstreetmap.org/copyright",
            listOf("www.openstreetmap.org", "tile.openstreetmap.org"),
        ),
        DataSource(
            DataGroup.MAPS, "Place search (Photon by komoot)", "Finds places for Where to?", DataTag.SENDS,
            "The words you type in Where to? (3 letters or more, after a short pause) are sent to komoot's Photon, with no name or sign-in.",
            "OpenStreetMap data, ODbL; a free public server with fair-use limits", OSM, "https://photon.komoot.io/", listOf("photon.komoot.io"),
        ),
        DataSource(
            DataGroup.MAPS, "Wikipedia", "Photo and short description of a place.", DataTag.SENDS,
            "When you open a place found by the search, its name is sent to Wikipedia, and its map point if no article of that name is near. The photo comes from Wikimedia.",
            "Text CC BY-SA 4.0; each photo has its own author and licence", "Text from Wikipedia, CC BY-SA 4.0. Each photo has its own author and licence.",
            "https://en.wikipedia.org/", listOf("en.wikipedia.org", "upload.wikimedia.org"),
        ),
        DataSource(
            DataGroup.MAPS, "Route lines and walking paths", "Bus lines on the map and walking directions.", DataTag.STAYS,
            "Built into the app: bus road lines made with OSRM, and walking paths around UM. Walking routes are worked out on the phone.",
            "Open Database License (ODbL)", OSM, "https://www.openstreetmap.org/copyright",
        ),
        DataSource(
            DataGroup.MAPS, "Your phone's place search", "Saving your places, and when OpenStreetMap finds nothing.", DataTag.SENDS,
            "The words you type go to the phone's own place search, which may go online.",
            "The phone maker's service and terms",
        ),
        DataSource(
            DataGroup.MAPS, "Google Maps", "Directions, and places you share to the app.", DataTag.SENDS,
            "Only when you tap or share. Directions send the start (which can be your location) and the destination. " +
                "A short Google Maps link you share to the app is opened on Google's servers to read where it is.",
            "Google's terms", url = "https://maps.google.com/", hosts = listOf("maps.google.com", "www.google.com", "maps.app.goo.gl"),
        ),

        DataSource(
            DataGroup.TRANSPORT, "Rapid KL buses and trains", "Routes, stations and timetables.", DataTag.DOWNLOAD,
            "Built into the app with the shuttle data, and updated with it.",
            "CC BY 4.0", PRASARANA, "https://data.gov.my/", listOf("data.gov.my"), date = busDate,
        ),
        DataSource(
            DataGroup.TRANSPORT, "Live Rapid KL buses", "Where the buses are now.", DataTag.DOWNLOAD,
            "While the Shuttle screen or a trip is open, the app fetches the positions of all buses again and again. Nothing about you or your route is sent.",
            "CC BY 4.0", PRASARANA, "https://data.gov.my/", listOf("api.data.gov.my"),
        ),
        DataSource(
            DataGroup.TRANSPORT, "Train changes", "Which stations connect, and the walk between them.", DataTag.STAYS,
            "Built into the app, from the Klang Valley Integrated Transit Map (APAD / Rapid KL). Walking minutes are estimates.",
            "APAD / Rapid KL map", date = { "Read 16 Dec 2026" },
        ),

        DataSource(
            DataGroup.WEATHER, "Open-Meteo", "Rain forecast for UM.", DataTag.DOWNLOAD,
            "Fetched at most every 2 hours. The request asks for UM's location, never yours.",
            "CC BY 4.0", "Forecast by Open-Meteo (CC BY 4.0). A forecast, not a promise: it can be wrong.",
            "https://open-meteo.com/", listOf("open-meteo.com", "api.open-meteo.com"),
        ),

        DataSource(
            DataGroup.PHONE, "Oli on this phone", "Oli's own answers.", DataTag.STAYS,
            "A small model built into the app reads your question and answers from what the app has saved.",
            "Part of the app",
        ),
        DataSource(
            DataGroup.PHONE, "Lecturers' announcements", "Class changes and tests your lecturer wrote about.", DataTag.STAYS,
            "Read on the phone, from the announcements fetched from Spectrum. Nothing changes without a tap.",
            "UM data",
        ),
        DataSource(
            DataGroup.PHONE, "Your location", "Nearby stops, trips and walking directions.", DataTag.SENDS,
            "Used on the phone when you allow it. It can leave the phone when you open Google Maps or Grab from your location, " +
                "and the map fetches the area around where you are looking.",
            "Android permission",
        ),
        DataSource(
            DataGroup.PHONE, "Phone calendar", "Showing your events, and copying yours into it.", DataTag.STAYS,
            "Read only when you switch on showing it. Your own events are copied into it only if you switch on sync or add one. " +
                "The app sends neither anywhere; your calendar account may sync the copies.",
            "Android permission",
        ),
        DataSource(
            DataGroup.PHONE, "Widgets and files", "Home screen widgets, course files and files you hand in.", DataTag.STAYS,
            "Widgets show what the app has saved. A file you open or share goes to the app you pick. Files you hand in are also kept in Documents/sn doc.",
            "Part of the app",
        ),

        DataSource(
            DataGroup.OPTIONAL, "AI helper (your own key)", "Oli's AI answers.", DataTag.SENDS,
            "Your question and the looked-up answers go to the provider you chose, within the limits below.",
            "Your provider's terms", hosts = listOf("api.openai.com", "generativelanguage.googleapis.com"), points = AI_LIMITS,
        ),
        DataSource(
            DataGroup.OPTIONAL, "Speech to text", "Talking to Oli.", DataTag.SENDS,
            "Your phone's speech service turns speech into text, on the phone when it can; it may use the internet. Oli only gets the text.",
            "The speech service's terms",
        ),
        DataSource(
            DataGroup.OPTIONAL, "Read aloud", "Oli reads answers and walking directions.", DataTag.SENDS,
            "With the phone voice, the app picks an offline voice when there is one; an online voice may get the text. " +
                "With the AI voice, the text read out is sent to your AI provider.",
            "Your phone's or your provider's terms",
        ),
        DataSource(
            DataGroup.OPTIONAL, "Scan to PDF (Google)", "Scanning pages for an assignment.", DataTag.SENDS,
            "Google's scanner runs in Google Play services on your phone. Google's scanner code may send Google technical figures about its use.",
            "Google's ML Kit terms",
        ),
        DataSource(
            DataGroup.OPTIONAL, "Grab and Bolt", "Booking a ride from a train trip.", DataTag.SENDS,
            "Only when you tap. The destination goes to the app you open; Grab also gets where your phone last was, if known.",
            "Grab's and Bolt's terms",
        ),
        DataSource(
            DataGroup.OPTIONAL, "Links you open", "UM pages, class meetings, lecturers' links, Spotify and the Play Store.", DataTag.SENDS,
            "Opened only when you tap, in the browser or their own app, which then talks to that site. A Spotify link carries a ready-made search.",
            "Each site's own terms",
            hosts = listOf("spectrumexam.um.edu.my", "epay.um.edu.my", "mysis.um.edu.my", "starecs.um.edu.my", "maya.um.edu.my",
                "teams.microsoft.com", "open.spotify.com", "play.google.com"),
        ),
        DataSource(
            DataGroup.OPTIONAL, "Feedback", "Your tickets to the developer.", DataTag.SENDS,
            "When you tap Send: your message, photos you add, app and phone details, an install number, and for a bug the app's recent error places. " +
                "A ticket that could not be sent is tried again by the background checks, which also ask for news on your tickets.",
            "Google Apps Script, into a private list", url = "https://developers.google.com/apps-script",
            hosts = listOf("developers.google.com", "script.google.com"),
        ),

        DataSource(
            DataGroup.BUILT_IN, "App updates (GitHub)", "New version notice and download.", DataTag.DOWNLOAD,
            "The background checks ask GitHub for the newest version number. The new app is downloaded in your browser.",
            "GitHub's terms", url = "https://github.com/Ystan35/SpectrumNotify", hosts = listOf("github.com", "raw.githubusercontent.com"),
        ),
        DataSource(
            DataGroup.BUILT_IN, "Open-source licences", "Fonts and libraries in the app.", DataTag.STAYS,
            "Built into the app.", "Listed below",
            points = listOf(
                "Atkinson Hyperlegible Next (font): SIL Open Font License 1.1",
                "AndroidX (WorkManager, Browser, Security): Apache License 2.0",
                "Kotlin and kotlinx.coroutines: Apache License 2.0",
                "Google Tink: Apache License 2.0",
                "Protocol Buffers (inside Tink): BSD 3-Clause License",
                "osmdroid: Apache License 2.0",
                "TensorFlow Lite: Apache License 2.0",
                "Apache POI: Apache License 2.0",
                "Apache Commons Codec, Collections, IO and Math: Apache License 2.0",
                "Apache Log4j API: Apache License 2.0",
                "SparseBitSet: Apache License 2.0",
                "Google Play services document scanner (ML Kit): Google's own terms, not open source",
                "SpectrumNotify itself: MIT License",
            ),
        ),
    )
}
