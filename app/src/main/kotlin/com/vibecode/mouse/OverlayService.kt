package com.vibecode.mouse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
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
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import androidx.core.app.ServiceCompat
import com.topjohnwu.superuser.Shell
import rikka.shizuku.Shizuku
import java.io.File

/**
 * The overlay is now just a discreet toggle button. Mouse handling happens in
 * the privileged process (MouseBridge), which reads evdev and re-injects the
 * mouse with an infinite-wrap right drag — no pointer capture, no focus theft.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var toggleButton: Button? = null

    private var injector: InjectorClient? = null
    private var shizukuArgs: Shizuku.UserServiceArgs? = null
    private var shizukuConnection: ServiceConnection? = null
    private var binderListener: Shizuku.OnBinderReceivedListener? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val buttonWatcher = object : Runnable {
        override fun run() {
            ensureToggleButton()
            mainHandler.postDelayed(this, 2_000L)
        }
    }

    private var mode = MODE_SHIZUKU
    private var sensitivity = 1.5f
    private var cameraActive = false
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

        ensureToggleButton()
        mainHandler.postDelayed(buttonWatcher, 2_000L)
        Diag.write("app: overlay criado")
    }

    /** Re-creates the floating button if the window was removed or the game covered it. */
    private fun ensureToggleButton() {
        if (!Settings.canDrawOverlays(this)) return
        val current = toggleButton
        if (current != null && current.isAttachedToWindow) return
        if (current != null) {
            runCatching { windowManager.removeViewImmediate(current) }
            toggleButton = null
        }

        val buttonSize = (56 * resources.displayMetrics.density).toInt()
        val button = Button(this).apply {
            text = "◉"
            textSize = 20f
            isAllCaps = false
            setBackgroundResource(R.drawable.bg_toggle)
            setOnClickListener { toggleCamera() }
        }
        val params = WindowManager.LayoutParams(
            buttonSize, buttonSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 16
            y = 72
        }

        try {
            windowManager.addView(button, params)
            toggleButton = button
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "Cannot add toggle button: ${t.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let {
            mode = it.getIntExtra(EXTRA_MODE, MODE_SHIZUKU)
            sensitivity = it.getFloatExtra(EXTRA_SENSITIVITY, 1.5f).coerceIn(0.1f, 5.0f)
        }
        refreshScreenSize()
        ensureToggleButton()
        startAsForeground()
        Diag.write("app: servico iniciado modo=$mode sens=$sensitivity")

        when (mode) {
            MODE_ROOT -> connectRootInjector()
            else -> connectShizukuInjector()
        }
        // If Realme UI kills the service while Roblox is loading, let Android recreate it.
        return START_STICKY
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
                    Diag.write("app: Shizuku injector conectado")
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
                        Diag.write("app: Root injector conectado")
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
            .setAutoCancel(false)
            .setPriority(Notification.PRIORITY_MAX)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)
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
                    NotificationManager.IMPORTANCE_HIGH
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
        if (cameraActive) return
        cameraActive = true
        Diag.write("app: camera ativada injector=${injector != null}")
        injector?.inject(CTRL_SCREEN, screenW.toFloat(), screenH.toFloat())
        injector?.inject(CTRL_START, sensitivity, 0f)
        toast(getString(R.string.camera_locked))
    }

    private fun deactivateCamera() {
        if (!cameraActive) return
        cameraActive = false
        injector?.inject(CTRL_STOP, 0f, 0f)
        toast(getString(R.string.camera_free))
    }

    private fun toast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(buttonWatcher)
        deactivateCamera()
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

        toggleButton?.let { runCatching { windowManager.removeView(it) } }
        toggleButton = null
        super.onDestroy()
    }
}
