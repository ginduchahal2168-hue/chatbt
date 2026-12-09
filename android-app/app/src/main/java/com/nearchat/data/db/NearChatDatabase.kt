package com.nearchat.data.db

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

enum class MessageDeliveryStatus { QUEUED, PENDING, SENT, DELIVERED, READ, FAILED }

object DeliveryStatusTransitions {
    private fun rank(status: MessageDeliveryStatus): Int = when (status) {
        MessageDeliveryStatus.QUEUED -> 0
        MessageDeliveryStatus.PENDING -> 0
        MessageDeliveryStatus.SENT -> 1
        MessageDeliveryStatus.DELIVERED -> 2
        MessageDeliveryStatus.READ -> 3
        MessageDeliveryStatus.FAILED -> 1 // Cannot override DELIVERED (2) or READ (3)
    }

    /**
     * Enforces monotonic forward progression:
     * QUEUED/PENDING -> SENT -> DELIVERED -> READ.
     * FAILED can only be applied if the message has NOT yet been DELIVERED or READ.
     */
    fun canAdvance(current: MessageDeliveryStatus, next: MessageDeliveryStatus): Boolean {
        if (current == next) return false
        if (current == MessageDeliveryStatus.READ) return false
        if (current == MessageDeliveryStatus.DELIVERED && next != MessageDeliveryStatus.READ) return false
        if (next == MessageDeliveryStatus.FAILED) {
            return current == MessageDeliveryStatus.QUEUED ||
                current == MessageDeliveryStatus.PENDING ||
                current == MessageDeliveryStatus.SENT
        }
        return rank(next) > rank(current)
    }
}

class NearChatTypeConverters {
    @TypeConverter
    fun fromStatus(status: MessageDeliveryStatus): String = status.name

    @TypeConverter
    fun toStatus(value: String): MessageDeliveryStatus =
        runCatching { MessageDeliveryStatus.valueOf(value) }
            .getOrDefault(MessageDeliveryStatus.QUEUED)
}

@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val deviceId: String,
    val endpointId: String?,
    val displayName: String,
    val avatarColorHex: Long,
    val publicKeyB64: String?,
    val safetyFingerprint: String?,
    val trusted: Boolean,
    val identityVerified: Boolean = false,
    val blocked: Boolean,
    val connected: Boolean,
    val outOfRange: Boolean,
    val isRelayed: Boolean,
    val hopCount: Int,
    val isTyping: Boolean,
    val lastSeenAt: Long,
    val lastIncomingSeq: Long = 0L,
    val nextOutgoingSeq: Long = 1L,
    val replayWindowMask: Long = 0L,
    val wifiP2pMac: String? = null
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val isRoom: Boolean,
    val title: String,
    val peerDeviceId: String?,
    val roomPasswordHash: String?,
    val roomKeyB64: String? = null,
    val pendingRoomKeyB64: String? = null,
    val roomLocked: Boolean = false,
    val pinned: Boolean,
    val muted: Boolean,
    val unreadCount: Int,
    val lastMessageText: String,
    val lastMessageAt: Long,
    val lastMessageStatus: MessageDeliveryStatus = MessageDeliveryStatus.SENT
)

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val senderId: String,
    val senderName: String,
    val recipientId: String,
    val kind: String,
    val text: String,
    val attachmentPath: String?,
    val attachmentName: String?,
    val replyToId: String?,
    val replyToSnippet: String?,
    val forwardedFrom: String?,
    val timestamp: Long,
    val status: MessageDeliveryStatus,
    val isRelayed: Boolean,
    val hopCount: Int,
    val encrypted: Boolean,
    val seqNumber: Long,
    val expiresAt: Long?
)

@Entity(tableName = "pending_packets")
data class PendingPacketEntity(
    @PrimaryKey val packetId: String,
    val targetDeviceId: String,
    val wireJson: String,
    val createdAt: Long,
    val retryCount: Int = 0,
    val lastAttemptAt: Long = 0L,
    val nextRetryAt: Long = 0L,
    val maxRetries: Int = 5,
    val sentOverWire: Boolean = false
)

@Entity(tableName = "ack_states")
data class AckStateEntity(
    @PrimaryKey val conversationId: String,
    val highestIncoming: Long = 0,
    val incomingMask: Long = 0,
    val lastOutgoing: Long = 0
)

@Entity(tableName = "calls")
data class CallLogEntity(
    @PrimaryKey val id: String,
    val peerId: String,
    val peerName: String,
    val direction: String,
    val callType: String,
    val outcome: String,
    val startedAt: Long,
    val durationSec: Int
)

@Entity(tableName = "mesh_logs")
data class MeshLogEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val packetId: String,
    val fromDevice: String,
    val toDevice: String,
    val action: String,
    val hopCount: Int,
    val ttl: Int,
    val timestamp: Long,
    val note: String
)

