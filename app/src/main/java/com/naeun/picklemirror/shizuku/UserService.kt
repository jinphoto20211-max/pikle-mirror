package com.naeun.picklemirror.shizuku

import android.app.ActivityOptions
import android.app.Service
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * v0.3.0-poc: Shizuku UserService — 공기계에서 **shell UID 2000** 으로 실행되는 부분.
 *
 * Shizuku 가 앱 APK 의 이 클래스를 shell 프로세스에서 띄우고 [onBind] 로 AIDL 바인더를 넘긴다.
 * 여기서만 할 수 있는 일:
 *  - `DisplayManager.createVirtualDisplay` 로 독립 가상화면(displayId 2, 3, …) 생성/해제
 *    (셸 패키지 이름 `com.android.shell` 컨텍스트로 만들어야 Android 12+/17 의 packageName 검증을 통과한다)
 *  - 가상화면에 앱 실행(`ActivityOptions.setLaunchDisplayId` → `am start --display <id>` 폴백)
 *  - `displayId` 기반 터치/키 주입 (`MotionEvent.setDisplayId` + `InputManager.injectInputEvent` → `input -d <id>` 폴백)
 *  - `screencap -d <displayId>` 로 화면 덤프
 *
 * MediaCodec 인코더는 앱 프로세스에서 만들고, `createInputSurface()` 의 Surface 를 AIDL 로 넘겨
 * 이 서비스가 만든 VirtualDisplay 에 직결한다(zero-copy, 물리 화면을 켜지 않아도 스트리밍 가능).
 */
class UserService : Service() {

    companion object {
        private const val TAG = "PickleMirrorUserService"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val SHELL_UID = 2000
        private const val MAX_SCREENSHOT_BYTES = 700 * 1024
        private const val SCREENSHOT_MAX_WIDTH = 720
    }

    private class Holder(
        val virtualDisplay: VirtualDisplay,
        var surface: Surface?,
        var width: Int,
        var height: Int,
        var dpi: Int
    )

    private val displays = ConcurrentHashMap<Int, Holder>()

    @Volatile
    private var fallbackContext: Context? = null

    private val stub = object : IUserService.Stub() {
        override fun getInfo(): String = infoJson()
        override fun createVirtualDisplay(name: String?, width: Int, height: Int, dpi: Int, surface: Surface?): String =
            createDisplay(name, width, height, dpi, surface)
        override fun resizeVirtualDisplay(displayId: Int, width: Int, height: Int, dpi: Int, surface: Surface?): String =
            attachSurface(displayId, width, height, dpi, surface)
        override fun detachSurface(displayId: Int): String = detachSurfaceInternal(displayId)
        override fun releaseVirtualDisplay(displayId: Int): String = releaseDisplay(displayId)
        override fun launchApp(displayId: Int, packageName: String?): String =
            launchAppInternal(displayId, packageName.orEmpty())
        override fun injectTap(displayId: Int, x: Float, y: Float): String = tap(displayId, x, y)
        override fun injectSwipe(displayId: Int, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int): String =
            swipe(displayId, x1, y1, x2, y2, durationMs)
        override fun injectKey(displayId: Int, keyName: String?): String =
            key(displayId, keyName.orEmpty())
        override fun screenshot(displayId: Int, maxWidth: Int, quality: Int): String =
            screenshotJson(displayId, maxWidth, quality)
    }

    override fun onCreate() {
        super.onCreate()
        fallbackContext = applicationContext ?: this
    }

    override fun onBind(intent: Intent?): IBinder = stub

    override fun onDestroy() {
        for (id in displays.keys.toList()) {
            try {
                releaseDisplay(id)
            } catch (t: Throwable) {
                Log.w(TAG, "release on destroy failed #$id", t)
            }
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------ 컨텍스트 (shell 패키지 이름)

    /**
     * Shizuku user service 에는 system context 가 없으므로 ActivityThread.systemMain() 으로 얻는다.
     * 그대로 쓰면 packageName 이 "android" 라서 DisplayManagerService 가
     * `SecurityException: packageName must match the calling uid` 로 거부한다(Android 12+/17).
     * → 패키지 이름을 com.android.shell (uid 2000 의 실제 패키지) 로 바꾼 ContextWrapper 로 감싼다.
     */
    private fun shellContext(): Context? {
        val base: Context? = try {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as? Context
        } catch (t: Throwable) {
            Log.w(TAG, "systemMain context failed: ${t.javaClass.simpleName}: ${t.message}")
            try {
                val at = Class.forName("android.app.ActivityThread")
                val thread = at.getMethod("currentActivityThread").invoke(null)
                if (thread != null) at.getMethod("getSystemContext").invoke(thread) as? Context else null
            } catch (t2: Throwable) {
                Log.w(TAG, "currentActivityThread context failed: ${t2.javaClass.simpleName}: ${t2.message}")
                fallbackContext
            }
        } ?: fallbackContext
        return base?.let { ShellContext(it) }
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PACKAGE
        override fun getOpPackageName(): String = SHELL_PACKAGE

        override fun getAttributionSource(): AttributionSource {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    return AttributionSource.Builder(Process.myUid())
                        .setPackageName(SHELL_PACKAGE)
                        .build()
                } catch (t: Throwable) {
                    // 기본값으로 폴백
                }
            }
            return super.getAttributionSource()
        }
    }

