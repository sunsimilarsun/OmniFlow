# Stable signed ZIP ABI. Public/protected binary API is retained; private
# implementation is still optimized. Descriptor classes preserve API types.
# Nested Kotlin Companion / DefaultImpls / model classes are part of this ABI.
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeEntrypoint { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeEntrypoint$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipBrowserEntrypoint { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipBrowserEntrypoint$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipSignedModuleEntrypointV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipSignedModuleEntrypointV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipModuleProviderEntrypointV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipModuleProviderEntrypointV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipSystemHostedModuleEntrypointV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipSystemHostedModuleEntrypointV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipHostedModuleEntrypointV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipHostedModuleEntrypointV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipMediaEntrypoint { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipMediaEntrypoint$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleScreen { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleScreen$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleJob { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleJob$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HostedBrowserScreen { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HostedBrowserScreen$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityPort { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityPort$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.RouterAiDraftPort { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.RouterAiDraftPort$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.RouterNoteCapturePort { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.RouterNoteCapturePort$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.NativeTodoSearchPort { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.NativeTodoSearchPort$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchHit { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchHit$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchResult { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchResult$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionPort { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionPort$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.TodoHomeSourcePort { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.TodoHomeSourcePort$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionStamp { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionStamp$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionJournalState { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionJournalState$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionFence { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionFence$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.WorkspaceFeatureBridge { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.WorkspaceFeatureBridge$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityProtocolV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityProtocolV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleCapabilityProtocolV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleCapabilityProtocolV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostContractV1 { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostContractV1$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostActivity { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostActivity$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostService { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostService$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.BrowserHostActivity { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.BrowserHostActivity$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.OmniHostApplication { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.OmniHostApplication$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.OmniHostComponentFactory { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.OmniHostComponentFactory$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleSystemComponentSwitch { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleSystemComponentSwitch$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeRuntime { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeRuntime$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleBuildProfile { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModuleBuildProfile$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModulePreferences { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class dev.omniflow.omniflow.ModulePreferences$* { public *; protected *; }

# Signed module DEX shares the host Kotlin runtime (not an isolated copy).
# APK shrinking cannot see its calls into the standard library.
-keep,allowoptimization,includedescriptorclasses class kotlin.** { public *; protected *; }

# Typed ZIP workspace providers link these embedding APIs outside the APK's R8
# graph. Preserve only the public channel API used by native module bridges.
-keep,allowoptimization,includedescriptorclasses class io.flutter.plugin.common.BinaryMessenger { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class io.flutter.plugin.common.BinaryMessenger$* { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class io.flutter.plugin.common.MethodCall { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class io.flutter.plugin.common.MethodChannel { public *; protected *; }
-keep,allowoptimization,includedescriptorclasses class io.flutter.plugin.common.MethodChannel$* { public *; protected *; }

# Additional Core types used by feature sources are generated at staging in
# omniflow_zip_references.pro, with source evidence in CORE_ZIP_ABI.json.
