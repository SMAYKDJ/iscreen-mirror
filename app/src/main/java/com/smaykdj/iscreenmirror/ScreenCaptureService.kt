package com.smaykdj.iscreenmirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import androidx.core.app.NotificationCompat

/**
 * Foreground service que:
 *  1. Recebe o resultado da permissão de MediaProjection (via Intent).
 *  2. Cria um VirtualDisplay que espelha a tela do aparelho.
 *  3. Alimenta um MediaCodec (encoder H.264) com a Surface do VirtualDisplay.
 *  4. Retira os bytes codificados do encoder e manda para o [StreamSender].
 *
 * O destino (host/porta) vem como extras no Intent que inicia o serviço.
 */
class ScreenCaptureService : Service() {

    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val CHANNEL_ID = "iscreen_mirror_channel"
        private const val NOTIFICATION_ID = 1001

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"

        const val ACTION_STOP = "com.smaykdj.iscreenmirror.STOP"
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private var sender: StreamSender? = null
    @Volatile private var drainThread: Thread? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val resultData: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        val host = intent?.getStringExtra(EXTRA_HOST)
        val port = intent?.getIntExtra(EXTRA_PORT, -1) ?: -1

        if (resultCode == Int.MIN_VALUE || resultData == null || host.isNullOrBlank() || port <= 0) {
            Log.e(TAG, "Parâmetros inválidos para iniciar a captura; parando serviço.")
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification())
        startCapture(resultCode, resultData, host, port)
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .addAction(0, getString(R.string.notification_stop_action), stopPending)
            .setOngoing(true)
            .build()
    }

    private fun startCapture(resultCode: Int, resultData: Intent, host: String, port: Int) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val projection = mpm.getMediaProjection(resultCode, resultData) ?: run {
            Log.e(TAG, "Não foi possível obter MediaProjection.")
            stopSelf()
            return
        }
        mediaProjection = projection

        val metrics = DisplayMetrics()
        val wm = getSystemService(WindowManager::class.java)
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)

        // Reduz um pouco a resolução para manter a taxa de bits controlada.
        val width = (metrics.widthPixels / 1).let { if (it % 2 == 0) it else it - 1 }
        val height = (metrics.heightPixels / 1).let { if (it % 2 == 0) it else it - 1 }
        val density = metrics.densityDpi

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface: Surface = codec.createInputSurface()
        codec.start()
        encoder = codec

        virtualDisplay = projection.createVirtualDisplay(
            "iScreenMirrorCapture",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            inputSurface, null, null
        )

        val streamSender = TcpRawH264Sender(host, port)
        sender = streamSender
        running = true

        drainThread = Thread {
            try {
                streamSender.connect()
            } catch (e: Exception) {
                Log.e(TAG, "Falha ao conectar no destino $host:$port", e)
                running = false
            }
            drainEncoder(codec, streamSender)
        }.also { it.start() }
    }

    private fun drainEncoder(codec: MediaCodec, streamSender: StreamSender) {
        val bufferInfo = MediaCodec.BufferInfo()
        while (running) {
            val outIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, 10_000)
            } catch (e: IllegalStateException) {
                break
            }
            when {
                outIndex >= 0 -> {
                    val outBuffer = codec.getOutputBuffer(outIndex) ?: continue
                    val data = ByteArray(bufferInfo.size)
                    outBuffer.get(data)
                    val isKeyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    streamSender.sendEncodedFrame(data, 0, data.size, isKeyFrame)
                    codec.releaseOutputBuffer(outIndex, false)
                }
                else -> { /* INFO_TRY_AGAIN_LATER ou mudança de formato: ignorar */ }
            }
        }
    }

    private fun stopEverything() {
        running = false
        try {
            drainThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        try {
            encoder?.stop()
            encoder?.release()
        } catch (_: Exception) {
        }
        encoder = null

        virtualDisplay?.release()
        virtualDisplay = null

        mediaProjection?.stop()
        mediaProjection = null

        sender?.close()
        sender = null

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopEverything()
        super.onDestroy()
    }
}
