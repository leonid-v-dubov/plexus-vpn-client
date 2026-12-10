package ing.plexus.vpn.settings

/** Package policy for night traffic restriction. The default user-visible
 * allowlist is intentionally messaging-first; users can add or remove apps in
 * settings. Push infrastructure stays allowed because otherwise Android cannot
 * even deliver the notification envelope that tells a messenger to wake up. */
object NightSaverPackagePolicy {
    val DefaultMessengerPackages: Set<String> = setOf(
        "de.leonidu.plexus",
        "de.leonidu.plexus.dbg",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.telegram.plus",
        "org.thunderdog.challegram",
        "tw.nekomimi.nekogram",
        "nekox.messenger",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.thoughtcrime.securesms",
        "com.viber.voip",
        "com.facebook.orca",
        "com.vk.im",
        "com.yandex.yamb",
        "com.discord",
        "com.slack",
        "com.microsoft.teams",
        "com.google.android.apps.messaging",
        "com.android.messaging",
        "com.samsung.android.messaging",
        "ch.threema.app",
        "com.wire",
        "network.loki.messenger",
        "im.vector.app",
        "io.element.android.x",
        "com.tencent.mm",
        "jp.naver.line.android",
        "kik.android",
        "com.zing.zalo",
    )

    val PushInfrastructurePackages: Set<String> = setOf(
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.ims",
        "com.xiaomi.xmsf",
        "com.huawei.hwpush",
        "com.huawei.hwid",
        "com.heytap.mcs",
        "com.vivo.pushsdk",
    )
}
