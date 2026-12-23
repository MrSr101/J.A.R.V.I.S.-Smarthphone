package pt.jarvis.telemovel

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** A bolinha da Jarvis por cima das outras apps: tocar fala ou cala, segurar abre a app, arrastar muda de sítio. */
@SuppressLint("ViewConstructor")
class Bolinha(ctx: Context, private val tocar: () -> Unit, private val abrir: () -> Unit) : View(ctx) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    private val lado = (58 * resources.displayMetrics.density).toInt()
    private val folga = 10 * resources.displayMetrics.density
    private val p = WindowManager.LayoutParams(lado, lado, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.getInt("bola_x", 0)
        y = prefs.getInt("bola_y", (260 * resources.displayMetrics.density).toInt())
    }
    private val tinta = Paint(Paint.ANTI_ALIAS_FLAG)
    private var estado = Estado.DESLIGADA
    private var x0 = 0f
    private var y0 = 0f
    private var px = 0
    private var py = 0
    private var mexeu = false
    private val segurar = Runnable { mexeu = true; abrir() }

    init {
        contentDescription = "Jarvis"
        wm.addView(this, p)
    }

    fun mostrar(e: Estado) { estado = e; contentDescription = "Jarvis: ${e.texto}"; invalidate() }

    override fun onDraw(c: Canvas) {
        val m = lado / 2f
        val vivo = estado == Estado.OUVIR || estado == Estado.FALAR || estado == Estado.PENSAR
        val pulso = if (vivo) sin(System.currentTimeMillis() % 1000 / 1000.0 * 2 * Math.PI).toFloat() * lado * .035f else 0f
        tinta.style = Paint.Style.FILL
        tinta.color = Color.parseColor("#E607101C")
        c.drawCircle(m, m, lado * .44f, tinta)
        tinta.color = estado.cor
        c.drawCircle(m, m, lado * .20f + pulso, tinta)
        tinta.style = Paint.Style.STROKE
        tinta.strokeWidth = lado * .045f
        c.drawCircle(m, m, lado * .36f, tinta)
        if (vivo) postInvalidateDelayed(50)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; px = p.x; py = p.y; mexeu = false; postDelayed(segurar, 550) }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - x0
                val dy = e.rawY - y0
                if (!mexeu && abs(dx) + abs(dy) > folga) { mexeu = true; removeCallbacks(segurar) }
                if (mexeu) { p.x = px + dx.toInt(); p.y = py + dy.toInt(); wm.updateViewLayout(this, p) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(segurar)
                if (!mexeu && e.action == MotionEvent.ACTION_UP) { performClick(); tocar() }
                else {
                    val t = resources.displayMetrics
                    p.x = min(p.x, t.widthPixels - lado).coerceAtLeast(0)
                    p.y = min(p.y, t.heightPixels - lado).coerceAtLeast(0)
                    wm.updateViewLayout(this, p)
                    prefs.edit().putInt("bola_x", p.x).putInt("bola_y", p.y).apply()
                }
            }
        }
        return true
    }

    fun tirar() { removeCallbacks(segurar); wm.removeView(this) }
}
