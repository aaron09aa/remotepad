package com.remotepad.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.text.InputFilter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.HorizontalScrollView
import android.widget.Toast
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("remote", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var surface: RemoteSurface
    @Volatile private var socket: Socket? = null
    private var worker: Thread? = null
    private var outgoing = LinkedBlockingDeque<String>(1000)
    @Volatile private var connected = false
    @Volatile private var generation = 0
    @Volatile private var protocol = 1
    private var voiceDraft = ""
    private var dictationDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(17, 22, 31)) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(16, 4, 16, 4) }
        status = TextView(this).apply { text = "● Desconectado"; setTextColor(Color.LTGRAY); textSize = 13f }
        val settings = TextView(this).apply { text = "⚙ Conectar"; textSize = 15f; setTextColor(Color.WHITE); setPadding(18, 8, 18, 8); setOnClickListener { showSettings() } }
        val mode = TextView(this).apply { text = "⇄ Teclado"; textSize = 15f; setTextColor(Color.WHITE); setPadding(18, 8, 18, 8); setOnClickListener { surface.toggleMode() } }
        val voice = TextView(this).apply { text = "🎙 Voz"; contentDescription = "Dictar texto"; textSize = 15f; setTextColor(Color.WHITE); setPadding(18, 8, 18, 8); setOnClickListener { startVoice() }; setOnLongClickListener { showVoicePreview(voiceDraft); true } }
        val blender = TextView(this).apply { text = "Blender"; textSize = 15f; setTextColor(Color.WHITE); setPadding(18, 8, 18, 8) }
        bar.addView(status, LinearLayout.LayoutParams(0, -2, 1f)); bar.addView(voice); bar.addView(blender); bar.addView(mode); bar.addView(settings)
        root.addView(bar)
        val blenderBar = HorizontalScrollView(this).apply { visibility = View.GONE; isHorizontalScrollBarEnabled = true }
        val blenderButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        blenderBar.addView(blenderButtons)
        val modeButtons = mutableMapOf<String, TextView>()
        fun selectNavigation(name: String) {
            surface.setNavigation(name)
            modeButtons.forEach { (label, button) -> button.setBackgroundColor(if (label == name) Color.rgb(55, 133, 231) else Color.rgb(38, 48, 65)) }
        }
        fun addControl(label: String, action: () -> Unit): TextView {
            val dp = resources.displayMetrics.density
            val button = TextView(this).apply { text = label; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding((12*dp).toInt(), (10*dp).toInt(), (12*dp).toInt(), (10*dp).toInt()); setOnClickListener { action() } }
            blenderButtons.addView(button)
            return button
        }
        addControl("Soltar") { selectNavigation("Cursor"); send(JSONObject().put("type", "release")) }
        for (name in listOf("Cursor", "Orbitar", "Desplazar", "Derecho", "Zoom")) modeButtons[name] = addControl(name) { selectNavigation(name) }
        for ((label, key) in listOf("Centrar" to "NumDecimal", "Frente" to "Num1", "Lado" to "Num3", "Arriba" to "Num7", "Perspectiva" to "Num5", "Mover G" to "G", "Rotar R" to "R", "Escalar S" to "S", "Tab" to "Tab", "Esc" to "Esc", "Deshacer" to "Z")) {
            addControl(label) { surface.cancelGesture(); send(JSONObject().put("type", "key").put("key", key).put("ctrl", label == "Deshacer").put("physical", true)) }
        }
        blender.setOnClickListener {
            blenderBar.visibility = if (blenderBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            surface.blenderKeys = blenderBar.visibility == View.VISIBLE
            selectNavigation("Cursor")
            blender.setTextColor(if (blenderBar.visibility == View.VISIBLE) Color.rgb(105, 180, 255) else Color.WHITE)
        }
        root.addView(blenderBar)
        surface = RemoteSurface(this) { event -> send(event) }
        selectNavigation("Cursor")
        root.addView(surface, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showSettings()
    }

    private fun startVoice() {
        if (!connected) { Toast.makeText(this, "Conecta Windows antes de dictar", Toast.LENGTH_LONG).show(); return }
        if (protocol < 2) { Toast.makeText(this, "Actualiza el receptor Windows a 1.2", Toast.LENGTH_LONG).show(); return }
        surface.cancelGesture()
        try {
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-PA")
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla para escribir en Windows")
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1), 42)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No hay dictado instalado. Puedes escribir aquí o usar el micrófono de tu teclado.", Toast.LENGTH_LONG).show()
            showVoicePreview(voiceDraft)
        } catch (_: SecurityException) {
            Toast.makeText(this, "El servicio de dictado no permite usar el micrófono. Revisa sus permisos.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42 && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrBlank()) showVoicePreview(text)
            else Toast.makeText(this, "No se reconoció texto; intenta de nuevo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendText(text: String): Boolean {
        if (!connected || protocol < 2 || text.isEmpty() || text.length > 4096) return false
        val chunks = mutableListOf<String>()
        var offset = 0
        while (offset < text.length) {
            val end = text.offsetByCodePoints(offset, minOf(128, text.codePointCount(offset, text.length)))
            chunks.add(JSONObject().put("type", "text").put("text", text.substring(offset, end)).toString())
            offset = end
        }
        if (outgoing.remainingCapacity() < chunks.size) return false
        chunks.forEach { outgoing.offer(it) }
        return true
    }

    private fun showVoicePreview(text: String) {
        surface.cancelGesture()
        dictationDialog?.dismiss()
        voiceDraft = text
        val input = EditText(this).apply { setText(text); hint = "Texto para escribir en la ventana activa de Windows"; minLines = 2; maxLines = 5; filters = arrayOf(InputFilter.LengthFilter(4096)); setSelection(length()) }
        val dialog = AlertDialog.Builder(this).setTitle("Revisar dictado → Windows").setView(input)
            .setPositiveButton("Enviar", null).setNegativeButton("Cancelar", null).create()
        dictationDialog = dialog
        dialog.setOnDismissListener { voiceDraft = input.text.toString(); if (dictationDialog === dialog) dictationDialog = null }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString()
                if (sendText(value)) { input.setText(""); dialog.dismiss(); Toast.makeText(this, "Texto enviado", Toast.LENGTH_SHORT).show() }
                else input.error = "Conecta el receptor 1.2 e introduce texto (máximo 4096 caracteres)"
            }
        }
        dialog.show()
    }

    private fun showSettings() {
        surface.cancelGesture()
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 8) }
        val ip = EditText(this).apply { hint = "IP de Windows (ej. 192.168.1.20)"; setSingleLine(true); setText(prefs.getString("ip", "")) }
        val pin = EditText(this).apply { hint = "PIN de 6 dígitos"; setSingleLine(true); inputType = 2; setText(prefs.getString("pin", "")) }
        layout.addView(ip); layout.addView(pin)
        AlertDialog.Builder(this).setTitle("Conectar por Wi-Fi local").setView(layout)
            .setPositiveButton("Conectar") { _, _ ->
                val host = ip.text.toString().trim(); val code = pin.text.toString().trim()
                if (host.isEmpty() || !code.matches(Regex("[0-9]{6}"))) { updateStatus("Introduce IP y PIN de 6 dígitos"); return@setPositiveButton }
                prefs.edit().putString("ip", host).putString("pin", code).apply()
                connect(host, code)
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun connect(host: String, pin: String) {
        generation += 1
        val myGeneration = generation
        connected = false
        surface.cancelGesture()
        worker?.interrupt()
        try { socket?.close() } catch (_: Exception) {}
        val queue = LinkedBlockingDeque<String>(1000)
        outgoing = queue
        updateStatus("Conectando a $host…")
        worker = Thread {
            var current: Socket? = null
            try {
                current = Socket(); current.connect(InetSocketAddress(host, 48765), 4000)
                current.tcpNoDelay = true
                if (myGeneration != generation) { current.close(); return@Thread }
                socket = current
                val input = BufferedReader(InputStreamReader(current.getInputStream(), Charsets.UTF_8))
                val output = BufferedWriter(OutputStreamWriter(current.getOutputStream(), Charsets.UTF_8))
                output.write(JSONObject().put("type", "hello").put("pin", pin).toString() + "\n"); output.flush()
                current.soTimeout = 5000
                val response = JSONObject(input.readLine() ?: "{}")
                if (!response.optBoolean("ok")) throw IllegalStateException(response.optString("error", "PIN incorrecto"))
                protocol = response.optInt("protocol", 1)
                if (myGeneration != generation) return@Thread
                current.soTimeout = 5000
                connected = true; updateStatus("● Conectado a $host")
                while (myGeneration == generation && !current.isClosed) {
                    val msg = queue.poll(2, TimeUnit.SECONDS)
                    if (msg == null) {
                        output.write("{\"type\":\"ping\"}\n"); output.flush()
                        if (!JSONObject(input.readLine() ?: "{}").optBoolean("pong")) throw IllegalStateException("Receptor desconectado")
                        continue
                    }
                    output.write(msg); output.write("\n"); output.flush()
                }
            } catch (e: Exception) {
                if (myGeneration == generation) updateStatus("● Sin conexión: ${e.message ?: "error"}")
            } finally {
                if (myGeneration == generation) connected = false
                try { current?.close() } catch (_: Exception) {}
            }
        }.apply { isDaemon = true; start() }
    }

    private fun updateStatus(s: String) { main.post { status.text = s } }
    private fun send(event: JSONObject) {
        if (!connected) return
        if (!outgoing.offer(event.toString())) {
            connected = false
            worker?.interrupt()
            try { socket?.close() } catch (_: Exception) {}
            updateStatus("● Cola llena; vuelve a conectar")
        }
    }
    override fun onPause() { send(JSONObject().put("type", "release")); surface.cancelGesture(); super.onPause() }
    override fun onDestroy() { generation++; connected = false; try { socket?.close() } catch (_: Exception) {}; worker?.interrupt(); super.onDestroy() }
}

