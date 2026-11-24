package dev.omniflow.omniflow

import android.content.ComponentName
import org.json.JSONArray
import org.json.JSONObject

data class SearchShellLaunchSpec(val argv: List<String>, val root: Boolean = false)

/** A single am start invocation. No general shell, interpolation, redirects, pipelines or scripts. */
internal object SearchShellLaunchPolicy {
    const val MAX_COMMAND_TEXT = 80 * 1024 // Quoted representation can be larger than the 16KiB argv payload.
    private val singles = setOf("-W")
    private val pairs = setOf("-n", "-a", "-d", "-t", "-p", "-c", "-f", "--user")
    private val extras = setOf("--es", "--ez", "--ei", "--el", "--ef")
    fun tokenize(raw: String): List<String> {
        require(raw.length in 1..MAX_COMMAND_TEXT && raw.none { it == '\u0000' || it == '\n' || it == '\r' }) {
            "不允许多行或控制字符"
        }
        val result = mutableListOf<String>(); val token = StringBuilder()
        var quote: Char? = null; var escaped = false; var started = false
        for (c in raw) {
            require(quote == '\'' || c !in "`$") { "动态Shell表达式不受支持；字面量美元符或反引号需放入单引号" }
            if (escaped) {
                // Within double quotes POSIX keeps a backslash before ordinary characters.
                if (quote == '"' && c != '"' && c != '\\') token.append('\\')
                token.append(c); escaped = false; started = true; continue
            }
            if (c == '\\' && quote != '\'') { escaped = true; started = true; continue }
            if (quote != null) { if (c == quote) quote = null else token.append(c); started = true; continue }
            when {
                c == '\'' || c == '"' -> { quote = c; started = true }
                c.isWhitespace() -> if (started) { result += token.toString(); token.setLength(0); started = false }
                c in ";|&<>" -> error("不允许命令拼接、管道或重定向；参数中的字符需加引号")
                else -> { token.append(c); started = true }
            }
        }
        require(quote == null && !escaped) { "Shell引号或转义不完整" }
        if (started) result += token.toString()
        require(result.size <= 128) { "Shell参数过多" }
        return result
    }
    fun parse(raw: String, root: Boolean = false): SearchShellLaunchSpec {
        val tokens = tokenize(raw).let { if (it.firstOrNull() == "shell") it.drop(1) else it }
        require(tokens.size >= 2 && tokens[0] in setOf("am", "/system/bin/am") && tokens[1] == "start") {
            "仅支持 am start 启动入口；不执行其他Shell命令"
        }
        return SearchShellLaunchSpec(listOf("am", "start") + tokens.drop(2), root).also(::validate)
    }
    fun validate(spec: SearchShellLaunchSpec) {
        val a = spec.argv
        require(a.size in 3..128 && a.take(2) == listOf("am", "start") &&
            a.sumOf { it.length } <= 16384 && a.none { value -> value.any { it == '\u0000' || it == '\n' || it == '\r' } }) {
            "Shell参数无效或含动态表达式"
        }
        val seen = mutableSetOf<String>(); val extraKeys = mutableSetOf<String>()
        var i = 2; var owner: String? = null; var componentOwner: String? = null; var hasTarget = false
        while (i < a.size) {
            val option = a[i++]
            when {
                option in singles -> require(seen.add(option)) { "参数重复：$option" }
                option in pairs -> {
                    require(i < a.size) { "$option 缺少值" }; val value = a[i++]
                    require(value.isNotBlank() && (option == "-c" || seen.add(option))) { "$option 重复或为空" }
                    when (option) {
                        "-n" -> {
                            val c = ComponentName.unflattenFromString(value) ?: error("-n必须为包名/类名")
                            require(SourceIconSpec.validPackage(c.packageName) && Regex("[A-Za-z_.$][A-Za-z0-9_.$]*").matches(c.className)) { "Component无效" }
                            componentOwner = c.packageName; hasTarget = true
                        }
                        "-p" -> { require(SourceIconSpec.validPackage(value)) { "-p包名无效" }; owner = value; hasTarget = true }
                        "-a" -> { require(value.length <= 512) { "Action过长" }; hasTarget = true }
                        "-d" -> { SearchAdvancedIntentPolicy.validate(SearchAdvancedIntentSpec(action = "android.intent.action.VIEW", data = value)); hasTarget = true }
                        "-t" -> require(Regex("[^\\s/]+/[^\\s/]+").matches(value)) { "MIME无效" }
                        "-f" -> SearchAdvancedIntentPolicy.validate(SearchAdvancedIntentSpec(action = "android.intent.action.VIEW", flags = parseFlags(value)))
                        "--user" -> require(value == "current" || value.toIntOrNull()?.let { it >= 0 } == true) { "--user仅支持current或非负用户ID" }
                        "-c" -> require(value.length <= 512) { "Category过长" }
                    }
                }
                option == "--esn" -> { require(i < a.size && a[i].isNotBlank() && extraKeys.add(a[i++])) { "空值Extra缺少唯一名称" } }
                option in extras -> {
                    require(i + 1 < a.size) { "${option}缺少名称或值" }
                    val key = a[i++]; val value = a[i++]
                    require(key.length in 1..100 && extraKeys.add(key) && value.length <= 4096) { "Extra名称重复或参数过长" }
                    when (option) {
                        "--ez" -> require(value in setOf("true", "false")) { "--ez需true/false" }
                        "--ei" -> require(value.toIntOrNull() != null) { "--ei需整数" }
                        "--el" -> require(value.toLongOrNull() != null) { "--el需长整数" }
                        "--ef" -> require(value.toFloatOrNull()?.isFinite() == true) { "--ef需有限浮点数" }
                    }
                }
                else -> error("不支持的am start参数：$option（未丢弃或执行）")
            }
        }
        require(hasTarget && (owner == null || componentOwner == null || owner == componentOwner)) { "缺少启动目标或Package与Component不一致" }
        require(a.none { "{query}" in it }) { "Shell入口仅允许固定参数；动态关键词请使用高级Intent" }
    }
    fun parseFlags(raw: String): Int = if (raw.startsWith("0x", true)) raw.substring(2).toLong(16).also {
        require(it in 0..0xFFFFFFFFL) { "Flags超过32位" }
    }.toInt() else raw.toInt()
    fun owner(spec: SearchShellLaunchSpec): String? {
        validate(spec)
        var i = 2; var pkg: String? = null; var component: String? = null
        while (i < spec.argv.size) {
            val option = spec.argv[i++]
            when {
                option in singles -> Unit
                option in pairs -> { val value = spec.argv[i++]; if (option == "-n") component = value.substringBefore('/'); if (option == "-p") pkg = value }
                option == "--esn" -> i++
                option in extras -> i += 2
            }
        }
        return component ?: pkg
    }
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    fun display(spec: SearchShellLaunchSpec): String = spec.argv.joinToString(" ") { quote(it) }
    fun processArgv(spec: SearchShellLaunchSpec): List<String> {
        validate(spec)
        val command = listOf("/system/bin/am") + spec.argv.drop(1)
        // su implementations accept a command string. Every argument is a separately quoted literal;
        // there is no user command substitution, shell grammar, or fallback to elevated execution.
        return if (spec.root) listOf("su", "-c", command.joinToString(" ", transform = ::quote)) else command
    }
    fun encode(spec: SearchShellLaunchSpec): JSONObject = JSONObject().put("argv", JSONArray(spec.argv)).put("root", spec.root).also { validate(spec) }
    fun decode(value: JSONObject): SearchShellLaunchSpec {
        require(value.keys().asSequence().toSet() == setOf("argv", "root") && value.get("root") is Boolean) { "Shell字段无效" }
        val args = value.getJSONArray("argv"); require(args.length() <= 128) { "Shell参数过多" }
        return SearchShellLaunchSpec((0 until args.length()).map { args.get(it) as? String ?: error("Shell参数必须为文本") }, value.getBoolean("root")).also(::validate)
    }
}
