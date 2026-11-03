package dev.omniflow.omniflow

/** Never replace a caller's package pin set with just its newest shortcut. */
internal object SearchPinPolicy {
    fun requireRemovable(hasReceipt: Boolean) {
        require(!hasReceipt) { "请先取消系统固定，再移除清单引用；固定管理记录已保留" }
    }
    fun requireExactReceipt(expected: Set<String>, actual: Set<String>) {
        check(expected == actual) { "系统固定列表与请求不一致，请重新读取；未自动清空或重试覆盖" }
    }
    fun withTarget(current: Set<String>, target: String): List<String> {
        require(target.length in 1..1024 && current.all { it.length in 1..1024 })
        require(current.size <= 2048)
        require(current.size < 2048 || target in current) { "固定条目达到上限" }
        return (current + target).sorted()
    }
    fun withoutTarget(current: Set<String>, target: String): List<String> {
        require(target.length in 1..1024 && current.all { it.length in 1..1024 })
        require(current.size <= 2048)
        return (current - target).sorted()
    }
}