private data class Key(val label: String, val weight: Float = 1f)
private data class Hit(val label: String, val rect: RectF)

private class RemoteSurface(context: Context, val emit: (JSONObject) -> Unit) : View(context) {
    private val paint = Paint(3)
    private val bg = Color.rgb(27, 35, 48)
    private val keyBg = Color.rgb(55, 68, 87)
    private val accent = Color.rgb(55, 133, 231)
    private val hits = ArrayList<Hit>()
    private var keyboard = false
    private var shift = false
    private var ctrl = false
    private var alt = false
    private var win = false
    private var caps = false
    private var pointerX = 0f
    private var pointerY = 0f
    private var lastScrollY = 0f
    private var downX = 0f
    private var downY = 0f
    private var gestureMoved = false
    private var dragging = false
    private var scrolling = false
    private var pendingHit: String? = null
    var blenderKeys = false
    private var navigation = "Cursor"
    private var buttonPointerId = -1
    private var movingPointerId = -1
    private var dragButton = "left"
    private var residualX = 0f
    private var residualY = 0f
    private val hold = Runnable {
        if (!keyboard && !scrolling && !gestureMoved && navigation == "Cursor" && buttonPointerId < 0 && downY < height - buttonHeight()) {
            beginDrag("left")
        }
    }
    private val density = resources.displayMetrics.density
    private val edge = 26f * density
    private val shifted = "1234567890-=[]\\;',./".zip("!@#$%^&*()_+{}|:\"<>?").associate { it.first.toString() to it.second.toString() }
    private val rows = listOf(
        listOf(Key("Esc", 1.2f), Key("F1"), Key("F2"), Key("F3"), Key("F4"), Key("F5"), Key("F6"), Key("F7"), Key("F8"), Key("F9"), Key("F10"), Key("F11"), Key("F12"), Key("Del", 1.2f)),
        "1234567890".map { Key(it.toString()) } + listOf(Key("-"), Key("="), Key("Backspace", 2.4f)),
        listOf(Key("Tab", 1.5f)) + "QWERTYUIOP".map { Key(it.toString()) } + listOf(Key("["), Key("]"), Key("\\", 1.5f)),
        listOf(Key("Caps", 1.8f)) + "ASDFGHJKLÑ".map { Key(it.toString()) } + listOf(Key(";"), Key("'"), Key("Enter", 2.2f)),
        listOf(Key("Shift", 2.3f)) + "ZXCVBNM".map { Key(it.toString()) } + listOf(Key(","), Key("."), Key("/"), Key("↑"), Key("Shift", 2.3f)),
        listOf(Key("Ctrl", 1.6f), Key("Win", 1.5f), Key("Alt", 1.5f), Key("Space", 7f), Key("Alt", 1.5f), Key("Ctrl", 1.6f), Key("←"), Key("↓"), Key("→"))
    )
    init { isClickable = true }
    private fun buttonHeight() = (54f * density).coerceAtMost(height * .25f)
    private fun beginDrag(button: String, withShift: Boolean = false) { dragButton = button; dragging = true; event("mouse_down", "button" to button, "shift" to withShift); invalidate() }
    fun cancelGesture() { removeCallbacks(hold); if (dragging) event("release"); dragging = false; scrolling = false; pendingHit = null; buttonPointerId = -1; movingPointerId = -1; residualX = 0f; residualY = 0f; invalidate() }
    fun setNavigation(name: String) { cancelGesture(); shift = false; ctrl = false; alt = false; win = false; navigation = name; keyboard = false; invalidate() }
    fun toggleMode() { cancelGesture(); keyboard = !keyboard; emit(JSONObject().put("type", "release")); invalidate() }
    private fun event(type: String, vararg pairs: Pair<String, Any>) {
        val j = JSONObject().put("type", type); pairs.forEach { j.put(it.first, it.second) }; emit(j)
    }
    private fun drawText(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int = Color.WHITE) {
        paint.color = color; paint.textSize = size * density; paint.textAlign = Paint.Align.CENTER; paint.style = Paint.Style.FILL
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
    }
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(bg)
        if (keyboard) drawKeyboard(canvas) else drawPad(canvas)
    }
    private fun drawPad(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val buttonH = (54f * density).coerceAtMost(h * .25f)
        paint.color = Color.rgb(38, 48, 65); canvas.drawRoundRect(RectF(10f, 8f, w - 10f, h - buttonH - 6f), 18f, 18f, paint)
        val title = when (navigation) { "Orbitar" -> "ORBITAR · Botón central"; "Desplazar" -> "DESPLAZAR · Shift + central"; "Derecho" -> "ARRASTRE DERECHO"; "Zoom" -> "ZOOM"; else -> "TRACKPAD" }
        drawText(canvas, title, w / 2, (h - buttonH) / 2 - 18f * density, 19f, if (dragging) accent else Color.WHITE)
        val hint = if (navigation == "Cursor") "Un dedo: cursor · Dos dedos: scroll" else "Desliza un dedo · Al levantarlo se suelta el botón"
        drawText(canvas, hint, w / 2, (h - buttonH) / 2 + 14f * density, 12f, Color.rgb(162, 178, 199))
        drawText(canvas, "Mantén un botón abajo y mueve otro dedo arriba", w / 2, (h - buttonH) / 2 + 38f * density, 11f, Color.rgb(162, 178, 199))
        val gap = 8f * density; val bw = (w - 5 * gap) / 4f
        for ((i, name) in listOf("IZQUIERDO", "CENTRAL", "SCROLL ↑ / ↓", "DERECHO").withIndex()) {
            val left = gap + i * (bw + gap)
            paint.color = if (dragging && listOf("left", "middle", "scroll", "right")[i] == dragButton) accent else keyBg
            canvas.drawRoundRect(RectF(left, h - buttonH, left + bw, h - gap), 12f, 12f, paint)
            drawText(canvas, name, left + bw / 2, h - (buttonH + gap) / 2, 12f)
        }
    }
    private fun drawKeyboard(canvas: Canvas) {
        hits.clear(); val gap = 4f * density; val pad = 7f * density; val rowH = (height - pad * 2 - gap * 5) / 6f
        rows.forEachIndexed { r, row ->
            val total = row.sumOf { it.weight.toDouble() }.toFloat()
            val available = width - pad * 2 - gap * (row.size - 1)
            var x = pad
            row.forEach { key ->
                val kw = available * key.weight / total
                val rect = RectF(x, pad + r * (rowH + gap), x + kw, pad + r * (rowH + gap) + rowH)
                hits.add(Hit(key.label, rect))
                val selected = when (key.label) { "Shift" -> shift; "Ctrl" -> ctrl; "Alt" -> alt; "Win" -> win; "Caps" -> caps; else -> false }
                paint.color = if (selected) accent else keyBg
                canvas.drawRoundRect(rect, 7f * density, 7f * density, paint)
                val label = if (key.label.length == 1 && key.label[0].isLetter() && !(shift xor caps)) key.label.lowercase() else if (shift) shifted[key.label] ?: key.label else key.label
                drawText(canvas, label, rect.centerX(), rect.centerY(), if (label.length > 5) 10f else 14f)
                x += kw + gap
            }
        }
    }
    private fun pressKey(key: String) {
        when (key) {
            "Shift" -> shift = !shift
            "Ctrl" -> ctrl = !ctrl
            "Alt" -> alt = !alt
            "Win" -> win = !win
            "Caps" -> caps = !caps
            else -> {
                val sentKey = if (shift && !ctrl && !alt && !win) shifted[key] ?: key else key
                event("key", "key" to sentKey, "shift" to shift, "ctrl" to ctrl, "alt" to alt, "win" to win, "caps" to caps, "physical" to blenderKeys)
                shift = false; ctrl = false; alt = false; win = false
            }
        }
        invalidate()
    }
    private fun bottomButton(x: Float): Int = (x / (width / 4f)).toInt().coerceIn(0, 3)
    private fun moveCursor(x: Float, y: Float) {
        residualX += (x - pointerX) / density * 1.35f
        residualY += (y - pointerY) / density * 1.35f
        val dx = residualX.roundToInt(); val dy = residualY.roundToInt()
        residualX -= dx; residualY -= dy
        if (dx != 0 || dy != 0) event("move", "dx" to dx, "dy" to dy)
        pointerX = x; pointerY = y
    }
    private fun scrollAt(y: Float) {
        val steps = ((y - lastScrollY) / (12f * density)).toInt().coerceIn(-8, 8)
        if (steps != 0) { event("scroll", "delta" to steps); lastScrollY += steps * 12f * density }
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        if (keyboard) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pendingHit = hits.firstOrNull { it.rect.contains(x, y) }?.label; return true }
                MotionEvent.ACTION_UP -> { val hit = hits.firstOrNull { it.rect.contains(x, y) }?.label; if (hit != null && hit == pendingHit) pressKey(hit); pendingHit = null; return true }
                MotionEvent.ACTION_CANCEL -> { pendingHit = null; return true }
            }
            return true
        }
        val buttonH = buttonHeight()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelGesture()
                downX = x; downY = y; pointerX = x; pointerY = y; lastScrollY = y; gestureMoved = false
                movingPointerId = e.getPointerId(0)
                if (y > height - buttonH) {
                    val button = listOf("left", "middle", "scroll", "right")[bottomButton(x)]
                    if (button != "scroll") { buttonPointerId = movingPointerId; beginDrag(button) }
                } else when (navigation) {
                    "Orbitar" -> beginDrag("middle")
                    "Desplazar" -> beginDrag("middle", true)
                    "Derecho" -> beginDrag("right")
                    "Zoom" -> Unit
                    else -> postDelayed(hold, 550)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(hold)
                if (buttonPointerId >= 0) {
                    val i = e.actionIndex
                    if (e.getY(i) < height - buttonH) {
                        movingPointerId = e.getPointerId(i); pointerX = e.getX(i); pointerY = e.getY(i)
                    }
                } else if (navigation == "Cursor" && e.pointerCount >= 2) {
                    if (dragging) { event("release"); dragging = false; invalidate() }
                    scrolling = true; lastScrollY = (e.getY(0) + e.getY(1)) / 2f
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = e.findPointerIndex(movingPointerId)
                if (index < 0) return true
                val mx = e.getX(index); val my = e.getY(index)
                if (buttonPointerId >= 0) {
                    moveCursor(mx, my)
                } else if (scrolling) {
                    if (e.pointerCount >= 2) scrollAt((e.getY(0) + e.getY(1)) / 2f)
                } else if (downY >= height - buttonH || navigation == "Zoom") {
                    scrollAt(my)
                } else {
                    if (abs(mx - downX) > 8f * density || abs(my - downY) > 8f * density) { gestureMoved = true; removeCallbacks(hold) }
                    if (navigation == "Cursor" && !dragging) {
                        if ((downX < edge && mx - downX > 95f * density) || (downX > width - edge && downX - mx > 95f * density)) { toggleMode(); return true }
                    }
                    if (navigation != "Cursor" || dragging || (downX >= edge && downX <= width - edge)) moveCursor(mx, my)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = e.getPointerId(e.actionIndex)
                if (buttonPointerId >= 0) {
                    if (lifted == buttonPointerId) {
                        cancelGesture(); scrolling = true; gestureMoved = true
                    } else if (lifted == movingPointerId) {
                        movingPointerId = buttonPointerId
                        val i = e.findPointerIndex(movingPointerId)
                        if (i >= 0) { pointerX = e.getX(i); pointerY = e.getY(i) }
                    }
                } else if (navigation != "Cursor" && lifted == movingPointerId) {
                    cancelGesture(); scrolling = true; gestureMoved = true
                } else scrolling = true
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                if (dragging) event("release")
                else if (navigation == "Cursor" && !scrolling && !gestureMoved && downY < height - buttonH) event("click", "button" to "left")
                dragging = false; cancelGesture(); performClick(); return true
            }
            MotionEvent.ACTION_CANCEL -> { cancelGesture(); return true }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
