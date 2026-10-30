package dev.omniflow.omniflow

import android.content.Intent
import android.provider.Settings
import java.math.BigDecimal
import java.math.MathContext
import java.text.Normalizer
import java.util.Locale

/** Small local tools: no network, disk index, scripts or arbitrary Intent parsing. */
internal object NativeSearchUtilities {
    data class Setting(val id: String, val title: String, val words: String, val action: String)
    private val settings = listOf(
        Setting("wifi", "Wi-Fi 设置", "wifi wlan 无线网络 网络设置", Settings.ACTION_WIFI_SETTINGS),
        Setting("bluetooth", "蓝牙设置", "bluetooth 蓝牙", Settings.ACTION_BLUETOOTH_SETTINGS),
        Setting("display", "显示与亮度", "display brightness 显示 亮度 屏幕", Settings.ACTION_DISPLAY_SETTINGS),
        Setting("sound", "声音与振动", "sound volume 声音 音量 铃声 振动", Settings.ACTION_SOUND_SETTINGS),
        Setting("apps", "应用管理", "apps applications 应用管理 软件管理", Settings.ACTION_APPLICATION_SETTINGS),
        Setting("battery", "省电设置", "battery 电池 省电 电量", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Setting("storage", "存储空间", "storage 存储 空间 清理", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        Setting("location", "定位设置", "location gps 定位 位置", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        Setting("accessibility", "无障碍设置", "accessibility 无障碍 辅助功能", Settings.ACTION_ACCESSIBILITY_SETTINGS),
        Setting("keyboard", "键盘与输入法", "keyboard input 键盘 输入法", Settings.ACTION_INPUT_METHOD_SETTINGS),
        Setting("date", "日期与时间", "date time 日期 时间 时区", Settings.ACTION_DATE_SETTINGS),
        Setting("home", "默认桌面", "launcher home 默认桌面 启动器 快捷方式权限", Settings.ACTION_HOME_SETTINGS),
        Setting("about", "关于手机", "about 关于手机 设备信息 系统版本", Settings.ACTION_DEVICE_INFO_SETTINGS),
    )

    fun settings(query: String): List<Setting> {
        val term = Normalizer.normalize(query, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
        if (term.length !in 2..40) return emptyList()
        return settings.filter { it.title.lowercase(Locale.ROOT).contains(term) || it.words.contains(term) }.take(4)
    }

    fun settingIntent(id: String): Intent = Intent(settings.firstOrNull { it.id == id }?.action
        ?: throw IllegalArgumentException("未知系统设置入口"))

    private fun expression(input: String): String = Normalizer.normalize(input, Normalizer.Form.NFKC)
        .replace('×', '*').replace('÷', '/').replace('−', '-').trim().removeSuffix("=").trim()

    fun looksLikeCalculation(input: String): Boolean {
        if (input.length !in 3..80) return false
        val value = expression(input)
        return value.any(Char::isDigit) && value.any { it in "+-*/%" } &&
            value.all { it in "0123456789.+-*/%()" || it.isWhitespace() }
    }

    /** Bounded decimal arithmetic only. Invalid/divide-by-zero expressions yield no result. */
    fun calculate(input: String): String? {
        if (!looksLikeCalculation(input)) return null
        return try {
            val result = Parser(expression(input)).parse().stripTrailingZeros()
            if (result.precision() > 32 || result.scale() < -32) null
            else result.toPlainString().takeIf { it.length <= 64 }
        } catch (_: IllegalArgumentException) { null }
        catch (_: ArithmeticException) { null }
    }

    private class Parser(private val text: String) {
        private var index = 0
        private var depth = 0
        private var operations = 0
        private val math = MathContext.DECIMAL64
        private fun whitespace() { while (index < text.length && text[index].isWhitespace()) index++ }
        private fun take(char: Char): Boolean {
            whitespace()
            if (index == text.length || text[index] != char) return false
            index++; return true
        }
        fun parse(): BigDecimal {
            val value = sum()
            whitespace(); require(index == text.length)
            return value
        }
        private fun operation() { require(++operations <= 40) }
        private fun sum(): BigDecimal {
            var value = product()
            while (true) value = when {
                take('+') -> { operation(); value.add(product(), math) }
                take('-') -> { operation(); value.subtract(product(), math) }
                else -> return value
            }
        }
        private fun product(): BigDecimal {
            var value = atom()
            while (true) value = when {
                take('*') -> { operation(); value.multiply(atom(), math) }
                take('/') -> { operation(); value.divide(atom(), math) }
                else -> return value
            }
        }
        private fun atom(): BigDecimal {
            require(++depth <= 12)
            val value = when {
                take('+') -> { operation(); atom() }
                take('-') -> { operation(); atom().negate(math) }
                take('(') -> sum().also { require(take(')')) }
                else -> {
                    whitespace(); val start = index
                    while (index < text.length && (text[index] in '0'..'9' || text[index] == '.')) index++
                    require(index > start && index - start <= 32)
                    text.substring(start, index).toBigDecimal(math)
                }
            }
            depth--
            return if (take('%')) { operation(); value.divide(BigDecimal(100), math) } else value
        }
    }
}
