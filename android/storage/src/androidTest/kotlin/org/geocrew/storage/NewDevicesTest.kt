package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Instant
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.sync.NewsKind
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Devices signed in as the user (protocol v1 10.2) are told once each, and only those that came after the phone began to listen.
@RunWith(AndroidJUnit4::class)
class NewDevicesTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "new-devices-test")

    @Before
    fun setUp() {
        dir.deleteRecursively()
        SyncAccounts(dir).put("p", SyncAccount("https://fake", "w1", "me", "t1", background = true))
    }

    private fun device(id: String, minute: Int) = """{"id": "$id", "device": "$id", "created_at": "2026-12-24T05:$minute:00Z"}"""
    private fun hello(last: String?) = """{"type": "hello", "member": "me", "last_device": $last}"""
    private fun added(last: String) = """{"type": "device_added", "via": "transfer_code", "device": $last}"""

    // A new one each time, as after the app was ended: only what is on disk is left.
    private fun heard(m: String, where: String = NewDevices.APP) = NewDevices(dir, where).heard("p", Json.parseToJsonElement(m).jsonObject)?.id

    @Test
    fun eachIsToldOnceAndWhatWasThereBeforeIsNot() {
        assertEquals(listOf(null, null), listOf(heard(hello(device("old", 10))), heard(hello(device("old", 10)))))
        assertEquals(listOf("new", null, null), listOf(heard(added(device("new", 20))), heard(added(device("new", 20))), heard(hello(device("new", 20)))))
        // Signed out again: the one before it is the last once more, and no news.
        assertEquals(null, heard(hello(device("old", 10))))
        assertEquals(null, heard(hello(null)))
        // Missed while the phone was not connected.
        assertEquals("later", heard(hello(device("later", 30))))
        // The notifications tell of them on their own.
        assertEquals(listOf(null, "later"), listOf(heard(hello(device("new", 20)), NewDevices.NOTICES), heard(hello(device("later", 30)), NewDevices.NOTICES)))
    }

    @Test
    fun whatTheUserSaidNothingToIsAskedAgain() {
        // The app was put away before the user read it: a new one each time, as after that.
        fun app() = NewDevices(dir, NewDevices.APP)
        fun open() = app().open("p").let { (devices, codes) -> devices.map { it.id } to codes.map { it.by } }
        heard(hello(null))
        heard(added(device("one", 20)))
        heard(hello(device("two", 30)))
        heard("""{"type": "transfer_code", "by": "lead", "expires_at": "2999-01-01T00:00:00Z"}""")
        heard("""{"type": "transfer_code", "by": "lead", "expires_at": "2020-01-01T00:00:00Z"}""")
        assertEquals(listOf("one", "two") to listOf("lead"), open())
        app().answered("p", app().open("p").first[0])
        assertEquals(listOf("two") to listOf("lead"), open())
        app().answered("p", app().open("p").second.single())
        app().answered("p", app().open("p").first.single())
        assertEquals(emptyList<String>() to emptyList(), open())
        // Told once, it is not told again; and notifications keep nothing.
        assertEquals(null, heard(hello(device("two", 30))))
        heard(added(device("three", 40)), NewDevices.NOTICES)
        assertEquals(emptyList(), NewDevices(dir, NewDevices.NOTICES).open("p").first)
        heard(added(device("three", 40)))
        NewDevices.forget(dir, "p")
        assertEquals(emptyList<String>() to emptyList(), open())
    }

    @Test
    fun theFirstEverIsNews() {
        assertEquals(null, heard(hello(null)))
        assertEquals("first", heard(hello(device("first", 10))))
        // Told of before any hello: it came just now.
        assertEquals("now", heard(added(device("now", 20)), NewDevices.NOTICES))
        // An older server's hello says nothing of devices.
        assertEquals(null, heard("""{"type": "hello", "member": "me"}"""))
    }

    @Test
    fun whatTheUserLetInHereIsNoNews() {
        heard(hello(null))
        heard(hello(null), NewDevices.NOTICES)
        NewDevices.known(dir, "p", Instant.parse("2026-12-24T05:15:00Z"))
        assertEquals(listOf(null, null), listOf(NewDevices.APP, NewDevices.NOTICES).map { heard(hello(device("browser", 15)), it) })
        assertEquals("other", heard(added(device("other", 16))))
    }

    @Test
    fun notificationsTellOfDevicesAndCodes() {
        val listener = TeamNews(dir) { _, _ -> error("nothing is asked for this") }.of("p")
        fun told(m: String) = listener.heard(Json.parseToJsonElement(m).jsonObject).map { it as NewsStep.Tell }.map { it.news.kind to it.news.text }
        assertEquals(emptyList(), told(hello(device("old", 10))))
        assertEquals(listOf(NewsKind.DEVICE to "new"), told(added(device("new", 20))))
        assertEquals(emptyList(), told(hello(device("new", 20))))
        assertEquals(listOf(NewsKind.CODE to ""), told("""{"type": "transfer_code", "by": "me", "expires_at": "2026-12-24T05:30:00Z"}"""))
    }
}
