package ing.plexus.vpn.ui

/** Client-bundled country app presets. Package names are additive candidates:
 * absent apps are ignored by the picker, while Android also ignores an unknown
 * package when the tunnel interface is built. Every entry was verified against
 * a public store listing or vendor package identity on 2026-12-08; the German entries on 2026-12-09. */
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

    val germanyPackages: Set<String> = linkedSetOf(
        "com.starfinanz.smob.android.sfinanzstatus", // Sparkasse
        "com.db.pwcc.dbmobile", // Deutsche Bank
        "de.commerzbanking.mobil", // Commerzbank
        "de.number26.android", // N26
        "de.ingdiba.bankingapp", // ING Germany
        "com.governikus.ausweisapp2", // AusweisApp (federal ID)
        "de.hafas.android.db", // DB Navigator
        "de.dhl.paket", // DHL Paket
        "com.zdf.android.mediathek", // ZDFmediathek
        "de.prosiebensat1digital.seventv", // Joyn
        "com.zattoo.player", // Zattoo
    )

    private val catalogs: Map<String, Set<String>> = mapOf("ru" to russiaPackages, "de" to germanyPackages)

    /** Packages for the network country the device is registered in, or null when
     *  no preset catalog exists for it (including an unknown country). */
    fun catalogFor(countryIso: String?): Set<String>? = countryIso?.let { catalogs[it] }
}
