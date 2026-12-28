package com.cardesk.launcher.cluster

import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

// Independent reader for the C11CarTool .cpdash.json format. Bundled data only.
internal class Cpdash(source: String) {
    private val root = JSONObject(source)
    val mirror: JSONObject? = root.optJSONObject("mirror")
    private val defaults = mutableMapOf<String, Any>()
    private val expr = DashExpressions()
    private lateinit var palette: JSONObject
    private val paths = mutableMapOf<JSONObject, Path>()
    private val traces = mutableMapOf<JSONObject, MutableList<Pair<Long, Float>>>()
    private val springs = mutableMapOf<JSONObject, Spring>()
    private data class Spring(var start: Long, var from: Float, var target: Float)
    private var phase = ""
    private var elapsed = 0L

    init {
        require(root.getInt("schemaVersion") == 1)
        root.optJSONArray("params")?.each { defaults["param." + it.getString("key")] = it.get("default") }
        root.getJSONArray("layers")
    }

    private inline fun JSONArray.each(block: (JSONObject) -> Unit) {
        for (i in 0 until length()) block(getJSONObject(i))
    }

    fun render(c: Canvas, data: Map<String, Any>, dark: Boolean, timeMs: Long,
               transition: String = "", elapsedMs: Long = 0, map: Bitmap? = null,
               width: Int = c.width, height: Int = c.height) {
        expr.values = if (defaults.isEmpty()) data else defaults + data
        expr.time = timeMs
        phase = transition
        elapsed = elapsedMs
        palette = root.getJSONObject("tokens").getJSONObject(if (dark) "dark" else "light")
        val scale = min(width / 2048f, height / 768f)
        val save = c.save()
        try {
            c.translate((width - 2048 * scale) / 2, (height - 768 * scale) / 2)
            c.scale(scale, scale)
            c.clipRect(0f, 0f, 2048f, 768f)
            if (map != null && mirror != null && data["sys.showMap"] == true) drawMap(c, mirror, map)
            root.getJSONArray("layers").each { layer(c, it) }
        } finally {
            c.restoreToCount(save)
        }
    }

    private fun drawMap(c: Canvas, m: JSONObject, bitmap: Bitmap) {
        val save = c.save()
        c.scale(2048f / 1920, 768f / 720)
        c.translate(m.f("x"), m.f("y"))
        val w = m.f("w")
        val h = m.f("h")
        val src = Rect(0, 0, bitmap.width, bitmap.height)
        if (m.optBoolean("cropAuto")) {
            val ratio = min(bitmap.width / w, bitmap.height / h)
            src.inset(((bitmap.width - w * ratio) / 2).toInt(), ((bitmap.height - h * ratio) / 2).toInt())
        } else if (m.has("cropW")) {
            src.offsetTo(m.optInt("cropX"), m.optInt("cropY"))
            src.right = src.left + m.getInt("cropW")
            src.bottom = src.top + m.getInt("cropH")
            if (!src.intersect(0, 0, bitmap.width, bitmap.height)) {
                c.restoreToCount(save)
                return
            }
        }
        val box = RectF(0f, 0f, w, h)
        c.saveLayer(box, null)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(bitmap, src, box, p)
        m.optJSONObject("fade")?.let { fade ->
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            for (side in listOf("left", "top")) {
                val vertical = side == "top"
                val length = (if (vertical) h else w) * fade.f(side + "Band") / 100
                if (length <= 0) continue
                val edge = (255 * (1 - fade.f(side + "Edge") / 100)).toInt() shl 24
                p.shader = LinearGradient(0f, 0f, if (vertical) 0f else length, if (vertical) length else 0f,
                    edge, Color.BLACK, Shader.TileMode.CLAMP)
                c.drawRect(box, p)
            }
        }
        c.restoreToCount(save)
    }

    private fun JSONObject.f(key: String, fallback: Float = 0f): Float {
        val v = opt(key) ?: return fallback
        return if (v is Number) v.toFloat() else expr.expand(v.toString()).toFloat()
    }

    private fun color(raw: String): Int {
        val s = expr.expand(raw)
        return Color.parseColor(if (s.startsWith("@")) palette.getString(s.substring(1)) else s)
    }

    private fun JSONObject.col(key: String, fallback: Int = Color.WHITE) =
        if (has(key)) color(getString(key)) else fallback

