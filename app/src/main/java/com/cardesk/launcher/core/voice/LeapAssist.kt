package com.cardesk.launcher.core.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 内置语音助手（P4）：直接绑车机的**讯飞识别服务**，拿识别原文。
 *
 * ## 为什么这条路值得做
 *
 * 广播那条路只在「车机愿意发」时才有内容，而且经常只剩半句；
 * 识别服务是**真正产出结果的地方** —— 绑上它、注册回调、让它开麦，
 * 原文就是我们自己的了。麦克风由原车服务持有，我们不申请 `RECORD_AUDIO`、
 * 不抢麦、不改变原车的语音链路（原版 `Speech` 就是这么干的）。
 *
 * ## AIDL 口径（逆向 `Speech`）
 *
 * 服务：
 *
 * ```
 * package: com.leapmotor.leapmotoriflyspeechservice
 * action : com.leapmotor.speechtotext.service.action
 * service: com.leapmotor.speechtotext.service.SpeechToTextService
 * desc   : com.leapmotor.speechtotext.ISpeechToTextService
 * ```
 *
 * 调用（`Parcel` 先 `writeInterfaceToken(desc)`，再 `IBinder.transact(code, …)`）：
 *
 * | code | 参数 | 含义 |
 * |---|---|---|
 * | 3 | writeString(包名) + writeStrongBinder(回调) | 注册结果回调 |
 * | 1 | writeString(包名) | 开始识别 |
 * | 4 | writeString(包名) + writeStrongBinder(回调) | 释放 |
 *
 * 回调（本地 Binder，由服务端调用）：
 *
 * ```
 * descriptor: com.leapmotor.speechtotext.ISpeechTextResult
 * onTransact code 1: enforceInterface → readString(状态) → readString(原文)
 * ```
 *
 * ## 失败很正常
 *
 * ROM 完全可能不让第三方绑（selinux 或 `exported=false`）。失败就只记日志，
 * **不重试**（避免每 5 秒一次 bind 把系统服务打烦），设置页那行会显示原因。
 */
object LeapAssist {

    const val PKG = "com.leapmotor.leapmotoriflyspeechservice"
    const val ACT = "com.leapmotor.speechtotext.service.action"
    const val SVC = "com.leapmotor.speechtotext.service.SpeechToTextService"
    const val DESC = "com.leapmotor.speechtotext.ISpeechToTextService"
    const val CB_DESC = "com.leapmotor.speechtotext.ISpeechTextResult"

    /** 一次识别最多等多久（毫秒）。 */
    private const val TIMEOUT_MS = 15_000L

    private var binder: IBinder? = null

    private var binding = false

    @Volatile
    private var app: Context? = null

    @Volatile
    var state: String = "未连接"
        private set

    @Volatile
    var lastText: String = ""
        private set

    private var connection: ServiceConnection? = null

    private val callback: IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != 1) return super.onTransact(code, data, reply, flags)
            return runCatching {
                data.enforceInterface(CB_DESC)
                data.readString()          // 状态 / 会话号，不用
                val text = data.readString().orEmpty()
                reply?.writeNoException()
                if (text.isNotEmpty()) {
                    lastText = text
                    val ctx = app
                    Logx.i(LogTags.KEYS, "语音助手：识别结果", "text" to text)
                    if (ctx != null) VoiceRuntime.handle(ctx, text, "助手")
                }
                true
            }.getOrElse {
                Logx.w(LogTags.KEYS, "语音助手：回调解析失败", it)
                true
            }
        }
    }

    /**
     * 叫起一次识别。
     *
     * @param source 谁叫的（日志用）
     * @return false = 车机上没有这个服务（或者绑不上）
     */
    fun start(context: Context, source: String): Boolean {
        val ctx = context.applicationContext ?: context
        app = ctx
        val prefs = Prefs(ctx)
        if (!prefs.leapAssistOn) {
            state = "开关未开"
            return false
        }
        val installed = runCatching {
            ctx.packageManager.getPackageInfo(PKG, 0) != null
        }.getOrDefault(false)
        if (!installed) {
            state = "车机上没有 $PKG"
            Logx.w(LogTags.KEYS, "语音助手：没有识别服务", "pkg" to PKG)
            return false
        }
        if (binder != null) {
            begin(ctx, source)
            return true
        }
        if (binding) return true
        binding = true
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binding = false
                binder = service
                if (service == null) {
                    state = "绑定成功但没拿到 binder"
                    return
                }
                state = "已连接"
                Logx.i(LogTags.KEYS, "语音助手：服务已连接", "source" to source)
                begin(ctx, source)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binder = null
                state = "服务断开"
                Logx.w(LogTags.KEYS, "语音助手：服务断开")
            }
        }
        connection = conn
        val intent = Intent(ACT).setClassName(PKG, SVC)
        val ok = runCatching { ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE) }
            .getOrElse { e ->
                Logx.w(LogTags.KEYS, "语音助手：bindService 抛异常", e)
                false
            }
        if (!ok) {
            binding = false
            state = "绑定被拒（bindService=false）"
            Logx.w(LogTags.KEYS, "语音助手：绑定被拒绝")
        }
        return ok
    }

    /** 注册回调 + 开麦。 */
    private fun begin(context: Context, source: String) {
        val b = binder ?: return
        val pkg = context.packageName
        state = "正在听…"
        transact(b, 3) { parcel ->
            parcel.writeString(pkg)
            parcel.writeStrongBinder(callback)
        }
        transact(b, 1) { parcel ->
            parcel.writeString(pkg)
        }
        Logx.i(LogTags.KEYS, "语音助手：已开麦", "source" to source)
        // 超时保护：15 秒没结果就停止，别一直占着原车服务
        val startedAt = SystemClock.uptimeMillis()
        Thread({
            while (SystemClock.uptimeMillis() - startedAt < TIMEOUT_MS) {
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    break
                }
                if (lastText.isNotEmpty()) break
            }
            stop(context)
        }, "leap-assist-timeout").apply { isDaemon = true }.start()
    }

    /** 停止并释放（幂等）。 */
    fun stop(context: Context) {
        val b = binder
        if (b != null) {
            transact(b, 4) { parcel ->
                parcel.writeString(context.packageName)
                parcel.writeStrongBinder(callback)
            }
        }
        state = if (b != null) "已停止" else state
    }

    /** 彻底断开（退出时用）。 */
    fun release(context: Context) {
        stop(context)
        val conn = connection ?: return
        connection = null
        runCatching { context.applicationContext.unbindService(conn) }
        binder = null
    }

    private fun transact(b: IBinder, code: Int, write: (Parcel) -> Unit) {
        var data: Parcel? = null
        var reply: Parcel? = null
        try {
            data = Parcel.obtain()
            reply = Parcel.obtain()
            data.writeInterfaceToken(DESC)
            write(data)
            b.transact(code, data, reply, 0)
        } catch (t: Throwable) {
            Logx.w(LogTags.KEYS, "语音助手：调用 $code 失败", t)
            state = "调用失败：${t.message}"
        } finally {
            runCatching { reply?.recycle() }
            runCatching { data?.recycle() }
        }
    }

    fun statusText(): String = state
}
