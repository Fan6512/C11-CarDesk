package com.cardesk.launcher.vehicle.signal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PrivilegeStreamTest {
    private val id = "0123456789abcdef"
    private val identity = """"protocol":"c11-link/1","epoch":"abc","clientId":"$id""""
    private val lease = """{"success":true,$identity,"sessionToken":"$id$id","renewAfterMs":15000,"leaseTtlMs":60000,"streamUrl":"http://example.invalid/"}"""
    private val hello = """data: {"type":"hello",$identity,"latestSeq":8}"""
    private var frames = ""
    private var status = 200
    private var now = 0L
    private val calls = mutableListOf<Request>()
    private val stream = PrivilegeStream({ Request(it).also(calls::add) }, { now })

    private inner class Request(url: URL) : HttpURLConnection(url) {
        val body = ByteArrayOutputStream()
        var closed = false
        override fun getOutputStream() = body
        override fun getInputStream() = (if (requestMethod == "GET") frames else lease).byteInputStream()
        override fun getResponseCode() = status
        override fun getContentType() = "text/event-stream; charset=utf-8"
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun connect() = Unit
    }

    @Test fun foregroundRenewsAndFiltersUntilDisconnect() {
        frames = """
            $hello

            : ping

            data: {"type":"event","seq":8,"topic":"signal.gear"}
            data: {"type":"event","seq":10,"topic":"signal.turn"}
            data: {"type":"event","seq":10,"topic":"signal.turn"}
            data: {"type":"event","seq":11,"topic":"signal.gear"}
            data: {"type":"event","seq":12,"topic":"signal.lock"}
            data: {"type":"invoke"}
            data: {"type":"telemetry","topic":"telemetry.vehicle","data":{"speed":25}}
            data: {"type":"telemetry","topic":"telemetry.vehicle","data":{"speed":25}}
            data: {"type":"telemetry","topic":"telemetry.vehicle","data":{"speed":25,"steeringAngle":2}}
        """.trimIndent() + "\n"
        var hints = 0
        val error = runCatching {
            stream.listen("desk", { true }) { hints++; now = 16000 }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(5, hints)
        assertEquals(listOf("register","stream","register","unregister"), calls.map { it.url.path.substringAfterLast('/') })
        assertTrue(calls.all { it.closed && !it.instanceFollowRedirects && it.url.host == "127.0.0.1" && it.url.port == 8092 })
        val first = JSONObject(calls.first().body.toString())
        assertEquals("desk.display", first.getString("appId"))
        assertEquals(3, first.getJSONArray("subscriptions").length())
        assertFalse(first.has("callbacks"))
        for (call in calls.takeLast(2)) {
            val body = JSONObject(call.body.toString())
            assertEquals(id, body.getString("clientId"))
            assertEquals(id + id, body.getString("sessionToken"))
        }
    }

    @Test fun backgroundSkipsRegistrationAndEndsActiveSession() {
        var visible = false
        stream.listen("desk", { visible }) { fail() }
        assertTrue(calls.isEmpty())
        visible = true
        frames = "$hello\n\ndata: {\"type\":\"event\",\"topic\":\"signal.turn\",\"seq\":10}\n"
        var hints = 0
        stream.listen("desk", { visible }) { hints++; visible = false }
        assertEquals(1, hints)
        assertEquals("/api/link/unregister", calls.last().url.path)
    }

    @Test fun wrongEpochAndRejectedRegistrationNeverRefresh() {
        frames = hello.replace("abc", "other") + "\n"
        assertTrue(runCatching { stream.listen("desk", { true }) { fail() } }.exceptionOrNull() is IllegalStateException)
        assertEquals("/api/link/unregister", calls.last().url.path)
        calls.clear()
        status = 401
        assertTrue(runCatching { stream.listen("desk", { true }) { fail() } }.exceptionOrNull() is IllegalStateException)
        assertEquals("/api/link/register", calls.single().url.path)
    }
}
