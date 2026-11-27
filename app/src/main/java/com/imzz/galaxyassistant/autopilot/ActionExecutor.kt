package com.imzz.galaxyassistant.autopilot

import android.content.Context
import com.imzz.galaxyassistant.accessibility.GalaxyAccessibilityService
import com.imzz.galaxyassistant.accessibility.GestureController
import com.imzz.galaxyassistant.apps.AppLauncher
import com.imzz.galaxyassistant.apps.PackageResolver

object ActionExecutor {
    sealed class Result {
        data object Success : Result()
        data class Failed(val message: String) : Result()
        data class NeedsHuman(val message: String) : Result()
    }

    /** Aksi yang aman dijalankan walau layar tampak sensitif (tidak menyentuh isi layar). */
    private val alwaysAllowed = setOf(
        "back", "home", "recents", "notifications", "quick_settings", "screenshot",
        "scroll_down", "scroll_up", "swipe_left", "swipe_right", "wait", "open_app", "ask_user", "stop", "done"
    )

    /** Aplikasi chat: Enter di sini bisa berarti mengirim pesan, jadi tidak dilakukan otomatis. */
    private val messengerPackages = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.facebook.orca",
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "jp.naver.line.android",
        "com.discord", "com.instagram.android"
    )

    fun execute(context: Context, action: PlannedAction, ocrText: String, layout: String = ""): Result {
        val type = action.type
        if (type !in alwaysAllowed && ScreenUnderstanding.isSensitiveScreen(ocrText)) {
            return Result.NeedsHuman("Layar mungkin berisi autentikasi atau tindakan sensitif. Kontrol otomatis dihentikan demi keamanan.")
        }
        if (type == "type_text" && ScreenUnderstanding.hasSoftWords(ocrText)) {
            return Result.NeedsHuman("Ini layar kirim pesan/posting. Ketik dan kirim manual ya bre.")
        }
        if ((type == "tap" || type == "long_press" || type == "double_tap") &&
            ScreenUnderstanding.tapsSoftTarget(layout, action.x, action.y)
        ) {
            return Result.NeedsHuman("Tombol kirim/pesan/posting. Gw nggak tekan otomatis, lu yang tekan bre.")
        }
        if ((type == "click_text" || type == "long_click_text") && ScreenUnderstanding.isRiskyLabel(action.text)) {
            return Result.NeedsHuman("Tombol '${action.text}' itu kirim/bayar/login. Gw nggak tekan otomatis, lu yang tekan bre.")
        }

        val service = GalaxyAccessibilityService.instance
        fun needService(): Result.Failed = Result.Failed("Aktifkan Accessibility Service terlebih dahulu.")
        fun swipe(x1: Double, y1: Double, x2: Double, y2: Double): Result =
            if (service == null) needService()
            else if (GestureController.swipeNormalized(context, x1, y1, x2, y2)) Result.Success
            else Result.Failed("Gesture swipe gagal dikirim.")

        return when (type) {
            "tap" -> if (GestureController.tapNormalized(context, action.x, action.y)) Result.Success
                else Result.Failed("Accessibility gesture belum tersedia atau ditolak Android.")
            "long_press" -> if (GestureController.pressNormalized(context, action.x, action.y, 800L)) Result.Success
                else Result.Failed("Gesture tahan gagal dikirim.")
            "double_tap" -> if (GestureController.doubleTapNormalized(context, action.x, action.y)) Result.Success
                else Result.Failed("Gesture ketuk dua kali gagal dikirim.")
            "swipe" -> if (GestureController.swipeNormalized(context, action.x, action.y, action.x2, action.y2)) Result.Success
                else Result.Failed("Gesture swipe gagal dikirim.")
            "scroll_down" -> swipe(0.5, 0.72, 0.5, 0.28)
            "scroll_up" -> swipe(0.5, 0.28, 0.5, 0.72)
            "swipe_left" -> swipe(0.85, 0.5, 0.15, 0.5)
            "swipe_right" -> swipe(0.15, 0.5, 0.85, 0.5)
            "back", "home", "recents", "notifications", "quick_settings", "screenshot" ->
                if (service == null) needService()
                else if (service.globalAction(type)) Result.Success
                else Result.Failed("Android menolak aksi $type di perangkat ini.")
            "click_text", "long_click_text" -> {
                if (service == null) return needService()
                if (action.text.isBlank()) Result.Failed("Teks tombol kosong.")
                else if (service.clickByText(action.text, longPress = type == "long_click_text")) Result.Success
                else Result.Failed("Elemen '${action.text}' nggak ketemu di layar.")
            }
            "type_text" -> {
                if (service == null) return needService()
                if (action.text.isBlank()) Result.Failed("Teks input kosong.")
                else if (service.setFocusedText(action.text)) Result.Success
                else Result.NeedsHuman("Kolom input aman yang sedang fokus tidak ditemukan. Silakan pilih kolomnya secara manual.")
            }
            "ime_enter" -> {
                if (service == null) return needService()
                if (service.targetPackage() in messengerPackages) {
                    Result.NeedsHuman("Ini aplikasi chat. Enter bisa mengirim pesan, jadi lu yang tekan bre.")
                } else if (service.pressImeEnter()) Result.Success
                else Result.NeedsHuman("Enter keyboard nggak bisa dikirim otomatis. Tekan tombol cari di keyboard ya bre.")
            }
            "open_app" -> {
                val match = PackageResolver.resolve(action.text, CommandCenter.knownApps(context)).firstOrNull()
                if (match == null) Result.Failed("Aplikasi '${action.text}' belum ketemu.")
                else {
                    val launched = AppLauncher.launch(context, match)
                    if (launched.success) Result.Success else Result.Failed(launched.message)
                }
            }
            "wait" -> Result.Success
            "ask_user" -> Result.NeedsHuman(action.reason.ifBlank { "AI perlu arahan pengguna." })
            "stop", "done" -> Result.NeedsHuman(action.reason.ifBlank { "AI memilih berhenti." })
            else -> Result.Failed("Jenis aksi tidak didukung: ${action.type}")
        }
    }
}
