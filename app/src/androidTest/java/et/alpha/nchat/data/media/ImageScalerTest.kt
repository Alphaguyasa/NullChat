package et.alpha.nchat.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageScalerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "image-scaler-test")
    private val scaler = ImageScaler(context)

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun aMirroredSidewaysPhotoArrivesUpright() {
        // Stored 200 x 100 with a red left half. Orientation 5 swaps the axes:
        // upright it is 100 x 200 with the red half on top.
        val stored = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            Canvas(this).drawRect(0f, 0f, 100f, 100f, Paint().apply { color = Color.RED })
        }
        save(stored, Bitmap.CompressFormat.JPEG)
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_TRANSPOSE.toString())
            saveAttributes()
        }

        val sent = scaled()

        assertEquals(100 to 200, sent.width to sent.height)
        assertTrue("top is red", Color.red(sent.getPixel(50, 30)) > 180)
        assertTrue("bottom is blue", Color.blue(sent.getPixel(50, 170)) > 180)
    }

    @Test
    fun aTransparentBackgroundTurnsWhiteNotBlack() {
        val drawing = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawRect(90f, 0f, 110f, 200f, Paint().apply { color = Color.BLACK })
        }
        save(drawing, Bitmap.CompressFormat.PNG)

        val sent = scaled()

        assertTrue("background is light", Color.green(sent.getPixel(30, 100)) > 220)
        assertTrue("the line is dark", Color.green(sent.getPixel(100, 100)) < 60)
    }

    private fun save(bitmap: Bitmap, format: Bitmap.CompressFormat) {
        file.outputStream().use { bitmap.compress(format, 95, it) }
    }

    private fun scaled(): Bitmap {
        val image = checkNotNull(runBlocking { scaler.scale(Uri.fromFile(file)) })
        return BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size)
    }
}
