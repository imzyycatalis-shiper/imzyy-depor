package com.imzz.galaxyassistant.autopilot

/**
 * Perintah layar yang dipahami langsung tanpa AI (instan, tanpa kuota API).
 * Contoh: "kembali", "home", "scroll bawah 5 kali", "klik Pencarian", "ketik halo dunia", "double tap".
 */
object DirectCommands {
    data class Direct(val action: PlannedAction, val repeat: Int = 1)

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val filler = rx("^(tolong|coba|dong|ayo|yuk|please|pls)\\s+")
    private val tail = rx("\\s+(dong|ya|yah|bre|bro|deh|aja|saja|donk|sekarang|dulu)$")
    private val repeatSuffix = rx("\\s*(\\d{1,2})\\s*(x|kali)$")

    private val backRx = rx("^(kembali|balik|back|mundur|ke belakang|tombol kembali|tekan kembali)$")
    private val homeRx = rx("^(home|beranda|layar utama|ke home|ke beranda|ke layar utama|tombol home|tekan home)$")
    private val recentsRx = rx("^(recent|recents|terbaru|aplikasi terbaru|app terbaru|multitasking|tampilkan recent|buka recent)$")
    private val notifRx = rx("^(notifikasi|notif|buka notifikasi|tarik notifikasi|panel notifikasi|lihat notifikasi)$")
    private val quickRx = rx("^(pengaturan cepat|quick settings|panel cepat|buka pengaturan cepat)$")
    private val shotRx = rx("^(screenshot|tangkap layar|ss|ambil screenshot|ambil ss|ss layar)$")
    private val downRx = rx("^((scroll|gulir|geser)\\s*)?(ke\\s+)?(bawah|turun)$|^(next|next video|video berikutnya|video selanjutnya|skip video|lanjut video)$")
    private val upRx = rx("^((scroll|gulir|geser)\\s*)?(ke\\s+)?(atas|naik)$|^(prev|prev video|previous video|video sebelumnya|video tadi)$")
    private val leftRx = rx("^(geser|swipe|usap|gesek)\\s*(ke\\s+)?kiri$")
    private val rightRx = rx("^(geser|swipe|usap|gesek)\\s*(ke\\s+)?kanan$")
    private val tapCenterRx = rx("^(ketuk|klik|tap|tekan|pencet|sentuh)\\s+(di\\s+)?(tengah|layar|tengah layar)$")
    private val doubleRx = rx("^(double tap|dobel tap|ketuk dua kali|klik dua kali|ketuk 2x|tap dua kali)(\\s+(di\\s+)?(tengah|layar))?$")
    private val longRx = rx("^(tahan|tekan lama|long press|tekan tahan|tahan lama)\\s+(.+)$")
    private val enterRx = rx("^(enter|submit|tekan enter|cari|search|tekan cari)$")
    private val typeRx = rx("^(ketik|tulis|ketikkan)\\s+(.+)$")
    private val clickRx = rx("^(klik|ketuk|tap|tekan|pencet|sentuh|pilih)\\s+(?:tombol\\s+|menu\\s+|ikon\\s+|tab\\s+)?(.+)$")

    private fun act(type: String, speech: String, text: String = "", x: Double = 0.5, y: Double = 0.5) =
        PlannedAction(type = type, text = text, x = x, y = y, reason = "Perintah langsung: $type", speech = speech)

    private fun clean(value: String) = value.trim().trim('"', '\'', '“', '”').trim()

    fun parse(raw: String): Direct? {
        var s = raw.trim().trimEnd('.', '!', '?', ',')
        for (i in 0 until 2) {
            s = tail.replace(filler.replace(s, ""), "").trim()
        }
        if (s.isBlank()) return null
        core(s)?.let { return Direct(it) }
        val rep = repeatSuffix.find(s)
        if (rep != null) {
            val times = rep.groupValues[1].toIntOrNull()?.coerceIn(1, 10) ?: 1
            val base = s.removeRange(rep.range).trim()
            val action = core(base)
            if (action != null && action.type in repeatable) return Direct(action, times)
        }
        return null
    }

    private val repeatable = setOf("back", "scroll_down", "scroll_up", "swipe_left", "swipe_right", "tap", "double_tap")

    private fun core(s: String): PlannedAction? {
        return when {
            backRx.matches(s) -> act("back", "Kembali bre")
            homeRx.matches(s) -> act("home", "Ke layar utama")
            recentsRx.matches(s) -> act("recents", "Aplikasi terbaru")
            notifRx.matches(s) -> act("notifications", "Buka notifikasi")
            quickRx.matches(s) -> act("quick_settings", "Buka pengaturan cepat")
            shotRx.matches(s) -> act("screenshot", "Screenshot bre")
            downRx.matches(s) -> act("scroll_down", "Siap, gulir bawah")
            upRx.matches(s) -> act("scroll_up", "Siap, gulir atas")
            leftRx.matches(s) -> act("swipe_left", "Geser kiri")
            rightRx.matches(s) -> act("swipe_right", "Geser kanan")
            tapCenterRx.matches(s) -> act("tap", "Oke, gw ketuk tengah")
            doubleRx.matches(s) -> act("double_tap", "Ketuk dua kali")
            longRx.matches(s) -> longRx.matchEntire(s)?.groupValues?.get(2)?.let {
                act("long_click_text", "Gw tahan ${clean(it)}", text = clean(it))
            }
            enterRx.matches(s) -> act("ime_enter", "Enter bre")
            typeRx.matches(s) -> typeRx.matchEntire(s)?.groupValues?.get(2)?.let {
                act("type_text", "Gw ketik ya", text = clean(it).take(200))
            }
            clickRx.matches(s) -> clickRx.matchEntire(s)?.groupValues?.get(2)?.let {
                act("click_text", "Gw ketuk ${clean(it)}", text = clean(it))
            }
            else -> null
        }
    }
}
