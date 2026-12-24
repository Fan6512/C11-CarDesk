package com.cardesk.launcher.core.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 唤醒词（P4）：把自定义唤醒词注册进车机的 MVM 服务。
 *
 * ## 只在原车服务允许时才成立
 *
 * 唤醒词是**车机自己的唤醒引擎**在跑（低功耗 DSP），第三方 App 只能「加一个词」，
 * 不能自己听。注册成功后，用户喊这个词，服务回调我们 → 立刻走一次识别（[LeapAssist]）。
 *
 * ## AIDL 口径（逆向 `Wake`）
 *
 * ```
 * action : com.leapmotor.leapmotoriflyspeechservice.mvmservice.action
 * service: com.leapmotor.leapmotoriflyspeechservice.mvmservice.MvmService
 * desc   : com.leapmotor.leapmotoriflyspeechservice.IMvwService
 * 回调   : com.leapmotor.leapmotoriflyspeechservice.IMvwCallback
 * ```
 *
 * | code | 参数 | 含义 |
 * |---|---|---|
 * | 2 | writeString(词) + writeStringList([词]) | 注册唤醒词 |
 * | 1 | writeString(desc) | 注销 |
 */
object LeapWake {

    const val PKG = "com.leapmotor.leapmotoriflyspeechservice"
    const val ACT = "com.leapmotor.leapmotoriflyspeechservice.mvmservice.action"
    const val SVC = "com.leapmotor.leapmotoriflyspeechservice.mvmservice.MvmService"
    const val DESC = "com.leapmotor.leapmotoriflyspeechservice.IMvwService"
    const val CB_DESC = "com.leapmotor.leapmotoriflyspeechservice.IMvwCallback"

    private var binder: IBinder? = null
    private var connection: ServiceConnection? = null

    @Volatile
    private var app: Context? = null

    @Volatile
    var state: String = "未注册"
        private set

    @Volatile
    var lastHitAt: Long = 0L
        private set

    private val callback: IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != 1) return super.onTransact(code, data, reply, flags)
            lastHitAt = System.currentTimeMillis()
            Logx.i(LogTags.KEYS, "唤醒词：命中")
            val ctx = app
            if (ctx != null && Prefs(ctx).leapAssistOn) {
                LeapAssist.start(ctx, "唤醒词")
            }
            return true
        }
    }

    /** 注册当前配置里的唤醒词。 */
    fun sync(context: Context): String {
        val ctx = context.applicationContext ?: context
        app = ctx
        val prefs = Prefs(ctx)
        if (!prefs.leapAssistOn) {
            state = "未开启"
            return state
        }
        if (binder == null && !bind(ctx)) return state
        val word = prefs.leapAssistWord.trim().ifEmpty { "小方小方" }
        val b = binder ?: return state
        transact(b, 2) { parcel ->
            parcel.writeString(word)
            parcel.writeStrongBinder(callback)
            parcel.writeStringList(listOf(word))
        }
        state = "已注册「$word」"
        Logx.i(LogTags.KEYS, "唤醒词：已注册", "word" to word)
        return state
    }

    private fun bind(context: Context): Boolean {
        val installed = runCatching { context.packageManager.getPackageInfo(PKG, 0) != null }
            .getOrDefault(false)
        if (!installed) {
            state = "车机上没有唤醒服务"
            return false
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binder = service
                state = "已连接"
                Logx.i(LogTags.KEYS, "唤醒词：服务已连接")
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binder = null
                state = "服务断开"
            }
        }
        connection = conn
        val ok = runCatching {
            context.bindService(Intent(ACT).setClassName(PKG, SVC), conn, Context.BIND_AUTO_CREATE)
        }.getOrElse { e ->
            Logx.w(LogTags.KEYS, "唤醒词：绑定异常", e)
            false
        }
        if (!ok) {
            state = "绑定被拒"
            Logx.w(LogTags.KEYS, "唤醒词：绑定被拒绝")
        }
        return ok
    }

    /** 注销。 */
    fun stop(context: Context) {
        val b = binder ?: return
        transact(b, 1) { parcel -> parcel.writeString(DESC) }
        state = "已注销"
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
            Logx.w(LogTags.KEYS, "唤醒词：调用 $code 失败", t)
            state = "调用失败：${t.message}"
        } finally {
            runCatching { reply?.recycle() }
            runCatching { data?.recycle() }
        }
    }

    fun statusText(): String = state
}
