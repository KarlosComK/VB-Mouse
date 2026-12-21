package com.vibecode.mouse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import androidx.core.app.ServiceCompat
import com.topjohnwu.superuser.Shell
import rikka.shizuku.Shizuku
import java.io.File

class OverlayService : Service() {

    /**
     * Small focusable window. With pointer capture it receives the physical mouse
     * deltas, but as it occupies only a few pixels the synthetic events injected
     * for Roblox are delivered to Roblox's window, not to ours.
     */
    private inner class CaptureView(context: Context) : View(context) {

        private var lastEventKey = ""

        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
            if (keyCode == KeyEvent.KEYCODE_ALT_LEFT || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                toggleCamera()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }

        override fun onCapturedPointerEvent(event: MotionEvent): Boolean = handlePointer(event)

        override fun onGenericMotionEvent(event: MotionEvent): Boolean = handlePointer(event)

        private fun handlePointer(event: MotionEvent): Boolean {
            val action = event.actionMasked
            val button = event.actionButton
            val state = event.buttonState
            val axisDx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
            val axisDy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
            // Under pointer capture the relative movement is also exposed via getX/getY.
            val dx = if (axisDx != 0f) axisDx else event.x
            val dy = if (axisDy != 0f) axisDy else event.y

            // Both callbacks may report the same event; deliver it only once.
            val key = "${event.eventTime}:$action:$button:$dx:$dy"
            if (key == lastEventKey) return true
            lastEventKey = key

            when (action) {
                MotionEvent.ACTION_BUTTON_PRESS -> {
                    when (button) {
                        MotionEvent.BUTTON_SECONDARY -> startCameraDrag()
                        MotionEvent.BUTTON_PRIMARY -> performPrimaryClick()
                    }
                }

                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    if (button == MotionEvent.BUTTON_SECONDARY) stopCameraDrag()
                }

                MotionEvent.ACTION_DOWN -> {
                    when {
                        state and MotionEvent.BUTTON_SECONDARY != 0 -> startCameraDrag()
                        state and MotionEvent.BUTTON_PRIMARY != 0 -> performPrimaryClick()
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (state and MotionEvent.BUTTON_SECONDARY != 0) stopCameraDrag()
                }

                MotionEvent.ACTION_MOVE -> {
                    if (dx != 0f || dy != 0f) handleRelativeMove(dx, dy)
                }
            }
            return true
        }
    }

    private lateinit var windowManager: WindowManager
    private var captureView: CaptureView? = null
    private var toggleButton: Button? = null
    private var captureParams: WindowManager.LayoutParams? = null

    private var injector: InjectorClient? = null
    private var shizukuArgs: Shizuku.UserServiceArgs? = null
    private var shizukuConnection: ServiceConnection? = null
    private var binderListener: Shizuku.OnBinderReceivedListener? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private var mode = MODE_SHIZUKU
    private var sensitivity = 1.5f
    private var cameraActive = false
    private var dragging = false
    private var virtualX = 0f
    private var virtualY = 0f
    private var screenW = 0
    private var screenH = 0

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        refreshScreenSize()

        if (!Settings.canDrawOverlays(this)) {
            toast(getString(R.string.overlay_permission_required))
            stopSelf()
            return
        }

        val capture = CaptureView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        val buttonSize = (48 * resources.displayMetrics.density).toInt()
        val button = Button(this).apply {
            text = "◉"
            textSize = 18f
            isAllCaps = false
            setBackgroundResource(R.drawable.bg_toggle)
            setOnClickListener { toggleCamera() }
        }
        val buttonParams = WindowManager.LayoutParams(
            buttonSize, buttonSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 12
            y = 12
        }

