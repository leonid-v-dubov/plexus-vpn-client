# gomobile JNI bindings: go.Seq proxies Java objects into the Go runtime by
# reflection, and the native side references binding classes by name. Any
# shrinking/renaming here breaks the engine at runtime in ways the compiler
# cannot see.
-keep class go.** { *; }
-keep class libXray.** { *; }

# The vkturn harvester implementation ships only in the private companion
# build and is resolved by reflection through this exact class name
# (VkTurnHarvesterProvider.IMPL_CLASS). The rule is a no-op in builds where
# the implementation is absent — public builds simply never match it.
-keep class ing.plexus.vpn.vkturnharvest.impl.VkTurnHarvesterProviderImpl { <init>(); }

# gomobile loads the native library statically; nothing in the app relies on
# JNI-discovered app classes beyond the bindings above. Kotlinx.serialization
# and Compose ship their own consumer rules through the Gradle plugins.
