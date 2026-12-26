package com.example.mineincremental

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.*
import android.os.Bundle
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import java.util.Locale
import kotlin.math.*
import kotlin.random.Random

class MainActivity : Activity() {

    private lateinit var game: MineGameView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        game = MineGameView(this)
        setContentView(game)
        hideSystemUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }
}

class MineGameView(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private val MAX_DEPTH = 1000f
    private val WALL_R = 6f

    private class Vein(
        val phi: Float,
        val y: Float,
        val radius: Float,
        val type: Int,
        val maxHp: Double,
        val reward: Double,
        var hp: Double,
        var respawn: Float = 0f,
        var flash: Float = 0f,
        val isCore: Boolean = false
    )

    private class FloatText(
        var x: Float,
        var y: Float,
        val text: String,
        var life: Float = 1.3f,
        val color: Int = Color.rgb(255, 235, 150)
    )

    private class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var life: Float,
        val color: Int
    )

    private val veins = ArrayList<Vein>()
    private val texts = ArrayList<FloatText>()
    private val particles = ArrayList<Particle>()

    private var ore = 0.0
    private var pickLv = 0
    private var drillLv = 0
    private var speedLv = 0

    private var camY = 0f
    private var yaw = 0f
    private var elapsed = 0f
    private var won = false
    private var winTime = 0f

    private var upHeld = false
    private var downHeld = false
    private var manualBoost = false
    private var cheatInstant = false

    private var upPointer = -1
    private var downPointer = -1
    private var lookPointer = -1
    private var lastLookX = 0f

    private var currentTarget: Vein? = null
    private var cheatOpen = false

    private var running = false
    private var lastFrame = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrame == 0L) lastFrame = frameTimeNanos

            val dt = ((frameTimeNanos - lastFrame) / 1_000_000_000f)
                .coerceAtMost(0.034f)
            lastFrame = frameTimeNanos

            update(dt)
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        generateWorld()
    }

    private fun zoneOf(depth: Float): Int {
        return (depth / 200f).toInt().coerceIn(0, 4)
    }

    private fun calcHp(depth: Float): Double {
        val z = zoneOf(depth)
        val frac = ((depth % 200f) / 200f).toDouble().coerceIn(0.0, 1.0)
        return 60.0 * 4.2.pow(z.toDouble()) * (1.0 + frac * 0.8)
    }

    private fun calcReward(depth: Float): Double {
        val z = zoneOf(depth)
        val frac = ((depth % 200f) / 200f).toDouble().coerceIn(0.0, 1.0)
        return 8.0 * 3.8.pow(z.toDouble()) * (1.0 + frac * 0.6)
    }

    private fun generateWorld() {
        veins.clear()

        var y = 0f
        while (y < MAX_DEPTH) {
            val count = 3
            val base = Random(y.toInt()).nextFloat() * 6.28f

            for (i in 0 until count) {
                val phi = base + i * (6.283185f / count)
                val hp = calcHp(y)
                val reward = calcReward(y)
                val type = when {
                    y < 150f -> 0
                    y < 400f -> 1
                    y < 700f -> 2
                    else -> 3
                }

                veins.add(
                    Vein(
                        phi = phi,
                        y = y,
                        radius = 0.95f + type * 0.12f,
                        type = type,
                        maxHp = hp,
                        reward = reward,
                        hp = hp
                    )
                )
            }
            y += 5f
        }

        val coreHp = 60000.0
        veins.add(
            Vein(
                phi = 0f,
                y = MAX_DEPTH,
                radius = 3.0f,
                type = 4,
                maxHp = coreHp,
                reward = 50000.0,
                hp = coreHp,
                isCore = true
            )
        )
    }

    private fun pickDps(): Double {
        if (cheatInstant) return 99999999.0
        return 10.0 * (1.0 + pickLv * 0.55) * 1.06.pow(pickLv.toDouble())
    }

    private fun drillDps(): Double {
        if (cheatInstant) return 99999999.0
        return 4.0 * (1.0 + drillLv * 0.6) * 1.06.pow(drillLv.toDouble())
    }

    private fun moveSpeed(): Float {
        return 10f + speedLv * 2.5f
    }

    private fun pickCost(): Double {
        return 18.0 * 1.21.pow(pickLv.toDouble())
    }

    private fun drillCost(): Double {
        return 28.0 * 1.22.pow(drillLv.toDouble())
    }

    private fun speedCost(): Double {
        return 15.0 * 1.28.pow(speedLv.toDouble())
    }

    private fun fmt(v: Double): String {
        return when {
            v >= 1_000_000_000 -> String.format(Locale.US, "%.1fB", v / 1_000_000_000)
            v >= 1_000_000 -> String.format(Locale.US, "%.1fM", v / 1_000_000)
            v >= 1000 -> String.format(Locale.US, "%.1fK", v / 1000)
            v >= 10 -> String.format(Locale.US, "%.0f", v)
            else -> String.format(Locale.US, "%.1f", v)
        }
    }

    private fun resetGame() {
        ore = 0.0
        pickLv = 0
        drillLv = 0
        speedLv = 0
        camY = 0f
        yaw = 0f
        elapsed = 0f
        won = false
        winTime = 0f
        texts.clear()
        particles.clear()
        cheatInstant = false
        cheatOpen = false

        generateWorld()
        Toast.makeText(context, "重新开始", Toast.LENGTH_SHORT).show()
    }

    private fun addText(wx: Float, wy: Float, str: String, color: Int = Color.rgb(255, 235, 150)) {
        texts.add(FloatText(wx, wy, str, 1.3f, color))
    }

    private fun burst(sx: Float, sy: Float, color: Int) {
        repeat(14) {
            particles.add(
                Particle(
                    x = sx,
                    y = sy,
                    vx = (Random.nextFloat() - 0.5f) * 260f,
                    vy = (Random.nextFloat() - 0.5f) * 260f,
                    life = 1f,
                    color = color
                )
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private fun hit(x: Float, y: Float, bx: Float, by: Float, bw: Float, bh: Float): Boolean {
        return x >= bx && x <= bx + bw && y >= by && y <= by + bh
    }

    private fun wDp(): Float = width / d
    private fun hDp(): Float = height / d

    private fun cheatButtonRect(index: Int, w: Float, h: Float): FloatArray {
        val panelX = w * 0.44f
        val panelY = 58f
        val colW = (w * 0.54f - 20f) / 2f
        val rowH = 36f
        val col = index % 2
        val row = index / 2
        val bx = panelX + 8f + col * (colW + 4f)
        val by = panelY + 26f + row * (rowH + 4f)
        return floatArrayOf(bx, by, colW, rowH)
    }

    private fun handleCheatClick(index: Int) {
        when (index) {
            0 -> {
                ore += 1000.0
                addText(0f, camY, "+1000矿")
            }
            1 -> {
                ore += 50000.0
                addText(0f, camY, "+5万矿")
            }
            2 -> pickLv += 10
            3 -> drillLv += 10
            4 -> speedLv += 5
            5 -> cheatInstant = !cheatInstant
            6 -> camY = 900f
            7 -> camY = 1000f
            8 -> {
                won = true
                winTime = elapsed
            }
            9 -> cheatOpen = false
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = wDp()
        val h = hDp()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {

                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val x = event.getX(idx) / d
                val y = event.getY(idx) / d

                if (won) {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) resetGame()
                    return true
                }

                if (hit(x, y, w - 104f, 12f, 92f, 38f)) {
                    cheatOpen = !cheatOpen
                    return true
                }

                if (cheatOpen) {
                    val panelX = w * 0.44f
                    val panelW = w * 0.54f
                    val panelY = 58f
                    val panelH = 230f

                    if (hit(x, y, panelX, panelY, panelW, panelH)) {
                        for (i in 0 until 10) {
                            val r = cheatButtonRect(i, w, h)
                            if (hit(x, y, r[0], r[1], r[2], r[3])) {
                                handleCheatClick(i)
                                return true
                            }
                        }
                        return true
                    }
                }

                if (hit(x, y, 150f, h - 96f, 140f, 74f)) {
                    val c = pickCost()
                    if (ore >= c) {
                        ore -= c
                        pickLv++
                    }
                    return true
                }

                if (hit(x, y, 298f, h - 96f, 140f, 74f)) {
                    val c = drillCost()
                    if (ore >= c) {
                        ore -= c
                        drillLv++
                    }
                    return true
                }

                if (hit(x, y, 446f, h - 96f, 140f, 74f)) {
                    val c = speedCost()
                    if (ore >= c) {
                        ore -= c
                        speedLv++
                    }
                    return true
                }

                if (hit(x, y, 20f, h - 96f, 100f, 42f)) {
                    upPointer = pid
                    upHeld = true
                    return true
                }

                if (hit(x, y, 20f, h - 48f, 100f, 42f)) {
                    downPointer = pid
                    downHeld = true
                    return true
                }

                if (lookPointer == -1) {
                    lookPointer = pid
                    lastLookX = x
                    manualBoost = true
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    val x = event.getX(i) / d

                    if (pid == lookPointer) {
                        val dx = x - lastLookX
                        yaw -= dx * 0.006f
                        lastLookX = x
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_CANCEL -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)

                if (pid == upPointer) {
                    upPointer = -1
                    upHeld = false
                }
                if (pid == downPointer) {
                    downPointer = -1
                    downHeld = false
                }
                if (pid == lookPointer) {
                    lookPointer = -1
                    manualBoost = false
                }

                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    upHeld = false
                    downHeld = false
                    manualBoost = false
                    upPointer = -1
                    downPointer = -1
                    lookPointer = -1
                }
                return true
            }
        }
        return true
    }

    private fun project(phi: Float, y: Float, radius: Float, w: Float, h: Float): FloatArray? {
        val wx = radius * sin(phi)
        val wz = radius * cos(phi)

        val cosY = cos(yaw)
        val sinY = sin(yaw)

        val rx = wx * cosY - wz * sinY
        val rz = wx * sinY + wz * cosY

        if (rz <= 0.55f) return null

        val fX = w * 0.55f
        val fY = h * 0.60f
        val ry = y - camY

        val sx = w / 2f + (rx / rz) * fX
        val sy = h / 2f + (ry / rz) * fY
        val scale = fY / rz

        return floatArrayOf(sx, sy, scale, rx, rz)
    }

    private fun update(dt: Float) {
        if (won) {
            winTime = elapsed
            return
        }

        elapsed += dt

        if (upHeld) camY -= moveSpeed() * dt
        if (downHeld) camY += moveSpeed() * dt
        camY = camY.coerceIn(0f, MAX_DEPTH)

        val w = wDp()
        val h = hDp()

        var bestVein: Vein? = null
        var bestDist = Float.MAX_VALUE

        for (v in veins) {
            if (v.respawn > 0f) continue

            val p = project(v.phi, v.y, 5.15f, w, h) ?: continue
            val sx = p[0]
            val sy = p[1]

            if (sx < -80f || sx > w + 80f || sy < -80f || sy > h + 80f) continue

            val dist = hypot(sx - w / 2f, sy - h / 2f)
            val hitRadius = max(56f, p[2] * v.radius * 0.9f)

            if (dist < hitRadius && dist < bestDist) {
                bestDist = dist
                bestVein = v
            }
        }

        currentTarget = bestVein

        if (bestVein != null) {
            val boost = if (manualBoost) 1.6 else 1.0
            bestVein.hp -= pickDps() * boost * dt
            bestVein.flash = 0.15f

            if (bestVein.hp <= 0.0) {
                breakVein(bestVein, w, h)
            }
        }

        var drillTarget: Vein? = null
        var drillBest = Float.MAX_VALUE

        for (v in veins) {
            if (v.respawn > 0f) continue
            if (abs(v.y - camY) > 12f) continue

            val d2 = abs(v.y - camY) + abs(angleDiff(v.phi, yaw)) * 0.5f
            if (d2 < drillBest) {
                drillBest = d2
                drillTarget = v
            }
        }

        if (drillTarget != null) {
            drillTarget.hp -= drillDps() * dt
            drillTarget.flash = 0.08f

            if (drillTarget.hp <= 0.0) {
                breakVein(drillTarget, w, h)
            }
        }

        for (v in veins) {
            if (v.respawn > 0f) {
                v.respawn -= dt
                if (v.respawn <= 0f) {
                    v.hp = v.maxHp
                }
            }
            if (v.flash > 0f) v.flash = max(0f, v.flash - dt * 2.5f)
        }

        for (i in texts.indices.reversed()) {
            val t = texts[i]
            t.y += 2.5f * dt
            t.life -= dt
            if (t.life <= 0f) texts.removeAt(i)
        }

        for (i in particles.indices.reversed()) {
            val p = particles[i]
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.life -= dt * 1.8f
            if (p.life <= 0f) particles.removeAt(i)
        }
    }

    private fun angleDiff(a: Float, b: Float): Float {
        var diff = a - b
        while (diff > PI.toFloat()) diff -= (PI * 2).toFloat()
        while (diff < -PI.toFloat()) diff += (PI * 2).toFloat()
        return diff
    }

    private fun breakVein(v: Vein, w: Float, h: Float) {
        if (v.isCore) {
            won = true
            winTime = elapsed
            v.respawn = 9999f
            addText(v.phi, v.y, "地心晶核破碎！", Color.rgb(120, 255, 255))
            val p = project(v.phi, v.y, 5.15f, w, h)
            if (p != null) burst(p[0], p[1], Color.rgb(120, 255, 255))
            return
        }

        ore += v.reward
        addText(v.phi, v.y, "+${fmt(v.reward)}矿", Color.rgb(255, 230, 120))

        val p = project(v.phi, v.y, 5.15f, w, h)
        if (p != null) {
            val color = when (v.type) {
                0 -> Color.rgb(180, 170, 160)
                1 -> Color.rgb(255, 150, 80)
                2 -> Color.rgb(255, 215, 80)
                else -> Color.rgb(160, 110, 255)
            }
            burst(p[0], p[1], color)
        }

        v.respawn = 0.9f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(d, d)

        val w = wDp()
        val h = hDp()

        drawScene(canvas, w, h)
        drawHud(canvas, w, h)
        drawControls(canvas, w, h)

        if (cheatOpen) drawCheatPanel(canvas, w, h)
        if (won) drawWin(canvas, w, h)

        canvas.restore()
    }

    private fun zoneBaseColor(depth: Float): Int {
        return when {
            depth < 200f -> Color.rgb(48, 40, 35)
            depth < 400f -> Color.rgb(55, 43, 36)
            depth < 600f -> Color.rgb(44, 40, 52)
            depth < 800f -> Color.rgb(36, 34, 50)
            else -> Color.rgb(26, 24, 42)
        }
    }

    private fun drawScene(canvas: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            Color.rgb(18, 16, 22),
            Color.rgb(8, 7, 12),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        val fX = w * 0.55f
        val fY = h * 0.60f
        val cosY = cos(yaw)
        val sinY = sin(yaw)

        val dphiStep = 0.13f
        val lyStep = 4f

        val startLy = floor((camY - 16f) / lyStep) * lyStep
        val endLy = camY + 16f

        var dphi = -0.85f
        while (dphi < 0.85f) {
            val p0 = dphi
            val p1 = dphi + dphiStep

            var ly = startLy
            while (ly < endLy) {
                val l0 = ly
                val l1 = ly + lyStep

                fun wallPoint(dp: Float, yy: Float): FloatArray {
                    val phi = yaw + dp
                    val wx = WALL_R * sin(phi)
                    val wz = WALL_R * cos(phi)
                    val rx = wx * cosY - wz * sinY
                    val rz = wx * sinY + wz * cosY
                    val sx = w / 2f + (rx / rz) * fX
                    val sy = h / 2f + ((yy - camY) / rz) * fY
                    return floatArrayOf(sx, sy)
                }

                val a = wallPoint(p0, l0)
                val b = wallPoint(p1, l0)
                val c = wallPoint(p1, l1)
                val dpt = wallPoint(p0, l1)

                val checker = (((p0 + 1f) / dphiStep).toInt() + (ly / lyStep).toInt()) % 2
                val base = zoneBaseColor(camY)
                val rBase = Color.red(base)
                val gBase = Color.green(base)
                val bBase = Color.blue(base)
                val delta = if (checker == 0) -10 else 8

                paint.style = Paint.Style.FILL
                paint.color = Color.rgb(
                    (rBase + delta).coerceIn(0, 255),
                    (gBase + delta).coerceIn(0, 255),
                    (bBase + delta).coerceIn(0, 255)
                )

                path.reset()
                path.moveTo(a[0], a[1])
                path.lineTo(b[0], b[1])
                path.lineTo(c[0], c[1])
                path.lineTo(dpt[0], dpt[1])
                path.close()
                canvas.drawPath(path, paint)

                ly += lyStep
            }
            dphi += dphiStep
        }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.color = Color.argb(40, 255, 255, 255)

        var ringY = floor(camY / 10f) * 10f - 20f
        while (ringY <= camY + 20f) {
            path.reset()
            var first = true
            var dp = -0.82f
            while (dp <= 0.82f) {
                val phi = yaw + dp
                val wx = WALL_R * sin(phi)
                val wz = WALL_R * cos(phi)
                val rx = wx * cosY - wz * sinY
                val rz = wx * sinY + wz * cosY
                if (rz > 0.5f) {
                    val sx = w / 2f + (rx / rz) * fX
                    val sy = h / 2f + ((ringY - camY) / rz) * fY
                    if (first) {
                        path.moveTo(sx, sy)
                        first = false
                    } else {
                        path.lineTo(sx, sy)
                    }
                }
                dp += 0.08f
            }
            canvas.drawPath(path, paint)
            ringY += 10f
        }

        for (v in veins) {
            if (v.respawn > 0f) continue

            val p = project(v.phi, v.y, 5.12f, w, h) ?: continue
            val sx = p[0]
            val sy = p[1]
            val scale = p[2]
            val radiusPx = v.radius * scale

            if (sx < -120f || sx > w + 120f || sy < -120f || sy > h + 120f) continue

            val baseColor = when (v.type) {
                0 -> Color.rgb(150, 140, 130)
                1 -> Color.rgb(215, 125, 65)
                2 -> Color.rgb(245, 200, 70)
                3 -> Color.rgb(145, 100, 245)
                else -> Color.rgb(110, 255, 245)
            }

            val hpRatio = (v.hp / v.maxHp).coerceIn(0.0, 1.0).toFloat()

            paint.style = Paint.Style.FILL
            paint.color = Color.argb(
                if (v.isCore) 80 else 45,
                Color.red(baseColor),
                Color.green(baseColor),
                Color.blue(baseColor)
            )
            canvas.drawCircle(sx, sy, radiusPx * 1.45f, paint)

            path.reset()
            val r = radiusPx
            path.moveTo(sx, sy - r)
            path.lineTo(sx + r * 0.78f, sy - r * 0.15f)
            path.lineTo(sx + r * 0.55f, sy + r * 0.85f)
            path.lineTo(sx - r * 0.55f, sy + r * 0.85f)
            path.lineTo(sx - r * 0.78f, sy - r * 0.15f)
            path.close()

            paint.color = if (v.flash > 0.02f) {
                Color.WHITE
            } else {
                Color.rgb(
                    (Color.red(baseColor) * (0.55f + hpRatio * 0.45f)).toInt(),
                    (Color.green(baseColor) * (0.55f + hpRatio * 0.45f)).toInt(),
                    (Color.blue(baseColor) * (0.55f + hpRatio * 0.45f)).toInt()
                )
            }
            canvas.drawPath(path, paint)

            paint.color = Color.argb(150, 255, 255, 255)
            canvas.drawCircle(sx - r * 0.25f, sy - r * 0.25f, r * 0.18f, paint)

            if (!v.isCore) {
                val bw = max(24f, r * 1.2f)
                val bh = 4f
                paint.color = Color.argb(160, 0, 0, 0)
                canvas.drawRect(sx - bw / 2f, sy + r + 6f, sx + bw / 2f, sy + r + 6f + bh, paint)
                paint.color = Color.rgb(110, 240, 140)
                canvas.drawRect(
                    sx - bw / 2f,
                    sy + r + 6f,
                    sx - bw / 2f + bw * hpRatio,
                    sy + r + 6f + bh,
                    paint
                )
            }
        }

        if (camY > 900f && !won) {
            val core = veins.lastOrNull { it.isCore }
            if (core != null && core.respawn <= 0f) {
                val p = project(core.phi, core.y, 5.12f, w, h)
                if (p == null || p[0] < 0 || p[0] > w || p[1] < 0 || p[1] > h) {
                    paint.color = Color.argb(220, 100, 255, 245)
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = 13f
                    canvas.drawText("← 转动视角寻找地心晶核 →", w / 2f, 90f, paint)
                }
            }
        }

        drawTool(canvas, w, h)

        val cx = w / 2f
        val cy = h / 2f

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = if (currentTarget != null) Color.rgb(255, 235, 120) else Color.argb(180, 255, 255, 255)
        canvas.drawCircle(cx, cy, 13f, paint)

        canvas.drawLine(cx - 22f, cy, cx - 8f, cy, paint)
        canvas.drawLine(cx + 8f, cy, cx + 22f, cy, paint)
        canvas.drawLine(cx, cy - 22f, cx, cy - 8f, paint)
        canvas.drawLine(cx, cy + 8f, cx, cy + 22f, paint)

        val target = currentTarget
        if (target != null && !won) {
            val ratio = (target.hp / target.maxHp).coerceIn(0.0, 1.0).toFloat()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4f
            paint.color = Color.argb(70, 255, 255, 255)
            canvas.drawCircle(cx, cy, 28f, paint)

            paint.color = if (manualBoost) Color.rgb(255, 210, 80) else Color.rgb(100, 220, 255)
            canvas.drawArc(
                cx - 28f,
                cy - 28f,
                cx + 28f,
                cy + 28f,
                -90f,
                360f * ratio,
                false,
                paint
            )
        }

        paint.style = Paint.Style.FILL
        for (p in particles) {
            paint.color = p.color
            paint.alpha = (255f * p.life.coerceIn(0f, 1f)).toInt()
            canvas.drawCircle(p.x, p.y, 3f * p.life + 1f, paint)
        }
        paint.alpha = 255

        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 11f
        paint.isFakeBoldText = true
        for (t in texts) {
            val sx = w / 2f + (angleDiff(t.phiForText(), yaw) * 0.7f) * w
            val sy = h / 2f - (t.y - camY) * 20f
            val alpha = (255f * (t.life / 1.3f).coerceIn(0f, 1f)).toInt()
            paint.color = Color.argb(alpha, Color.red(t.color), Color.green(t.color), Color.blue(t.color))
            canvas.drawText(t.text, sx.coerceIn(40f, w - 40f), sy, paint)
        }
        paint.isFakeBoldText = false
    }

    private fun FloatText.phiForText(): Float {
        return yaw
    }

    private fun drawTool(canvas: Canvas, w: Float, h: Float) {
        val bob = if (currentTarget != null) {
            sin(elapsed * 18f) * 4f
        } else {
            sin(elapsed * 3f) * 2f
        }

        val baseX = w * 0.68f
        val baseY = h + 20f + bob

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 7f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.rgb(90, 65, 45)
        canvas.drawLine(baseX, baseY, baseX - 70f, baseY - 110f, paint)

        paint.strokeWidth = 5f
        paint.color = Color.rgb(170, 190, 210)
        canvas.drawLine(
            baseX - 98f, baseY - 94f,
            baseX - 42f, baseY - 126f,
            paint
        )
    }

    private fun drawHud(canvas: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(175, 6, 10, 18)
        canvas.drawRoundRect(12f, 12f, 238f, 92f, 10f, 10f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f
        paint.color = Color.argb(60, 255, 255, 255)
        canvas.drawRoundRect(12f, 12f, 238f, 92f, 10f, 10f, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.isFakeBoldText = true
        paint.textSize = 13f
        paint.color = Color.rgb(255, 235, 160)
        canvas.drawText("矿石: ${fmt(ore)}", 22f, 34f, paint)

        paint.textSize = 11f
        paint.color = Color.WHITE
        canvas.drawText("深度: ${camY.toInt()}m / ${MAX_DEPTH.toInt()}m", 22f, 54f, paint)

        paint.isFakeBoldText = false
        paint.textSize = 9.5f
        paint.color = Color.argb(210, 180, 225, 255)
        canvas.drawText("镐力: ${fmt(pickDps())}/s", 22f, 72f, paint)
        canvas.drawText("自动钻机: ${fmt(drillDps())}/s", 120f, 72f, paint)

        val zone = zoneOf(camY)
        val zoneName = when (zone) {
            0 -> "浅层煤矿"
            1 -> "铜铁矿层"
            2 -> "金银矿层"
            3 -> "紫晶矿层"
            else -> "地心附近"
        }
        paint.color = Color.argb(200, 255, 200, 140)
        canvas.drawText("当前层: $zoneName", 22f, 86f, paint)

        paint.style = Paint.Style.FILL
        paint.color = if (cheatOpen) Color.argb(220, 190, 70, 70) else Color.argb(190, 30, 42, 66)
        canvas.drawRoundRect(w - 104f, 12f, w - 12f, 50f, 9f, 9f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f
        paint.color = Color.argb(120, 255, 255, 255)
        canvas.drawRoundRect(w - 104f, 12f, w - 12f, 50f, 9f, 9f, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = 12f
        paint.color = Color.WHITE
        canvas.drawText("作弊器", w - 58f, 36f, paint)
        paint.isFakeBoldText = false
    }

    private fun drawControls(canvas: Canvas, w: Float, h: Float) {
        drawSimpleButton(
            canvas, 20f, h - 96f, 100f, 42f,
            "▲ 上升",
            upHeld,
            Color.rgb(70, 150, 235)
        )

        drawSimpleButton(
            canvas, 20f, h - 48f, 100f, 42f,
            "▼ 下降",
            downHeld,
            Color.rgb(70, 150, 235)
        )

        drawUpgradeButton(
            canvas, 150f, h - 96f, 140f, 74f,
            "镐力 Lv$pickLv",
            "矿石 ${fmt(pickCost())}",
            ore >= pickCost()
        )

        drawUpgradeButton(
            canvas, 298f, h - 96f, 140f, 74f,
            "钻机 Lv$drillLv",
            "矿石 ${fmt(drillCost())}",
            ore >= drillCost()
        )

        drawUpgradeButton(
            canvas, 446f, h - 96f, 140f, 74f,
            "升降 Lv$speedLv",
            "矿石 ${fmt(speedCost())}",
            ore >= speedCost()
        )
    }

    private fun drawSimpleButton(
        canvas: Canvas,
        x: Float, y: Float, bw: Float, bh: Float,
        text: String,
        active: Boolean,
        accent: Int
    ) {
        paint.style = Paint.Style.FILL
        paint.color = if (active) {
            Color.argb(220, Color.red(accent), Color.green(accent), Color.blue(accent))
        } else {
            Color.argb(180, 26, 34, 48)
        }
        canvas.drawRoundRect(x, y, x + bw, y + bh, 9f, 9f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.3f
        paint.color = Color.argb(140, 255, 255, 255)
        canvas.drawRoundRect(x, y, x + bw, y + bh, 9f, 9f, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = 12f
        paint.color = Color.WHITE
        canvas.drawText(text, x + bw / 2f, y + bh / 2f + 4f, paint)
        paint.isFakeBoldText = false
    }

    private fun drawUpgradeButton(
        canvas: Canvas,
        x: Float, y: Float, bw: Float, bh: Float,
        title: String,
        cost: String,
        enabled: Boolean
    ) {
        paint.style = Paint.Style.FILL
        paint.color = if (enabled) Color.argb(215, 22, 44, 68) else Color.argb(160, 20, 22, 28)
        canvas.drawRoundRect(x, y, x + bw, y + bh, 10f, 10f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f
        paint.color = if (enabled) Color.rgb(95, 205, 255) else Color.argb(75, 255, 255, 255)
        canvas.drawRoundRect(x, y, x + bw, y + bh, 10f, 10f, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = 11.5f
        paint.color = if (enabled) Color.WHITE else Color.argb(145, 255, 255, 255)
        canvas.drawText(title, x + bw / 2f, y + 26f, paint)

        paint.isFakeBoldText = false
        paint.textSize = 10f
        paint.color = if (enabled) Color.rgb(255, 230, 120) else Color.argb(110, 255, 255, 255)
        canvas.drawText(cost, x + bw / 2f, y + 50f, paint)

        paint.textSize = 8.5f
        paint.color = Color.argb(150, 180, 220, 255)
        canvas.drawText("点击升级", x + bw / 2f, y + 66f, paint)
    }

    private fun drawCheatPanel(canvas: Canvas, w: Float, h: Float) {
        val panelX = w * 0.44f
        val panelW = w * 0.54f
        val panelY = 58f
        val panelH = 230f

        paint.style = Paint.Style.FILL
        paint.color = Color.argb(235, 14, 16, 26)
        canvas.drawRoundRect(panelX, panelY, panelX + panelW, panelY + panelH, 10f, 10f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.color = Color.rgb(255, 110, 110)
        canvas.drawRoundRect(panelX, panelY, panelX + panelW, panelY + panelH, 10f, 10f, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.isFakeBoldText = true
        paint.textSize = 12f
        paint.color = Color.rgb(255, 160, 160)
        canvas.drawText("手动作弊器（点击生效）", panelX + 10f, panelY + 19f, paint)
        paint.isFakeBoldText = false

        val labels = arrayOf(
            "+1千矿石",
            "+5万矿石",
            "镐力+10级",
            "钻机+10级",
            "移速+5级",
            if (cheatInstant) "秒挖: 开" else "秒挖: 关",
            "传送到900m",
            "传送到1000m",
            "一键通关",
            "关闭面板"
        )

        for (i in labels.indices) {
            val r = cheatButtonRect(i, w, h)
            val bx = r[0]
            val by = r[1]
            val bw = r[2]
            val bh = r[3]

            paint.style = Paint.Style.FILL
            paint.color = when {
                i == 5 && cheatInstant -> Color.argb(220, 200, 60, 60)
                i == 8 -> Color.argb(220, 180, 130, 30)
                i == 9 -> Color.argb(190, 50, 55, 70)
                else -> Color.argb(210, 34, 40, 58)
            }
            canvas.drawRoundRect(bx, by, bx + bw, by + bh, 6f, 6f, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = Color.argb(100, 255, 255, 255)
            canvas.drawRoundRect(bx, by, bx + bw, by + bh, 6f, 6f, paint)

            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = true
            paint.textSize = 9.5f
            paint.color = Color.WHITE
            canvas.drawText(labels[i], bx + bw / 2f, by + bh / 2f + 3.5f, paint)
            paint.isFakeBoldText = false
        }
    }

    private fun drawWin(canvas: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(195, 4, 6, 12)
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = 22f
        paint.color = Color.rgb(120, 255, 245)
        canvas.drawText("通关！你挖穿了地心晶核", w / 2f, h / 2f - 30f, paint)

        paint.isFakeBoldText = false
        paint.textSize = 13f
        paint.color = Color.WHITE
        val min = (winTime / 60f).toInt()
        val sec = (winTime % 60f).toInt()
        canvas.drawText("用时: ${min}分${sec}秒    总矿石: ${fmt(ore)}", w / 2f, h / 2f + 4f, paint)

        paint.textSize = 12f
        paint.color = Color.rgb(255, 230, 130)
        canvas.drawText("点击屏幕重新开始", w / 2f, h / 2f + 40f, paint)
    }
}
