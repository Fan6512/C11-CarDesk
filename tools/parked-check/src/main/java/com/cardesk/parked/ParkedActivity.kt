package com.cardesk.parked

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.Build
import android.view.View
import android.widget.*
import com.cardesk.launcher.blind.BlindPreviewSettings as Config
import com.cardesk.launcher.blind.BlindSourcePlan
import com.cardesk.launcher.core.diagnostics.BlindFirmwareReader

/** Separate, permission-free parked diagnostics. Never starts a desktop or a vehicle source. */
class ParkedActivity : Activity() {
    private var config = Config()
    private var mode = Config.Mode.NORMAL
    private lateinit var status: TextView
    private lateinit var sketch: View
    private var pendingReport: String? = null
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    // Only report fixed match reasons and an eight-digit public build segment, never the raw fingerprint.
    private fun firmwareDetail(): String {
        val fp = Build.FINGERPRINT.orEmpty()
        val inc = Build.VERSION.INCREMENTAL.orEmpty()
        val segment = BlindSourcePlan.buildSegment(fp.takeIf { it.length <= 256 }.orEmpty())
        val prefix = fp.startsWith(BlindSourcePlan.LEGACY_FINGERPRINT_PREFIX)
        val eightDigits = Regex("[0-9]{8}")
        val visibleInc = if (eightDigits.matches(inc)) inc else "非八位数字或缺失"
        val reason = when {
            Build.VERSION.SDK_INT != 28 -> "Android 非 API28"
            Build.SUPPORTED_ABIS?.contains("arm64-v8a") != true -> "ARM64 未确认"
            fp.isBlank() -> "指纹缺失"
            fp.length > 256 -> "指纹长度超限"
            !prefix -> "平台指纹前缀不匹配"
            segment == null -> "完整指纹格式不匹配"
            inc != segment -> "增量版本与指纹构建号不一致"
            BlindFirmwareReader.observe() == BlindSourcePlan.FirmwareObservation.UNKNOWN -> "该构建号未纳入 C11 候选"
            else -> "候选规则匹配（非车型或视频源证明）"
        }
        return "匹配说明：$reason\n指纹构建号：${segment ?: "未识别"}\n增量构建号：$visibleInc"
    }
    private fun report() = listOf(
        "C11 驻车只读验收 0.2 · 9853fa7 来源模型",
        "固件自动匹配：${BlindFirmwareReader.observe().label}",
        firmwareDetail(),
        "Android API：${Build.VERSION.SDK_INT}",
        "ARM64：${if (Build.SUPPORTED_ABIS?.contains("arm64-v8a") == true) "是" else "否"}",
        "视频来源预览偏好：${config.source.label}",
        "画质预览：${config.quality.label}",
        "真实取流：未接通", "原厂共享授权：待核实", "原厂资源归属：待核实",
        "本包不打开摄像头、不执行车辆控制、不验证实际视频。"
    ).joinToString("\n")
    private fun refresh() { status.text = report(); sketch.invalidate() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = Config.decode(savedInstanceState?.getString("preview") ?: "")
        mode = runCatching { Config.Mode.valueOf(savedInstanceState?.getString("mode") ?: "NORMAL") }.getOrDefault(Config.Mode.NORMAL)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(20), dp(24), dp(20)) }
        val scroll = ScrollView(this).apply { addView(col) }; setContentView(scroll)
        fun label(s: String, size: Float) = TextView(this).apply { text = s; textSize = size; setPadding(0,dp(6),0,dp(6)); col.addView(this) }
        fun button(s: String, click: () -> Unit) { col.addView(Button(this).apply { text=s; setOnClickListener { click() } }) }
        label("C11 · 驻车验收", 26f)
        label("仅停车时使用 · 真实补盲未接通 · 不替换原桌面", 18f)
        status = label("", 16f)
        fun options(title:String, names:List<String>, selected:Int, apply:(Int)->Unit) {
            label(title,18f)
            col.addView(Spinner(this).apply {
                adapter=ArrayAdapter(this@ParkedActivity, android.R.layout.simple_spinner_dropdown_item, names)
                setSelection(selected)
                onItemSelectedListener=object: AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { apply(position); refresh() }
                }
            })
        }
        sketch = object: View(this) {
            private val p=Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                super.onDraw(c)
                c.drawColor(0xff242d3b.toInt())
                val m=config.windows(mode)
                fun box(w: Config.Window, name:String) {
                    p.color=0xff8bc6ff.toInt(); p.style=Paint.Style.STROKE; p.strokeWidth=dp(2).toFloat()
                    val x=width*w.x/100f; val y=height*w.y/100f
                    c.drawRect(x,y,x+width*w.width/100f,y+height*w.height/100f,p)
                    p.style=Paint.Style.FILL; p.textSize=dp(14).toFloat(); c.drawText(name,x+dp(6),y+dp(20),p)
                }
                box(m.left,"左侧示意"); box(m.right,"右侧示意")
            }
        }
        options("视频来源（仅预览）",Config.Source.values().map { it.label },config.source.ordinal) { config=config.copy(source=Config.Source.values()[it]) }
        options("画质（仅预览）",Config.Quality.values().map { it.label },config.quality.ordinal) { config=config.copy(quality=Config.Quality.values()[it]) }
        options("窗口布局（示意）",listOf("普通","窄路","雨夜"),mode.ordinal) { mode=Config.Mode.values()[it] }
        col.addView(sketch, LinearLayout.LayoutParams(-1,dp(200)))
        label("示意图不是车辆摄像头画面。", 16f)
        label("基于 CarDesk（Bigcaibird/cardesk）开发 · 非商业许可", 14f)
        button("刷新只读诊断") { refresh() }
        button("复制诊断") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("C11 驻车诊断",report()))
            Toast.makeText(this,"已复制诊断",Toast.LENGTH_SHORT).show()
        }
        button("导出诊断 TXT") {
            pendingReport=report()
            runCatching { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="text/plain"; putExtra(Intent.EXTRA_TITLE,"C11-parked-diagnostic.txt") }, 41) }.onFailure {
                pendingReport=null; Toast.makeText(this,"本机不支持文件选择器，请用复制诊断",Toast.LENGTH_LONG).show()
            }
        }
        button("退出") { finish() }
        refresh()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState); outState.putString("preview",Config.encode(config)); outState.putString("mode",mode.name)
    }
    @Deprecated("Android document provider result")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=41) return
        val report=pendingReport; pendingReport=null
        if(resultCode!=RESULT_OK || report==null) return
        val uri=data?.data ?: return
        val ok=runCatching { require(uri.scheme=="content"); requireNotNull(contentResolver.openOutputStream(uri)).use { it.write(report.toByteArray(Charsets.UTF_8)) } }.isSuccess
        Toast.makeText(this,if(ok) "已导出只读诊断" else "导出失败，请复制诊断",Toast.LENGTH_SHORT).show()
    }
}
