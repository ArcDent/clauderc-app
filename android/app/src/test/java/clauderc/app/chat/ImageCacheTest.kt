package clauderc.app.chat

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.annotation.GraphicsMode

/** Chat pictures are decoded off the main thread once and reused after that. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ImageCacheTest {
    @get:Rule val compose = createComposeRule()
    @Test fun decodesOnceAndReuses() = runTest(UnconfinedTestDispatcher()) {
        var decodes = 0
        var thread: String? = null
        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
        val cache = ImageCache(background = kotlinx.coroutines.Dispatchers.Default, decode = { decodes++; thread = Thread.currentThread().name; bitmap })
        val main = Thread.currentThread().name
        assertSame(bitmap, cache.load("a") { byteArrayOf(1) })
        assertSame(bitmap, cache.load("a") { byteArrayOf(1) })
        assertEquals(1, decodes)
        assert(thread != main) { "decoded on the calling thread" }
        assertSame(bitmap, cache.peek("a"))
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun chatThumbnailIsSampledToAtMost480() {
        val original = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also { original.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val data = java.util.Base64.getEncoder().encodeToString(bytes)
        var shown: ImageBitmap? = null
        compose.setContent { shown = rememberChatImage(LegacyImageThumb(data)) { bytes } }
        compose.waitUntil(5_000) { shown != null }
        assertTrue(maxOf(shown!!.width, shown!!.height) <= 480)
    }

    @Test fun undecodablePicturesAreNotCached() = runTest(UnconfinedTestDispatcher()) {
        val cache = ImageCache(decode = { null })
        assertNull(cache.load("b") { byteArrayOf(0) })
        assertNull(cache.peek("b"))
    }

    @Test fun rememberChatImageSwitchesBitmapWhenKeyChanges() {
        val red = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }.asImageBitmap()
        val green = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GREEN) }.asImageBitmap()
        val cache = ImageCache(background = UnconfinedTestDispatcher(), decode = { b -> if (b[0] == 1.toByte()) red else green })
        var key by mutableStateOf("a")
        var bytes by mutableStateOf(byteArrayOf(1))
        var shown: ImageBitmap? = null
        compose.setContent { shown = rememberChatImage(key, cache) { bytes } }
        compose.waitForIdle()
        assertSame(red, shown)

        compose.runOnUiThread { key = "b"; bytes = byteArrayOf(2) }
        compose.waitForIdle()
        assertSame("changing key must decode and show B, not keep A", green, shown)
    }
}
