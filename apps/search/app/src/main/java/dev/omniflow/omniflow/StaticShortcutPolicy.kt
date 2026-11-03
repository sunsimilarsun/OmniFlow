package dev.omniflow.omniflow

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Locale

/** Android-free description of public, installed static shortcut declarations.
 * No Intent URI deserialization, executable code, or arbitrary Bundle objects are stored.
 */
internal object StaticShortcutPolicy {
    const val MAX_LAUNCHERS = 1024
    const val MAX_SCAN_ROWS = 2048
    const val MAX_FILE_ROWS = 128
    const val MAX_INTENTS = 8
    const val MAX_EXTRAS = 64
    const val MAX_XML_EVENTS = 30000
    const val MAX_SELECTED = 512
    const val PAGE_SIZE = 40
    private val PACKAGE = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    private val CLASS = Regex("[A-Za-z_.$][A-Za-z0-9_.$]*")
    private val HASH = Regex("[0-9a-f]{64}")

    sealed class Value {
        data class Text(val value: String) : Value()
        data class Bool(val value: Boolean) : Value()
        data class Integer(val value: Int) : Value()
        data class Decimal(val value: Float) : Value()
    }
    data class IntentSpec(val action: String, val targetPackage: String? = null,
                          val targetClass: String? = null, val data: String? = null,
                          val mimeType: String? = null, val categories: List<String> = emptyList(),
                          val extras: Map<String, Value> = emptyMap())
    data class Definition(val id: String, val label: String, val longLabel: String?,
                          val enabled: Boolean, val iconResource: Int,
                          val intents: List<IntentSpec>)
    data class Ref(val owner: String, val launcher: String, val shortcutId: String,
                   val fingerprint: String, val label: String, val appLabel: String,
                   val iconResource: Int = 0) {
        val key: String get() = key(owner, launcher, shortcutId)
    }

    fun validPackage(value: String) = PACKAGE.matches(value)
    fun validClass(value: String) = value.length <= 512 && CLASS.matches(value)
    fun validText(value: String, max: Int) = value.isNotBlank() && value.length <= max &&
        value.none { Character.isISOControl(it) }
    fun className(owner: String, raw: String): String = when {
        raw.startsWith('.') -> owner + raw
        '.' !in raw -> "$owner.$raw"
        else -> raw
    }
    fun key(owner: String, launcher: String, id: String): String = hashFields(owner, launcher, id)
    fun validRef(ref: Ref): Boolean = validPackage(ref.owner) && validClass(ref.launcher) &&
        validText(ref.shortcutId, 1024) && HASH.matches(ref.fingerprint) &&
        validText(ref.label, 200) && validText(ref.appLabel, 200) && ref.iconResource >= 0

    /** Conservative first release: only the publisher's activities are dispatched.
     * Cross-package declarations remain visible with a reason, not silently retargeted.
     */
    fun problem(owner: String, spec: Definition): String? {
        if (!validPackage(owner)) return "应用身份无效"
        if (!validText(spec.id, 1024) || !validText(spec.label, 200)) return "名称或快捷方式 ID 无效"
        if (!spec.enabled) return "应用声明此入口已停用"
        if (spec.intents.isEmpty() || spec.intents.size > MAX_INTENTS) return "Intent 栈为空或超过安全上限"
        for (intent in spec.intents) {
            if (!validText(intent.action, 512)) return "缺少有效 Action"
            if (intent.targetPackage != null && intent.targetPackage != owner)
                return "跨应用 Intent 暂不执行；不会改换目标"
            if (intent.targetClass != null && !validClass(className(owner, intent.targetClass)))
                return "目标组件名称无效"
            if (intent.categories.size > 16 || intent.categories.any { !validText(it, 512) })
                return "Intent 分类无效"
            if (intent.extras.size > MAX_EXTRAS || intent.extras.keys.any { !validText(it, 256) })
                return "Intent 参数数量或名称无效"
            if (intent.extras.values.any { when (it) {
                    is Value.Text -> it.value.length > 8192 || '\u0000' in it.value
                    is Value.Decimal -> !it.value.isFinite()
                    else -> false
                } }) return "Intent 参数值无效或过大"
            val data = intent.data
            if (data != null) {
                if (data.length > 8192 || data.any { Character.isISOControl(it) }) return "Intent 地址无效"
                val scheme = data.substringBefore(':', "").lowercase(Locale.ROOT)
                if (scheme.isEmpty() || scheme in setOf("file", "javascript", "intent", "data"))
                    return "此地址类型不允许直接执行"
            }
            if (intent.mimeType != null && !validText(intent.mimeType, 256)) return "MIME 类型无效"
        }
        return null
    }

    /** Includes signer/version identity plus the *entire ordered* stack and typed extras.
     * Length-prefixed binary encoding avoids delimiter collisions; labels are not identity.
     */
    fun fingerprint(owner: String, launcher: String, packageStamp: String, spec: Definition): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun field(value: String?) {
                if (value == null) out.writeInt(-1) else {
                    val b = value.toByteArray(Charsets.UTF_8); out.writeInt(b.size); out.write(b)
                }
            }
            field("static-shortcut-v1"); field(owner); field(launcher); field(packageStamp)
            field(spec.id); out.writeBoolean(spec.enabled); out.writeInt(spec.iconResource)
            out.writeInt(spec.intents.size)
            spec.intents.forEach { intent ->
                field(intent.action); field(intent.targetPackage); field(intent.targetClass)
                field(intent.data); field(intent.mimeType)
                val categories = intent.categories.distinct().sorted()
                out.writeInt(categories.size); categories.forEach(::field)
                out.writeInt(intent.extras.size)
                intent.extras.toSortedMap().forEach { (name, value) ->
                    field(name)
                    when (value) {
                        is Value.Text -> { out.writeByte(1); field(value.value) }
                        is Value.Bool -> { out.writeByte(2); out.writeBoolean(value.value) }
                        is Value.Integer -> { out.writeByte(3); out.writeInt(value.value) }
                        is Value.Decimal -> { out.writeByte(4); out.writeInt(value.value.toRawBits()) }
                    }
                }
            }
        }
        return digest(bytes.toByteArray())
    }
    fun boundFingerprint(owner: String, launcher: String, packageStamp: String,
                         spec: Definition, components: List<String>): String =
        hashFields(fingerprint(owner, launcher, packageStamp, spec), *components.toTypedArray())

    fun hashFields(vararg fields: String): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out -> fields.forEach {
            val b = it.toByteArray(Charsets.UTF_8); out.writeInt(b.size); out.write(b)
        } }
        return digest(bytes.toByteArray())
    }
    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

    /** Old cards must not execute a changed or removed saved selection. */
    fun sameSelection(a: Ref, b: Ref) = a.key == b.key && a.fingerprint == b.fingerprint && a.label == b.label
}
