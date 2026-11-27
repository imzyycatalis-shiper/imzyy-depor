package com.imzz.galaxyassistant.autopilot

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.imzz.galaxyassistant.accessibility.GalaxyAccessibilityService
import com.imzz.galaxyassistant.apps.AppInfo
import com.imzz.galaxyassistant.apps.AppLauncher
import com.imzz.galaxyassistant.apps.AppScanner
import com.imzz.galaxyassistant.apps.PackageResolver
import com.imzz.galaxyassistant.voice.VoiceFeedback
import java.util.Locale

/**
 * Pintu masuk tunggal untuk semua perintah (kolom chat, suara, dan bubble melayang):
 * stop/pause -> buka app -> perintah layar langsung -> obrolan -> goal Autopilot AI.
 */
object CommandCenter {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var apps: List<AppInfo> = emptyList()

    private const val PREFS = "galaxy_prefs"
    private const val KEY_CONSENT = "direct_consent"

    fun hasConsent(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CONSENT, false)

    fun grantConsent(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONSENT, true).apply()
    }

    fun knownApps(context: Context): List<AppInfo> {
        if (apps.isEmpty()) apps = runCatching { AppScanner.scan(context.applicationContext) }.getOrElse { emptyList() }
        return apps
    }

    private val chatRx = Regex(
        "\\b(halo|hai|hi|hello|woi|makasih|terima kasih|siapa|apa kabar|joget|lompat|tidur)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun looksLikeChat(text: String): Boolean = text.trim().endsWith("?") || chatRx.containsMatchIn(text)

    private fun say(message: String) {
        AutopilotEngine.notifyStatus(message)
        VoiceFeedback.speak(message)
    }

    /**
     * @param fromApp true kalau perintah diketik di layar app Galaxy sendiri (app tujuan dibawa ke depan dulu).
     * @param forceChat true kalau pengguna jelas menyapa Skylen ("skylen, ...").
     * @param onChat dipanggil untuk obrolan biasa (bukan perintah layar).
     */
    fun handle(
        context: Context,
        raw: String,
        fromApp: Boolean = false,
        forceChat: Boolean = false,
        onChat: ((String) -> Unit)? = null
    ) {
        val app = context.applicationContext
        val command = raw.trim()
        if (command.isBlank()) return
        val lower = command.lowercase(Locale.ROOT)

        when {
            lower in listOf("stop", "berhenti", "berhenti dulu", "stop dulu", "emergency stop") -> {
                AutopilotEngine.stop("Dihentikan lewat perintah.")
                VoiceFeedback.speak("Oke bre, gw berhenti.")
                return
            }
            lower in listOf("pause", "jeda", "pause dulu") -> {
                AutopilotEngine.pause("Dijeda lewat perintah.")
                return
            }
            lower in listOf("resume", "lanjut", "lanjutkan") -> {
                AutopilotEngine.resume()
                return
            }
        }

        val openMatch = Regex("^(buka|open|jalankan|launch)\\s+(.+)$", RegexOption.IGNORE_CASE).find(command)
        if (openMatch != null) {
            openApp(app, openMatch.groupValues[2].trim())
            return
        }

        val direct = DirectCommands.parse(command)
        if (direct != null) {
            runDirect(app, direct, fromApp)
            return
        }

        val hasTarget = GalaxyAccessibilityService.currentPackageName.isNotBlank() || !fromApp
        if (forceChat || looksLikeChat(command) || !hasTarget) {
            onChat?.invoke(command) ?: say("Itu obrolan bre. Buka app Galaxy buat ngobrol sama Skylen.")
            return
        }
        startGoal(app, "Lakukan perintah pengguna di aplikasi yang sedang terbuka: $command", assist = false, fromApp = fromApp)
    }

    /** Buka app lewat nama. Kalau ada beberapa yang mirip, dipilih yang paling cocok. */
    private fun openApp(app: Context, query: String) {
        val composite = Regex("^(.+?)\\s+(?:dan|and|lalu|terus)\\s+(.+)$", RegexOption.IGNORE_CASE).find(query)
        val name = composite?.groupValues?.get(1)?.trim() ?: query
        val followUp = composite?.groupValues?.get(2)?.trim()
        val match = PackageResolver.resolve(name, knownApps(app)).firstOrNull()
        if (match == null) {
            say("Aplikasi $name belum ketemu bre. Scan ulang dulu di app Galaxy.")
            return
        }
        val result = AppLauncher.launch(app, match)
        if (!result.success) {
            say(result.message)
            return
        }
        VoiceFeedback.speak("Baik bre, ${match.label} gw buka.")
        AutopilotEngine.notifyStatus("Membuka ${match.label}")
        if (!followUp.isNullOrBlank()) {
            main.postDelayed({
                startGoal(app, "Setelah membuka ${match.label}, lakukan: $followUp", assist = false, fromApp = false)
            }, 2200L)
        }
    }

    private fun bringTargetToFront(app: Context): Boolean {
        val target = GalaxyAccessibilityService.currentPackageName
        if (target.isBlank()) return false
        val intent = app.packageManager.getLaunchIntentForPackage(target) ?: return false
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    /** Jalankan [block] setelah app tujuan di depan (kalau perintah datang dari layar app Galaxy sendiri). */
    private fun withTargetInFront(app: Context, fromApp: Boolean, block: () -> Unit) {
        val service = GalaxyAccessibilityService.instance
        if (fromApp && service != null && service.isOwnAppForeground()) {
            if (bringTargetToFront(app)) {
                main.postDelayed(block, 1100L)
            } else {
                say("Buka dulu aplikasi tujuannya bre, baru gw bisa kontrol layarnya.")
            }
        } else {
            block()
        }
    }

    private fun runDirect(app: Context, direct: DirectCommands.Direct, fromApp: Boolean) {
        if (GalaxyAccessibilityService.instance == null) {
            say("Aktifkan Accessibility Galaxy dulu bre, biar gw bisa kontrol layar.")
            return
        }
        withTargetInFront(app, fromApp) {
            if (direct.action.speech.isNotBlank()) VoiceFeedback.speak(direct.action.speech)
            runStep(app, direct, 0)
        }
    }

    private fun runStep(app: Context, direct: DirectCommands.Direct, index: Int) {
        val (screenText, layout) = AutopilotEngine.screenSnapshot()
        when (val result = ActionExecutor.execute(app, direct.action, screenText, layout)) {
            ActionExecutor.Result.Success -> {
                AutopilotEngine.notifyStatus("DONE: ${direct.action.type} ${direct.action.text}".trim())
                if (index + 1 < direct.repeat) {
                    main.postDelayed({ runStep(app, direct, index + 1) }, 700L)
                }
            }
            is ActionExecutor.Result.Failed -> say(result.message)
            is ActionExecutor.Result.NeedsHuman -> say(result.message)
        }
    }

    /** Mulai goal Autopilot AI. Persetujuan privasi harus sudah diberikan sekali dari app Galaxy. */
    fun startGoal(context: Context, goal: String, assist: Boolean, fromApp: Boolean) {
        val app = context.applicationContext
        if (!hasConsent(app)) {
            say("Buka app Galaxy dan setujui izin AI sekali dulu bre.")
            return
        }
        withTargetInFront(app, fromApp) { AutopilotEngine.start(app, goal, assist) }
    }
}
