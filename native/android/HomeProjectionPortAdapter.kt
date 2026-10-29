package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.Keep

/** Home owns display-only projections. Other modules retain their own data. */
@Keep
internal class HomeProjectionPortAdapter : HomeProjectionPort {
    override fun updateRss(context: Context, titles: List<String>, updatedAt: Long) {
        HomeSnapshotStore.updateRss(context, titles, updatedAt)
    }

    override fun updateInfoCards(context: Context, cards: List<Map<*, *>>) {
        HomeSnapshotStore.updateInfoCards(context, cards)
    }

    override fun updateFocusCards(context: Context, raw: Map<*, *>) {
        HomeSnapshotStore.updateFocusCards(context, raw)
    }

    override fun captureTodoFence(context: Context, instanceId: String): HomeProjectionFence =
        HomeSnapshotStore.captureFence(true, instanceId)

    override fun invalidateTodos(context: Context, redact: Boolean) {
        HomeSnapshotStore.invalidateTodos(context, redact)
    }

    override fun publishTodoCandidate(context: Context, fence: HomeProjectionFence,
        source: HomeProjectionStamp, raw: Map<*, *>): Boolean =
        HomeSnapshotStore.publishCandidate(context, true, fence, source,
            HomeFocusSnapshotPolicy.fromWire(raw))

    override fun verifyTodoPublished(context: Context, fence: HomeProjectionFence,
        source: HomeProjectionStamp): Boolean =
        HomeSnapshotStore.verifyPublished(context, true, fence, source)
}

/**
 * Home ZIP v1 entrypoint. The Android framework still owns the exact, Core
 * manifest-declared OmniHomeActivity identity; no generic hosted screen can
 * impersonate a launcher. This type must stay in a Home-owned source file so
 * the independent Home DEX contains it without changing Core's source list.
 */
@Keep
class HomeZipEntry : ZipSystemHostedModuleEntrypointV1, ZipModuleProviderEntrypointV1 {
    override val moduleId: String = "home"

    override fun selfTest(): String = if (
        HomeLayoutPolicy.validId("home-zip-v1") &&
        HomeLayoutPolicy.MAX_PAGES == 5 &&
        HomeLayoutPolicy.MAX_WIDGETS == 3
    ) "OMNIFLOW_HOME_ABI_V1" else "HOME_SELF_TEST_FAILED"

    override fun createHomeProjectionPort(): HomeProjectionPort = HomeProjectionPortAdapter()

    /**
     * This is a READ-ONLY activation gate, not evidence of a successful device
     * launcher test. Never request ROLE_HOME, allocate widget IDs, mutate an
     * Activity component or create a second application data store here.
     *
     * In particular require a DIFFERENT enabled HOME candidate before Core
     * can expose our component to the system. If that cannot be established
     * (including package-visibility restrictions), installation fails closed.
     */
    override fun hostReady(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 28) return false
        return try {
            val manager = context.packageManager
            val homeName = "dev.omniflow.omniflow.OmniHomeActivity"
            val info = manager.getActivityInfo(
                android.content.ComponentName(context.packageName, homeName),
                android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
            )
            val request = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
                .addCategory(android.content.Intent.CATEGORY_DEFAULT)
            val declaredHome = manager.queryIntentActivities(request,
                android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).any {
                it.activityInfo?.packageName == context.packageName &&
                    it.activityInfo?.name == homeName
            }
            val fallback = manager.queryIntentActivities(request,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).any {
                val candidate = it.activityInfo
                candidate != null && candidate.packageName != context.packageName &&
                    candidate.enabled && candidate.applicationInfo?.enabled == true
            }
            val themeAvailable = info.themeResource != 0 && runCatching {
                context.resources.getResourceName(info.themeResource)
            }.isSuccess
            HomeZipHostPolicy.canActivate(
                HomeZipHostPolicy.Facts(
                    sdk = android.os.Build.VERSION.SDK_INT,
                    coreOnly = ModuleBuildProfile.isCoreOnlyHost(context),
                    factoryName = context.applicationInfo.appComponentFactory,
                    declared = info.name == homeName && info.packageName == context.packageName,
                    exported = info.exported,
                    homeIntentDeclared = declaredHome,
                    themeAvailable = themeAvailable,
                    alternativeHomeAvailable = fallback,
                    activityInZip = OmniHomeActivity::class.java.classLoader ===
                        HomeZipEntry::class.java.classLoader &&
                        android.app.Activity::class.java.isAssignableFrom(OmniHomeActivity::class.java)
                )
            )
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        } catch (_: AssertionError) {
            false
        }
    }
}

/** Pure deterministic activation policy, separate from PackageManager I/O. */
internal object HomeZipHostPolicy {
    const val REQUIRED_FACTORY = "dev.omniflow.omniflow.OmniHostComponentFactory"
    data class Facts(
        val sdk: Int,
        val coreOnly: Boolean,
        val factoryName: String?,
        val declared: Boolean,
        val exported: Boolean,
        val homeIntentDeclared: Boolean,
        val themeAvailable: Boolean,
        val alternativeHomeAvailable: Boolean,
        val activityInZip: Boolean,
    )

    fun canActivate(facts: Facts): Boolean =
        facts.sdk >= 28 && facts.coreOnly &&
            facts.factoryName == REQUIRED_FACTORY &&
            facts.declared && facts.exported && facts.homeIntentDeclared &&
            facts.themeAvailable && facts.alternativeHomeAvailable &&
            facts.activityInZip
}
