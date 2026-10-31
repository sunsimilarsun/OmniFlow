package dev.omniflow.omniflow

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
    private val PACKAGE = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+""")
    private val CLASS = Regex("""[A-Za-z_.$][A-Za-z0-9_.$]*""")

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

    @Suppress("DEPRECATION")
    private fun label(context: Context, component: ComponentName): String {
        return runCatching {
            context.packageManager.getActivityInfo(component, 0)
                .loadLabel(context.packageManager)?.toString()
        }.getOrNull().orEmpty().ifBlank { component.packageName }
    }

    /** No user's query is sent to target applications during discovery. */
    @Suppress("DEPRECATION")
    fun discover(context: Context): Scan {
        val raw = mutableListOf<Endpoint>()
        val search = context.getSystemService(Context.SEARCH_SERVICE) as? SearchManager
        var partial = search == null
        val global = try {
            search?.searchablesInGlobalSearch.orEmpty()
        } catch (_: RuntimeException) {
            partial = true
            emptyList()
        }
        for (info in global) {
            val component = info.searchActivity ?: continue
            if (!accessible(context, component)) continue
            raw.add(Endpoint(component.packageName, component.className,
                label(context, component), Evidence.SEARCHABLE_INFO))
        }
        // ACTION_SEARCH is often declared without CATEGORY_DEFAULT; do not use
        // MATCH_DEFAULT_ONLY or assume a target's launcher is its searchable Activity.
        val candidates = try {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEARCH), 0)
        } catch (_: RuntimeException) {
            partial = true
            emptyList()
        }
        for (candidate in candidates) {
            val activity = candidate.activityInfo ?: continue
            val component = ComponentName(activity.packageName, activity.name)
            if (!accessible(context, component)) continue
            val searchable = try {
                declaredSearchTarget(context, search, component)
            } catch (_: RuntimeException) {
                partial = true
                continue
            }
            // A matching activity may point at its app's actual search receiver
            // through android.app.default_searchable. The framework follows this
            // declaration when it submits SearchView queries.
            val target = searchable ?: component
            val title = runCatching {
                candidate.loadLabel(context.packageManager)?.toString()
            }.getOrNull().orEmpty().ifBlank { label(context, component) }
            raw.add(Endpoint(target.packageName, target.className,
                title, if (searchable != null) Evidence.SEARCHABLE_INFO else Evidence.ACTION_SEARCH))
        }
        val normalized = normalize(raw)
        return Scan(normalized.take(MAX_ENDPOINTS), partial,
            normalized.size > MAX_ENDPOINTS)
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
                                     component: ComponentName): ComponentName? {
        val target = search?.getSearchableInfo(component)?.searchActivity ?: return null
        require(target.packageName == component.packageName) { "搜索协议指向其他应用" }
        require(accessible(context, target)) { "应用声明的搜索页面未公开、已停用或无权访问" }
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