    private fun JSONObject.visible() = !has("visible") || DashExpressions.truth(expr.evaluate(getString("visible")))

    private fun gradient(l: JSONObject): Shader {
        val a = l.getJSONArray("colors")
        val colors = IntArray(a.length()) { color(a.getString(it)) }
        val stops = l.optJSONArray("stops")?.let { s -> FloatArray(a.length()) { s.getDouble(it).toFloat() } }
        return if (l.optString("type").startsWith("radial"))
            RadialGradient(l.f("cx"), l.f("cy"), l.f("radius"), colors, stops, Shader.TileMode.CLAMP)
        else LinearGradient(l.f("x"), l.f("y"), l.f("x2"), l.f("y2"), colors, stops, Shader.TileMode.CLAMP)
    }

    private fun path(l: JSONObject) = paths.getOrPut(l) {
        val path = Path()
        if (l.has("points")) {
            val points = l.getJSONArray("points")
            for (i in 0 until points.length()) {
                val pair = points.getJSONArray(i)
                val x = pair.getDouble(0).toFloat()
                val y = pair.getDouble(1).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        } else {
            val tokens = l.getString("path").trim().split(Regex("[,\\s]+")).iterator()
            fun n() = tokens.next().toFloat()
            while (tokens.hasNext()) when (val op = tokens.next()) {
                "M" -> path.moveTo(n(), n())
                "L" -> path.lineTo(n(), n())
                "Q" -> path.quadTo(n(), n(), n(), n())
                "C" -> path.cubicTo(n(), n(), n(), n(), n(), n())
                "Z" -> path.close()
                else -> error("SVG $op")
            }
        }
        path
    }

    private fun spring(t: Float, k: Float, damping: Float): Float {
        if (t >= 1) return 1f
        val angle = k * t * sqrt(1 - damping * damping)
        return 1 - exp(-damping * k * t) * (cos(angle) + damping / sqrt(1 - damping * damping) * sin(angle))
    }

    private fun transform(c: Canvas, tr: JSONObject) {
        val step = tr.optJSONObject(phase) ?: return
        val t = ((elapsed - step.f("delayMs")) / max(1f, step.f("durationMs"))).coerceIn(0f, 1f)
        val eased = when (step.optString("easing")) {
            "spring" -> spring(t, step.f("stiffness", 12f), step.f("damping", .6f).coerceIn(0f, .999f))
            "anticipate" -> t * t * (t + step.f("overshoot", 2f) * (t - 1))
            "easeIn" -> t * t
            "easeOut" -> 1 - (1 - t) * (1 - t)
            else -> t
        }
        val entering = phase == "enter"
        fun mix(key: String, initial: Float = 0f) = initial +
            (step.f((if (entering) "from" else "to") + key, initial) - initial) * if (entering) 1 - eased else eased
        c.translate(mix("X"), mix("Y"))
        val x = tr.f("pivotX")
        val y = tr.f("pivotY")
        c.rotate(mix("Rotate"), x, y)
        val scale = mix("Scale", 1f)
        c.scale(scale, scale, x, y)
        val alpha = mix("Alpha", 1f).coerceIn(0f, 1f)
        if (alpha < 1) c.saveLayerAlpha(null, (255 * alpha).roundToInt())
    }

    private fun layer(c: Canvas, l: JSONObject) {
        if (!l.visible()) return
        val anim = l.optJSONObject("anim")
        if (anim?.optString("type") == "blink" && expr.time / max(1L, anim.optLong("periodMs", 660) / 2) % 2 != 0L) return
        val save = c.save()
        try {
            if (phase.isNotEmpty()) l.optJSONObject("transition")?.let { transform(c, it) }
            val x = l.f("x")
            val y = l.f("y")
            val w = l.f("w")
            val h = l.f("h")
            val r = l.f("cornerRadius")
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
            p.strokeWidth = l.f("strokeWidth", 1f)
            if (l.optString("strokeCap") == "round") p.strokeCap = Paint.Cap.ROUND
            l.optJSONObject("shadow")?.let { p.setShadowLayer(it.f("radius"), it.f("dx"), it.f("dy"), it.col("color")) }
            when (val type = l.getString("type")) {
                "group" -> {
                    c.translate(x, y)
                    l.getJSONArray("layers").each { layer(c, it) }
                }
                "text" -> text(c, l, p)
                "linear_gradient", "radial_gradient" -> {
                    p.shader = gradient(l)
                    c.drawRect(x, y, x + w, y + h, p)
                }
                "rect", "line", "circle", "svg_path", "polygon" -> {
                    if (type == "svg_path") {
                        c.translate(x, y)
                        c.scale(w / l.f("viewBoxW"), h / l.f("viewBoxH"))
                    }
                    fun draw() {
                        when (type) {
                            "rect" -> c.drawRoundRect(x, y, x+w, y+h, r, r, p)
                            "circle" -> c.drawCircle(l.f("cx"), l.f("cy"), l.f("radius"), p)
                            "line" -> c.drawLine(x, y, l.f("x2"), l.f("y2"), p)
                            else -> c.drawPath(path(l), p)
                        }
                    }
                    if (l.has("fill") || l.has("fillGradient")) {
                        p.color = l.col("fill")
                        p.shader = l.optJSONObject("fillGradient")?.let(::gradient)
                        draw()
                    }
                    if (l.has("stroke")) {
                        p.shader = null
                        p.style = Paint.Style.STROKE
                        p.color = l.col("stroke")
                        draw()
                    }
                }
                "tick_ring" -> ticks(c, l, p)
                "progress_bar", "arc_gauge", "sparkline" -> {
                    val raw = expr.evaluate(l.getString("value"))?.toString()?.toFloatOrNull() ?: return
                    if (!raw.isFinite()) return
                    var value = raw
                    if (anim?.optString("type") == "spring") {
                        val s = springs.getOrPut(l) { Spring(expr.time, raw, raw) }
                        val t = (expr.time - s.start).coerceAtLeast(0L) / anim.f("durationMs", 160f)
                        value = s.from + (s.target - s.from) * spring(t, 9f, .72f)
                        if (raw != s.target) springs[l] = Spring(expr.time, value, raw)
                    }
                    when (type) {
                        "progress_bar" -> bar(c, l, p, value)
                        "arc_gauge" -> arc(c, l, p, value)
                        else -> trace(c, l, p, value)
                    }
                }
                else -> widget(c, l, p)
            }
        } finally {
            c.restoreToCount(save)
        }
    }

    private fun text(c: Canvas, l: JSONObject, p: TextPaint) {
        val spans = l.optJSONArray("spans")
        val parts = mutableListOf<JSONObject>()
        if (spans == null) parts.add(l) else spans.each { if (it.visible()) parts.add(it) }
        val chunks = parts.map { s ->
            val paint = TextPaint(p)
            paint.textSize = s.f("size", l.f("size", 32f))
            paint.typeface = when (s.optString("weight", l.optString("weight"))) {
                "bold" -> Typeface.DEFAULT_BOLD
                "medium" -> Typeface.create("sans-serif-medium", 0)
                else -> Typeface.DEFAULT
            }
            paint.color = s.col("color", l.col("color"))
            val value = expr.expand(s.getString("text"))
            if (s.has("fitWidth")) {
                val width = paint.measureText(value)
                if (width > s.f("fitWidth")) paint.textSize *= s.f("fitWidth") / width
            }
            val str = if (s.has("maxWidth")) TextUtils.ellipsize(value, paint, s.f("maxWidth"),
                TextUtils.TruncateAt.END).toString() else value
            str to paint
        }
        val width = chunks.indices.sumOf { i ->
            (chunks[i].second.measureText(chunks[i].first) + if (i == 0) 0f else parts[i].f("gap")).toDouble()
        }.toFloat()
        var x = l.f("x") - when (l.optString("align")) {
            "center" -> width / 2
            "right" -> width
            else -> 0f
        }
        chunks.forEachIndexed { i, (str, paint) ->
            if (i > 0) x += parts[i].f("gap")
            c.drawText(str, x, l.f("y"), paint)
            x += paint.measureText(str)
        }
    }

    private fun bar(c: Canvas, l: JSONObject, p: Paint, value: Float) {
        val x = l.f("x")
        val y = l.f("y")
        val w = l.f("w")
        val h = l.f("h")
        val r = l.f("cornerRadius")
        l.optJSONObject("clip")?.let { c.clipPath(path(it)) }
        c.clipPath(Path().apply { addRoundRect(x,y,x+w,y+h,r,r,Path.Direction.CW) })
        p.color = l.col("trackColor", 0)
        c.drawRect(x,y,x+w,y+h,p)
        val dual = l.optString("mode") == "bidirectional"
        val low = if (dual) -l.f("minNeg") else l.f("min")
        val high = if (dual) l.f("maxPos") else l.f("max",100f)
        val start = if (dual) -low / (high-low) else 0f
        val end = ((value-low)/(high-low)).coerceIn(0f,1f)
        if (start == end) return
        val direction = l.optString("direction")
        val vertical = direction == "up" || direction == "down"
        fun coordinate(q: Float) = if (vertical) y+h*(if (direction == "up") 1-q else q) else x+w*q
        val a = coordinate(start)
        val b = coordinate(end)
        p.color = l.col(if (end < start) "negColor" else "posColor", l.col("fill"))
        p.shader = l.optJSONObject("fillGradient")?.let(::gradient)
        if (vertical) c.drawRect(x,min(a,b),x+w,max(a,b),p) else c.drawRect(min(a,b),y,max(a,b),y+h,p)
        l.optJSONObject("tipLine")?.let {
            p.shader = null
            p.color = it.col("color")
            p.strokeWidth = it.f("width")
            if (vertical) c.drawLine(x,b,x+w,b,p) else c.drawLine(b,y,b,y+h,p)
        }
    }

    private fun arc(c: Canvas, l: JSONObject, p: Paint, value: Float) {
        val x = l.f("cx")
        val y = l.f("cy")
        val r = l.f("radius")
        val start = l.f("startAngle")
        val end = start + l.f("sweepAngle")
        val dual = l.optString("mode") == "bidirectional"
        val zero = l.f("zeroAngle", start)
        val gap = l.f("gapAngle") / 2
        val neg = dual && value < 0
        val base = if (neg) zero-gap else zero+gap
        val fraction = when {
            neg -> -value / l.f("minNeg")
            dual -> value / l.f("maxPos")
            else -> (value-l.f("min")) / (l.f("max")-l.f("min"))
        }.coerceIn(0f,1f)
        val sweep = ((if (neg) start else end) - base) * fraction
        p.style = Paint.Style.STROKE
        fun segment(from: Float, angle: Float, color: Int) {
            p.color = color
            c.drawArc(x-r,y-r,x+r,y+r,from,angle,false,p)
        }
        if (dual) segment(start,zero-gap-start,l.col("negTrackColor"))
        segment(zero+gap,end-zero-gap,l.col("trackColor"))
        val accent = l.col(if (neg) "negColor" else "posColor")
        segment(base,sweep,accent)
        if (l.optBoolean("showTipDot")) {
            val rad = Math.toRadians((base+sweep).toDouble())
            val dx = x + r*cos(rad).toFloat()
            val dy = y + r*sin(rad).toFloat()
            p.style = Paint.Style.FILL
            p.color = l.col("tipDotFill")
            c.drawCircle(dx,dy,l.f("tipDotRadius"),p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = l.f("tipDotStrokeWidth")
            p.color = accent
            c.drawCircle(dx,dy,l.f("tipDotRadius"),p)
        }
    }

    private fun ticks(c: Canvas, l: JSONObject, p: Paint) {
        val count = l.getInt("count")
        val radius = l.f("radius")
        val labels = l.optJSONArray("customLabels")
        c.translate(l.f("cx"),l.f("cy"))
        p.textSize = l.f("labelSize",16f)
        p.textAlign = Paint.Align.CENTER
        fun label(angle: Float, text: String, color: Int) {
            val rad = Math.toRadians(angle.toDouble())
            p.color = color
            c.drawText(text, l.f("labelRadius")*cos(rad).toFloat(),
                l.f("labelRadius")*sin(rad).toFloat() - (p.ascent()+p.descent())/2,p)
        }
        for (i in 0..count) {
            val major = i % l.getInt("majorEvery") == 0
            val key = if (major) "major" else "minor"
            val angle = l.f("startAngle") + l.f("sweepAngle")*i/count
            p.color = l.col(if (angle < l.f("negBeforeAngle")) "negColor" else key+"Color")
            p.strokeWidth = l.f(key+"Width")
            c.save()
            c.rotate(angle)
            c.drawLine(radius,0f,radius-l.f(key+"Len"),0f,p)
            c.restore()
            if (major && labels == null && l.optBoolean("showLabels"))
                label(angle,(i*l.optInt("labelStep",1)).toString(),l.col("labelColor"))
        }
        if (l.optBoolean("showLabels")) labels?.each { label(it.f("angle"),it.getString("text"),it.col("color")) }
    }

    private fun trace(c: Canvas, l: JSONObject, p: Paint, value: Float) {
        val samples = traces.getOrPut(l) { mutableListOf() }
        val count = l.getInt("sampleCount")
        if (samples.isEmpty() || expr.time - samples.last().first >= l.getLong("sampleIntervalMs")) {
            samples.add(expr.time to value)
            if (samples.size > count) samples.removeAt(0)
        }
        c.translate(l.f("x"),l.f("y"))
        val w = l.f("w")
        val h = l.f("h")
        fun y(v: Float) = h*((l.f("max")-v)/(l.f("max")-l.f("min"))).coerceIn(0f,1f)
        val zero = y(l.f("zeroValue"))
        p.color = l.col("baselineColor")
        c.drawLine(0f,zero,w,zero,p)
        val line = Path()
        val step = w/(count-1)
        val left = w-step*(samples.size-1)
        samples.forEachIndexed { i, point ->
            if (i == 0) line.moveTo(left,y(point.second)) else line.lineTo(left+i*step,y(point.second))
        }
        val area = Path(line).apply { lineTo(w,zero); lineTo(left,zero); close() }
        for (positive in listOf(true,false)) {
            c.save()
            if (positive) c.clipRect(0f,0f,w,zero) else c.clipRect(0f,zero,w,h)
            p.color = l.col(if (positive) "posColor" else "negColor")
            p.style = Paint.Style.STROKE
            c.drawPath(line,p)
            p.style = Paint.Style.FILL
            p.alpha = (255*l.f("fillAlpha")).toInt()
            c.drawPath(area,p)
            c.restore()
        }
        if (l.optBoolean("showTipDot")) {
            p.color = l.col(if (samples.last().second < l.f("zeroValue")) "negColor" else "posColor")
            c.drawCircle(w,y(samples.last().second),l.f("tipDotRadius"),p)
        }
    }

    private fun widget(c: Canvas, l: JSONObject, p: TextPaint) {
        val data = expr.values
        fun on(key: String) = DashExpressions.truth(data["vehicle.$key"])
        val w = l.f("w", 232f)
        val h = l.f("h", 42f)
        val x = l.f("x", l.f("cx") - w/2)
        val y = l.f("y", l.f("cy") - h/2)
        val accent = l.col("accentColor", Color.rgb(255,159,10))
        val muted = l.col("mutedColor", Color.GRAY)
        val primary = l.col("primaryColor")
        fun pill() {
            p.color = l.col("bgColor", 0)
            c.drawRoundRect(x,y,x+w,y+h,h/2,h/2,p)
            p.color = l.col("stroke",0)
            p.style = Paint.Style.STROKE
            c.drawRoundRect(x,y,x+w,y+h,h/2,h/2,p)
            p.style = Paint.Style.FILL
        }
        fun write(value: Any?, cx: Float, cy: Float, size: Float, color: Int) {
            p.textSize = size
            p.textAlign = Paint.Align.CENTER
            p.color = color
            c.drawText(value?.toString() ?: "--",cx,cy-(p.ascent()+p.descent())/2,p)
        }
        when (val type = l.getString("type")) {
            "widget_battery_icon" -> {
                p.color = primary
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2f
                c.drawRoundRect(x,y,x+w-5,y+h,4f,4f,p)
                p.style = Paint.Style.FILL
                c.drawRect(x+w-4,y+h*.3f,x+w,y+h*.7f,p)
                val soc = (data["vehicle.socValue"] as? Number)?.toFloat() ?: return
                p.color = if (on("socLow")) l.col("lowColor") else accent
                c.drawRect(x+3,y+3,x+3+(w-11)*soc.coerceIn(0f,100f)/100,y+h-3,p)
            }
            "widget_gear_strip" -> {
                val bar = l.optString("variant") == "bar"
                if (!bar) pill()
                "PRND".forEachIndexed { i, gear ->
                    val active = data["vehicle.gearText"] == gear.toString()
                    val cx = x + w*(i+.5f)/4
                    if (active && bar) {
                        p.color = l.col("activeBgColor")
                        c.drawRoundRect(cx-h/2,y,cx+h/2,y+h,8f,8f,p)
                    }
                    write(gear,cx,y+h/2,h*.57f,if (!active) muted else if (bar) primary else accent)
                }
            }
            "widget_cruise_status" -> {
                if (data["vehicle.cruiseVisible"] == false) return
                val mode = data["vehicle.cruiseMode"] ?: listOf("lcc","acc","ccs").firstOrNull {
                    on(it+"Active") || on(it+"Available")
                } ?: return
                val active = on("cruiseActive") || on("accActive") || on("lccActive") || on("ccsActive")
                val speed = data["vehicle.cruiseSetSpeedText"] ?: data["vehicle.cruiseSetSpeedKmh"] ?: "--"
                write(mode.toString().uppercase()+" "+speed,x+w/2,y+h/2,h*.64f,if (active) accent else muted)
            }
            "widget_light_bar" -> {
                listOf("positionLightOn","lowBeamOn","highBeamOn","rearFogOn").forEachIndexed { i, key ->
                    val ink = if (!on(key)) muted else when (i) {
                        2 -> Color.BLUE
                        3 -> Color.YELLOW
                        else -> Color.GREEN
                    }
                    write("位近远雾"[i],x+(i+.5f)*h*1.4f,y,h*.88f,ink)
                }
            }
            "widget_fault_badges" -> {
                val badges = mutableListOf<String>()
                if (on("isReady")) {
                    when (val names = data["vehicle.faultNames"] ?: data["vehicle.faultLamps"]) {
                        is List<*> -> badges.addAll(names.filterIsInstance<String>())
                        is String -> badges.addAll(names.split(",").filter(String::isNotBlank))
                    }
                }
                if (on("tireLeakAlert")) badges.add("漏气")
                if (on("tirePressAlert")) badges.add("胎压异常")
                if (on("tireTempAlert")) badges.add("胎温高")
                if (on("anyDoorOpen") && on("doorsKnown")) badges.add("车门未关")
                p.color = Color.RED
                p.textSize = 21f
                c.drawText(badges.take(l.optInt("maxCount",4)).joinToString(" · "),x,y,p)
            }
            "widget_tire_car" -> {
                p.color = muted
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3f
                c.drawRoundRect(x+10,y,x+w-10,y+h,w*.3f,w*.3f,p)
                p.style = Paint.Style.FILL
                listOf("Fl","Fr","Rl","Rr").forEachIndexed { i, wheel ->
                    val side = if (i%2 == 0) -1 else 1
                    val cx = x+w/2+side*w*.44f
                    val cy = y+h*(if (i<2) .22f else .78f)
                    p.color = if (on("tire"+wheel+"Alert")) Color.RED else accent
                    c.drawRoundRect(cx-8,cy-22,cx+8,cy+22,5f,5f,p)
                    write(data["vehicle.tire"+wheel+"BarNum"],cx+side*62,cy,26f,p.color)
                }
            }
            "widget_lane_bar" -> {
                if (data["navi.hasLanes"] == false) return
                val lineY = if (data["navi.showCard"] == true) l.f("y2",l.f("cy")) else l.f("cy")
                val lanes = data["navi.lanes"] as? List<*> ?: return
                lanes.forEachIndexed { i, direction ->
                    write(direction,l.f("cx")+(i-(lanes.size-1)/2f)*44,lineY,34f,primary)
                }
            }
            "widget_navi_card" -> {
                if (data["navi.showCard"] != true) return
                if (l.optString("variant") == "top_right") {
                    p.textAlign = Paint.Align.RIGHT
                    p.textSize = 38f
                    p.color = primary
                    c.drawText(data["navi.remainDistance"]?.toString() ?: "--",x,80f,p)
                    p.textSize = 28f
                    p.color = l.col("secondaryColor")
                    val road = data["navi.nextRoadName"]?.toString() ?: "--"
                    c.drawText(TextUtils.ellipsize(road,p,420f,TextUtils.TruncateAt.END).toString(),x,124f,p)
                    return
                }
                pill()
                p.color = l.col("dividerColor")
                c.drawLine(x+w*.32f,y+h*.2f,x+w*.32f,y+h*.8f,p)
                write(data["navi.remainDistance"],x+w*.16f,y+h/2,h*.44f,accent)
                p.textSize = h*.44f
                val road = TextUtils.ellipsize(data["navi.nextRoadName"]?.toString() ?: "--",p,w*.62f,TextUtils.TruncateAt.END)
                write(road,x+w*.66f,y+h/2,h*.44f,primary)
            }
            else -> error("Unsupported layer $type")
        }
    }
}
