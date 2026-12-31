package mt.marvin.dashcam
import android.content.Intent
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.regex.Pattern

class FolderTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val c = ins.targetContext
    private val d = UiDevice.getInstance(ins)
    private fun sh(s: String) = d.executeShellCommand(s).trim()
    private var n = 0
    private fun shot(s: String) { sh("mkdir -p /data/local/tmp/shots"); sh("screencap -p /data/local/tmp/shots/${n++}_$s.png") }
    private fun tap(p: String): Boolean { val o = d.wait(Until.findObject(By.text(Pattern.compile(p, Pattern.CASE_INSENSITIVE)).enabled(true)), 15000) ?: return false; o.click(); return true }
    private fun openPicker() {
        c.startActivity(Intent(c, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        d.wait(Until.findObject(By.text("Settings")), 20000)
        UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView("Choose folder")
        Thread.sleep(1000); shot("settings")
        assertTrue(tap("Choose folder")); Thread.sleep(5000); shot("picker")
    }
    private fun save(name: String, text: String): android.net.Uri {
        val o = Folder.create(c, name, 1798000000000L)
        c.contentResolver.openOutputStream(o.uri)!!.use { it.write(text.toByteArray()) }
        println("during: " + sh("ls /sdcard/Dashcam /sdcard/Movies/Dashcam"))
        return o.finish()
    }
    @Test fun all() {
        sh("rm -rf /sdcard/Dashcam")
        val a = save("2026_1231_100000_000001F.MP4", "movies")
        assertTrue(sh("ls /sdcard/Movies/Dashcam").contains("000001F.MP4"))
        openPicker(); d.pressBack(); d.pressBack()
        sh("mkdir /sdcard/Dashcam"); assertTrue("found", Folder.found())
        openPicker()
        assertTrue("use", tap("Use this folder")); Thread.sleep(1500); shot("allow")
        assertTrue("allow", tap("Allow")); Thread.sleep(2500); shot("done")
        assertEquals("Internal storage › Dashcam", Folder.label(c))
        sh("sh -c 'echo x > /sdcard/Dashcam/2026_1231_100100_000002F.MP4.part'")
        val b = save("2026_1231_100100_000002F.MP4", "own folder")
        val ls = sh("ls /sdcard/Dashcam"); assertEquals("2026_1231_100100_000002F.MP4", ls)
        assertEquals("own folder", c.contentResolver.openInputStream(b)!!.bufferedReader().readText())
        c.contentResolver.openFileDescriptor(android.net.Uri.parse(b.toString()), "r")!!.close()
        Thread.sleep(3000)
        val seen = sh("content query --uri content://media/external/video/media --projection _data"); assertTrue("gallery: $seen", seen.contains("/Dashcam/2026_1231_100100_000002F.MP4"))
        val o = Folder.create(c, "x.MP4", 0); o.discard(); assertEquals(ls, sh("ls /sdcard/Dashcam"))
        Folder.delete(c, b); assertEquals("", sh("ls /sdcard/Dashcam"))
        Folder.delete(c, a); assertFalse(sh("ls /sdcard/Movies/Dashcam").contains("000001F"))
        sh("rm -rf /sdcard/Dashcam")
        val f = save("2026_1231_100200_000003F.MP4", "fallback"); println("fallback $f")
        assertTrue((sh("ls /sdcard/Movies/Dashcam") + sh("ls /sdcard/Dashcam")).contains("000003F.MP4"))
    }
}
