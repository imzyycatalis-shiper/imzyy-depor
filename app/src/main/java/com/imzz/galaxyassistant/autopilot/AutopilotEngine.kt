package com.imzz.galaxyassistant.autopilot

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.imzz.galaxyassistant.accessibility.GalaxyAccessibilityService
import com.imzz.galaxyassistant.screen.ScreenCaptureService
import com.imzz.galaxyassistant.voice.VoiceFeedback
import java.util.Locale
import java.util.concurrent.Executors

object AutopilotEngine {
    enum class State { STOPPED, PLANNING, RUNNING, PAUSED, WAITING_FOR_USER, ERROR }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var state = State.STOPPED
    @Volatile private var listener: ((State, String) -> Unit)? = null
    /** Pendengar kedua (bubble melayang). */
    @Volatile var overlayListener: ((State, String) -> Unit)? = null
    private var appContext: Context? = null
    private var goal = ""
    @Volatile private var latestOcr = ""
    @Volatile private var latestOcrAt = 0L
    @Volatile private var latestLayout = ""
    @Volatile private var latestTree = ""
    private val history = mutableListOf<String>()
    private val recentSignatures = mutableListOf<String>()
    private var startedAt = 0L
    private var actionCount = 0
    private var assistOnly = false
    @Volatile private var session = 0
    @Volatile private var emptyScreens = 0

    private const val MAX_DURATION_MS = 10 * 60 * 1000L
    private const val MAX_ACTIONS = 120
    private const val OCR_FRESH_MS = 15_000L
    private val loopExempt = setOf("wait", "scroll_down", "scroll_up", "swipe_left", "swipe_right", "swipe")

    fun setListener(callback: ((State, String) -> Unit)?) {
        listener = callback
    }

    fun start(context: Context, userGoal: String, assist: Boolean = false) {
        val app = context.applicationContext
        val hasAccessibility = GalaxyAccessibilityService.instance != null
        if (!assist && !hasAccessibility) {
            publish(State.ERROR, "Aktifkan Galaxy Accessibility di pengaturan Android.")
            return
        }
        if (assist && !hasAccessibility && !ScreenCaptureService.isRunning) {
            publish(State.ERROR, "Aktifkan Accessibility atau Screen Share terlebih dahulu.")
            return
        }
        if (!AiVisionApiClient.isConfigured()) {
            publish(State.ERROR, "AI API endpoint belum dikonfigurasi di build.")
            return
        }
        mainHandler.removeCallbacksAndMessages(null)
        session++
        appContext = app
        goal = userGoal.ifBlank { "Bantu navigasi aplikasi yang sedang terbuka." }
        assistOnly = assist
        startedAt = System.currentTimeMillis()
        actionCount = 0
        emptyScreens = 0
        history.clear()
        recentSignatures.clear()
        state = State.PLANNING
        publish(State.PLANNING, if (assist) "AI Assist sedang menganalisis layar melalui API." else "AI Autopilot mulai menyusun langkah melalui API.")
        scheduleStep(400L)
    }

    fun updateOcr(text: String, layout: String = "") {
        latestOcr = text.take(12_000)
        latestLayout = layout.take(6_000)
        latestOcrAt = System.currentTimeMillis()
    }

    private fun freshOcr(): String =
        if (System.currentTimeMillis() - latestOcrAt <= OCR_FRESH_MS) latestOcr else ""

    /**
     * Cuplikan layar saat ini untuk pemeriksaan keamanan dan perintah langsung:
     * (teks layar, layout "x,y label"). Gabungan elemen Accessibility dan OCR segar.
     */
    fun screenSnapshot(): Pair<String, String> {
        val tree = GalaxyAccessibilityService.instance?.dumpScreen().orEmpty()
        val ocr = freshOcr()
        val layout = if (ocr.isNotBlank()) tree + "\n" + latestLayout else tree
        return (tree + "\n" + ocr) to layout
    }

    fun pause(reason: String = "Dijeda oleh pengguna.") {
        if (state == State.RUNNING || state == State.PLANNING) {
            state = State.PAUSED
            mainHandler.removeCallbacksAndMessages(null)
            publish(State.PAUSED, reason)
        }
    }

    fun resume() {
        if (state == State.PAUSED || state == State.WAITING_FOR_USER) {
            state = State.PLANNING
            publish(State.PLANNING, "AI melanjutkan analisis layar.")
            scheduleStep(300L)
        }
    }

    fun stop(reason: String = "Dihentikan.") {
        mainHandler.removeCallbacksAndMessages(null)
        session++
        state = State.STOPPED
        publish(State.STOPPED, reason)
    }

    fun currentState(): State = state

    /** Kirim pesan status ke dashboard/bubble tanpa mengubah state. */
    fun notifyStatus(message: String) {
        publish(state, message)
    }

    private fun scheduleStep(delay: Long) {
        mainHandler.postDelayed({ step() }, delay)
    }

    private fun needsHuman(message: String) {
        state = State.WAITING_FOR_USER
        publish(State.WAITING_FOR_USER, message)
        VoiceFeedback.speak(message)
    }

