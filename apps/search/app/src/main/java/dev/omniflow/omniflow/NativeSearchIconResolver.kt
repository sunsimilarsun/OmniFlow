package dev.omniflow.omniflow

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

/** Local installed resources, private immutable PNGs and validated text. No network/URI loading. */
object NativeSearchIconResolver {
    private const val MAX_APPS = 512
    private const val MAX_PACKS = 32
    internal const val MAX_PACK_ITEMS = 20_000
    private const val MAX_XML_BYTES = 4 * 1024 * 1024
    private const val MAX_XML_TOKENS = 120_000
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(2, 2, 15L, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(64), { command ->
            Thread(command, "omniflow-search-icon").apply { isDaemon = true }
        }).apply { allowCoreThreadTimeOut(true) }
    private data class BitmapKey(val value: String, val target: String?, val size: Int,
        val tint: Int, val stamp: String, val packages: Set<String>)
    private val bitmaps = object : LruCache<BitmapKey, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: BitmapKey, value: Bitmap): Int = value.allocationByteCount
    }
    private val indexes = LruCache<String, PackIndex>(2)
    private val indexLocks = Array(4) { Any() }
    private val observingPackages = AtomicBoolean(false)
    private val generation = AtomicLong()
    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            intent.data?.schemeSpecificPart?.let(::invalidatePackage)
            NativeLocalSearch.invalidateCaches()
        }
    }

    /** Background resolution; cancelled jobs never update a recycled source view. */
    fun load(context: Context, value: String?, targetPackage: String?, targetActivity: String?,
        sizePx: Int, tint: Int, callback: (Bitmap?) -> Unit): Future<*>? {
        val app = context.applicationContext
        lateinit var task: FutureTask<Unit>
        task = object : FutureTask<Unit>({
            val result = runCatching { loadBitmap(app, value, targetPackage, targetActivity, sizePx, tint) }.getOrNull()
            if (!task.isCancelled && !Thread.currentThread().isInterrupted) main.post {
                if (!task.isCancelled) callback(result)
            }
            Unit
        }) {
            override fun done() { if (isCancelled) worker.remove(this) }
        }
        return try { worker.execute(task); task }
            catch (_: RejectedExecutionException) { task.cancel(false); null }
    }

    /** Worker-only MethodChannel preview. Bitmap decoding never runs on the UI thread. */
    fun loadPng(context: Context, value: String?, targetPackage: String?, targetActivity: String?,
        sizePx: Int, tint: Int): ByteArray? {
        requireWorker()
        val bitmap = loadBitmap(context.applicationContext, value, targetPackage, targetActivity, sizePx, tint)
            ?: return null
        return ByteArrayOutputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
            output.toByteArray()
        }
    }

    /** Worker-only bounded metadata list: no icons or pack XML are decoded here. */
    fun listSources(context: Context): Map<String, Any> {
        requireWorker()
        observePackages(context.applicationContext)
        val pm = context.packageManager
        val applications = linkedMapOf<String, Map<String, String>>()
        val packs = linkedMapOf<String, Map<String, String>>()
        var appsTruncated = false
        var packsTruncated = false
        for (entry in query(pm, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))) {
            val info = entry.activityInfo ?: continue
            val packageName = info.packageName
            if (!info.enabled || !info.applicationInfo.enabled || !SourceIconSpec.validPackage(packageName)) continue
            if (packageName in applications) continue
            if (applications.size >= MAX_APPS) { appsTruncated = true; break }
            applications[packageName] = mapOf("value" to "app:$packageName", "packageName" to packageName,
                "label" to runCatching { entry.loadLabel(pm).toString().take(120) }.getOrDefault(packageName))
        }
        for (request in packIntents()) for (entry in query(pm, request)) {
            val info = entry.activityInfo ?: continue
            val packageName = info.packageName
            if (!info.enabled || !info.applicationInfo.enabled || !SourceIconSpec.validPackage(packageName)) continue
            if (packageName in packs) continue
            if (packs.size >= MAX_PACKS) { packsTruncated = true; break }
            packs[packageName] = mapOf("value" to "pack:$packageName", "packageName" to packageName,
                "label" to runCatching { info.applicationInfo.loadLabel(pm).toString().take(120) }.getOrDefault(packageName))
        }
        fun sorted(values: Collection<Map<String, String>>) = values.sortedWith(
            compareBy<Map<String, String>> { it["label"].orEmpty().lowercase(Locale.ROOT) }.thenBy { it["packageName"] })
        return mapOf("apps" to sorted(applications.values), "packs" to sorted(packs.values),
            "appsTruncated" to appsTruncated, "packsTruncated" to packsTruncated)
    }

    /** Worker-only picker page, combining drawable.xml and appfilter fallback entries. */
    fun listPackIcons(context: Context, packageName: String, query: String = "",
        offset: Int = 0, limit: Int = 60): Map<String, Any?> {
        requireWorker()
        require(SourceIconSpec.validPackage(packageName) && query.length <= 100 && offset >= 0 && limit in 1..96)
        observePackages(context.applicationContext)
        val stamp = packageStamp(context, packageName) ?: throw IllegalArgumentException("ICON_PACKAGE_UNAVAILABLE")
        val index = indexFor(context, packageName, stamp)
        val wanted = query.trim().lowercase(Locale.ROOT)
        val filtered = if (wanted.isEmpty()) index.icons else index.icons.filter {
            it.name.lowercase(Locale.ROOT).contains(wanted) || it.category.lowercase(Locale.ROOT).contains(wanted)
        }
        val start = offset.coerceAtMost(filtered.size)
        val end = (start + limit).coerceAtMost(filtered.size)
        val page = filtered.subList(start, end).map {
            mapOf("value" to "pack:$packageName:${it.name}", "label" to it.name,
                "resource" to it.name, "category" to it.category)
        }
        return mapOf("items" to page, "total" to filtered.size,
            "nextOffset" to end.takeIf { it < filtered.size }, "truncated" to index.truncated)
    }

    internal fun invalidatePackage(packageName: String) {
        generation.incrementAndGet()
        bitmaps.snapshot().keys.filter { packageName in it.packages }.forEach { bitmaps.remove(it) }
        indexes.snapshot().keys.filter { it.startsWith("$packageName|") }.forEach { indexes.remove(it) }
    }

    internal fun invalidateAssets() {
        generation.incrementAndGet()
        bitmaps.snapshot().keys.filter { it.value.startsWith("asset:") }.forEach { bitmaps.remove(it) }
    }

    private fun loadBitmap(context: Context, value: String?, targetPackage: String?, targetActivity: String?,
        sizePx: Int, tint: Int): Bitmap? {
        requireWorker()
        val spec = SourceIconSpec.parse(value) ?: return null
        val size = sizePx.coerceIn(16, 192)
        if (spec.packageName != null) observePackages(context)
        val epoch = generation.get()
        val packages = linkedSetOf<String>()
        val stamp = if (spec.packageName != null) {
            packages.add(spec.packageName)
            packageStamp(context, spec.packageName) ?: return null
        } else "builtin"
        val component = if (spec.kind == "pack" && spec.resource == null) {
            if (targetPackage == null || !SourceIconSpec.validPackage(targetPackage)) return null
            packages.add(targetPackage)
            if (packageStamp(context, targetPackage) == null) return null
            if (targetActivity != null) normalizeComponent("$targetPackage/$targetActivity")
            else context.packageManager.getLaunchIntentForPackage(targetPackage)?.component?.flattenToString()
        } else null
        val configuration = context.resources.configuration
        val key = BitmapKey(value!!, component, size, tint,
            "$stamp|${configuration.densityDpi}|${configuration.uiMode}|${configuration.locales.toLanguageTags()}", packages)
        bitmaps.get(key)?.let { return it }
        if (spec.kind == "asset" || spec.kind == "text") {
            val bitmap = if (spec.kind == "text") {
                SearchIconTextRenderer.render(requireNotNull(SearchIconTextSpec.parse(value)), size)
            } else {
                val bytes = SearchIconAssets.readPng(context, requireNotNull(spec.resource))
                val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                try {
                    require(source.width == SearchIconAssets.ICON_EDGE && source.height == SearchIconAssets.ICON_EDGE)
                    Bitmap.createScaledBitmap(source, size, size, true)
                } finally { source.recycle() }
            }
            if (generation.get() != epoch || Thread.currentThread().isInterrupted) {
                bitmap.recycle()
                return null
            }
            bitmaps.put(key, bitmap)
            return bitmap
        }
        val drawable = try {
            when (spec.kind) {
                "glyph" -> OmniGlyph(spec.resource!!, tint)
                "app" -> {
                    @Suppress("DEPRECATION")
                    val info = context.packageManager.getApplicationInfo(spec.packageName!!, 0)
                    if (info.icon == 0) context.packageManager.defaultActivityIcon
                    else resourceDrawable(context.packageManager.getResourcesForApplication(info), info.icon, size)
                }
                "pack" -> {
                    val name = spec.resource ?: indexFor(context, spec.packageName!!, stamp).components[component]
                        ?: return null
                    val resources = context.packageManager.getResourcesForApplication(spec.packageName!!)
                    val id = resources.getIdentifier(name, "drawable", spec.packageName)
                        .takeIf { it != 0 } ?: resources.getIdentifier(name, "mipmap", spec.packageName)
                    if (id == 0) return null
                    resourceDrawable(resources, id, size)
                }
                else -> return null
            }
        } catch (_: PackageManager.NameNotFoundException) { return null }
          catch (_: Resources.NotFoundException) { return null }
          catch (_: IllegalArgumentException) { return null }
        val bitmap = fitCenter(drawable, size)
        if (generation.get() != epoch || Thread.currentThread().isInterrupted) return null
        bitmaps.put(key, bitmap)
        return bitmap
    }

    /** Sample raster resources before allocating their pixels; XML/vector icons stay Drawables. */
    private fun resourceDrawable(resources: Resources, id: Int, size: Int): Drawable {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        BitmapFactory.decodeResource(resources, id, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return resources.getDrawable(id, null)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= size || bounds.outHeight / (sample * 2) >= size) sample *= 2
        val bitmap = BitmapFactory.decodeResource(resources, id,
            BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false })
            ?: throw Resources.NotFoundException("ICON_RESOURCE_UNAVAILABLE")
        return BitmapDrawable(resources, bitmap)
    }

    /** Square transparent target, one uniform scale; no stretch or forced icon masking. */
    internal fun fitCenter(drawable: Drawable, size: Int): Bitmap {
        require(size in 1..192)
        val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val image = drawable.constantState?.newDrawable()?.mutate() ?: drawable.mutate()
        val width = image.intrinsicWidth.takeIf { it > 0 } ?: size
        val height = image.intrinsicHeight.takeIf { it > 0 } ?: size
        val ratio = min(size.toFloat() / width, size.toFloat() / height)
        val fittedWidth = (width * ratio).roundToInt().coerceIn(1, size)
        val fittedHeight = (height * ratio).roundToInt().coerceIn(1, size)
        val old = Rect(image.bounds)
        try {
            image.setBounds((size - fittedWidth) / 2, (size - fittedHeight) / 2,
                (size + fittedWidth) / 2, (size + fittedHeight) / 2)
            image.draw(Canvas(result))
        } finally { image.bounds = old }
        return result
    }

    internal data class PackIcon(val name: String, val category: String)
    internal data class PackIndex(val components: Map<String, String>, val icons: List<PackIcon>, val truncated: Boolean)

    private fun indexFor(context: Context, packageName: String, stamp: String): PackIndex {
        val configuration = context.resources.configuration
        val key = "$packageName|$stamp|${configuration.locales.toLanguageTags()}|${configuration.uiMode}"
        indexes.get(key)?.let { return it }
        val lock = indexLocks[(packageName.hashCode() and Int.MAX_VALUE) % indexLocks.size]
        return synchronized(lock) {
            indexes.get(key) ?: run {
                val resources = context.packageManager.getResourcesForApplication(packageName)
                val mapped = document(resources, packageName, "appfilter")
                val browsable = document(resources, packageName, "drawable")
                val combined = linkedMapOf<String, PackIcon>()
                for (icon in browsable.icons + mapped.icons) {
                    if (combined.size >= MAX_PACK_ITEMS) break
                    combined.putIfAbsent(icon.name, icon)
                }
                PackIndex(mapped.components, combined.values.toList(), mapped.truncated || browsable.truncated ||
                    browsable.icons.size + mapped.icons.size > MAX_PACK_ITEMS).also { indexes.put(key, it) }
            }
        }
    }

    private fun document(resources: Resources, packageName: String, name: String): PackIndex {
        val xml = resources.getIdentifier(name, "xml", packageName)
        if (xml != 0) return resources.getXml(xml).use { parseDocument(it) }
        val raw = resources.getIdentifier(name, "raw", packageName)
        val stream = if (raw != 0) resources.openRawResource(raw)
            else try { resources.assets.open("$name.xml") } catch (_: java.io.FileNotFoundException) {
                return PackIndex(emptyMap(), emptyList(), false)
            }
        return stream.use {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(BoundedInput(it), "UTF-8")
            parseDocument(parser)
        }
    }

    internal fun parseDocument(parser: XmlPullParser): PackIndex {
        val components = linkedMapOf<String, String>()
        val icons = linkedMapOf<String, PackIcon>()
        var category = ""
        var tokens = 0
        var truncated = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            check(!Thread.currentThread().isInterrupted) { "ICON_LOAD_CANCELLED" }
            if (++tokens > MAX_XML_TOKENS) { truncated = true; break }
            require(event != XmlPullParser.DOCDECL) { "ICON_PACK_XML_DOCTYPE_UNSUPPORTED" }
            if (event == XmlPullParser.START_TAG) {
                if (parser.name == "category") category = parser.getAttributeValue(null, "title").orEmpty().take(120)
                if (parser.name == "item") {
                    val name = parser.getAttributeValue(null, "drawable")?.removePrefix("@drawable/")
                    if (name != null && SourceIconSpec.validResource(name)) {
                        if (icons.size < MAX_PACK_ITEMS) icons.putIfAbsent(name, PackIcon(name, category)) else truncated = true
                        val component = parser.getAttributeValue(null, "component")?.let(::normalizeComponent)
                        if (component != null) {
                            if (components.size < MAX_PACK_ITEMS) components.putIfAbsent(component, name) else truncated = true
                        }
                    }
                }
            }
            event = parser.nextToken()
        }
        return PackIndex(components.toMap(), icons.values.toList(), truncated)
    }

    internal fun normalizeComponent(raw: String): String? {
        if (raw.length > 600) return null
        val value = if (raw.startsWith("ComponentInfo{") && raw.endsWith('}')) raw.substring(14, raw.length - 1) else raw
        val parts = value.split('/')
        if (parts.size != 2 || !SourceIconSpec.validPackage(parts[0]) ||
            !Regex("\\.?[A-Za-z_][A-Za-z0-9_.$]*").matches(parts[1])) return null
        val activity = if (parts[1].startsWith('.')) parts[0] + parts[1] else parts[1]
        return ComponentName(parts[0], activity).flattenToString()
    }

    private class BoundedInput(stream: InputStream) : FilterInputStream(stream) {
        private var count = 0
        override fun read(): Int = super.read().also { if (it >= 0) account(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            `in`.read(buffer, offset, length).also { if (it > 0) account(it) }
        private fun account(value: Int) { count += value; require(count <= MAX_XML_BYTES) { "ICON_PACK_XML_TOO_LARGE" } }
    }

    @Suppress("DEPRECATION")
    private fun packageStamp(context: Context, packageName: String): String? = try {
        val info = context.packageManager.getPackageInfo(packageName, 0)
        "${info.lastUpdateTime}:${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()}:${info.applicationInfo?.sourceDir}"
    } catch (_: PackageManager.NameNotFoundException) { null }

    internal fun observePackages(context: Context) {
        if (!observingPackages.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED); addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(packageChanges, filter, Context.RECEIVER_NOT_EXPORTED)
            else { @Suppress("DEPRECATION") context.registerReceiver(packageChanges, filter) }
        } catch (_: RuntimeException) {
            observingPackages.set(false) // Package version keys still prevent stale reuse.
        }
    }

    @Suppress("DEPRECATION")
    private fun query(pm: PackageManager, intent: Intent) = pm.queryIntentActivities(intent, 0)

    private fun packIntents() = listOf(
        Intent("org.adw.launcher.THEMES"), Intent("org.adw.ActivityStarter.THEMES"),
        Intent("com.novalauncher.THEME"), Intent("com.gau.go.launcherex.theme"),
        Intent("com.dlto.atom.launcher.THEME"), Intent("ch.deletescape.lawnchair.ICONPACK"),
        Intent(Intent.ACTION_MAIN).addCategory("com.anddoes.launcher.THEME")
    )

    private fun requireWorker() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "ICON_WORKER_REQUIRED" }
    }
}
