package org.fossify.messages.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "recycle_bin_messages",
    primaryKeys = ["id", "is_mms"],
    indices = [Index(value = ["id", "is_mms"], unique = true)]
)
data class RecycleBinMessage(
    val id: Long,
    @ColumnInfo(name = "deleted_ts") var deletedTS: Long,
    @ColumnInfo(name = "is_mms", defaultValue = "0") val isMMS: Boolean = false,
)
