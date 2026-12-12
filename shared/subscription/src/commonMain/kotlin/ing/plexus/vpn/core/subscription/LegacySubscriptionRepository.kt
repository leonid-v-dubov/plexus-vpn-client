package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.api.SubscriptionApi
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import ing.plexus.vpn.core.domain.EndpointSelectionIds
import ing.plexus.vpn.core.domain.SubscriptionSnapshot

/** Platform persistence boundary. Implementations must encrypt the whole
 * snapshot at rest because the URL and endpoint UUIDs are credential material. */
interface SubscriptionStore {
    fun load(): SubscriptionSnapshot?
    fun save(snapshot: SubscriptionSnapshot)
    fun clear()
}

enum class SubscriptionError {
    InvalidUrl,
    NoSubscription,
    SubscriptionNotFound,
    SubscriptionRejected,
    SubscriptionUnavailable,
    SecureConnectionFailed,
    NetworkUnavailable,
    EmptySubscription,
    InvalidSubscription,
    StorageUnavailable,
}

data class SubscriptionOperationResult(
    val snapshot: SubscriptionSnapshot?,
    val error: SubscriptionError? = null,
) {
    val success: Boolean get() = error == null && snapshot != null
}

class LegacySubscriptionRepository(
    private val api: SubscriptionApi,
    private val store: SubscriptionStore,
    private val nowEpochSeconds: () -> Long,
) {
    fun current(): SubscriptionSnapshot? = runCatching { store.load() }.getOrNull()

    fun removeSubscription(): Boolean = runCatching {
        store.clear()
    }.isSuccess

    fun selectEndpoint(endpointId: String): SubscriptionSnapshot? {
        val current = current() ?: return null
        val supportedSelection = endpointId == EndpointSelectionIds.AutomaticFastestEu ||
            current.endpoints.any { it.id == endpointId }
        if (!supportedSelection) return current
        val updated = current.copy(selectedEndpointId = endpointId)
        return runCatching {
            store.save(updated)
            updated
        }.getOrElse { current }
    }

    fun importSubscription(rawUrl: String): SubscriptionOperationResult {
        val url = normalizeAndValidateUrl(rawUrl)
            ?: return SubscriptionOperationResult(null, SubscriptionError.InvalidUrl)
        return fetchAndStore(url, previous = null)
    }

    fun refresh(): SubscriptionOperationResult {
        val current = current() ?: return SubscriptionOperationResult(null, SubscriptionError.NoSubscription)
        val url = normalizeAndValidateUrl(current.subscriptionUrl)
            ?: return SubscriptionOperationResult(current, SubscriptionError.InvalidUrl)
        return fetchAndStore(url, previous = current)
    }

    fun refreshDue(snapshot: SubscriptionSnapshot): Boolean {
        val fetchedAt = snapshot.fetchedAtEpochSeconds ?: return true
        return nowEpochSeconds() - fetchedAt >= automaticRefreshIntervalHours(snapshot) * 3600L
    }

    fun normalizeAndValidateUrl(rawUrl: String): String? {
        val url = rawUrl.trim()
        if (!url.startsWith("https://") || url.length <= "https://".length) return null
        if (url.any { it.isWhitespace() }) return null
        val withoutScheme = url.removePrefix("https://")
        val authority = withoutScheme.substringBefore('/')
        val path = withoutScheme.substringAfter('/', "")
        if (authority.isBlank() || authority.contains('@')) return null
        val host = authority.substringBefore(':')
        if (host.isBlank() || !host.contains('.')) return null
        val tokenPath = "/$path".substringBefore('?').substringBefore('#')
        val hasSubscriptionShape = tokenPath.startsWith("/sub/") || tokenPath.startsWith("/vpn/sub/")
            || tokenPath.startsWith("/api/vpn/sub/")
        val token = tokenPath.substringAfterLast('/')
        if (!hasSubscriptionShape || token.length < 8) return null
        return url
    }

    private fun fetchAndStore(url: String, previous: SubscriptionSnapshot?): SubscriptionOperationResult {
        val fetched = when (val result = api.fetchLegacyShareLinks(url)) {
            is SubscriptionTransportResult.Success -> result.response
            is SubscriptionTransportResult.Failure -> return SubscriptionOperationResult(
                previous,
                result.toSubscriptionError(),
            )
        }
        val parsed = LegacySubscriptionParser.parseEndpoints(fetched.body)
        if (parsed !is SubscriptionParseResult.Success) {
            return SubscriptionOperationResult(previous, parsed.toSubscriptionError())
        }
        val endpoints = parsed.endpoints
        val selected = previous?.selectedEndpointId
            ?.takeIf { selectedId ->
                selectedId == EndpointSelectionIds.AutomaticFastestEu ||
                    endpoints.any { it.id == selectedId }
            }
            ?: endpoints.first().id
        val headers = fetched.headers
        val snapshot = SubscriptionSnapshot(
            subscriptionUrl = url,
            endpoints = endpoints,
            selectedEndpointId = selected,
            profileTitle = SubscriptionMetadataParser.profileTitle(headers),
            quota = SubscriptionMetadataParser.quota(headers),
            fetchedAtEpochSeconds = nowEpochSeconds(),
            updateIntervalHours = SubscriptionMetadataParser.updateIntervalHours(headers),
            bypassDomains = parsed.bypassDomains,
            bypassV2 = parsed.bypassV2,
            splitTunnel = parsed.splitTunnel,
            vkturn = parsed.vkturn,
        )
        return runCatching {
            store.save(snapshot)
            SubscriptionOperationResult(snapshot)
        }.getOrElse {
            SubscriptionOperationResult(previous, SubscriptionError.StorageUnavailable)
        }
    }

    private fun SubscriptionTransportResult.Failure.toSubscriptionError(): SubscriptionError = when (kind) {
        SubscriptionTransportFailureKind.InvalidUrl -> SubscriptionError.InvalidUrl
        SubscriptionTransportFailureKind.Http -> when (status) {
            401, 403 -> SubscriptionError.SubscriptionRejected
            404, 410 -> SubscriptionError.SubscriptionNotFound
            else -> SubscriptionError.SubscriptionUnavailable
        }
        SubscriptionTransportFailureKind.Tls -> SubscriptionError.SecureConnectionFailed
        SubscriptionTransportFailureKind.Network -> SubscriptionError.NetworkUnavailable
    }

    private fun SubscriptionParseResult.toSubscriptionError(): SubscriptionError =
        when ((this as? SubscriptionParseResult.Failure)?.error) {
            SubscriptionParseError.EmptyBody -> SubscriptionError.EmptySubscription
            SubscriptionParseError.NoEndpoints -> SubscriptionError.EmptySubscription
            else -> SubscriptionError.InvalidSubscription
        }

    companion object {
        const val DefaultUpdateIntervalHours = 12
        const val MinimumAutomaticRefreshIntervalHours = 24

        fun automaticRefreshIntervalHours(snapshot: SubscriptionSnapshot): Int = maxOf(
            snapshot.updateIntervalHours ?: DefaultUpdateIntervalHours,
            MinimumAutomaticRefreshIntervalHours,
        )
    }
}
