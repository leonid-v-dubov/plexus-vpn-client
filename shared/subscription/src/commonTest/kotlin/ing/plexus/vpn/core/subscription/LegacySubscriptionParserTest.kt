package ing.plexus.vpn.core.subscription

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals

class LegacySubscriptionParserTest {
    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun decodesBase64ShareLinkBody() {
        val raw = "vless://one\nvless://two\n"
        val encoded = Base64.encode(raw.encodeToByteArray())
        assertEquals(listOf("vless://one", "vless://two"), LegacySubscriptionParser.shareLinks(encoded))
    }

    @Test
    fun detectsJsonArrayBody() {
        assertEquals(true, LegacySubscriptionParser.isJsonProfileBody("  []"))
    }
}
