package dev.omniflow.omniflow

/** The caller holds its store lock throughout. SharedPreferences can change its in-memory map
 * even when commit() returns false, so restore the prior value and verify that receipt too. */
internal object SearchBackupTransaction {
    fun <T> commit(before: T, next: T, read: () -> T, write: (T) -> Unit) {
        SearchImportPolicy.requireUnchanged(before, read())
        try {
            write(next)
            check(read() == next) { "分区写入回读未确认" }
        } catch (failure: Exception) {
            try {
                write(before)
                check(read() == before) { "分区回滚回读未确认" }
            } catch (rollback: Exception) {
                throw IllegalStateException("分区写入及回滚均未确认，请保留备份并重新读取核对；未自动清空其他分区", failure)
                    .also { it.addSuppressed(rollback) }
            }
            throw IllegalStateException("分区写入失败，已恢复导入前配置；图片暂保留为未引用资产", failure)
        }
    }
}
