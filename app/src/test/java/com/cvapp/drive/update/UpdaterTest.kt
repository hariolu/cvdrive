package com.cvapp.drive.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun `versions compare by numbers`() {
        assertTrue(Updater.compareVersions("0.10", "0.9") > 0)
        assertTrue(Updater.compareVersions("v0.5", "0.4") > 0)
        assertTrue(Updater.compareVersions("0.3.1", "0.3") > 0)
        assertEquals(0, Updater.compareVersions("0.5", "0.5.0"))
        assertTrue(Updater.compareVersions("latest", "0.5") < 0)
    }

    private fun release(vararg assets: String) =
        JSONObject("""{"tag_name":"v0.6","body":"Notes\n","assets":[${assets.joinToString()}]}""")

    @Test fun `a release is its first APK`() {
        val r = Updater.parse(release("""{"name":"sums.txt","browser_download_url":"https://x/sums.txt"}""",
            """{"name":"cvdrive-0.6.apk","browser_download_url":"https://x/a.apk","size":12}"""))
        assertEquals(Release("0.6", "Notes", "https://x/a.apk", "cvdrive-0.6.apk", 12), r)
    }

    @Test fun `no APK, a path for a name or plain http is no update`() {
        assertNull(Updater.parse(release()))
        assertNull(Updater.parse(release("""{"name":"../a.apk","browser_download_url":"https://x/a.apk"}""")))
        assertNull(Updater.parse(release("""{"name":"a.apk","browser_download_url":"http://x/a.apk"}""")))
    }

    @Test fun `notes lose git's line breaks and keep lists`() {
        assertEquals("One two.\n\nNew:\n- a b\n- c", Updater.unwrap("One\ntwo.\n\nNew:\n- a\n  b\n- c\n"))
    }
}
