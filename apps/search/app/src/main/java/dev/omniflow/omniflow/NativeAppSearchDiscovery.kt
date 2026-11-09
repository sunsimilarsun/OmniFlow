package dev.omniflow.omniflow

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.Process
import java.util.Locale

/**
 * Bounded discovery of *public* Android ACTION_SEARCH activities.
 *
 * - SearchManager's global searchable list is a subset, not a list of all apps.
 * - Other candidates come from ACTION_SEARCH intent resolution, not guessed classes.
 * - No QUERY_ALL_PACKAGES, hidden APIs, private ContentProvider or AppSearch access.
 * - Scanning is performed by the caller on a worker thread. Nothing auto-launches.
 */
internal object NativeAppSearchDiscovery {
    enum class Evidence { ACTION_SEARCH, SEARCHABLE_INFO }

    data class Endpoint(
        val packageName: String,
        val className: String,
        val label: String,
        val evidence: Evidence
    )

    data class Scan(val endpoints: List<Endpoint>, val partial: Boolean, val truncated: Boolean)

    private const val MAX_ENDPOINTS = 120
    private const val MAX_INPUT_COMPONENTS = 256
    private val snapshots = SearchAppSearchSnapshotCache<Scan>()
    private val PACKAGE = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+""")
    private val CLASS = Regex("""[A-Za-z_.$][A-Za-z0-9_.$]*""")

    /** No personal queries are cached or sent to other apps. Caller runs this on a worker. */
    fun snapshot(context: Context, cancellation: CancellationSignal? = null): Scan {
        val app = context.applicationContext
        val identity = "${Process.myUid()}:${app.packageName}:${app.applicationInfo.dataDir}"
        return snapshots.get(identity, { checkCancellation(cancellation) }) { discover(app, cancellation) }
    }

    /** Package changes and explicit refresh invalidate metadata; no Binder call occurs here. */
    fun invalidate() = snapshots.invalidate()

    private fun checkCancellation(cancellation: CancellationSignal?) {
        cancellation?.throwIfCanceled()
        if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
    }

    private fun checkReadFailure(error: RuntimeException, cancellation: CancellationSignal?) {
        if (error is OperationCanceledException) throw error
        checkCancellation(cancellation)
    }

    /** Pure deduplication and deterministic ordering, independently unit-testable. */
    fun normalize(entries: List<Endpoint>): List<Endpoint> {
        val found = linkedMapOf<String, Endpoint>()
        for (entry in entries) {
            if (!PACKAGE.matches(entry.packageName) || !CLASS.matches(entry.className)) continue
            val label = entry.label.filterNot { Character.isISOControl(it) }
                .trim().ifBlank { entry.packageName }.take(46)
            val normalized = entry.copy(label = label)
            val key = entry.packageName + "/" + entry.className
            val prior = found[key]
            if (prior == null || (prior.evidence == Evidence.ACTION_SEARCH &&
                    entry.evidence == Evidence.SEARCHABLE_INFO)) {
                found[key] = normalized
            }
        }
        return found.values.sortedWith(
            compareBy<Endpoint>({ it.label.lowercase(Locale.ROOT) },
                { it.packageName }, { it.className }))
    }

    @Suppress("DEPRECATION")
    private fun accessible(context: Context, component: ComponentName): Boolean {
        if (component.packageName == context.packageName) return false
        return try {
            val info = context.packageManager.getActivityInfo(component, 0)
            info.exported && info.enabled && info.applicationInfo.enabled &&
                (info.permission.isNullOrBlank() ||
                    context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    /** No user's query is sent to target applications during discovery. */
    @Suppress("DEPRECATION")
    @JvmOverloads
    fun discover(context: Context, cancellation: CancellationSignal? = null): Scan {
        checkCancellation(cancellation)
        val raw = mutableListOf<Endpoint>()
        val pm = context.packageManager
        val search = context.getSystemService(Context.SEARCH_SERVICE) as? SearchManager
        var partial = search == null
        var truncated = false
        var scanned = 0
        val metadata = HashMap<ComponentName, ActivityInfo?>()
        fun readPublic(component: ComponentName): ActivityInfo? {
            checkCancellation(cancellation)
            if (component.packageName == context.packageName) return null
            if (metadata.containsKey(component)) return metadata[component]
            val info = try { pm.getActivityInfo(component, 0) }
            catch (_: PackageManager.NameNotFoundException) { partial = true; null }
            catch (error: RuntimeException) { checkReadFailure(error, cancellation); partial = true; null }
            checkCancellation(cancellation)
            val allowed = info?.takeIf { it.packageName == component.packageName && it.exported && it.enabled &&
                it.applicationInfo?.enabled == true && (it.permission.isNullOrBlank() ||
                    context.checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED) }
            if (info != null && info.applicationInfo == null) partial = true
            metadata[component] = allowed
            return allowed
        }
        fun title(component: ComponentName): String = runCatching {
            readPublic(component)?.loadLabel(pm)?.toString()
        }.getOrElse { error ->
            if (error is RuntimeException) checkReadFailure(error, cancellation)
            null
        }.orEmpty().ifBlank { component.packageName }
        fun takeInput(): Boolean {
            checkCancellation(cancellation)
            if (scanned >= MAX_INPUT_COMPONENTS) { truncated = true; return false }
            scanned++
            return true
        }
        val global = try {
            search?.searchablesInGlobalSearch.orEmpty()
        } catch (error: RuntimeException) {
            checkReadFailure(error, cancellation)
            partial = true
            emptyList()
        }
        for (info in global) {
            if (!takeInput()) break
            val component = info.searchActivity ?: continue
            if (readPublic(component) == null) continue
            raw.add(Endpoint(component.packageName, component.className,
                title(component), Evidence.SEARCHABLE_INFO))
        }
        // ACTION_SEARCH is often declared without CATEGORY_DEFAULT; do not use
        // MATCH_DEFAULT_ONLY or assume a target's launcher is its searchable Activity.
        checkCancellation(cancellation)
        val candidates = if (scanned >= MAX_INPUT_COMPONENTS) {
            truncated = true
            emptyList()
        } else try {
            pm.queryIntentActivities(Intent(Intent.ACTION_SEARCH), 0)
        } catch (error: RuntimeException) {
            checkReadFailure(error, cancellation)
            partial = true
            emptyList()
        }
        for (candidate in candidates) {
            if (!takeInput()) break
            val activity = candidate.activityInfo ?: continue
            val component = ComponentName(activity.packageName, activity.name)
            if (readPublic(component) == null) continue
            val searchable = try {
                declaredSearchTarget(context, search, component) { readPublic(it) != null }
            } catch (error: RuntimeException) {
                checkReadFailure(error, cancellation)
                partial = true
                continue
            }
            // A matching activity may point at its app's actual search receiver
            // through android.app.default_searchable. The framework follows this
            // declaration when it submits SearchView queries.
            val target = searchable ?: component
            raw.add(Endpoint(target.packageName, target.className,
                title(component), if (searchable != null) Evidence.SEARCHABLE_INFO else Evidence.ACTION_SEARCH))
        }
        checkCancellation(cancellation)
        val normalized = normalize(raw)
        return Scan(normalized.take(MAX_ENDPOINTS), partial,
            truncated || normalized.size > MAX_ENDPOINTS)
    }

    /** Recheck before save and before launching; never trust a cached scan alone. */
    @Suppress("DEPRECATION")
    fun isAvailable(context: Context, packageName: String, className: String): Boolean {
        if (!PACKAGE.matches(packageName) || !CLASS.matches(className)) return false
        val component = ComponentName(packageName, className)
        if (!accessible(context, component)) return false
        val search = context.getSystemService(Context.SEARCH_SERVICE) as? SearchManager
        val searchable = try {
            declaredSearchTarget(context, search, component)
        } catch (_: RuntimeException) {
            return false
        }
        if (searchable != null) return true
        return try {
            context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_SEARCH).setPackage(packageName), 0).any {
                it.activityInfo?.packageName == packageName &&
                    it.activityInfo?.name == className
            }
        } catch (_: RuntimeException) {
            false
        }
    }

    /** Match SearchView's public contract while keeping handoffs inside the chosen app. */
    private fun declaredSearchTarget(context: Context, search: SearchManager?,
                                     component: ComponentName,
                                     canAccess: (ComponentName) -> Boolean = { accessible(context, it) }): ComponentName? {
        val target = search?.getSearchableInfo(component)?.searchActivity ?: return null
        require(target.packageName == component.packageName) { "搜索协议指向其他应用" }
        require(canAccess(target)) { "应用声明的搜索页面未公开、已停用或无权访问" }
        return target
    }

    fun standardTarget(context: Context, component: ComponentName): ComponentName {
        val search = context.getSystemService(Context.SEARCH_SERVICE) as? SearchManager
        return declaredSearchTarget(context, search, component) ?: component
    }

    /** SearchView sends both documented fields for a typed standard query.
     * A user-configured custom contract only receives its configured field. */
    internal fun keywordExtras(action: String, queryKey: String, rawQuery: String): Map<String, String> {
        val query = rawQuery.trim()
        require(query.isNotEmpty() && query.length <= 4096 && '\u0000' !in query) {
            "搜索关键词为空或不合法"
        }
        return if (action == Intent.ACTION_SEARCH && queryKey == SearchManager.QUERY)
            mapOf(SearchManager.QUERY to query, SearchManager.USER_QUERY to query)
        else mapOf(queryKey to query)
    }
}
