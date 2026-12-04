package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Query("SELECT * FROM saved_routers ORDER BY lastConnectedTime DESC")
    fun getAllSavedRouters(): Flow<List<SavedRouterEntity>>

    @Query("SELECT * FROM saved_routers ORDER BY lastConnectedTime DESC")
    suspend fun getAllSavedRoutersSync(): List<SavedRouterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedRouter(router: SavedRouterEntity): Long

    @Query("SELECT * FROM saved_routers WHERE ipAddress = :ipAddress LIMIT 1")
    suspend fun getSavedRouterByIp(ipAddress: String): SavedRouterEntity?

    @Query("SELECT * FROM saved_routers WHERE ipAddress = :ipAddress AND isPlatformMode = :isPlatformMode LIMIT 1")
    suspend fun getSavedRouterByIpAndMode(ipAddress: String, isPlatformMode: Boolean): SavedRouterEntity?

    @Query("UPDATE saved_routers SET inventorySyncedAt = :syncedAt WHERE ipAddress = :ipAddress")
    suspend fun updateSavedRouterInventorySyncedAt(ipAddress: String, syncedAt: Long)

    @Query("UPDATE saved_routers SET inventorySyncedAt = :syncedAt WHERE ipAddress = :ipAddress AND isPlatformMode = :isPlatformMode")
    suspend fun updateSavedRouterInventorySyncedAtByMode(ipAddress: String, isPlatformMode: Boolean, syncedAt: Long)

    @Query("DELETE FROM saved_routers WHERE id = :id")
    suspend fun deleteSavedRouter(id: Long)

    @Query("SELECT * FROM batch_history ORDER BY createdAt DESC")
    fun getAllBatches(): Flow<List<BatchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatch(batch: BatchHistoryEntity)

    @Query("DELETE FROM batch_history WHERE batchId = :batchId")
    suspend fun deleteBatch(batchId: String)

    // ==========================================
    // POS Agents & Resellers
    // ==========================================
    @Query("SELECT * FROM pos_agents ORDER BY name ASC")
    fun getAllPosAgents(): Flow<List<PosAgentEntity>>

    @Query("SELECT * FROM pos_agents ORDER BY name ASC")
    suspend fun getAllPosAgentsSync(): List<PosAgentEntity>

    @Query("SELECT * FROM pos_agents WHERE id = :agentId")
    suspend fun getPosAgentById(agentId: Long): PosAgentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPosAgent(agent: PosAgentEntity): Long

    @Query("DELETE FROM pos_agents WHERE id = :agentId")
    suspend fun deletePosAgent(agentId: Long)

    // ==========================================
    // POS Card Assignments
    // ==========================================
    @Query("SELECT * FROM pos_card_assignments ORDER BY assignedAt DESC")
    fun getAllCardAssignments(): Flow<List<PosCardAssignmentEntity>>

    @Query("SELECT * FROM pos_card_assignments WHERE agentId = :agentId ORDER BY assignedAt DESC")
    fun getAssignmentsByAgent(agentId: Long): Flow<List<PosCardAssignmentEntity>>

    @Query("SELECT * FROM pos_card_assignments WHERE cardName = :cardName LIMIT 1")
    suspend fun getAssignmentByCardName(cardName: String): PosCardAssignmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCardAssignments(assignments: List<PosCardAssignmentEntity>)

    @Query("SELECT DISTINCT cardName FROM pos_card_assignments WHERE isSold = 0")
    suspend fun getUnsoldAssignedCardNamesSync(): List<String>

    @Query("UPDATE pos_card_assignments SET isSold = 1, soldAt = :soldAt WHERE isSold = 0 AND cardName IN (:cardNames)")
    suspend fun markCardsAsSoldBatch(cardNames: List<String>, soldAt: Long)

    @Query("UPDATE pos_card_assignments SET isSold = 1, soldAt = :soldAt WHERE cardName = :cardName AND isSold = 0")
    suspend fun markCardAsSold(cardName: String, soldAt: Long)

    @Query("DELETE FROM pos_card_assignments WHERE id = :assignmentId")
    suspend fun deleteCardAssignment(assignmentId: Long)

    @Query("DELETE FROM pos_card_assignments WHERE agentId = :agentId")
    suspend fun deleteAssignmentsByAgent(agentId: Long)

    // ==========================================
    // POS Payments
    // ==========================================
    @Query("SELECT * FROM pos_payments ORDER BY paymentDate DESC")
    fun getAllPosPayments(): Flow<List<PosPaymentEntity>>

    @Query("SELECT * FROM pos_payments WHERE agentId = :agentId ORDER BY paymentDate DESC")
    fun getPaymentsByAgent(agentId: Long): Flow<List<PosPaymentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPosPayment(payment: PosPaymentEntity): Long

    @Query("DELETE FROM pos_payments WHERE id = :paymentId")
    suspend fun deletePosPayment(paymentId: Long)

    // ==========================================
    // Package Pricing (Cost & Sale Price per Package)
    // ==========================================
    @Query("SELECT * FROM package_pricing")
    fun getAllPackagePricings(): Flow<List<PackagePricingEntity>>

    @Query("SELECT * FROM package_pricing")
    suspend fun getAllPackagePricingsSync(): List<PackagePricingEntity>

    @Query("SELECT * FROM package_pricing WHERE profileName = :profileName LIMIT 1")
    suspend fun getPricingForProfile(profileName: String): PackagePricingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPackagePricing(pricing: PackagePricingEntity)

    @Query("DELETE FROM package_pricing WHERE profileName = :profileName")
    suspend fun deletePackagePricing(profileName: String)

    // ==========================================
    // Session History & Audit Archive
    // ==========================================
    @Query("SELECT * FROM session_archive ORDER BY timestamp DESC")
    fun getAllArchivedSessions(): Flow<List<SessionArchiveEntity>>

    @Query("DELETE FROM session_archive WHERE sessionId LIKE 'sess_card_%'")
    suspend fun deleteLegacyCardSnapshotSessions()

    @Query("SELECT * FROM session_archive WHERE isOnline = 1 ORDER BY timestamp DESC")
    fun getActiveArchivedSessions(): Flow<List<SessionArchiveEntity>>

    @Query("SELECT * FROM session_archive WHERE isQuotaExhausted = 1 ORDER BY timestamp DESC")
    fun getQuotaExhaustedSessions(): Flow<List<SessionArchiveEntity>>

    @Query("SELECT * FROM session_archive WHERE username = :username ORDER BY timestamp DESC")
    fun getArchivedSessionsForUser(username: String): Flow<List<SessionArchiveEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateSession(session: SessionArchiveEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateSessions(sessions: List<SessionArchiveEntity>)

    @Query("SELECT * FROM session_archive ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentArchivedSessionsSync(limit: Int = 200): List<SessionArchiveEntity>

    @Query("UPDATE session_archive SET isOnline = 0, logoutTime = :logoutTime, terminateReason = :reason, isQuotaExhausted = :isQuotaExhausted WHERE sessionId = :sessionId")
    suspend fun markSessionOffline(sessionId: String, logoutTime: String, reason: String, isQuotaExhausted: Boolean)

    // ==========================================
    // Router Error Logs
    // ==========================================
    @Query("SELECT * FROM router_error_logs ORDER BY timestamp DESC LIMIT 50")
    fun getAllErrorLogs(): Flow<List<RouterErrorLogEntity>>

    @Query("SELECT * FROM router_error_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentErrorLogsSync(limit: Int = 50): List<RouterErrorLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertErrorLog(log: RouterErrorLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateErrorLogs(logs: List<RouterErrorLogEntity>)

    // ==========================================
    // User Login & Device History per Subscriber
    // ==========================================
    @Query("SELECT * FROM user_login_history WHERE username = :username ORDER BY timestamp DESC")
    fun getLoginHistoryForUser(username: String): Flow<List<UserLoginHistoryEntity>>

    @Query("SELECT * FROM user_login_history ORDER BY timestamp DESC LIMIT 5000")
    fun getAllLoginHistory(): Flow<List<UserLoginHistoryEntity>>

    @Query("SELECT * FROM user_login_history ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentLoginHistorySync(limit: Int = 150): List<UserLoginHistoryEntity>

    @Query("SELECT * FROM user_login_history WHERE username = :username AND logoutTime = 'متصل الآن' ORDER BY timestamp DESC LIMIT 1")
    suspend fun getActiveLoginForUser(username: String): UserLoginHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLoginHistory(entry: UserLoginHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateLoginHistories(entries: List<UserLoginHistoryEntity>)

    @Query("UPDATE user_login_history SET bytesIn = :bytesIn, bytesOut = :bytesOut, totalBytes = :totalBytes, duration = :duration WHERE username = :username AND logoutTime = 'متصل الآن'")
    suspend fun updateActiveLoginStats(username: String, bytesIn: Long, bytesOut: Long, totalBytes: Long, duration: String)

    @Query("UPDATE user_login_history SET bytesIn = :bytesIn, bytesOut = :bytesOut, totalBytes = :totalBytes, duration = :duration, ipAddress = :ipAddress, macAddress = :macAddress, deviceModel = :deviceModel, deviceBrand = :deviceBrand, nodeName = :nodeName WHERE username = :username AND logoutTime = 'متصل الآن'")
    suspend fun updateActiveLoginFullStats(username: String, bytesIn: Long, bytesOut: Long, totalBytes: Long, duration: String, ipAddress: String, macAddress: String, deviceModel: String, deviceBrand: String, nodeName: String)

    @Query("UPDATE user_login_history SET logoutTime = :logoutTime, duration = :duration, bytesIn = :bytesIn, bytesOut = :bytesOut, totalBytes = :totalBytes, terminateReason = :reason, ipAddress = :ipAddress, macAddress = :macAddress, deviceModel = :deviceModel, deviceBrand = :deviceBrand, deviceCategory = :deviceCategory, nodeName = :nodeName WHERE username = :username AND logoutTime = 'متصل الآن'")
    suspend fun finalizeUserLogin(username: String, logoutTime: String, duration: String, bytesIn: Long, bytesOut: Long, totalBytes: Long, reason: String, ipAddress: String, macAddress: String, deviceModel: String, deviceBrand: String, deviceCategory: String, nodeName: String)

    // ==========================================
    // Network Nodes & Heartbeat Status Storage
    // ==========================================
    @Query("SELECT * FROM network_nodes WHERE routerIp = :routerIp ORDER BY lastCheckTime DESC")
    fun getNetworkNodesByRouterFlow(routerIp: String): Flow<List<NetworkNodeEntity>>

    @Query("SELECT * FROM network_nodes WHERE routerIp = :routerIp")
    suspend fun getNetworkNodesByRouterSync(routerIp: String): List<NetworkNodeEntity>

    @Query("SELECT * FROM network_nodes")
    suspend fun getAllNetworkNodesSync(): List<NetworkNodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateNetworkNodes(nodes: List<NetworkNodeEntity>)

    @Query("UPDATE network_nodes SET status = :status, isOnline = :isOnline, pingMs = :pingMs, lastCheckTime = :lastCheckTime WHERE routerIp = :routerIp AND id = :nodeId")
    suspend fun updateNodeHeartbeat(routerIp: String, nodeId: String, status: String, isOnline: Boolean, pingMs: Long, lastCheckTime: Long)

    @Query("DELETE FROM network_nodes WHERE routerIp = :routerIp AND id = :nodeId")
    suspend fun deleteNetworkNodeEntity(routerIp: String, nodeId: String)

    @Query("DELETE FROM network_nodes WHERE routerIp = :routerIp AND (id = :nodeId OR (ipAddress != '' AND ipAddress = :ipAddress) OR (interfaceName != '' AND interfaceName = :interfaceName))")
    suspend fun deleteNetworkNodesFlexible(routerIp: String, nodeId: String, ipAddress: String, interfaceName: String)

    @Query("DELETE FROM network_nodes WHERE routerIp = :routerIp AND id NOT IN (:activeIds)")
    suspend fun deleteStaleNodesForRouter(routerIp: String, activeIds: List<String>)

    @Query("DELETE FROM network_nodes WHERE routerIp = :routerIp")
    suspend fun deleteAllNodesForRouter(routerIp: String)

    @Query("DELETE FROM network_nodes WHERE routerIp = ''")
    suspend fun deleteUnscopedLegacyNodes()

    @Query("DELETE FROM network_nodes WHERE id LIKE 'node_home_%' OR id LIKE 'demo_%' OR id = 'node_ap_main'")
    suspend fun purgeDemoNodes()

    // ==========================================
    // System Event Logs (Add, Edit, Delete Operations)
    // ==========================================
    @Query("SELECT * FROM system_event_logs ORDER BY timestamp DESC LIMIT 300")
    fun getAllSystemEventLogs(): Flow<List<SystemEventLogEntity>>

    @Query("SELECT * FROM system_event_logs WHERE actionType = :actionType ORDER BY timestamp DESC")
    fun getSystemEventLogsByAction(actionType: String): Flow<List<SystemEventLogEntity>>

    @Query("SELECT * FROM system_event_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentSystemEventLogsSync(limit: Int = 100): List<SystemEventLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSystemEventLog(log: SystemEventLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateSystemEventLogs(logs: List<SystemEventLogEntity>)

    @Query("DELETE FROM system_event_logs WHERE id = :id")
    suspend fun deleteSystemEventLogById(id: Long)

    // ==========================================
    // Database Maintenance & High-Volume Optimization
    // ==========================================
    @Query("SELECT COUNT(*) FROM session_archive")
    suspend fun getSessionArchiveCount(): Int

    @Query("SELECT COUNT(*) FROM system_event_logs")
    suspend fun getSystemEventLogCount(): Int

    @Query("SELECT COUNT(*) FROM router_error_logs")
    suspend fun getRouterErrorLogCount(): Int

    @Query("SELECT COUNT(*) FROM pos_card_assignments")
    suspend fun getCardAssignmentCount(): Int

    @Query("SELECT COUNT(*) FROM pos_payments")
    suspend fun getPosPaymentCount(): Int

    // ==========================================
    // Local Cards Database & Sync
    // ==========================================
    @Query("SELECT * FROM local_cards ORDER BY createdTimestamp DESC")
    fun getAllLocalCardsFlow(): Flow<List<LocalCardEntity>>

    @Query("SELECT * FROM local_cards WHERE routerIp = :routerIp OR routerIp = '' ORDER BY createdTimestamp DESC")
    fun getLocalCardsForRouterOrLegacyFlow(routerIp: String): Flow<List<LocalCardEntity>>

    @Query("SELECT * FROM local_cards ORDER BY createdTimestamp DESC")
    suspend fun getAllLocalCardsSync(): List<LocalCardEntity>

    @Query("SELECT * FROM local_cards WHERE routerIp = :routerIp ORDER BY createdTimestamp DESC")
    suspend fun getLocalCardsByRouterSync(routerIp: String): List<LocalCardEntity>

    @Query("SELECT * FROM local_cards WHERE name = :cardName LIMIT 1")
    suspend fun getLocalCardByName(cardName: String): LocalCardEntity?

    @Query("SELECT * FROM local_cards WHERE name = :cardName AND routerIp = :routerIp LIMIT 1")
    suspend fun getLocalCardByNameAndRouter(cardName: String, routerIp: String): LocalCardEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateLocalCard(card: LocalCardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateLocalCards(cards: List<LocalCardEntity>)

    @Query("DELETE FROM local_cards WHERE name = :cardName")
    suspend fun deleteLocalCardByName(cardName: String)

    @Query("DELETE FROM local_cards WHERE name = :cardName AND (routerIp = :routerIp OR routerIp = '')")
    suspend fun deleteLocalCardByNameAndRouter(cardName: String, routerIp: String)

    @Query("DELETE FROM local_cards WHERE routerIp = :routerIp")
    suspend fun clearLocalCardsForRouter(routerIp: String)

    @Query("DELETE FROM local_cards WHERE routerIp = ''")
    suspend fun deleteLegacyUnscopedCards()

    @Query("DELETE FROM local_cards")
    suspend fun clearAllLocalCards()

    // ==========================================
    // Monthly Profit Records
    // ==========================================
    @Query("SELECT * FROM monthly_profit_records ORDER BY year DESC, month DESC")
    fun getAllMonthlyProfitRecordsFlow(): Flow<List<MonthlyProfitRecordEntity>>

    @Query("SELECT * FROM monthly_profit_records ORDER BY year DESC, month DESC")
    suspend fun getAllMonthlyProfitRecordsSync(): List<MonthlyProfitRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateMonthlyProfitRecord(record: MonthlyProfitRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateMonthlyProfitRecords(records: List<MonthlyProfitRecordEntity>)

    // ==========================================
    // Router Task Queue (Offline sync & Exponential Backoff)
    // ==========================================
    @Query("SELECT * FROM router_task_queue WHERE status = 'PENDING' AND nextAttemptTimestamp <= :currentTime ORDER BY createdAt ASC")
    suspend fun getPendingTasksReady(currentTime: Long): List<RouterTaskEntity>

    @Query("SELECT * FROM router_task_queue WHERE status IN ('PENDING', 'FAILED') ORDER BY createdAt ASC")
    suspend fun getAllRetryableTasks(): List<RouterTaskEntity>

    @Query("SELECT * FROM router_task_queue WHERE status != 'COMPLETED' ORDER BY createdAt DESC")
    fun getAllActiveTasksFlow(): Flow<List<RouterTaskEntity>>

    @Query("SELECT COUNT(*) FROM router_task_queue WHERE status = 'PENDING'")
    fun getPendingTaskCountFlow(): Flow<Int>

    @Query("SELECT COUNT(*) FROM router_task_queue WHERE status = 'PENDING'")
    suspend fun getPendingTaskCount(): Int

    @Query("SELECT * FROM router_task_queue ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentRouterTasksSync(limit: Int = 100): List<RouterTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: RouterTaskEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateTasks(tasks: List<RouterTaskEntity>)

    @androidx.room.Update
    suspend fun updateTask(task: RouterTaskEntity)

    @Query("UPDATE router_task_queue SET status = :status, lastError = :error WHERE id = :id")
    suspend fun updateTaskStatus(id: Long, status: String, error: String? = null)

    @Query("DELETE FROM router_task_queue WHERE id = :id")
    suspend fun deleteTaskById(id: Long)

    @Query("DELETE FROM router_task_queue WHERE cardName = :cardName")
    suspend fun deleteTasksByCardName(cardName: String)

    @Query("DELETE FROM router_task_queue WHERE cardName = :cardName AND taskType = :taskType AND status IN ('PENDING', 'FAILED')")
    suspend fun deletePendingTasksByCardAndType(cardName: String, taskType: String)

    @Query("DELETE FROM router_task_queue WHERE status = 'COMPLETED'")
    suspend fun clearCompletedTasks()

    @Query("SELECT * FROM materialized_summaries WHERE id = 'global_summary' LIMIT 1")
    suspend fun getMaterializedSummary(): MaterializedSummaryEntity?

    @Query("SELECT * FROM materialized_summaries WHERE id = 'global_summary' LIMIT 1")
    fun getMaterializedSummaryFlow(): Flow<MaterializedSummaryEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateMaterializedSummary(summary: MaterializedSummaryEntity)

    @Query("DELETE FROM router_task_queue")
    suspend fun clearAllTasks()

    // ==========================================
    // Workspace Sub-Users, Quotas & Settlements Cache
    // ==========================================
    @Query("SELECT * FROM workspace_member_cache WHERE memberUid = :memberUid LIMIT 1")
    suspend fun getWorkspaceMemberCache(memberUid: String): WorkspaceMemberCacheEntity?

    @Query("SELECT * FROM workspace_member_cache WHERE memberUid = :memberUid LIMIT 1")
    fun getWorkspaceMemberCacheFlow(memberUid: String): Flow<WorkspaceMemberCacheEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateWorkspaceMemberCache(cache: WorkspaceMemberCacheEntity)

    @Query("DELETE FROM workspace_member_cache WHERE memberUid = :memberUid")
    suspend fun deleteWorkspaceMemberCache(memberUid: String)

    @Query("SELECT * FROM workspace_quota_cards WHERE memberUid = :memberUid ORDER BY assignedAt DESC")
    fun getWorkspaceQuotaCardsFlow(memberUid: String): Flow<List<WorkspaceQuotaCardEntity>>

    @Query("SELECT * FROM workspace_quota_cards WHERE memberUid = :memberUid ORDER BY assignedAt DESC")
    suspend fun getWorkspaceQuotaCardsSync(memberUid: String): List<WorkspaceQuotaCardEntity>

    @Query("SELECT * FROM workspace_quota_cards WHERE memberUid = :memberUid AND cardName = :cardName LIMIT 1")
    suspend fun getWorkspaceQuotaCardByName(memberUid: String, cardName: String): WorkspaceQuotaCardEntity?

    @Query("SELECT * FROM workspace_quota_cards WHERE pendingCloudSync = 1")
    suspend fun getPendingSyncQuotaCards(): List<WorkspaceQuotaCardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateWorkspaceQuotaCards(cards: List<WorkspaceQuotaCardEntity>)

    @Query("UPDATE workspace_quota_cards SET sold = 1, soldAt = :soldAt, pendingCloudSync = :pendingCloudSync WHERE quotaId = :quotaId")
    suspend fun markWorkspaceQuotaCardSold(quotaId: String, soldAt: Long, pendingCloudSync: Boolean)

    @Query("UPDATE workspace_quota_cards SET pendingCloudSync = 0 WHERE quotaId = :quotaId")
    suspend fun markWorkspaceQuotaCardCloudSynced(quotaId: String)

    @Query("DELETE FROM workspace_quota_cards WHERE memberUid = :memberUid")
    suspend fun clearWorkspaceQuotaCardsForMember(memberUid: String)

    @Query("SELECT * FROM workspace_settlements_cache WHERE ownerUid = :ownerUid ORDER BY createdAtMs DESC")
    fun getWorkspaceSettlementsByOwnerFlow(ownerUid: String): Flow<List<WorkspaceSettlementCacheEntity>>

    @Query("SELECT * FROM workspace_settlements_cache WHERE memberUid = :memberUid ORDER BY createdAtMs DESC")
    fun getWorkspaceSettlementsByMemberFlow(memberUid: String): Flow<List<WorkspaceSettlementCacheEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateWorkspaceSettlements(items: List<WorkspaceSettlementCacheEntity>)
}
