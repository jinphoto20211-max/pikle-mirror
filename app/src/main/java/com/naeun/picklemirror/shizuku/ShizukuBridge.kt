package com.naeun.picklemirror.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArrayList

/**
 * v0.3.0-poc: 앱 프로세스 쪽 Shizuku 연결 관리자.
 *
 * - Shizuku 바인더 수신/종료, 권한 요청 결과, UserService 연결 상태를 추적한다.
 * - 상태가 바뀌면 [listener] 들에게 알린다 (UI 1초 새로고침과 별개로 즉시 반영).
 * - Shizuku 의 실제 API 호출은 모두 try/catch 로 감싸 앱이 죽지 않게 한다.
 */
object ShizukuBridge {

    private const val TAG = "PickleMirrorShizuku"

    /** UserService 코드가 바뀌면 올린다 — Shizuku 가 새 버전으로 서비스를 다시 만든다 */
    const val USER_SERVICE_VERSION = 11

    private const val PERMISSION_REQUEST_CODE = ShizukuStatus.REQUEST_CODE_PERMISSION
    private const val BIND_RETRY_MS = 8000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var initialized = false
    @Volatile
    private var binding = false
    private var boundArgs: Shizuku.UserServiceArgs? = null
    private var bindStartedAt = 0L

    @Volatile
    var installed: Boolean = false
        private set
    @Volatile
    var binderAlive: Boolean = false
        private set
    @Volatile
    var permissionGranted: Boolean = false
        private set
    @Volatile
    var userService: IUserService? = null
        private set
    @Volatile
    var userServiceConnected: Boolean = false
        private set
    @Volatile
    var serviceUid: Int = 0
        private set
    @Volatile
    var shizukuVersion: Int = 0
        private set
    @Volatile
    var lastError: String? = null
        private set

    fun snapshot(): ShizukuStatus.Snapshot = ShizukuStatus.Snapshot(
        installed = installed,
        binderAlive = binderAlive,
        permissionGranted = permissionGranted,
        userServiceConnected = userServiceConnected,
        uid = serviceUid,
        version = shizukuVersion,
        lastError = lastError
    )

    val isReady: Boolean
        get() = ShizukuStatus.isReady(snapshot())

    fun addListener(l: () -> Unit) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyListeners() {
        main.post {
            for (l in listeners) {
                try {
                    l()
                } catch (t: Throwable) {
                    Log.w(TAG, "listener failed", t)
                }
            }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        Log.i(TAG, "Shizuku binder received")
        refresh()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.i(TAG, "Shizuku binder dead")
        binderAlive = false
        permissionGranted = false
        binding = false
        userService = null
        userServiceConnected = false
        serviceUid = 0
        lastError = "Shizuku 서비스가 종료됐어요"
        notifyListeners()
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == PERMISSION_REQUEST_CODE) {
            Log.i(TAG, "Shizuku permission result=$grantResult")
            refresh()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binding = false
            val svc = try {
                IUserService.Stub.asInterface(service)
            } catch (t: Throwable) {
                Log.w(TAG, "asInterface failed", t)
                null
            }
            userService = svc
            userServiceConnected = svc != null
            if (svc == null) {
                lastError = "Shizuku UserService 바인더를 얻지 못했어요"
                notifyListeners()
                return
            }
            try {
                val info = JSONObject(svc.info)
                serviceUid = info.optInt("uid", 0)
                lastError = null
            } catch (t: Throwable) {
                Log.w(TAG, "getInfo failed", t)
                serviceUid = 0
            }
            Log.i(TAG, "UserService connected uid=$serviceUid")
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            userService = null
            userServiceConnected = false
            serviceUid = 0
            notifyListeners()
        }
    }

    /** 앱 시작 시 한 번 호출 — 리스너 등록 + 현재 상태 확인 */
    fun init(context: Context) {
        appContext = context.applicationContext
        if (initialized) {
            refresh()
            return
        }
        initialized = true
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
        } catch (t: Throwable) {
            lastError = "Shizuku 초기화 실패: ${t.javaClass.simpleName}: ${t.message}"
        }
        refresh()
    }

    private fun isInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(ShizukuStatus.MANAGER_PACKAGE, 0)
        true
    } catch (e: Exception) {
        false
    }

    /** 권한·바인더 상태를 다시 읽고, 가능하면 UserService 를 바인딩한다. */
    @Synchronized
    fun refresh() {
        val ctx = appContext
        if (ctx != null) installed = isInstalled(ctx)
        var alive = false
        var granted = false
        var version = 0
        try {
            alive = Shizuku.pingBinder()
            if (alive) {
                version = Shizuku.getVersion()
                granted = if (Shizuku.isPreV11()) true
                else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (t: Throwable) {
            alive = false
            lastError = "Shizuku 상태 확인 실패: ${t.javaClass.simpleName}: ${t.message}"
        }
        binderAlive = alive
        shizukuVersion = version
        permissionGranted = granted
        if (!alive) {
            binding = false
            userService = null
            userServiceConnected = false
            serviceUid = 0
        } else if (granted) {
            ensureBoundLocked()
        }
        notifyListeners()
    }

    /** Shizuku 권한 허용 대화상자를 요청한다. Shizuku 앱이 없거나 바인더가 없으면 false. */
    fun requestPermission(): Boolean {
        refresh()
        if (!binderAlive) return false
        return try {
            if (Shizuku.isPreV11() || Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ensureBound()
                true
            } else {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
                true
            }
        } catch (t: Throwable) {
            lastError = "Shizuku 권한 요청 실패: ${t.javaClass.simpleName}: ${t.message}"
            notifyListeners()
            false
        }
    }

    /** UserService 연결 상태를 다시 확인한다 (연결돼 있지 않으면 바인딩 시도). */
    fun ensureBound() {
        refresh()
    }

    @Synchronized
    private fun ensureBoundLocked() {
        val ctx = appContext ?: return
        if (userServiceConnected) return
        if (binding && SystemClock.elapsedRealtime() - bindStartedAt < BIND_RETRY_MS) return
        binding = false
        val alive = try {
            Shizuku.pingBinder()
        } catch (t: Throwable) {
            false
        }
        val granted = try {
            if (Shizuku.isPreV11()) true
            else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            false
        }
        if (!alive || !granted) return
        try {
            val args = Shizuku.UserServiceArgs(
                ComponentName(ctx.packageName, UserService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("vd")
                .debuggable((ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                .version(USER_SERVICE_VERSION)
            boundArgs = args
            binding = true
            bindStartedAt = SystemClock.elapsedRealtime()
            Shizuku.bindUserService(args, connection)
        } catch (t: Throwable) {
            binding = false
            lastError = "Shizuku UserService 바인딩 실패: ${t.javaClass.simpleName}: ${t.message}"
            notifyListeners()
        }
    }
}
