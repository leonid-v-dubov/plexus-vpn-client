package ing.plexus.vpn.net

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

private const val INVALID_SUBSCRIPTION_ID = -1
internal const val DEFAULT_SUBSCRIPTION_SENTINEL = Int.MAX_VALUE

/** Telephony facts of the subscription that Android selected for mobile data.
 * The legacy default subscription can follow the voice SIM on dual-SIM devices,
 * so an unavailable data subscription id must produce unknown facts rather than
 * silently borrowing the voice SIM's registration. */
internal class DataSubscriptionTelephony(
    private val defaultDataSubscriptionId: () -> Int,
    private val readsForSubscription: (Int) -> SubscriptionReads?,
) {
    data class NetworkIdentity(
        val operatorMccMnc: String?,
        val networkCountryIso: String?,
        val simCountryIso: String?,
    ) {
        companion object {
            val Empty = NetworkIdentity(null, null, null)
        }
    }

    internal data class SubscriptionReads(
        val operatorMccMnc: String?,
        val networkCountryIso: String?,
        val simCountryIso: String?,
    )

    fun currentIdentity(): NetworkIdentity {
        val subscriptionId = runCatching { defaultDataSubscriptionId() }.getOrNull()
            ?: return NetworkIdentity.Empty
        if (!isUsableDataSubscriptionId(subscriptionId)) return NetworkIdentity.Empty
        val reads = runCatching { readsForSubscription(subscriptionId) }.getOrNull()
            ?: return NetworkIdentity.Empty
        return NetworkIdentity(
            operatorMccMnc = normalizeOperatorMccMnc(reads.operatorMccMnc),
            networkCountryIso = normalizeCountryIso(reads.networkCountryIso),
            simCountryIso = normalizeCountryIso(reads.simCountryIso),
        )
    }

    companion object {
        fun forContext(context: Context): DataSubscriptionTelephony {
            val appContext = context.applicationContext
            return DataSubscriptionTelephony(
                defaultDataSubscriptionId = {
                    runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }
                        .getOrDefault(INVALID_SUBSCRIPTION_ID)
                },
                readsForSubscription = { subscriptionId ->
                    val telephony = appContext.getSystemService(TelephonyManager::class.java)
                        ?.let { base ->
                            runCatching { base.createForSubscriptionId(subscriptionId) }.getOrNull()
                        }
                    telephony?.let { scoped ->
                        SubscriptionReads(
                            operatorMccMnc = runCatching { scoped.networkOperator }.getOrNull(),
                            networkCountryIso = runCatching { scoped.networkCountryIso }.getOrNull(),
                            simCountryIso = runCatching { scoped.simCountryIso }.getOrNull(),
                        )
                    }
                },
            )
        }
    }
}

internal fun isUsableDataSubscriptionId(subscriptionId: Int): Boolean =
    subscriptionId >= 0 && subscriptionId != DEFAULT_SUBSCRIPTION_SENTINEL

internal fun normalizeOperatorMccMnc(raw: String?): String? =
    raw?.trim()?.takeIf { it.length in 5..6 && it.all { char -> char in '0'..'9' } }

internal fun normalizeCountryIso(raw: String?): String? =
    raw?.trim()?.lowercase()?.takeIf { it.length == 2 && it.all { char -> char in 'a'..'z' } }
