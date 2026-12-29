package ai.impo.minigames

import ai.impo.client.MiniGameRuntime
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Process
import androidx.camera.core.ImageProxy
import androidx.webkit.WebViewFeature
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.TensorFlowLite
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** The bundled Google graph includes its own normalization and pixel/variance decoders. */
internal class GnmModel private constructor(
    private val interpreter: Interpreter,
    private val fit: GnmFit,
) : AutoCloseable {
    private val rgb = buffer(SIDE * SIDE * 3)
    private val positions = buffer(GnmFit.POINTS * 2 * 4)
    private val variances = buffer(GnmFit.POINTS * 4)
    private val inputs = arrayOf<Any>(rgb)
    private val outputs = mapOf<Int, Any>(0 to positions, 1 to variances)
    private val xy = FloatArray(GnmFit.POINTS * 2)
    private val variance = FloatArray(GnmFit.POINTS)
    private val offsets = IntArray(SIDE)

    // CameraX returns unmirrored RGBA. Rotate the centre square into display coordinates.
    // The independent PreviewView mirrors the front camera for the player.
    private fun crop(image: ImageProxy) {
        val plane = image.planes[0]
        val bytes = plane.buffer
        val dx = plane.pixelStride
        val dy = plane.rowStride
        val side = minOf(image.width, image.height)
        val start = bytes.position() + (image.width-side)/2*dx + (image.height-side)/2*dy
        val last = side - 1
        val origin: Int
        val stepX: Int
        val stepY: Int
        when (image.imageInfo.rotationDegrees) {
            0 -> { origin = start; stepX = dx; stepY = dy }
            90 -> { origin = start + last*dy; stepX = -dy; stepY = dx }
            180 -> { origin = start + last*(dx+dy); stepX = -dx; stepY = -dy }
            270 -> { origin = start + last*dx; stepX = dy; stepY = -dx }
            else -> error("orientation")
        }
        for (i in offsets.indices) offsets[i] = (2*i+1)*side/(2*SIDE)
        rgb.clear()
        for (y in offsets) {
            val row = origin + y*stepY
            for (x in offsets) {
                val at = row + x*stepX
                rgb.put(bytes.get(at)).put(bytes.get(at+1)).put(bytes.get(at+2))
            }
        }
        rgb.rewind()
    }

    fun sample(image: ImageProxy): Double? {
        try {
            crop(image)
            positions.clear()
            variances.clear()
            interpreter.runForMultipleInputsOutputs(inputs, outputs)
            positions.rewind()
            variances.rewind()
            positions.asFloatBuffer().get(xy)
            variances.asFloatBuffer().get(variance)
            return fit.sample(xy, variance)
        } finally {
            xy.fill(0f)
            variance.fill(0f)
            wipe(rgb)
            wipe(positions)
            wipe(variances)
        }
    }

    override fun close() {
        fit.clear()
        interpreter.close()
    }

    companion object {
        private const val SIDE = 448
        private const val GRAPH = "minigames/gnm/glr_head_small.tflite"
        private const val BASIS = "minigames/gnm/basis.bin"
        private const val GRAPH_SIZE = 33_359_088L
        private const val BASIS_SIZE = 33 * GnmFit.STRIDE * 4
        private val zeros = ByteArray(8192)

        // Keep a stable profile for the entire feed. No model allocation, permission or camera open at startup.
        fun install(context: Context) {
            val capable = runCatching {
                if (!Process.is64Bit() || "arm64-v8a" !in Build.SUPPORTED_64_BIT_ABIS ||
                    context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != false ||
                    !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT) ||
                    !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
                    !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return@runCatching false
                val cameras = context.getSystemService(CameraManager::class.java) ?: return@runCatching false
                val front = cameras.cameraIdList.any { id ->
                    val info = cameras.getCameraCharacteristics(id)
                    info[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_FRONT &&
                        info[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]
                            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) == true &&
                        info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
                            ?.getOutputSizes(ImageFormat.YUV_420_888)?.any { minOf(it.width, it.height) >= SIDE } == true
                }
                front && context.assets.openFd(GRAPH).use { it.length == GRAPH_SIZE } &&
                    context.assets.open(BASIS).use { it.available() == BASIS_SIZE } &&
                    TensorFlowLite.runtimeVersion().isNotBlank()
            }.getOrDefault(false)
            if (capable) MiniGameRuntime.enableFaceMotion()
        }

        private fun buffer(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        private fun wipe(data: ByteBuffer) {
            data.clear()
            while (data.hasRemaining()) data.put(zeros, 0, minOf(data.remaining(), zeros.size))
        }

        private fun verify(data: ByteBuffer, expected: String) {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(data.duplicate())
            require(digest.digest().joinToString("") { "%02x".format(it) } == expected)
        }

        /** Only on the serial analyzer thread, after consent. Never fall back to another model. */
        fun open(assets: AssetManager, action: String): GnmModel {
            require(action == "tilt" || action == "jaw")
            val basis = ByteBuffer.wrap(assets.open(BASIS).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
            require(basis.remaining() == BASIS_SIZE)
            verify(basis, "e637c26c48933e2276562d53ba225b25bb1857ccb875f1a4e203adf86e2f16b6")
            val graph = assets.openFd(GRAPH).use { asset ->
                require(asset.length == GRAPH_SIZE)
                FileInputStream(asset.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length) }
            }
            verify(graph, "3bc19356b095dd4973e9781c771eb0838787f7dc5c3e1544b56c7670d01cb174")
            val fit = GnmFit(basis, action)
            val interpreter = Interpreter(graph, Interpreter.Options().apply {
                setNumThreads(2)
                setUseXNNPACK(true)
            })
            try {
                interpreter.allocateTensors()
                require(interpreter.inputTensorCount == 1 && interpreter.outputTensorCount == 2)
                val image = interpreter.getInputTensor(0)
                val landmarks = interpreter.getOutputTensor(0)
                val variance = interpreter.getOutputTensor(1)
                require(image.dataType() == DataType.UINT8 && image.shape().contentEquals(intArrayOf(1, SIDE, SIDE, 3)))
                require(landmarks.dataType() == DataType.FLOAT32 && landmarks.shape().contentEquals(intArrayOf(1, GnmFit.POINTS, 2)))
                require(variance.dataType() == DataType.FLOAT32 && variance.shape().contentEquals(intArrayOf(1, GnmFit.POINTS, 1)))
                return GnmModel(interpreter, fit)
            } catch (failure: Throwable) {
                interpreter.close()
                throw failure
            }
        }
    }
}
