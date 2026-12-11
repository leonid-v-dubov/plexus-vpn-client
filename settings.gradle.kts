pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "plexus-vpn-client"

include(":shared:domain")
include(":shared:subscription")
include(":shared:api")
include(":shared:control")
include(":shared:config")
include(":shared:ui")
include(":androidApp")
include(":engines:xray")
include(":engines:awg")
include(":platform-drivers")
include(":vkturnharvest")
include(":tunnel-contract")
include(":windowsApp")
include(":windowsService")
