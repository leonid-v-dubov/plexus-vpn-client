package ing.plexus.vpn.ui

/** Client-bundled country app presets. Package names are additive candidates:
 * absent apps are ignored by the picker, while Android also ignores an unknown
 * package when the tunnel interface is built. Every entry was verified against
 * a public store listing or vendor package identity on 2026-12-08. */
object CountryBypassPresets {
    val russiaPackages: Set<String> = linkedSetOf(
        "ru.sberbankmobile", // SberBank Online
        "com.idamob.tinkoff.android", // T-Bank
        "ru.alfabank.mobile.android", // Alfa-Bank
        "ru.vtb24.mobilebanking.android", // VTB Online
        "ru.rostel", // Gosuslugi
        "ru.mos.app", // My Moscow / mos.ru
        "ru.rzd.pass", // RZD Passengers
        "ru.tutu.tutu_emp", // Tutu.ru travel
        "ru.yandex.taxi", // Yandex Go
        "ru.yandex.music", // Yandex Music
        "com.yandex.browser", // Yandex Browser
        "ru.ozon.app.android", // Ozon
        "com.wildberries.ru", // Wildberries
        "com.avito.android", // Avito
    )
}
