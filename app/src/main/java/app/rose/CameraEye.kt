package app.rose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Base64
import android.util.Size
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.max

/** "عين" روز: تلتقط صورة من الكاميرا الخلفية وتعيدها Base64 JPEG. */
class CameraEye(private val act: AppCompatActivity) {
    private val bg = Executors.newSingleThreadExecutor()

    suspend fun capture(): String? {
        val provider = suspendCancellableCoroutine<ProcessCameraProvider?> { c ->
            val f = ProcessCameraProvider.getInstance(act)
            f.addListener({ c.resume(try { f.get() } catch (e: Exception) { null }) },
                ContextCompat.getMainExecutor(act))
        } ?: return null
        @Suppress("DEPRECATION")
        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setTargetResolution(Size(1280, 960)).build()
        return try {
            withContext(Dispatchers.Main) {
                provider.unbindAll()
                provider.bindToLifecycle(act, CameraSelector.DEFAULT_BACK_CAMERA, ic)
            }
            delay(900)   // وقت لضبط الإضاءة والتركيز
            suspendCancellableCoroutine<String?> { c ->
                ic.takePicture(bg, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val buf = image.planes[0].buffer
                        val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                        val rot = image.imageInfo.rotationDegrees
                        image.close()
                        c.resume(process(bytes, rot))
                    }
                    override fun onError(e: ImageCaptureException) { c.resume(null) }
                })
            }
        } catch (e: Exception) {
            null
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { provider.unbindAll() }
        }
    }

    private fun process(jpeg: ByteArray, rot: Int): String? {
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
        val scale = 896f / max(bmp.width, bmp.height)
        val m = Matrix().apply { postRotate(rot.toFloat()); if (scale < 1f) postScale(scale, scale) }
        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val o = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, o)
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }
}