    /** DisplayManager(Context) 생성자는 hidden 이라 reflection 으로 shell 컨텍스트를 넣어 만든다. */
    private fun createDisplayManager(ctx: Context): DisplayManager {
        return try {
            val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            ctor.isAccessible = true
            ctor.newInstance(ctx) as DisplayManager
        } catch (t: Throwable) {
            Log.w(TAG, "DisplayManager(Context) reflection failed: ${t.javaClass.simpleName}: ${t.message}")
            ctx.getSystemService(DisplayManager::class.java)
        }
    }

    // ------------------------------------------------------------ 정보

    private fun infoJson(): String {
        val obj = JSONObject()
        obj.put("ok", true)
        obj.put("uid", Process.myUid())
        obj.put("sdk", Build.VERSION.SDK_INT)
        obj.put("manufacturer", Build.MANUFACTURER ?: "unknown")
        obj.put("model", Build.MODEL ?: "unknown")
        obj.put("shellUid", SHELL_UID)
        return obj.toString()
    }

    private fun ok(): JSONObject = JSONObject().put("ok", true)

    private fun err(message: String): String = JSONObject().put("ok", false).put("error", message).toString()

    // ------------------------------------------------------------ VirtualDisplay 생성/해제

    private fun createDisplay(nameIn: String?, widthIn: Int, heightIn: Int, dpiIn: Int, surface: Surface?): String {
        val spec = VirtualDisplaySpec.normalize(widthIn, heightIn, dpiIn)
        val name = (nameIn ?: "").ifBlank { "pickle-vd" }
        val ctx = shellContext() ?: return err("시스템 컨텍스트를 얻지 못했어요")
        val dm = try {
            createDisplayManager(ctx)
        } catch (t: Throwable) {
            return err("DisplayManager 를 만들지 못했어요: ${t.javaClass.simpleName}: ${t.message}")
        }

        val attempts = JSONArray()
        var created: VirtualDisplay? = null
        var usedFlags = 0
        for (flags in VirtualDisplaySpec.flagCandidates(Build.VERSION.SDK_INT)) {
            try {
                val vd = dm.createVirtualDisplay(
                    name, spec.width, spec.height, spec.dpi,
                    surface, flags, null, null
                )
                if (vd != null) {
                    created = vd
                    usedFlags = flags
                    break
                }
                attempts.put("flags=0x${Integer.toHexString(flags)}: createVirtualDisplay returned null")
            } catch (t: Throwable) {
                val msg = "flags=0x${Integer.toHexString(flags)}: ${t.javaClass.simpleName}: ${t.message}"
                Log.w(TAG, "createVirtualDisplay failed: $msg")
                attempts.put(msg)
            }
        }
        if (created == null) {
            val obj = JSONObject()
            obj.put("ok", false)
            obj.put("error", "VirtualDisplay 생성 실패 (후보 ${attempts.length()}개 모두 실패): " +
                (attempts.optString(attempts.length() - 1).ifBlank { "원인 불명" }))
            obj.put("attempts", attempts)
            return obj.toString()
        }

        val displayId = try {
            created.display?.displayId ?: -1
        } catch (t: Throwable) {
            -1
        }
        if (displayId <= 0) {
            try {
                created.release()
            } catch (ignored: Throwable) {
            }
            return err("VirtualDisplay 는 만들어졌지만 displayId 를 얻지 못했어요")
        }

        displays[displayId] = Holder(created, surface, spec.width, spec.height, spec.dpi)
        Log.i(TAG, "VirtualDisplay #$displayId created ${spec.width}x${spec.height}@${spec.dpi} flags=0x${Integer.toHexString(usedFlags)}")
        return ok()
            .put("displayId", displayId)
            .put("name", name)
            .put("width", spec.width)
            .put("height", spec.height)
            .put("dpi", spec.dpi)
            .put("flags", usedFlags)
            .put("uid", Process.myUid())
            .put("sdk", Build.VERSION.SDK_INT)
            .toString()
    }

