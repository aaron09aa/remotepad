package com.remotepad.app

import android.app.Activity
import android.app.Instrumentation
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.speech.RecognizerIntent
import org.json.JSONObject
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Real activity + TCP regression checks, with no third-party test dependencies. */
class SmokeInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        val events = CopyOnWriteArrayList<JSONObject>()
        val peers = CopyOnWriteArrayList<Socket>()
        val server = ServerSocket(48765)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val s = server.accept(); peers.add(s)
                    Thread {
                        try {
                            val input = s.getInputStream().bufferedReader()
                            val out = s.getOutputStream().bufferedWriter()
                            val hello = JSONObject(input.readLine())
                            out.write(if (hello.optString("pin") == "123456") "{\"ok\":true,\"protocol\":2}\n" else "{\"ok\":false,\"error\":\"PIN incorrecto\"}\n"); out.flush()
                            while (!s.isClosed) {
                                val msg = JSONObject(input.readLine() ?: break)
                                if (msg.optString("type") == "ping") { out.write("{\"pong\":true}\n"); out.flush() }
                                else events.add(msg)
                            }
                        } catch (_: Exception) {} finally { s.close() }
                    }.apply { isDaemon = true; start() }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        var activity: Activity? = null
        try {
            val app = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            activity = app
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            val connect = MainActivity::class.java.getDeclaredMethod("connect", String::class.java, String::class.java).apply { isAccessible = true }
            val connected = MainActivity::class.java.getDeclaredField("connected").apply { isAccessible = true }
            val surface = MainActivity::class.java.getDeclaredField("surface").apply { isAccessible = true }.get(app) as View
            fun awaitCondition(label: String, predicate: () -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 8000
                while (!predicate() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25)
                check(predicate()) { label }
            }
            fun reconnect(pin: String = "123456") { runOnMainSync { connect.invoke(app, "127.0.0.1", pin) } }
            reconnect("000000"); SystemClock.sleep(500); check(!connected.getBoolean(app)) { "Bad PIN accepted" }
            reconnect(); awaitCondition("connect") { connected.getBoolean(app) }
            val x = surface.width / 2f; val y = surface.height / 2f
            fun touch(action: Int, px: Float = x, py: Float = y) {
                runOnMainSync {
                    val e = MotionEvent.obtain(SystemClock.uptimeMillis(),SystemClock.uptimeMillis(),action,px,py,0)
                    surface.onTouchEvent(e); e.recycle()
                }
            }
            repeat(2) { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }
            awaitCondition("two taps") { events.count { it.optString("type") == "click" } >= 2 }
            check(events.filter { it.optString("type") == "click" }.sumOf { it.optInt("count",1) } == 2) { "Double tap emitted extra clicks" }
            touch(MotionEvent.ACTION_DOWN); SystemClock.sleep(650); touch(MotionEvent.ACTION_MOVE,x+80,y); touch(MotionEvent.ACTION_CANCEL)
            awaitCondition("drag cancellation") { events.any { it.optString("type") == "mouse_down" } && events.any { it.optString("type") == "release" } }
            touch(MotionEvent.ACTION_DOWN)
            fun multi(action: Int, cy: Float) {
                runOnMainSync {
                    val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id=i; toolType=MotionEvent.TOOL_TYPE_FINGER } }
                    val coords = Array(2) { i -> MotionEvent.PointerCoords().apply { this.x=x+i*100; this.y=cy; pressure=1f; size=1f } }
                    val now=SystemClock.uptimeMillis()
                    val e=MotionEvent.obtain(now,now,action,2,props,coords,0,0,1f,1f,0,0,0,0)
                    surface.onTouchEvent(e); e.recycle()
                }
            }
            multi(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),y)
            repeat(60) { multi(MotionEvent.ACTION_MOVE,y+it*2) }
            touch(MotionEvent.ACTION_UP)
            awaitCondition("slow two-finger scroll") { events.any { it.optString("type") == "scroll" && it.optInt("delta") != 0 } }
            val navigation = surface.javaClass.getDeclaredMethod("setNavigation",String::class.java).apply { isAccessible = true }
            for ((mode,button) in listOf("Orbitar" to "middle", "Desplazar" to "middle", "Derecho" to "right")) {
                events.clear()
                runOnMainSync { navigation.invoke(surface,mode) }
                touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_MOVE,x+80,y+30); touch(MotionEvent.ACTION_UP)
                awaitCondition("$mode release") { events.any { it.optString("type") == "release" } }
                val first=events.first { it.optString("type") == "mouse_down" }
                check(first.optString("button") == button && first.optBoolean("shift") == (mode == "Desplazar")) { "$mode buttons" }
                check(events.any { it.optString("type") == "move" }) { "$mode no move" }
                check(events.none { it.optString("type") == "click" }) { "$mode accidental click" }
            }
            runOnMainSync { navigation.invoke(surface,"Cursor") }; events.clear()
            val bx=surface.width*.9f; val by=surface.height-20f
            touch(MotionEvent.ACTION_DOWN,bx,by)
            // One finger holds the right button; a second controls the pad.
            fun buttonAndPad(action: Int, px: Float) {
                runOnMainSync {
                    val props=Array(2) { i -> MotionEvent.PointerProperties().apply { id=i; toolType=MotionEvent.TOOL_TYPE_FINGER } }
                    val coords=Array(2) { i -> MotionEvent.PointerCoords().apply { this.x=if(i==0) bx else px; this.y=if(i==0) by else y; pressure=1f; size=1f } }
                    val now=SystemClock.uptimeMillis()
                    val e=MotionEvent.obtain(now,now,action,2,props,coords,0,0,1f,1f,0,0,0,0)
                    surface.onTouchEvent(e); e.recycle()
                }
            }
            buttonAndPad(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),x)
            buttonAndPad(MotionEvent.ACTION_MOVE,x+100)
            buttonAndPad(MotionEvent.ACTION_POINTER_UP,x+100) // Release button finger first.
            touch(MotionEvent.ACTION_UP)
            awaitCondition("two-finger right drag") { events.any { it.optString("type") == "release" } }
            check(events.any { it.optString("type") == "mouse_down" && it.optString("button") == "right" })
            check(events.any { it.optString("type") == "move" && it.optInt("dx") != 0 })
            check(events.none { it.optString("type") == "scroll" || it.optString("type") == "click" })
            events.clear()
            val speechResult = MainActivity::class.java.getDeclaredMethod("onActivityResult",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Intent::class.java).apply { isAccessible=true }
            val dialogField = MainActivity::class.java.getDeclaredField("dictationDialog").apply { isAccessible=true }
            val words="Hola, mañana en Blender 😀 ".repeat(12)
            runOnMainSync { speechResult.invoke(app,42,Activity.RESULT_OK,Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS,arrayListOf(words))) }
            SystemClock.sleep(200)
            check(events.none { it.optString("type") == "text" }) { "Dictation sent before confirmation" }
            runOnMainSync { (dialogField.get(app) as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            awaitCondition("dictation chunks") { events.filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") } == words }
            events.clear()
            runOnMainSync {
                speechResult.invoke(app,42,Activity.RESULT_OK,Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS,arrayListOf("cancelar")))
                (dialogField.get(app) as AlertDialog).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            SystemClock.sleep(200); check(events.none { it.optString("type") == "text" }) { "Cancelled dictation sent" }
            repeat(4) { reconnect(); awaitCondition("reconnect") { connected.getBoolean(app) }; SystemClock.sleep(100) }
            events.clear(); touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
            awaitCondition("event after reconnect") { events.any { it.optString("type") == "click" } }
            peers.forEach { it.close() }
            awaitCondition("idle disconnect detection") { !connected.getBoolean(app) }
            result.putString("stream", "PASS: wrong PIN, TCP connect, double tap, drag/cancel, slow two-finger scroll, orbit/pan/right drag, button+second finger, voice preview/confirm/cancel, Unicode chunking, four reconnects, idle disconnect\n")
            finish(Activity.RESULT_OK,result)
        } catch (e: Throwable) {
            result.putString("stream", "FAIL: ${e.stackTraceToString()}\n"); finish(Activity.RESULT_CANCELED,result)
        } finally {
            activity?.let { runOnMainSync { it.finish() } }
            server.close(); peers.forEach { it.close() }; serverThread.join(1000)
        }
    }
}
