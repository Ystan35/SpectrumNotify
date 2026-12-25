package my.spectrum.notify

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The bus.json download asks only for a changed file: it sends the ETag of the last reply it could read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuttleRefreshTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = ctx.getSharedPreferences("shuttle", Context.MODE_PRIVATE)
    private val server = TinyHttp()
    private val asked = ArrayList<String?>()
    private var answer = TinyHttp.Reply("200 OK")

    @Before fun start() {
        // Shuttle is one object for the whole test run: drop the last test's preferences and data
        Shuttle::class.java.getDeclaredField("sp").apply { isAccessible = true }.set(Shuttle, null)
        Shuttle.invalidate()
        Shuttle.setEnabled(ctx, true)
        server.reply("/bus.json") { asked.add(it["if-none-match"]); if (it["if-none-match"] == "\"v1\"") TinyHttp.Reply("304 Not Modified") else answer }
        server.start()
    }

    @After fun stop() {
        server.stop()
        Shuttle.invalidate()
    }

    private fun bus(date: String) = """{"generatedAt": "$date", "places": [{"id": "A", "stop": true}, {"id": "B", "stop": true}],
        "routes": [{"id": "Z", "stops": ["A", "B"], "offsets": [0, 1]}]}"""

    private fun ok(body: String, etag: String? = "\"v1\"") =
        TinyHttp.Reply("200 OK", body.toByteArray(), etag?.let { "ETag: $it\r\n" } ?: "")

    private fun refresh() = Shuttle.refresh(ctx, "http://127.0.0.1:${server.port}/bus.json")

    @Test fun theSecondDownloadSendsTheEtagAndKeepsTheStoredCopyOn304() {
        answer = ok(bus("2999-01-01"))
        refresh()
        val stored = prefs.getString("json", null)
        assertEquals(bus("2999-01-01"), stored)
        refresh()
        assertEquals(listOf(null, "\"v1\""), asked)
        assertEquals(stored, prefs.getString("json", null))
    }

    @Test fun aStoredCopyWinsOnlyWhenItIsNotOlderThanTheAppsOwn() {
        prefs.edit().putString("json", bus("2000-01-01")).commit()
        org.junit.Assert.assertTrue(Shuttle.data(ctx).places.size > 500)
        prefs.edit().putString("json", bus("2999-01-01")).commit()
        Shuttle.invalidate()
        assertEquals("2999-01-01", Shuttle.data(ctx).generatedAt)
    }

    @Test fun anOlderFileThatCanBeReadSavesItsEtagToo() {
        answer = ok(bus("2000-01-01"))
        refresh()
        assertNull(prefs.getString("json", null))
        assertEquals("\"v1\"", prefs.getString("etag", null))
    }

    @Test fun aBrokenOrEmptyFileSavesNoEtag() {
        for (body in listOf("{\"generatedAt\": ", """{"generatedAt": "2999-01-01", "places": [], "routes": []}""")) {
            answer = ok(body)
            refresh()
            assertNull(prefs.getString("etag", null))
        }
        assertEquals(listOf(null, null), asked)
    }

    @Test fun aReplyWithoutAnEtagAsksForTheWholeFileNextTime() {
        prefs.edit().putString("etag", "\"old\"").apply()
        answer = ok(bus("2999-01-01"), etag = null)
        refresh()
        refresh()
        assertEquals(listOf("\"old\"", null), asked)
    }
}