        try {
            windowManager.addView(capture, params)
            windowManager.addView(button, buttonParams)
            captureView = capture
            toggleButton = button
            captureParams = params
        } catch (t: Throwable) {
            toast("Overlay failed: ${t.message}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let {
            mode = it.getIntExtra(EXTRA_MODE, MODE_SHIZUKU)
            sensitivity = it.getFloatExtra(EXTRA_SENSITIVITY, 1.5f).coerceIn(0.1f, 5.0f)
        }
        refreshScreenSize()
        startAsForeground()

        when (mode) {
            MODE_ROOT -> connectRootInjector()
            else -> connectShizukuInjector()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun connectShizukuInjector() {
        try {
            if (!Shizuku.pingBinder()) {
                val listener = object : Shizuku.OnBinderReceivedListener {
                    override fun onBinderReceived() {
                        mainHandler.post { bindShizukuService() }
                    }
                }
                binderListener = listener
                Shizuku.addBinderReceivedListenerSticky(listener)
                toast(getString(R.string.waiting_for_shizuku))
            } else {
                bindShizukuService()
            }
        } catch (t: Throwable) {
            toast("Shizuku: ${t.message}")
        }
    }

    private fun bindShizukuService() {
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                toast(getString(R.string.shizuku_permission_required))
                return
            }
            val args = Shizuku.UserServiceArgs(
                ComponentName(this, InputInjectorService::class.java)
            )
                .daemon(false)
                .processNameSuffix("input")
                .debuggable(false)
                .version(BuildConfig.VERSION_CODE)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) return
                    injector = ShizukuInjectorClient(service)
                    toast(getString(R.string.injector_ready))
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    injector = null
                }
            }
            shizukuArgs = args
            shizukuConnection = connection
            Shizuku.bindUserService(args, connection)
        } catch (t: Throwable) {
            toast("Shizuku bind failed: ${t.message}")
        }
    }

    private fun connectRootInjector() {
        Thread({
            try {
                val shell = Shell.getShell()
                if (!shell.isRoot) {
                    mainHandler.post {
                        toast(getString(R.string.root_not_available))
                        stopSelf()
                    }
                    return@Thread
                }

                val apkPath = applicationInfo.sourceDir
                val socketPath = File(cacheDir, "injector.sock").absolutePath
                val killCmd = "pkill -f 'app_process /system/bin com\\.vibecode\\.mouse\\.RootInjectorServer'"
                Shell.cmd(killCmd).exec()
                Shell.cmd(
                    "CLASSPATH=$apkPath app_process /system/bin " +
                        "${RootInjectorServer::class.java.name} $socketPath"
                ).submit()

                val client = RootInjectorClient(socketPath)
                if (client.connect()) {
                    mainHandler.post {
                        injector = client
                        toast(getString(R.string.injector_ready))
                    }
                } else {
                    mainHandler.post {
                        toast(getString(R.string.root_injector_failed))
                        stopSelf()
                    }
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    toast("Root failed: ${t.message}")
                    stopSelf()
                }
            }
        }, "vb-root-connect").start()
    }

    private fun startAsForeground() {
        createChannel()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_stat)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun refreshScreenSize() {
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
    }

    private fun toggleCamera() {
        if (cameraActive) deactivateCamera() else activateCamera()
    }

    private fun activateCamera() {
        val view = captureView ?: return
        val params = captureParams ?: return
        if (cameraActive) return

        // Keep it tiny: a fullscreen capture window would swallow Roblox's mouse.
        // Keep FLAG_NOT_FOCUSABLE so the keyboard (WASD) stays with Roblox.
        params.width = 8
        params.height = 8
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        try {
            windowManager.updateViewLayout(view, params)
        } catch (t: Throwable) {
            toast("Overlay update failed: ${t.message}")
            return
        }

        cameraActive = true
        virtualX = screenW * 0.5f
        virtualY = screenH * 0.5f
        dragging = false

        view.post {
            try {
                // No requestFocus(): taking focus would steal WASD from Roblox.
                view.requestPointerCapture()
                if (!view.hasPointerCapture()) {
                    toast(getString(R.string.pointer_capture_failed))
                }
            } catch (t: Throwable) {
                toast("Pointer capture failed: ${t.message}")
            }
        }
        toast(getString(R.string.camera_locked))
    }

    private fun deactivateCamera() {
        val view = captureView ?: return
        val params = captureParams ?: return
        if (!cameraActive) return

        stopCameraDrag()
        cameraActive = false
        try {
            view.releasePointerCapture()
        } catch (_: Throwable) {
        }
        view.clearFocus()

        params.width = 1
        params.height = 1
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
        toast(getString(R.string.camera_free))
    }

    private fun startCameraDrag() {
        if (!cameraActive || dragging) return
        dragging = true
        // Non-primary buttons use ACTION_BUTTON_PRESS/RELEASE, with the button
        // encoded in the action's high bits (getActionButton()).
        injector?.inject(
            encodeInput(
                MotionEvent.ACTION_BUTTON_PRESS,
                MotionEvent.BUTTON_SECONDARY,
                true,
                MotionEvent.BUTTON_SECONDARY
            ),
            virtualX,
            virtualY
        )
    }

    private fun stopCameraDrag() {
        if (!dragging) return
        dragging = false
        injector?.inject(
            encodeInput(
                MotionEvent.ACTION_BUTTON_RELEASE,
                0,
                true,
                MotionEvent.BUTTON_SECONDARY
            ),
            virtualX,
            virtualY
        )
    }

    private fun handleRelativeMove(dxRaw: Float, dyRaw: Float) {
        if (!cameraActive) return
        val dx = dxRaw * sensitivity
        val dy = dyRaw * sensitivity
        if (dx == 0f && dy == 0f) return

        virtualX += dx
        virtualY += dy

        val margin = 80f
        if (virtualX < margin || virtualX > screenW - margin ||
            virtualY < margin || virtualY > screenH - margin
        ) {
            // End the right-button drag and restart at the centre so the next
            // movement keeps rotating in the same direction instead of hitting
            // the physical screen edge.
            if (dragging) {
                injector?.inject(
                    encodeInput(
                        MotionEvent.ACTION_BUTTON_RELEASE,
                        0,
                        true,
                        MotionEvent.BUTTON_SECONDARY
                    ),
                    virtualX,
                    virtualY
                )
            }
            virtualX = screenW * 0.5f
            virtualY = screenH * 0.5f
            if (dragging) {
                injector?.inject(
                    encodeInput(
                        MotionEvent.ACTION_BUTTON_PRESS,
                        MotionEvent.BUTTON_SECONDARY,
                        true,
                        MotionEvent.BUTTON_SECONDARY
                    ),
                    virtualX,
                    virtualY
                )
            }
        } else if (dragging) {
            injector?.inject(
                encodeInput(MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_SECONDARY, true),
                virtualX,
                virtualY
            )
        }
    }

    private fun performPrimaryClick() {
        if (!cameraActive) return
        val wasDragging = dragging
        if (wasDragging) stopCameraDrag()

        injector?.inject(
            encodeInput(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, true),
            virtualX,
            virtualY
        )
        injector?.inject(
            encodeInput(MotionEvent.ACTION_UP, MotionEvent.BUTTON_PRIMARY, true),
            virtualX,
            virtualY
        )

        if (wasDragging) startCameraDrag()
    }

    private fun toast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        if (cameraActive) deactivateCamera()
        injector?.destroy()
        injector = null

        binderListener?.let { Shizuku.removeBinderReceivedListener(it) }
        binderListener = null
        try {
            val args = shizukuArgs
            val connection = shizukuConnection
            if (args != null && connection != null && Shizuku.pingBinder()) {
                Shizuku.unbindUserService(args, connection, true)
            }
        } catch (_: Throwable) {
        }

        if (mode == MODE_ROOT) {
            try {
                Shell.cmd(
                    "pkill -f 'app_process /system/bin com\\.vibecode\\.mouse\\.RootInjectorServer'"
                ).submit()
            } catch (_: Throwable) {
            }
        }

        captureView?.let { runCatching { windowManager.removeView(it) } }
        toggleButton?.let { runCatching { windowManager.removeView(it) } }
        captureView = null
        toggleButton = null
        super.onDestroy()
    }
}
