package dev.omniflow.omniflow.content

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

/** UUID item_id is the public identity; local_id exists only for storage/cursors. */
@Entity(
    tableName = "content_item",
    indices = [
        Index(value = ["item_id"], unique = true),
        Index(value = ["updated_at", "local_id"]),
        Index(value = ["read_at"])
    ]
)
internal data class ContentItemEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "local_id") val localId: Long = 0,
    @ColumnInfo(name = "item_id") val itemId: String,
    val kind: String,
    val title: String,
    val body: String,
    @ColumnInfo(name = "body_format") val bodyFormat: String = "plain",
    @ColumnInfo(name = "body_state") val bodyState: String,
    @ColumnInfo(name = "body_coverage") val bodyCoverage: String,
    @ColumnInfo(name = "origin_url") val originUrl: String?,
    @ColumnInfo(name = "source_label") val sourceLabel: String,
    val revision: Long,
    @ColumnInfo(name = "body_hash") val bodyHash: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "read_at") val readAt: Long?,
    val favorite: Boolean,
    @ColumnInfo(name = "inbox_pending", defaultValue = "0") val inboxPending: Boolean = false,
    @ColumnInfo(name = "archived_at") val archivedAt: Long?,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?
)

@Entity(
    tableName = "source_link",
    primaryKeys = ["owner", "source_key"],
    foreignKeys = [ForeignKey(
        entity = ContentItemEntity::class, parentColumns = ["item_id"],
        childColumns = ["item_id"], onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["item_id"])]
)
internal data class SourceLinkEntity(
    val owner: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    @ColumnInfo(name = "source_revision") val sourceRevision: String?,
    @ColumnInfo(name = "original_url") val originalUrl: String?
)

@Entity(tableName = "tag", indices = [Index(value = ["normalized_name"], unique = true)])
internal data class TagEntity(
    @PrimaryKey @ColumnInfo(name = "tag_id") val tagId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "normalized_name") val normalizedName: String
)

@Entity(
    tableName = "content_tag",
    primaryKeys = ["item_id", "tag_id"],
    foreignKeys = [
        ForeignKey(entity = ContentItemEntity::class, parentColumns = ["item_id"],
            childColumns = ["item_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["tag_id"],
            childColumns = ["tag_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["tag_id"])]
)
internal data class ContentTagEntity(
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "tag_id") val tagId: String,
    val position: Int
)

@Entity(
    tableName = "content_relation",
    primaryKeys = ["from_item_id", "to_item_id", "relation_type"],
    foreignKeys = [
        ForeignKey(entity = ContentItemEntity::class, parentColumns = ["item_id"],
            childColumns = ["from_item_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ContentItemEntity::class, parentColumns = ["item_id"],
            childColumns = ["to_item_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["to_item_id"])]
)
internal data class ContentRelationEntity(
    @ColumnInfo(name = "from_item_id") val fromItemId: String,
    @ColumnInfo(name = "to_item_id") val toItemId: String,
    @ColumnInfo(name = "relation_type") val relationType: String
)

@Entity(
    tableName = "index_state",
    foreignKeys = [ForeignKey(entity = ContentItemEntity::class, parentColumns = ["item_id"],
        childColumns = ["item_id"], onDelete = ForeignKey.CASCADE)]
)
internal data class ContentIndexStateEntity(
    @PrimaryKey @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "indexed_revision") val indexedRevision: Long,
    @ColumnInfo(name = "tokenizer_version") val tokenizerVersion: Int,
    val state: String
)

@Fts4
@Entity(tableName = "content_fts")
internal data class ContentFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long,
    @ColumnInfo(name = "title_terms") val titleTerms: String,
    @ColumnInfo(name = "body_terms") val bodyTerms: String,
    @ColumnInfo(name = "source_terms") val sourceTerms: String
)

internal data class ContentSearchCandidateRow(
    val localId: Long,
    val itemId: String,
    val kind: String,
    val title: String,
    val bodyHash: String,
    val sourceLabel: String,
    val bodyState: String,
    val bodyCoverage: String,
    val revision: Long,
    val updatedAt: Long,
    val readAt: Long?,
    val favorite: Boolean,
    val inboxPending: Boolean
)

/** Bounded title/tag-only projection for optional memo phonetics; never carries a body. */
internal data class MemoTitleTagCandidate(
    val itemId: String,
    val title: String,
    val tags: String
)

/** Result of a committed write, in the SAME SQLite transaction as the mutation. */
@Entity(tableName = "content_command_receipt")
internal data class ContentCommandReceiptEntity(
    @PrimaryKey @ColumnInfo(name = "idempotency_key") val idempotencyKey: String,
    val method: String,
    @ColumnInfo(name = "request_digest") val requestDigest: String,
    @ColumnInfo(name = "response_json") val responseJson: String,
    @ColumnInfo(name = "committed_at") val committedAt: Long
)

/** Private derived-state journal, never part of portable content metadata. */
@Entity(tableName = "home_projection_journal")
internal data class HomeProjectionJournalEntity(
    @PrimaryKey val slot: Int = 1,
    @ColumnInfo(name = "store_id") val storeId: String,
    val generation: Long = 0,
    @ColumnInfo(name = "acknowledged_generation") val acknowledgedGeneration: Long = -1,
)

/** Must never project body into a list operation. */
internal data class ContentSummaryRow(
    val localId: Long,
    val itemId: String,
    val kind: String,
    val title: String,
    val sourceLabel: String,
    val bodyState: String,
    val bodyCoverage: String,
    val revision: Long,
    val updatedAt: Long,
    val readAt: Long?,
    val favorite: Boolean,
    val inboxPending: Boolean
)
