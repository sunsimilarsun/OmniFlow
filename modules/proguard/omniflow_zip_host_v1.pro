# Stable signed ZIP runtime v1 API. These classes are linked independently
# from Android/Flutter Core and must retain binary names and members under R8.
# Never use a blanket -keep of all optional module implementations.
-keep class dev.omniflow.omniflow.ZipProbeEntrypoint { *; }
-keep class dev.omniflow.omniflow.ZipBrowserEntrypoint { *; }
-keep class dev.omniflow.omniflow.ZipSignedModuleEntrypointV1 { *; }
-keep class dev.omniflow.omniflow.ZipSystemHostedModuleEntrypointV1 { *; }
-keep class dev.omniflow.omniflow.ZipHostedModuleEntrypointV1 { *; }
-keep class dev.omniflow.omniflow.ZipMediaEntrypoint { *; }
-keep class dev.omniflow.omniflow.HostedModuleScreen { *; }
-keep class dev.omniflow.omniflow.HostedBrowserScreen { *; }
-keep class dev.omniflow.omniflow.MediaCapabilityPort { *; }
-keep class dev.omniflow.omniflow.MediaCapabilityProtocolV1 { *; }
-keep class dev.omniflow.omniflow.MediaCapabilityProtocolV1$* { *; }
-keep class dev.omniflow.omniflow.ModuleCapabilityProtocolV1 { *; }
-keep class dev.omniflow.omniflow.ModuleCapabilityProtocolV1$* { *; }
-keep class dev.omniflow.omniflow.ModuleHostContractV1 { *; }
-keep class dev.omniflow.omniflow.ModuleHostActivity { *; }
-keep class dev.omniflow.omniflow.ModuleHostService { *; }
-keep class dev.omniflow.omniflow.BrowserHostActivity { *; }
-keep class dev.omniflow.omniflow.OmniHostApplication { *; }
-keep class dev.omniflow.omniflow.OmniHostComponentFactory { *; }
-keep class dev.omniflow.omniflow.ModuleSystemComponentSwitch { *; }
-keep class dev.omniflow.omniflow.ZipProbeRuntime { *; }
-keep class dev.omniflow.omniflow.ModuleBuildProfile { *; }
-keep class dev.omniflow.omniflow.ModulePreferences { *; }

# The Business ZIP's exact reflective entry names must stay unmodified
# when building libraries with a future shrinker. These do not cause feature
# source to be included in the Core APK.
-keep class dev.omniflow.omniflow.BrowserZipEntry { *; }
-keep class dev.omniflow.omniflow.MediaZipEntry { *; }
-keep class dev.omniflow.omniflow.HomeZipEntry { *; }
-keep class dev.omniflow.modules.HostedModuleEntry { *; }
