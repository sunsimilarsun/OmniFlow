# Stable signed ZIP ABI. External modules are invisible to R8.
# Preserve public/protected API and its inheritance semantics without optimization.
# Private members remain eligible for shrinking/optimization. Descriptor classes preserve API types.
# Nested Kotlin Companion / DefaultImpls / model classes are part of this ABI.
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeEntrypoint { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeEntrypoint$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipBrowserEntrypoint { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipBrowserEntrypoint$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipSignedModuleEntrypointV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipSignedModuleEntrypointV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipModuleProviderEntrypointV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipModuleProviderEntrypointV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipSystemHostedModuleEntrypointV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipSystemHostedModuleEntrypointV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipHostedModuleEntrypointV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipHostedModuleEntrypointV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipMediaEntrypoint { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipMediaEntrypoint$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleScreen { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleScreen$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleJob { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HostedModuleJob$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HostedBrowserScreen { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HostedBrowserScreen$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityPort { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityPort$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityRouter { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityRouter$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.RouterAiDraftPort { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.RouterAiDraftPort$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.RouterNoteCapturePort { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.RouterNoteCapturePort$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.NativeTodoSearchPort { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.NativeTodoSearchPort$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchHit { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchHit$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchResult { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.TodoSearchResult$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionPort { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionPort$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.TodoHomeSourcePort { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.TodoHomeSourcePort$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionStamp { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionStamp$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionJournalState { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionJournalState$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionFence { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.HomeProjectionFence$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.WorkspaceFeatureBridge { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.WorkspaceFeatureBridge$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityProtocolV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.MediaCapabilityProtocolV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleCapabilityProtocolV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleCapabilityProtocolV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostContractV1 { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostContractV1$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostActivity { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostActivity$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostService { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleHostService$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.BrowserHostActivity { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.BrowserHostActivity$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.OmniHostApplication { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.OmniHostApplication$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.OmniHostComponentFactory { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.OmniHostComponentFactory$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleSystemComponentSwitch { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleSystemComponentSwitch$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeRuntime { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ZipProbeRuntime$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleBuildProfile { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModuleBuildProfile$* { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModulePreferences { public *; protected *; }
-keep,includedescriptorclasses class dev.omniflow.omniflow.ModulePreferences$* { public *; protected *; }

# Signed module DEX shares the host Kotlin runtime (not an isolated copy).
# APK shrinking cannot see its calls into the standard library.
-keep,includedescriptorclasses class kotlin.** { public *; protected *; }

# Typed ZIP workspace providers link these embedding APIs outside the APK's R8
# graph. Preserve only the public channel API used by native module bridges.
-keep,includedescriptorclasses class io.flutter.plugin.common.BinaryMessenger { public *; protected *; }
-keep,includedescriptorclasses class io.flutter.plugin.common.BinaryMessenger$* { public *; protected *; }
-keep,includedescriptorclasses class io.flutter.plugin.common.MethodCall { public *; protected *; }
-keep,includedescriptorclasses class io.flutter.plugin.common.MethodChannel { public *; protected *; }
-keep,includedescriptorclasses class io.flutter.plugin.common.MethodChannel$* { public *; protected *; }

# Additional Core types used by feature sources are generated at staging in
# omniflow_zip_references.pro, with source evidence in CORE_ZIP_ABI.json.
