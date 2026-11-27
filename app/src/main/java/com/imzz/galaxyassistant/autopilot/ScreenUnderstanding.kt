package com.imzz.galaxyassistant.autopilot

import kotlin.math.abs

object ScreenUnderstanding {
    /** Autentikasi, pembayaran, penghapusan: layar yang memuat ini selalu menghentikan kontrol otomatis. */
    private val hardRegex = Regex(
        "\\b(password|passcode|otp|one time password|captcha|payment|checkout|purchase|buy now|top up|transfer|" +
            "delete account|confirm deletion|hapus akun|pembayaran|beli|bayar|kata sandi|verifikasi|login|" +
            "masuk akun|ubah email|ubah password)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Pesan/kirim: kata ini muncul normal di menu app seperti TikTok (tab "Pesan"), jadi layar yang memuatnya
     * tidak otomatis berhenti. Yang diblok: mengetik teks, atau mengetuk tepat di dekat kata tersebut.
     */
    private val softRegex = Regex(
        "\\b(send|kirim|chat|pesan|message|post|unggah|upload)",
        RegexOption.IGNORE_CASE
    )

    fun isSensitiveScreen(text: String): Boolean = hardRegex.containsMatchIn(text)

    fun hasSoftWords(text: String): Boolean = softRegex.containsMatchIn(text)

    /** Label tombol yang tidak boleh diketuk otomatis (kirim/posting/bayar/login...). */
    fun isRiskyLabel(label: String): Boolean = hardRegex.containsMatchIn(label) || softRegex.containsMatchIn(label)

    /** True kalau titik (x,y) berada dekat teks "kirim/pesan/post" di layout (baris "x,y label"). */
    fun tapsSoftTarget(layout: String, x: Double, y: Double): Boolean {
        for (line in layout.lineSequence()) {
            val space = line.indexOf(' ')
            if (space <= 0) continue
            val label = line.substring(space + 1)
            if (!softRegex.containsMatchIn(label)) continue
            val parts = line.substring(0, space).split(',')
            val lx = parts.getOrNull(0)?.toDoubleOrNull() ?: continue
            val ly = parts.getOrNull(1)?.toDoubleOrNull() ?: continue
            if (abs(lx - x) < 0.12 && abs(ly - y) < 0.05) return true
        }
        return false
    }

    fun summarize(ocrText: String): String = ocrText
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .take(12)
        .joinToString(" • ")
        .take(700)
}
