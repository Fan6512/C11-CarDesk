package com.cardesk.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.diagnostics.LocalCapabilities
import com.cardesk.launcher.core.diagnostics.LocalCapabilitySnapshot as Snapshot

/** Existing settings theme and action style. This page only reads on the explicit button click. */
internal class LocalCapabilityPage(
    private val context: Context,
    private val pal: Palette,
    private val host: LinearLayout,
    private val scale: (Int) -> Int,
    private val text: (CharSequence,Float,Int,Boolean) -> TextView,
    private val button: (String,Boolean) -> TextView,
) {
    private val owner = LocalCapabilities.owner
    private val page = owner.enter()
    private val handler = Handler(Looper.getMainLooper())
    private var disposed = false
    private var reading = false
    private var status = "尚未读取"
    private val root = object : LinearLayout(context) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility != View.VISIBLE) invalidateRead()
        }
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) invalidateRead()
        }
        override fun onDetachedFromWindow() { dispose(); super.onDetachedFromWindow() }
    }.apply { orientation = LinearLayout.VERTICAL }

    fun attach() { host.addView(root,LinearLayout.LayoutParams(-1,-2)); render() }
    fun dispose() { if (!disposed) { disposed = true; owner.leave(page) } }
    private fun invalidateRead() {
        if (disposed) return
        owner.invalidate(page); reading = false; status = "需手动重新读取"
        if (root.isAttachedToWindow) render()
    }

    private fun activeWindow() = !disposed && root.isAttachedToWindow && root.windowVisibility == View.VISIBLE && root.hasWindowFocus()
    private fun read() {
        if (!activeWindow() || reading) return
        val token = owner.begin(page) ?: return
        reading = true; status = "正在只读检测"; render()
        val accepted = LocalCapabilities.execute {
            if (!owner.active(page,token)) return@execute
            val value = runCatching { LocalCapabilities.read(context.applicationContext) }.getOrNull()
            handler.post {
                if (disposed) return@post
                if (!activeWindow()) { invalidateRead(); return@post }
                if (!owner.publish(page,token,value)) return@post
                reading = false
                status = if (value == null) "读取未确认 · 可重试" else "已读取 · 非授权结果"
                render()
            }
        }
        if (!accepted && owner.publish(page,token,null)) {
            reading = false; status = "前次读取未结束 · 稍后重试"; render()
        }
    }
    private fun copy() {
        if (!activeWindow()) return
        val value = owner.current(page) ?: return
        val ok = runCatching {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("本机能力脱敏摘要",value.summary())); true
        }.getOrDefault(false)
        Toast.makeText(context,if (ok) "已复制脱敏信息" else "复制失败，请重试",Toast.LENGTH_SHORT).show()
    }
    private fun col() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun card(strong: Boolean = false) = col().apply {
        background = Ui.round(if (strong) pal.surfaceStrong else pal.surfaceSoft,scale(18).toFloat(),1f,Skin.GLASS_STROKE)
        setPadding(scale(20),scale(14),scale(20),scale(14))
    }
    private fun add(parent: LinearLayout,v: View,gap: Int = 0,height: Int = -2) {
        parent.addView(v,LinearLayout.LayoutParams(-1,height).apply {
            topMargin = scale(gap); bottomMargin = if (v.tag === SettingsOverlay.ACTION_BUTTON_MARK) scale(24) else 0
        })
    }
    private fun half(parent: LinearLayout,v: View,gap: Int = 0,weight: Float = 1f,height: Int = -2) {
        parent.addView(v,LinearLayout.LayoutParams(0,height,weight).apply {
            leftMargin = scale(gap); bottomMargin = if (v.tag === SettingsOverlay.ACTION_BUTTON_MARK) scale(24) else 0
        })
    }
    private fun label(parent: LinearLayout,value: String,size: Float = 16f,color: Int = pal.textDim,bold: Boolean = false,gap: Int = 0) =
        text(value,size,color,bold).also { add(parent,it,gap) }
    private fun action(name: String,enabled: Boolean,click: ()->Unit) = button(name,false).apply {
        isEnabled = enabled; isClickable = enabled
        if (enabled) setOnClickListener { click() } else alpha = 0.55f
    }
    private fun divider(parent: LinearLayout) { add(parent,View(context).apply { setBackgroundColor(pal.stroke) },height=scale(1).coerceAtLeast(1)) }
    private fun kv(parent: LinearLayout,name: String,value: String,unknown: Boolean = false) {
        val line = row().apply { setPadding(0,scale(7),0,scale(7)) }
        half(line,text(name,16f,pal.textDim,false),weight=1f)
        half(line,text(value,16f,if (unknown) pal.warn else pal.text,false).apply { gravity=Gravity.END },8,1.35f)
        add(parent,line); divider(parent)
    }
    private fun render() {
        if (disposed) return
        val s = owner.current(page)
        fun shown(v: Any?) = v?.toString() ?: if (s == null) "未读取" else Snapshot.UNKNOWN
        root.removeAllViews()
        label(root,"C11 · 桌面全局只读信息，供各功能模块复用",16f,pal.textDim)
        val strip = card(true); val head = row()
        val details = col()
        label(details,"只读检测",21f,pal.text,true)
        label(details,"手动读取已公开的设备信息，不开启 ADB、不申请权限、不读取摄像头画面。",16f,pal.textDim,gap=4)
        label(details,status,15f,pal.warn,gap=4)
        half(head,details,weight=3f)
        half(head,action(if (reading) "读取中…" else "读取本机信息",!reading,::read),12,1f)
        add(strip,head); add(root,strip,10)
        val profile = card()
        label(profile,"设备与系统",23f,pal.text,true)
        kv(profile,"车型","目标 C11 · 本机待核实",true)
        kv(profile,"Android 设备型号",shown(s?.model)); kv(profile,"设备 / 产品代号",shown(s?.device)+" / "+shown(s?.product))
        kv(profile,"Android / SDK",shown(s?.release)+" / "+shown(s?.sdk))
        kv(profile,"系统构建 ID",shown(s?.build)); kv(profile,"CPU / ABI",shown(s?.abis?.joinToString(" / ")))
        val identity = card()
        label(identity,"身份与已有权限",23f,pal.text,true)
        kv(identity,"桌面应用身份",Snapshot.state(s?.systemUid,"系统 UID","非系统 UID"),s?.systemUid==null)
        kv(identity,"平台签名",Snapshot.state(s?.platformSignature,"匹配","不匹配"),s?.platformSignature==null)
        kv(identity,"写安全设置",Snapshot.state(s?.secureSettings),s?.secureSettings==null)
        kv(identity,"已有悬浮窗权限",Snapshot.state(s?.overlay),s?.overlay==null)
        kv(identity,"已有无障碍权限",Snapshot.state(s?.accessibility),s?.accessibility==null)
        label(identity,"只显示读取时状态，不构成操作权限。",14f,pal.textDim,gap=6)
        val pair = row().apply { gravity = Gravity.TOP }
        half(pair,profile,height=-1); half(pair,identity,12,height=-1); add(root,pair,12)
        val capabilities = card()
        label(capabilities,"功能能力与原厂接口",23f,pal.text,true)
        label(capabilities,"补盲自动匹配：${shown(s?.blindFirmware?.label)} · 不代表已授权",15f,pal.textDim,gap=4)
        fun tile(name: String,value: String,warn: Boolean): LinearLayout = card(true).apply {
            val row = row()
            half(row,text(name,16f,pal.text,true),weight=1.6f)
            half(row,text(value,15f,if (warn) pal.warn else pal.accent,false).apply { gravity=Gravity.END },8)
            add(this,row)
        }
        val interfaces = row(); half(interfaces,tile("原厂环影 · 共享视频接口",Snapshot.UNKNOWN,true)); half(interfaces,tile("侧视推流 · 共享视频接口",Snapshot.UNKNOWN,true),12); add(capabilities,interfaces,8)
        val other = row(); half(other,tile("公开相机候选 · 只查存在性",shown(s?.cameras)+ (if (s?.cameras != null) " 个（公开枚举）" else ""),true));
        half(other,tile("地图 / 仪表等其他模块","仅共享只读结果 · 不判可用",false),12); add(capabilities,other,8)
        add(root,capabilities,12)
        val footer = card(true); val line = row(); val copyInfo = col()
        label(copyInfo,"脱敏诊断摘要",21f,pal.text,true)
        label(copyInfo,"不读取 VIN、序列号、账号、Token、录音或图像；仅手动复制至本机剪贴板，不会自动上传。",15f,pal.textDim,gap=4)
        half(line,copyInfo,weight=3f); half(line,action("复制脱敏信息",s!=null && !reading,::copy),12,1f)
        add(footer,line); add(root,footer,12)
    }
}