    private fun step() {
        val context = appContext ?: return stop("Konteks aplikasi tidak tersedia.")
        if (state == State.PAUSED || state == State.STOPPED || state == State.WAITING_FOR_USER) return
        if (System.currentTimeMillis() - startedAt > MAX_DURATION_MS || actionCount >= MAX_ACTIONS) {
            stop("Batas sesi tercapai. Kontrol otomatis dihentikan.")
            VoiceFeedback.speak("Batas sesi autopilot tercapai bre. Gw berhenti dulu.")
            return
        }

        val mySession = session
        val historyText = history.takeLast(8).joinToString("\n")
        val currentGoal = goal
        state = State.PLANNING
        publish(State.PLANNING, "OBSERVE → UNDERSTAND → PLAN")
        worker.execute {
            try {
                val service = GalaxyAccessibilityService.instance
                val tree = service?.dumpScreen().orEmpty()
                val frame = ScreenCaptureService.latestFrame(context)
                val frameFresh = ScreenCaptureService.isRunning && frame.exists() && frame.length() > 0L &&
                    System.currentTimeMillis() - frame.lastModified() <= 12_000L
                val ocr = if (frameFresh) freshOcr() else ""
                val layout = if (frameFresh) latestLayout else ""
                latestTree = tree

                if (tree.isBlank() && !frameFresh) {
                    mainHandler.post { onEmptyScreen(mySession) }
                    return@execute
                }
                emptyScreens = 0

                // Layar sensitif tidak pernah dikirim ke API.
                if (ScreenUnderstanding.isSensitiveScreen(tree + "\n" + ocr)) {
                    mainHandler.post {
                        if (mySession == session && state != State.STOPPED && state != State.PAUSED) {
                            needsHuman("Layar mungkin berisi login, pembayaran, atau data sensitif. Lu ambil alih dulu bre.")
                        }
                    }
                    return@execute
                }

                val planned = AutopilotPlanner(context).next(
                    currentGoal, ocr, layout, tree, historyText, service?.targetPackage().orEmpty(), frameFresh
                )
                mainHandler.post { if (mySession == session) applyPlan(context, planned) }
            } catch (error: Exception) {
                mainHandler.post {
                    if (mySession == session) {
                        state = State.ERROR
                        publish(State.ERROR, "AI gagal menganalisis: ${error.message ?: "kesalahan jaringan"}")
                        VoiceFeedback.speak("Analisis AI gagal bre. Cek koneksi dan endpoint API dulu.")
                    }
                }
            }
        }
    }

    private fun onEmptyScreen(mySession: Int) {
        if (mySession != session || state == State.STOPPED || state == State.PAUSED) return
        emptyScreens++
        if (emptyScreens >= 6) {
            needsHuman("Layar nggak kebaca bre. Pastikan Accessibility aktif dan aplikasi tujuan ada di depan.")
            return
        }
        state = State.RUNNING
        publish(State.RUNNING, "Menunggu layar terbaca (Accessibility / Screen Share).")
        scheduleStep(1500L)
    }

    private fun applyPlan(context: Context, action: PlannedAction) {
        if (state == State.PAUSED || state == State.STOPPED) return
        if (action.speech.isNotBlank()) VoiceFeedback.speak(action.speech)
        val label = if (action.text.isNotBlank()) "${action.type} '${action.text}'" else action.type
        history += "$label: ${action.reason}".take(350)

        if (assistOnly) {
            val message = action.speech.ifBlank { action.reason.ifBlank { "Layar dianalisis. Belum ada saran tambahan." } }
            state = State.WAITING_FOR_USER
            publish(State.WAITING_FOR_USER, "AI Assist: $message")
            VoiceFeedback.speak(message)
            return
        }

        // Deteksi muter-muter: 4 aksi identik berturut-turut.
        val signature = String.format(Locale.US, "%s|%.2f|%.2f|%s", action.type, action.x, action.y, action.text)
        recentSignatures += signature
        while (recentSignatures.size > 4) recentSignatures.removeAt(0)
        if (action.type !in loopExempt && recentSignatures.size == 4 && recentSignatures.distinct().size == 1) {
            recentSignatures.clear()
            needsHuman("Gw muter-muter di aksi yang sama bre. Lu bantu arahin dulu.")
            return
        }

        when (action.type) {
            "stop" -> stop(action.reason.ifBlank { "AI memutuskan berhenti." })
            "done" -> {
                val message = action.speech.ifBlank { "Beres bre, tujuan selesai!" }
                stop("Selesai: ${action.reason.ifBlank { goal }}")
                VoiceFeedback.speak(message)
            }
            "ask_user" -> needsHuman(action.reason.ifBlank { "AI butuh konfirmasi sebelum melanjutkan." })
            "wait" -> {
                state = State.RUNNING
                publish(State.RUNNING, "Menunggu perubahan layar: ${action.reason}")
                scheduleStep(action.waitMs)
            }
            else -> {
                val snapshot = latestTree + "\n" + freshOcr()
                val layout = if (latestLayout.isNotBlank() && freshOcr().isNotBlank()) latestTree + "\n" + latestLayout else latestTree
                when (val result = ActionExecutor.execute(context, action, snapshot, layout)) {
                    ActionExecutor.Result.Success -> {
                        actionCount++
                        state = State.RUNNING
                        publish(State.RUNNING, "VERIFY: ${action.reason.ifBlank { label }} (aksi $actionCount/$MAX_ACTIONS)")
                        scheduleStep(if (action.type == "open_app") 2400L else 1100L)
                    }
                    is ActionExecutor.Result.Failed -> {
                        state = State.ERROR
                        publish(State.ERROR, result.message)
                        VoiceFeedback.speak(result.message)
                    }
                    is ActionExecutor.Result.NeedsHuman -> needsHuman(result.message)
                }
            }
        }
    }

    private fun publish(newState: State, message: String) {
        state = newState
        mainHandler.post {
            listener?.invoke(newState, message)
            overlayListener?.invoke(newState, message)
        }
    }
}
