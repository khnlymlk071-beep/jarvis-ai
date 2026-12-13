package com.aiassistant.device.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class CameraTool(private val context: Context) {

    fun openCameraApp(videoMode: Boolean): JSONObject {
        val action = if (videoMode) {
            MediaStore.ACTION_VIDEO_CAPTURE
        } else {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        }
        val intent = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return JSONObject().put("status", "camera_opened").put("videoMode", videoMode)
    }

    @SuppressLint("MissingPermission")
    suspend fun capturePhotoBase64(useFrontCamera: Boolean): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (useFrontCamera) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val cameraId = camManager.cameraIdList.firstOrNull { id ->
            camManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
        } ?: camManager.cameraIdList.firstOrNull() ?: return null

        val thread = HandlerThread("JarvisCameraThread").apply { start() }
        val handler = Handler(thread.looper)
        val resultDeferred = CompletableDeferred<String?>()
        val reader = ImageReader.newInstance(1280, 720, ImageFormat.JPEG, 2)
        var openedDevice: CameraDevice? = null

        reader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val buf = image.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val stream = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, stream)
                bmp.recycle()
                resultDeferred.complete(Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP))
            } catch (e: Exception) {
                resultDeferred.complete(null)
            } finally {
                image.close()
            }
        }, handler)

        camManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                openedDevice = camera
                try {
                    @Suppress("DEPRECATION")
                    camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            try {
                                val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                    addTarget(reader.surface)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                }
                                session.capture(req.build(), null, handler)
                            } catch (e: Exception) {
                                resultDeferred.complete(null)
                            }
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            resultDeferred.complete(null)
                        }
                    }, handler)
                } catch (e: Exception) {
                    resultDeferred.complete(null)
                }
            }
            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                resultDeferred.complete(null)
            }
            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                resultDeferred.complete(null)
            }
        }, handler)

        return try {
            withTimeoutOrNull(10_000L) { resultDeferred.await() }
        } finally {
            openedDevice?.close()
            reader.close()
            thread.quitSafely()
        }
    }
}