@Dao
interface NearChatDao {
    @Query("SELECT * FROM conversations ORDER BY pinned DESC, lastMessageAt DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getConversation(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conv: ConversationEntity)

    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :convId")
    suspend fun markConversationRead(convId: String)

    @Query("UPDATE conversations SET lastMessageStatus = :status WHERE id = :convId AND lastMessageAt = :timestamp")
    suspend fun updatePreviewStatus(convId: String, timestamp: Long, status: MessageDeliveryStatus)

    @Query("DELETE FROM conversations WHERE id = :convId")
    suspend fun deleteConversation(convId: String)

    @Query("SELECT * FROM messages WHERE conversationId = :convId ORDER BY timestamp ASC")
    fun observeMessages(convId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE id = :msgId LIMIT 1")
    suspend fun getMessage(msgId: String): MessageEntity?

    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    suspend fun getAllMessagesOnce(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :convId AND senderId != :myId AND status != 'READ'")
    suspend fun getUnreadIncomingMessages(convId: String, myId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(msg: MessageEntity)

    @Query("UPDATE messages SET status = :status WHERE id = :msgId")
    suspend fun updateMessageStatus(msgId: String, status: MessageDeliveryStatus)

    @Query("DELETE FROM messages WHERE id = :msgId")
    suspend fun deleteMessage(msgId: String)

    @Query("DELETE FROM messages WHERE conversationId = :convId")
    suspend fun deleteMessagesForConversation(convId: String)

    @Query("DELETE FROM messages WHERE expiresAt IS NOT NULL AND expiresAt <= :nowMs")
    suspend fun purgeExpiredMessages(nowMs: Long)

    @Query("SELECT * FROM peers ORDER BY connected DESC, lastSeenAt DESC")
    fun observePeers(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getPeer(deviceId: String): PeerEntity?

    @Query("SELECT * FROM peers WHERE endpointId = :endpointId LIMIT 1")
    suspend fun getPeerByEndpoint(endpointId: String): PeerEntity?

    @Query("SELECT * FROM peers WHERE publicKeyB64 IS NOT NULL AND blocked = 0")
    suspend fun getKnownKeyPeers(): List<PeerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: PeerEntity)

    @Query("UPDATE peers SET nextOutgoingSeq = :next WHERE deviceId = :peerId")
    suspend fun updateOutgoingMessageSequence(peerId: String, next: Long)

    @Query("UPDATE peers SET connected = 0, outOfRange = 1, isTyping = 0")
    suspend fun resetAllPeersDisconnected()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueuePendingPacket(packet: PendingPacketEntity)

    @Query("SELECT * FROM ack_states WHERE conversationId = :conversationId")
    suspend fun getAckState(conversationId: String): AckStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAckState(state: AckStateEntity)

    @Query("DELETE FROM ack_states")
    suspend fun clearAckStates()

    @Query("SELECT * FROM pending_packets WHERE packetId = :packetId")
    suspend fun getPendingPacket(packetId: String): PendingPacketEntity?

    @Query("SELECT * FROM pending_packets WHERE targetDeviceId = :targetDeviceId AND nextRetryAt < 9223372036854775807 ORDER BY createdAt ASC")
    suspend fun getPendingPacketsForTarget(targetDeviceId: String): List<PendingPacketEntity>

    @Query("SELECT * FROM pending_packets WHERE nextRetryAt <= :nowMs ORDER BY createdAt ASC")
    suspend fun getDuePendingPackets(nowMs: Long): List<PendingPacketEntity>

    @Query("DELETE FROM pending_packets WHERE packetId = :packetId")
    suspend fun removePendingPacket(packetId: String)

    @Query("SELECT COUNT(*) FROM pending_packets WHERE nextRetryAt < 9223372036854775807")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM calls ORDER BY startedAt DESC")
    fun observeCalls(): Flow<List<CallLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCall(call: CallLogEntity)

    @Query("SELECT * FROM mesh_logs ORDER BY timestamp DESC LIMIT 100")
    fun observeMeshLogs(): Flow<List<MeshLogEntity>>

    @Insert
    suspend fun insertMeshLog(log: MeshLogEntity)

    @Query("DELETE FROM conversations")
    suspend fun clearConversations()

    @Query("DELETE FROM messages")
    suspend fun clearMessages()

    @Query("DELETE FROM peers")
    suspend fun clearPeers()

    @Query("DELETE FROM pending_packets")
    suspend fun clearPendingPackets()

    @Query("DELETE FROM calls")
    suspend fun clearCalls()

    @Query("DELETE FROM mesh_logs")
    suspend fun clearMeshLogs()
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        runCatching { db.execSQL("ALTER TABLE peers ADD COLUMN lastIncomingSeq INTEGER NOT NULL DEFAULT 0") }
        runCatching { db.execSQL("ALTER TABLE peers ADD COLUMN nextOutgoingSeq INTEGER NOT NULL DEFAULT 1") }
        runCatching { db.execSQL("ALTER TABLE conversations ADD COLUMN lastMessageStatus TEXT NOT NULL DEFAULT 'SENT'") }
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE peers ADD COLUMN identityVerified INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE conversations ADD COLUMN roomKeyB64 TEXT")
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE peers ADD COLUMN replayWindowMask INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE peers ADD COLUMN wifiP2pMac TEXT")
        db.execSQL("ALTER TABLE conversations ADD COLUMN pendingRoomKeyB64 TEXT")
        db.execSQL("ALTER TABLE conversations ADD COLUMN roomLocked INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE pending_packets ADD COLUMN lastAttemptAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE pending_packets ADD COLUMN nextRetryAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE pending_packets ADD COLUMN maxRetries INTEGER NOT NULL DEFAULT 5")
        db.execSQL("ALTER TABLE pending_packets ADD COLUMN sentOverWire INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS ack_states (" +
                "conversationId TEXT NOT NULL PRIMARY KEY, highestIncoming INTEGER NOT NULL, " +
                "incomingMask INTEGER NOT NULL, lastOutgoing INTEGER NOT NULL)"
        )
    }
}

@Database(
    entities = [
        PeerEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        PendingPacketEntity::class,
        AckStateEntity::class,
        CallLogEntity::class,
        MeshLogEntity::class
    ],
    version = 6,
    exportSchema = false
)
@TypeConverters(NearChatTypeConverters::class)
abstract class NearChatDatabase : RoomDatabase() {
    abstract fun dao(): NearChatDao
}
