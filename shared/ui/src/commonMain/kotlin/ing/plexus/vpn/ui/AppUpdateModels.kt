package ing.plexus.vpn.ui

enum class AppUpdateStage {
    Available,
    Downloading,
    Verifying,
    ReadyToInstall,
    Failed,
}

data class AppUpdateUiState(
    val version: String,
    val stage: AppUpdateStage,
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
    val progressText: String? = null,
    val installPermissionRequired: Boolean = false,
)

data class AppUpdateStrings(
    val availableTitle: String,
    val availableBody: String,
    val download: String,
    val downloadingTitle: String,
    val verifyingTitle: String,
    val readyTitle: String,
    val readyBody: String,
    val install: String,
    val failedTitle: String,
    val failedBody: String,
    val retry: String,
    val cancel: String,
    val permissionTitle: String,
    val permissionBody: String,
    val openSettings: String,
)
