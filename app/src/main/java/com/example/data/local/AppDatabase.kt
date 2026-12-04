package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SavedRouterEntity::class,
        BatchHistoryEntity::class,
        PosAgentEntity::class,
        PosCardAssignmentEntity::class,
        PosPaymentEntity::class,
        PackagePricingEntity::class,
        SessionArchiveEntity::class,
        RouterErrorLogEntity::class,
        UserLoginHistoryEntity::class,
        NetworkNodeEntity::class,
        SystemEventLogEntity::class,
        LocalCardEntity::class,
        MonthlyProfitRecordEntity::class,
        RouterTaskEntity::class,
        MaterializedSummaryEntity::class,
        WorkspaceMemberCacheEntity::class,
        WorkspaceQuotaCardEntity::class,
        WorkspaceSettlementCacheEntity::class
    ],
    version = 23,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao

    companion object {
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS network_nodes_new (
                        id TEXT NOT NULL,
                        routerIp TEXT NOT NULL,
                        name TEXT NOT NULL,
                        ipAddress TEXT NOT NULL,
                        macAddress TEXT NOT NULL,
                        interfaceName TEXT NOT NULL,
                        model TEXT NOT NULL,
                        role TEXT NOT NULL,
                        nodeType TEXT NOT NULL,
                        status TEXT NOT NULL,
                        parentTowerId TEXT,
                        parentTowerName TEXT,
                        isOnline INTEGER NOT NULL,
                        pingMs INTEGER NOT NULL,
                        connectedUsers INTEGER NOT NULL,
                        uptime TEXT NOT NULL,
                        rxSpeedKbps REAL NOT NULL,
                        txSpeedKbps REAL NOT NULL,
                        totalBytesConsumed INTEGER NOT NULL,
                        signalDbm TEXT NOT NULL,
                        location TEXT NOT NULL,
                        cpuLoadPercent INTEGER NOT NULL,
                        memoryUsagePercent INTEGER NOT NULL,
                        temperature TEXT NOT NULL,
                        voltage TEXT NOT NULL,
                        frequency TEXT NOT NULL,
                        channelWidth TEXT NOT NULL,
                        ssid TEXT NOT NULL,
                        firmwareVersion TEXT NOT NULL,
                        vlanId INTEGER,
                        parentInterface TEXT,
                        lastSeenTime INTEGER NOT NULL,
                        lastCheckTime INTEGER NOT NULL,
                        PRIMARY KEY(id, routerIp)
                    )
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE IF EXISTS network_nodes")
                db.execSQL("ALTER TABLE network_nodes_new RENAME TO network_nodes")
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Clean any legacy orphan rows whose parent agent no longer exists before enforcing FK
                db.execSQL("DELETE FROM pos_card_assignments WHERE agentId NOT IN (SELECT id FROM pos_agents)")
                db.execSQL("DELETE FROM pos_payments WHERE agentId NOT IN (SELECT id FROM pos_agents)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pos_card_assignments_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        agentId INTEGER NOT NULL,
                        agentName TEXT NOT NULL,
                        cardName TEXT NOT NULL,
                        batchId TEXT NOT NULL,
                        profileName TEXT NOT NULL,
                        priceAmount REAL NOT NULL,
                        discountPercent REAL NOT NULL,
                        assignedAt INTEGER NOT NULL,
                        isSold INTEGER NOT NULL,
                        soldAt INTEGER NOT NULL,
                        FOREIGN KEY(agentId) REFERENCES pos_agents(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO pos_card_assignments_new (id, agentId, agentName, cardName, batchId, profileName, priceAmount, discountPercent, assignedAt, isSold, soldAt)
                    SELECT id, agentId, agentName, cardName, batchId, profileName, priceAmount, discountPercent, assignedAt, isSold, soldAt
                    FROM pos_card_assignments
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE pos_card_assignments")
                db.execSQL("ALTER TABLE pos_card_assignments_new RENAME TO pos_card_assignments")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_card_assignments_agentId ON pos_card_assignments(agentId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_card_assignments_isSold ON pos_card_assignments(isSold)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_card_assignments_batchId ON pos_card_assignments(batchId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_card_assignments_cardName ON pos_card_assignments(cardName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_card_assignments_soldAt ON pos_card_assignments(soldAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_card_assignments_agentId_isSold ON pos_card_assignments(agentId, isSold)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pos_payments_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        agentId INTEGER NOT NULL,
                        agentName TEXT NOT NULL,
                        amount REAL NOT NULL,
                        paymentDate INTEGER NOT NULL,
                        paymentNote TEXT NOT NULL,
                        FOREIGN KEY(agentId) REFERENCES pos_agents(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO pos_payments_new (id, agentId, agentName, amount, paymentDate, paymentNote)
                    SELECT id, agentId, agentName, amount, paymentDate, paymentNote
                    FROM pos_payments
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE pos_payments")
                db.execSQL("ALTER TABLE pos_payments_new RENAME TO pos_payments")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_payments_agentId ON pos_payments(agentId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pos_payments_paymentDate ON pos_payments(paymentDate)")
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE saved_routers ADD COLUMN connectionKind TEXT NOT NULL DEFAULT 'AUTO_MIKROTIK'")
                db.execSQL("ALTER TABLE saved_routers ADD COLUMN platformBaseUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE saved_routers ADD COLUMN platformEndpointsJson TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE saved_routers ADD COLUMN isPlatformMode INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE saved_routers ADD COLUMN inventorySyncedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE router_task_queue ADD COLUMN routerIp TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE router_task_queue ADD COLUMN targetMode TEXT NOT NULL DEFAULT 'API'")
            }
        }

        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workspace_member_cache (
                        memberUid TEXT NOT NULL,
                        ownerUid TEXT NOT NULL,
                        ownerEmail TEXT NOT NULL,
                        workspaceName TEXT NOT NULL,
                        memberEmail TEXT NOT NULL,
                        memberDisplayName TEXT NOT NULL,
                        inviteId TEXT NOT NULL,
                        roleTemplate TEXT NOT NULL,
                        permissionsCsv TEXT NOT NULL,
                        allowedRouterKeysCsv TEXT NOT NULL,
                        creditLimit REAL NOT NULL,
                        creditLimitEnforced INTEGER NOT NULL,
                        discountPercent REAL NOT NULL,
                        totalAssignedAmount REAL NOT NULL,
                        totalSoldAmount REAL NOT NULL,
                        totalSettledAmount REAL NOT NULL,
                        assignedCardsCount INTEGER NOT NULL,
                        soldCardsCount INTEGER NOT NULL,
                        memberStatus TEXT NOT NULL,
                        parentLicenseStatus TEXT NOT NULL,
                        parentExpiresAtMs INTEGER NOT NULL,
                        lastVerifiedServerMs INTEGER NOT NULL,
                        updatedAtMs INTEGER NOT NULL,
                        PRIMARY KEY(memberUid)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workspace_quota_cards (
                        quotaId TEXT NOT NULL,
                        ownerUid TEXT NOT NULL,
                        memberUid TEXT NOT NULL,
                        routerKey TEXT NOT NULL,
                        routerIp TEXT NOT NULL,
                        cardName TEXT NOT NULL,
                        cardPassword TEXT NOT NULL,
                        profileName TEXT NOT NULL,
                        batchId TEXT NOT NULL,
                        priceAmount REAL NOT NULL,
                        discountPercent REAL NOT NULL,
                        sold INTEGER NOT NULL,
                        soldAt INTEGER NOT NULL,
                        assignedAt INTEGER NOT NULL,
                        pendingCloudSync INTEGER NOT NULL,
                        PRIMARY KEY(quotaId)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_quota_cards_memberUid ON workspace_quota_cards(memberUid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_quota_cards_routerIp ON workspace_quota_cards(routerIp)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_quota_cards_sold ON workspace_quota_cards(sold)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workspace_settlements_cache (
                        requestId TEXT NOT NULL,
                        ownerUid TEXT NOT NULL,
                        memberUid TEXT NOT NULL,
                        memberEmail TEXT NOT NULL,
                        memberName TEXT NOT NULL,
                        amount REAL NOT NULL,
                        note TEXT NOT NULL,
                        status TEXT NOT NULL,
                        ownerNote TEXT NOT NULL,
                        createdAtMs INTEGER NOT NULL,
                        processedAtMs INTEGER NOT NULL,
                        PRIMARY KEY(requestId)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_settlements_cache_ownerUid ON workspace_settlements_cache(ownerUid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_settlements_cache_memberUid ON workspace_settlements_cache(memberUid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_settlements_cache_status ON workspace_settlements_cache(status)")
                db.execSQL("ALTER TABLE router_task_queue ADD COLUMN actorUid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE router_task_queue ADD COLUMN actorName TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS local_cards_new (
                        name TEXT NOT NULL,
                        routerIp TEXT NOT NULL DEFAULT '',
                        cardId TEXT NOT NULL,
                        password TEXT NOT NULL,
                        profile TEXT NOT NULL,
                        uptime TEXT NOT NULL,
                        bytesIn INTEGER NOT NULL,
                        bytesOut INTEGER NOT NULL,
                        limitUptime TEXT NOT NULL,
                        limitBytesTotal INTEGER NOT NULL,
                        comment TEXT NOT NULL,
                        disabled INTEGER NOT NULL,
                        price TEXT NOT NULL,
                        cardType TEXT NOT NULL,
                        createdTimestamp INTEGER NOT NULL,
                        firstSeenTimestamp INTEGER NOT NULL,
                        lastSyncTimestamp INTEGER NOT NULL,
                        sourceSystem TEXT NOT NULL,
                        PRIMARY KEY(name, routerIp)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO local_cards_new (
                        name, routerIp, cardId, password, profile, uptime, bytesIn, bytesOut,
                        limitUptime, limitBytesTotal, comment, disabled, price, cardType,
                        createdTimestamp, firstSeenTimestamp, lastSyncTimestamp, sourceSystem
                    )
                    SELECT
                        name, '', cardId, password, profile, uptime, bytesIn, bytesOut,
                        limitUptime, limitBytesTotal, comment, disabled, price, cardType,
                        createdTimestamp, firstSeenTimestamp, lastSyncTimestamp, sourceSystem
                    FROM local_cards
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE local_cards")
                db.execSQL("ALTER TABLE local_cards_new RENAME TO local_cards")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_cards_routerIp ON local_cards(routerIp)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_cards_createdTimestamp ON local_cards(createdTimestamp)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_cards_profile ON local_cards(profile)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_cards_disabled ON local_cards(disabled)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_cards_sourceSystem ON local_cards(sourceSystem)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_cards_cardId ON local_cards(cardId)")

                db.execSQL("ALTER TABLE batch_history ADD COLUMN routerIp TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE monthly_profit_records ADD COLUMN packageBreakdownJson TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "netmanager_database"
                )
                    .addMigrations(
                        MIGRATION_18_19,
                        MIGRATION_19_20,
                        MIGRATION_20_21,
                        MIGRATION_21_22,
                        MIGRATION_22_23
                    )
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
