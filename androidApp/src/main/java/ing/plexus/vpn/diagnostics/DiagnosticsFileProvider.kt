package ing.plexus.vpn.diagnostics

import androidx.core.content.FileProvider

/** Distinct provider class so manifest merging can keep the diagnostics share
 * provider separate from the full flavor's update-install provider. */
class DiagnosticsFileProvider : FileProvider()
