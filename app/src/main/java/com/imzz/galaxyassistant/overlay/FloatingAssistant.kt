package com.imzz.galaxyassistant.overlay

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.imzz.galaxyassistant.autopilot.AutopilotEngine
import com.imzz.galaxyassistant.autopilot.CommandCenter
import com.imzz.galaxyassistant.mascot.CatBrain
import com.imzz.galaxyassistant.voice.VoiceFeedback
import kotlin.math.abs

/**
 * Bubble kucing melayang di atas aplikasi lain (jendela overlay milik Accessibility Service, tanpa izin tambahan).
 * Ketuk bubble untuk membuka kolom perintah: ketik atau tekan mic, lalu Skylen langsung mengontrol layar.
 */
object FloatingAssistant {
    private var rootView: LinearLayout? = null
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var input: EditText? = null
    private var recognizer: SpeechRecognizer? = null
    private var expanded = false

    fun isShown(): Boolean = rootView != null

    fun toggle(service: AccessibilityService): Boolean {
        return if (isShown()) {
            hide()
            false
        } else {
            show(service)
            true
        }
    }

    fun show(service: AccessibilityService) {
        if (rootView != null) return
        val ctx: Context = service
        val density = ctx.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        fun round(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(1), stroke)
            cornerRadius = dp(radius).toFloat()
        }

        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val bubbleView = TextView(ctx).apply {
            text = "🐱"
            textSize = 24f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(235, 24, 30, 56))
                setStroke(dp(2), Color.rgb(155, 147, 255))
            }
        }
        root.addView(bubbleView, LinearLayout.LayoutParams(dp(52), dp(52)))

        val inputView = EditText(ctx).apply {
            hint = "Suruh Skylen..."
            textSize = 14f
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(150, 160, 185))
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = round(Color.argb(240, 18, 24, 44), Color.rgb(155, 147, 255), 22)
            setPadding(dp(14), 0, dp(14), 0)
        }

        fun smallButton(label: String, onClick: () -> Unit) = TextView(ctx).apply {
            text = label
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = round(Color.argb(240, 33, 40, 74), Color.rgb(155, 147, 255), 22)
            setOnClickListener { onClick() }
        }

        val panelView = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        panelView.addView(inputView, LinearLayout.LayoutParams(dp(190), dp(44)).apply { leftMargin = dp(6) })
        panelView.addView(smallButton("▶") { submit(ctx) }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4) })
        panelView.addView(smallButton("🎙") { listen(ctx) }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4) })
        panelView.addView(smallButton("⛔") {
            AutopilotEngine.stop("Dihentikan dari bubble.")
            VoiceFeedback.speak("Oke bre, stop.")
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4) })
        root.addView(panelView)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = dp(180)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(root, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) setExpanded(!expanded)
                    true
                }
                else -> false
            }
        }

        inputView.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submit(ctx)
                true
            } else false
        }

        rootView = root
        windowManager = wm
        layoutParams = lp
        bubble = bubbleView
        panel = panelView
        input = inputView
        expanded = false
        wm.addView(root, lp)

        AutopilotEngine.overlayListener = { state, _ ->
            bubbleView.post {
                bubbleView.text = when (state) {
                    AutopilotEngine.State.PLANNING, AutopilotEngine.State.RUNNING -> "🤖"
                    AutopilotEngine.State.PAUSED -> "⏸"
                    AutopilotEngine.State.WAITING_FOR_USER -> "🙋"
                    AutopilotEngine.State.ERROR -> "😿"
                    AutopilotEngine.State.STOPPED -> "🐱"
                }
            }
        }
    }

    fun hide() {
        AutopilotEngine.overlayListener = null
        runCatching { recognizer?.destroy() }
        recognizer = null
        val view = rootView
        if (view != null) runCatching { windowManager?.removeView(view) }
        rootView = null
        windowManager = null
        layoutParams = null
        bubble = null
        panel = null
        input = null
        expanded = false
    }

    private fun setExpanded(on: Boolean) {
        val view = rootView ?: return
        val lp = layoutParams ?: return
        val inputView = input ?: return
        expanded = on
        panel?.visibility = if (on) View.VISIBLE else View.GONE
        lp.flags = if (on) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        runCatching { windowManager?.updateViewLayout(view, lp) }
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (on) {
            inputView.postDelayed({
                inputView.requestFocus()
                imm.showSoftInput(inputView, InputMethodManager.SHOW_IMPLICIT)
            }, 200L)
        } else {
            imm.hideSoftInputFromWindow(inputView.windowToken, 0)
        }
    }

    private fun submit(ctx: Context) {
        val text = input?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        input?.setText("")
        execute(ctx, text)
    }

    /** Tutup panel dulu supaya app tujuan fokus lagi, baru perintah dijalankan. */
    private fun execute(ctx: Context, text: String) {
        setExpanded(false)
        val view = rootView ?: return
        view.postDelayed({
            CommandCenter.handle(ctx.applicationContext, text, fromApp = false, onChat = { message ->
                CatBrain.chat(message, emptyList()) { reply ->
                    VoiceFeedback.speak(reply.text, decorate = false)
                }
            })
        }, 450L)
    }

    private fun listen(ctx: Context) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(ctx, "Izinkan mikrofon dulu: buka app Galaxy, tekan VOICE COMMAND.", Toast.LENGTH_LONG).show()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            Toast.makeText(ctx, "Pengenalan suara tidak tersedia di perangkat ini.", Toast.LENGTH_LONG).show()
            return
        }
        runCatching { recognizer?.destroy() }
        val rec = SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { bubble?.text = "🎙" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) { bubble?.text = "🐱" }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onResults(results: Bundle?) {
                bubble?.text = "🐱"
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (spoken.isNotBlank()) execute(ctx, spoken)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
        }
        rec.startListening(intent)
    }
}