    /** 가상화면 크기를 맞추고 인코더 Surface 를 붙인다. (Stream 시작 시 호출) */
    private fun attachSurface(displayId: Int, width: Int, height: Int, dpiIn: Int, surface: Surface?): String {
        val holder = displays[displayId] ?: return err("가상화면 #$displayId 를 찾지 못했어요")
        return try {
            val spec = VirtualDisplaySpec.normalize(width, height, dpiIn)
            if (spec.width != holder.width || spec.height != holder.height || spec.dpi != holder.dpi) {
                holder.virtualDisplay.resize(spec.width, spec.height, spec.dpi)
                holder.width = spec.width
                holder.height = spec.height
                holder.dpi = spec.dpi
            }
            holder.virtualDisplay.setSurface(surface)
            val old = holder.surface
            holder.surface = surface
            if (old != null && old !== surface) {
                try {
                    old.release()
                } catch (ignored: Throwable) {
                }
            }
            ok()
                .put("displayId", displayId)
                .put("width", holder.width)
                .put("height", holder.height)
                .put("method", "VirtualDisplay.setSurface")
                .toString()
        } catch (t: Throwable) {
            err("surface 연결 실패: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun detachSurfaceInternal(displayId: Int): String {
        val holder = displays[displayId] ?: return ok().put("detached", false).toString()
        return try {
            holder.virtualDisplay.setSurface(null)
            val old = holder.surface
            holder.surface = null
            if (old != null) {
                try {
                    old.release()
                } catch (ignored: Throwable) {
                }
            }
            ok().put("detached", true).put("displayId", displayId).toString()
        } catch (t: Throwable) {
            err("surface 분리 실패: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun releaseDisplay(displayId: Int): String {
        val holder = displays.remove(displayId) ?: return ok().put("released", false).toString()
        try {
            holder.virtualDisplay.release()
        } catch (t: Throwable) {
            Log.w(TAG, "release failed #$displayId", t)
        }
        try {
            holder.surface?.release()
        } catch (ignored: Throwable) {
        }
        holder.surface = null
        return ok().put("released", true).put("displayId", displayId).toString()
    }

    // ------------------------------------------------------------ 앱 실행

    private fun launchAppInternal(displayId: Int, packageName: String): String {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return err("packageName 이 비어 있어요")
        if (!displays.containsKey(displayId)) {
            return err("가상화면 #$displayId 를 찾지 못했어요 — 먼저 가상화면을 만드세요")
        }
        val attempts = JSONArray()
        val ctx = shellContext()

        // 1) ActivityOptions.setLaunchDisplayId (API 26+) + startActivity
        if (ctx != null) {
            try {
                val launch = ctx.packageManager.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    launch.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    )
                    val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
                    ctx.startActivity(launch, options.toBundle())
                    return ok()
                        .put("method", "ActivityOptions.setLaunchDisplayId")
                        .put("displayId", displayId)
                        .put("packageName", pkg)
                        .toString()
                }
                attempts.put("getLaunchIntentForPackage($pkg) == null")
            } catch (t: Throwable) {
                attempts.put("startActivity: ${t.javaClass.simpleName}: ${t.message}")
            }

            // 2) am start --display <id> -n <component>
            val component = try {
                ctx.packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()
            } catch (t: Throwable) {
                null
            }
            if (!component.isNullOrBlank()) {
                val r = tryAmStart("am start --display $displayId -n $component", displayId, pkg, "am start --display -n", attempts)
                if (r != null) return r
            }
        }

        // 3) am start --display <id> -a MAIN -c LAUNCHER -p <pkg>
        tryAmStart(
            "am start --display $displayId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $pkg",
            displayId, pkg, "am start --display", attempts
        )?.let { return it }

        val obj = JSONObject()
        obj.put("ok", false)
        obj.put("error", "앱 실행 실패 ($pkg → display #$displayId): " +
            attempts.optString(attempts.length() - 1).ifBlank { "원인 불명" })
        obj.put("attempts", attempts)
        return obj.toString()
    }

    private fun tryAmStart(
        command: String,
        displayId: Int,
        pkg: String,
        method: String,
        attempts: JSONArray
    ): String? {
        return try {
            val out = runCommand(command)
            if (out.contains("Error", ignoreCase = true) || out.contains("Exception", ignoreCase = true) || out.contains("Error type")) {
                attempts.put("$method: ${out.take(200)}")
                null
            } else {
                ok()
                    .put("method", method)
                    .put("displayId", displayId)
                    .put("packageName", pkg)
                    .put("output", out.take(200))
                    .toString()
            }
        } catch (t: Throwable) {
            attempts.put("$method: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    // ------------------------------------------------------------ 터치 / 키 주입

    private fun buildMotion(displayId: Int, action: Int, x: Float, y: Float, eventTime: Long): MotionEvent? {
        return try {
            val ev = MotionEvent.obtain(eventTime, eventTime, action, x, y, 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            val setter = MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setter.invoke(ev, displayId)
            // setDisplayId 가 실제로 먹었는지 확인 — 실패한 채 주입하면 물리 화면(display 0)을 눌러 버린다.
            val applied = try {
                val getter = MotionEvent::class.java.getMethod("getDisplayId")
                (getter.invoke(ev) as? Int) ?: displayId
            } catch (t: Throwable) {
                displayId
            }
            if (applied != displayId) {
                ev.recycle()
                null
            } else {
                ev
            }
        } catch (t: Throwable) {
            Log.w(TAG, "buildMotion failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    private fun injectInputEvent(event: InputEvent): Boolean {
        return try {
            val cls = Class.forName("android.hardware.input.InputManager")
            val instance = cls.getMethod("getInstance").invoke(null)
            val inject = cls.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            // INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH = 2
            (inject.invoke(instance, event, 2) as? Boolean) ?: false
        } catch (t: Throwable) {
            Log.w(TAG, "injectInputEvent failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    private fun tap(displayId: Int, x: Float, y: Float): String {
        if (!displays.containsKey(displayId)) return err("가상화면 #$displayId 를 찾지 못했어요")
        val downTime = SystemClock.uptimeMillis()
        val down = buildMotion(displayId, MotionEvent.ACTION_DOWN, x, y, downTime)
        val up = buildMotion(displayId, MotionEvent.ACTION_UP, x, y, downTime + 60)
        if (down != null && up != null) {
            val okDown = injectInputEvent(down)
            val okUp = injectInputEvent(up)
            down.recycle()
            up.recycle()
            if (okDown && okUp) {
                return ok().put("method", "injectInputEvent+setDisplayId").put("displayId", displayId)
                    .put("x", x).put("y", y).toString()
            }
        } else {
            down?.recycle()
            up?.recycle()
        }
        return fallbackInput(
            "input -d $displayId tap ${x.toInt()} ${y.toInt()}",
            displayId, "input -d tap", "injectInputEvent 실패"
        )
    }

    private fun swipe(displayId: Int, x1: Float, y1: Float, x2: Float, y2: Float, durationMsIn: Int): String {
        if (!displays.containsKey(displayId)) return err("가상화면 #$displayId 를 찾지 못했어요")
        val duration = durationMsIn.coerceIn(30, 5000)
        val steps = 12
        val downTime = SystemClock.uptimeMillis()
        var allOk = true
        val events = ArrayList<MotionEvent>(steps + 2)
        val down = buildMotion(displayId, MotionEvent.ACTION_DOWN, x1, y1, downTime)
        if (down == null) {
            allOk = false
        } else {
            events.add(down)
            for (i in 1..steps) {
                val f = i.toFloat() / steps
                val x = x1 + (x2 - x1) * f
                val y = y1 + (y2 - y1) * f
                val action = if (i == steps) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                val ev = buildMotion(displayId, action, x, y, downTime + (duration.toLong() * i / steps))
                if (ev == null) {
                    allOk = false
                    break
                }
                events.add(ev)
            }
        }
        if (allOk) {
            for ((i, ev) in events.withIndex()) {
                val ok = injectInputEvent(ev)
                if (!ok) {
                    allOk = false
                    break
                }
                if (i in 1 until events.size - 1) {
                    try {
                        Thread.sleep(8)
                    } catch (ignored: InterruptedException) {
                    }
                }
            }
        }
        for (ev in events) {
            try {
                ev.recycle()
            } catch (ignored: Throwable) {
            }
        }
        if (allOk) {
            return ok().put("method", "injectInputEvent+setDisplayId").put("displayId", displayId).toString()
        }
        return fallbackInput(
            "input -d $displayId swipe ${x1.toInt()} ${y1.toInt()} ${x2.toInt()} ${y2.toInt()} $duration",
            displayId, "input -d swipe", "injectInputEvent 실패"
        )
    }

    private fun key(displayId: Int, keyNameIn: String): String {
        if (!displays.containsKey(displayId)) return err("가상화면 #$displayId 를 찾지 못했어요")
        val name = keyNameIn.trim()
        if (name.isEmpty()) return err("key 이름이 비어 있어요 (back | home | recents)")
        val code = DisplayInput.keyCode(name)
        if (code > 0) {
            val downTime = SystemClock.uptimeMillis()
            val down = buildKey(displayId, KeyEvent.ACTION_DOWN, code, downTime)
            val up = buildKey(displayId, KeyEvent.ACTION_UP, code, downTime + 40)
            if (down != null && up != null) {
                val okDown = injectInputEvent(down)
                val okUp = injectInputEvent(up)
                if (okDown && okUp) {
                    return ok().put("method", "injectInputEvent+setDisplayId").put("displayId", displayId)
                        .put("key", name).put("keyCode", code).toString()
                }
            }
        }
        val eventName = DisplayInput.keyEventName(name)
        return fallbackInput(
            "input -d $displayId keyevent $eventName",
            displayId, "input -d keyevent", "키 주입 실패"
        )
    }

    private fun buildKey(displayId: Int, action: Int, keyCode: Int, eventTime: Long): KeyEvent? {
        return try {
            val ev = KeyEvent(eventTime, eventTime, action, keyCode, 0)
            val setter = KeyEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setter.invoke(ev, displayId)
            ev
        } catch (t: Throwable) {
            Log.w(TAG, "buildKey failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    private fun fallbackInput(command: String, displayId: Int, method: String, primaryError: String): String {
        return try {
            val out = runCommand(command)
            if (out.contains("Error", ignoreCase = true) || out.contains("Exception", ignoreCase = true) ||
                out.contains("Unknown option", ignoreCase = true) || out.contains("usage:", ignoreCase = true)
            ) {
                err("$primaryError · $method 폴백도 실패: ${out.take(200)}")
            } else {
                ok().put("method", method).put("fallback", true).put("displayId", displayId)
                    .put("output", out.take(200)).toString()
            }
        } catch (t: Throwable) {
            err("$primaryError · $method 폴백 실패: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ------------------------------------------------------------ 스크린샷

    private fun screenshotJson(displayId: Int, maxWidthIn: Int, qualityIn: Int): String {
        if (!displays.containsKey(displayId)) return err("가상화면 #$displayId 를 찾지 못했어요")
        return try {
            val proc = ProcessBuilder("/system/bin/screencap", "-d", displayId.toString(), "-p")
                .redirectErrorStream(false)
                .start()
            val png = proc.inputStream.readBytes()
            val exit = proc.waitFor()
            val errText = try {
                proc.errorStream.bufferedReader().use { it.readText() }
            } catch (t: Throwable) {
                ""
            }
            if (exit != 0 || png.isEmpty()) {
                return err("screencap -d $displayId 실패 (exit=$exit): ${errText.trim().take(200)}")
            }
            var bytes = png
            var outW = 0
            var outH = 0
            var mime = "image/png"
            try {
                val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
                if (bmp != null) {
                    val maxW = if (maxWidthIn > 0) maxWidthIn.coerceIn(240, 1440) else SCREENSHOT_MAX_WIDTH
                    val scaled = if (bmp.width > maxW) {
                        val h = (bmp.height.toLong() * maxW / bmp.width).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(bmp, maxW, h, true)
                    } else bmp
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, qualityIn.coerceIn(30, 95), out)
                    bytes = out.toByteArray()
                    outW = scaled.width
                    outH = scaled.height
                    mime = "image/jpeg"
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "screenshot convert failed: ${t.javaClass.simpleName}: ${t.message}")
            }
            if (bytes.size > MAX_SCREENSHOT_BYTES) {
                return err("스크린샷이 너무 커요 (${bytes.size} bytes) — adb shell screencap -d $displayId 사용을 권장해요")
            }
            val obj = ok()
            obj.put("displayId", displayId)
            obj.put("mime", mime)
            if (outW > 0) {
                obj.put("width", outW)
                obj.put("height", outH)
            }
            obj.put("bytes", bytes.size)
            obj.put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            obj.toString()
        } catch (t: Throwable) {
            err("스크린샷 실패: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ------------------------------------------------------------ 셸 명령

    private fun runCommand(command: String): String {
        val proc = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        proc.waitFor()
        return out.trim()
    }
}
