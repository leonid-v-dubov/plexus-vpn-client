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

    /** Domain atoms bypassed per network country — the "local traffic goes direct"
     * half of the preset. The Russian atoms mirror the shipped server default;
     * the German list relies on the .de zone covering virtually all domestic
     * services, adding only the verified foreign-TLD exceptions (2026-12-09). */
    val russiaDomainAtoms: Set<String> = linkedSetOf(
        "ru", "xn--p1ai", "moscow", "xn--80adxhks",
        "vk.com", "vkontakte.com", "userapi.com", "vk-cdn.net", "vkuser.net", "vkuseraudio.net",
        "vkuserlive.net", "vkuservideo.net", "mycdn.me",
        "yandex.com", "yandex.net", "yastatic.net",
        "avito.com", "avito.st", "sberbank.com", "vtb.com", "alfabank.com", "tinkoff.net",
        "wbstatic.net", "wbcontent.net", "ozon.com", "ozonusercontent.com",
    )

    val germanyDomainAtoms: Set<String> = linkedSetOf(
        "de", "n26.com", "zattoo.com", "dhl.com",
    )

    private val domainCatalogs: Map<String, Set<String>> =
        mapOf("ru" to russiaDomainAtoms, "de" to germanyDomainAtoms)

    /** Every server-side default ever shipped, exactly as normalized server-side.
     *  A verbatim match means the user never made an explicit choice: the list
     *  was aimed at old clients and is superseded by the client-side per-country
     *  resolution. Anything else — including an empty list — is a deliberate
     *  user choice and is applied verbatim. */
    val shippedServerDomainDefaults: Set<String> = setOf(
        "ru,xn--p1ai,vk.com,yandex.com",
        "ru,xn--p1ai,moscow,xn--80adxhks,vk.com,vkontakte.com,userapi.com,vk-cdn.net,vkuser.net," +
            "vkuseraudio.net,vkuserlive.net,vkuservideo.net,mycdn.me,yandex.com,yandex.net,yastatic.net," +
            "avito.com,avito.st,sberbank.com,vtb.com,wbstatic.net,wbcontent.net,ozon.com,ozonusercontent.com",
        "ru,xn--p1ai,moscow,xn--80adxhks,vk.com,vkontakte.com,userapi.com,vk-cdn.net,vkuser.net," +
            "vkuseraudio.net,vkuserlive.net,vkuservideo.net,mycdn.me,yandex.com,yandex.net,yastatic.net," +
            "avito.com,avito.st,sberbank.com,vtb.com,alfabank.com,tinkoff.net," +
            "wbstatic.net,wbcontent.net,ozon.com,ozonusercontent.com",
    )

    fun domainCatalogFor(countryIso: String?): Set<String>? = countryIso?.let { domainCatalogs[it] }

    /** Effective bypass atoms for the tunnel. A hand-edited or deliberately
     * cleared server list wins verbatim — editing means taking manual control.
     * A shipped default resolves to the detected network country's catalog;
     * an unknown or uncatalogued country bypasses nothing — the same closed
     * posture as the app preset, which hides its checkbox when unsupported.
     * Guessing Russia here would silently strip exactly the protection a
     * traveller abroad relies on. */
    /** Effective bypass atoms for the tunnel. With a v2-capable server the
     * subscription itself carries the catalog and the server-owned manual
     * state: a hand-edited or deliberately cleared list wins verbatim in any
     * country, while a default peer resolves the catalog of its detected
     * network country — an unknown or uncatalogued country bypasses nothing,
     * the same closed posture as the app preset. The pre-v2 fallback keeps the
     * frozen bundled catalog and the shipped-default comparisons; it never
     * grows and disappears with the last pre-v2 server. */
    fun effectiveDomainBypass(
        serverAtoms: List<String>,
        countryIso: String?,
        domainsEnabled: Boolean = true,
        v2: ing.plexus.vpn.core.domain.BypassCatalogV2? = null,
    ): List<String> {
        if (v2 != null) {
            v2.customAtoms?.let { return it }
            if (!domainsEnabled) {
                return emptyList()
            }
            return v2.countryAtoms[countryIso].orEmpty()
        }
        if (serverAtoms.isEmpty()) {
            return emptyList()
        }
        val joined = serverAtoms.joinToString(",") { it.trim().lowercase() }
        if (joined !in shippedServerDomainDefaults) {
            return serverAtoms
        }
        if (!domainsEnabled) {
            return emptyList()
        }
        val catalog = countryIso?.let { domainCatalogs[it] }.orEmpty()
        return catalog.toList()
    }

    private val catalogs: Map<String, Set<String>> = mapOf("ru" to russiaPackages, "de" to germanyPackages)

    /** Packages for the network country the device is registered in, or null when
     *  no preset catalog exists for it (including an unknown country). */
    fun catalogFor(countryIso: String?): Set<String>? = countryIso?.let { catalogs[it] }
}
