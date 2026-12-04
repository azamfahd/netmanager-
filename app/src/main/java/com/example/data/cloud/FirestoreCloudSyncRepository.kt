package com.example.data.cloud

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.local.BatchHistoryEntity
import com.example.data.local.LocalSecretCipher
import com.example.data.local.MonthlyProfitRecordEntity
import com.example.data.local.PackagePricingEntity
import com.example.data.local.PosAgentEntity
import com.example.data.local.PosCardAssignmentEntity
import com.example.data.local.PosPaymentEntity
import com.example.data.local.RouterCacheManager
import com.example.data.local.RouterErrorLogEntity
import com.example.data.local.RouterSnapshot
import com.example.data.local.RouterTaskEntity
import com.example.data.local.SavedRouterEntity
import com.example.data.local.SessionArchiveEntity
import com.example.data.local.SystemEventLogEntity
import com.example.data.local.UserLoginHistoryEntity
import com.example.data.model.FinanceCloudValidator
import com.example.data.model.MonthlyPackageSales
import com.example.data.model.MonthlyPackageSalesCloud
import com.example.data.model.MonthlyProfitCloudRecord
import com.example.data.model.MonthlyProfitValidationResult
import com.example.data.model.MonthlySalesSummary
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

class FirestoreCloudSyncRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    // Tracks confirmed cloud document paths from real-time listeners and prior writes to avoid
    // redundant docRef.get() roundtrips on every subsequent update.
    private val knownExistingDocPaths = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var cachedUidForPaths: String? = null

    fun clearKnownDocCache() {
        knownExistingDocPaths.clear()
        cachedUidForPaths = null
    }

    private fun ensurePathCacheForUid(uid: String) {
        if (cachedUidForPaths != uid) {
            knownExistingDocPaths.clear()
            cachedUidForPaths = uid
        }
    }

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    private fun userDoc(uid: String): DocumentReference = db.collection("users").document(uid)

    private fun <T> observeSubcollection(
        uid: String,
        collectionName: String,
        mapper: (List<DocumentSnapshot>) -> T
    ): Flow<T> = flow {
        val currentUid = requireUserId()
        check(currentUid == uid) { "Signed-in user changed; refusing stale collection listener." }
        ensurePathCacheForUid(uid)
        val path = "users/$uid/$collectionName"
        emitAll(
            userDoc(uid).collection(collectionName)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.forEach { doc -> knownExistingDocPaths.add(doc.reference.path) }
                    mapper(snapshot.documents)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeSavedRouters(uid: String): Flow<List<CloudSavedRouter>> =
        observeSubcollection(uid, "saved_routers") { docs ->
            docs.mapNotNull {
                it.toObject(CloudSavedRouter::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeRouterInventories(uid: String): Flow<List<CloudRouterInventory>> =
        observeSubcollection(uid, "router_inventories") { docs ->
            docs.mapNotNull {
                it.toObject(CloudRouterInventory::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    suspend fun fetchInventoryChunks(uid: String, routerDocId: String): List<CloudInventoryChunk> {
        if (uid.isBlank() || routerDocId.isBlank()) return emptyList()
        val path = "users/$uid/router_inventories/$routerDocId/chunks"
        return try {
            val currentUid = requireUserId()
            check(currentUid == uid) { "Signed-in user changed." }
            val snap = userDoc(uid)
                .collection("router_inventories")
                .document(routerDocId)
                .collection("chunks")
                .get()
                .awaitFirestore()
            snap.documents.mapNotNull {
                knownExistingDocPaths.add(it.reference.path)
                it.toObject(CloudInventoryChunk::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }.sortedBy { it.chunkIndex }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetchInventoryChunks failed at $path: ${e.message}")
            emptyList()
        }
    }

    fun observePosAgents(uid: String): Flow<List<CloudPosAgent>> =
        observeSubcollection(uid, "pos_agents") { docs ->
            docs.mapNotNull {
                it.toObject(CloudPosAgent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observePosPayments(uid: String): Flow<List<CloudPosPayment>> =
        observeSubcollection(uid, "pos_payments") { docs ->
            docs.mapNotNull {
                it.toObject(CloudPosPayment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observePosCardAssignments(uid: String): Flow<List<CloudPosCardAssignment>> =
        observeSubcollection(uid, "pos_card_assignments") { docs ->
            docs.mapNotNull {
                it.toObject(CloudPosCardAssignment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observePackagePricings(uid: String): Flow<List<CloudPackagePricing>> =
        observeSubcollection(uid, "package_pricing") { docs ->
            docs.mapNotNull {
                it.toObject(CloudPackagePricing::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeBatchHistory(uid: String): Flow<List<CloudBatchHistory>> =
        observeSubcollection(uid, "batch_history") { docs ->
            docs.mapNotNull {
                it.toObject(CloudBatchHistory::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeSessionArchive(uid: String): Flow<List<CloudSessionArchive>> =
        observeSubcollection(uid, "session_archive") { docs ->
            docs.mapNotNull {
                it.toObject(CloudSessionArchive::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeUserLoginHistory(uid: String): Flow<List<CloudUserLoginHistory>> =
        observeSubcollection(uid, "user_login_history") { docs ->
            docs.mapNotNull {
                it.toObject(CloudUserLoginHistory::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeRouterErrorLogs(uid: String): Flow<List<CloudRouterErrorLog>> =
        observeSubcollection(uid, "router_error_logs") { docs ->
            docs.mapNotNull {
                it.toObject(CloudRouterErrorLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeSystemEventLogs(uid: String): Flow<List<CloudSystemEventLog>> =
        observeSubcollection(uid, "system_event_logs") { docs ->
            docs.mapNotNull {
                it.toObject(CloudSystemEventLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeRouterTasks(uid: String): Flow<List<CloudRouterTask>> =
        observeSubcollection(uid, "router_tasks") { docs ->
            docs.mapNotNull {
                it.toObject(CloudRouterTask::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
        }

    fun observeMonthlyProfits(uid: String): Flow<List<Pair<MonthlyProfitRecordEntity, List<MonthlyPackageSales>>>> =
        observeSubcollection(uid, "monthly_profits") { docs ->
            docs.mapNotNull { doc ->
                val raw = parseMonthlyProfitDoc(doc) ?: return@mapNotNull null
                when (val validated = FinanceCloudValidator.validateRecordFields(doc.id, raw, uid)) {
                    is MonthlyProfitValidationResult.Valid -> validated.entity to validated.breakdown
                    is MonthlyProfitValidationResult.Invalid -> null
                }
            }
        }

    private fun parseMonthlyProfitDoc(doc: DocumentSnapshot): MonthlyProfitCloudRecord? {
        val data = doc.data ?: return null
        val breakdownRaw = (data["packageBreakdown"] as? List<*>)
            ?.mapNotNull { entry ->
                val m = entry as? Map<*, *> ?: return@mapNotNull null
                MonthlyPackageSalesCloud(
                    packageName = (m["packageName"] as? String).orEmpty(),
                    cardsSold = (m["cardsSold"] as? Number)?.toLong() ?: 0L,
                    totalRevenue = (m["totalRevenue"] as? Number)?.toDouble() ?: 0.0,
                    netProfit = (m["netProfit"] as? Number)?.toDouble() ?: 0.0,
                    sharePercentage = (m["sharePercentage"] as? Number)?.toDouble() ?: 0.0
                )
            }
            ?: emptyList()

        val createdTs = doc.getTimestamp("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            ?.toDate()?.time
        val updatedTs = doc.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            ?.toDate()?.time

        return MonthlyProfitCloudRecord(
            id = doc.id,
            userId = (data["userId"] as? String).orEmpty(),
            monthKey = (data["monthKey"] as? String).orEmpty(),
            monthNameAr = (data["monthNameAr"] as? String).orEmpty(),
            year = (data["year"] as? Number)?.toLong() ?: 0L,
            month = (data["month"] as? Number)?.toLong() ?: 0L,
            yearMonthSerial = (data["yearMonthSerial"] as? Number)?.toLong() ?: 0L,
            totalRevenue = (data["totalRevenue"] as? Number)?.toDouble() ?: 0.0,
            totalCost = (data["totalCost"] as? Number)?.toDouble() ?: 0.0,
            netProfit = (data["netProfit"] as? Number)?.toDouble() ?: 0.0,
            soldCardsCount = (data["soldCardsCount"] as? Number)?.toLong() ?: 0L,
            totalCardsCount = (data["totalCardsCount"] as? Number)?.toLong() ?: 0L,
            topSellingProfile = (data["topSellingProfile"] as? String).orEmpty(),
            totalBytesConsumed = (data["totalBytesConsumed"] as? Number)?.toLong() ?: 0L,
            packageBreakdown = breakdownRaw,
            createdAtMillis = createdTs,
            updatedAtMillis = updatedTs
        )
    }

    private suspend fun upsertPreservingCreatedAt(
        docRef: DocumentReference,
        createMap: Map<String, Any>,
        updateMap: Map<String, Any>
    ): Result<Unit> {
        return try {
            if (knownExistingDocPaths.contains(docRef.path)) {
                try {
                    docRef.update(updateMap).awaitFirestore()
                    return Result.success(Unit)
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                        knownExistingDocPaths.remove(docRef.path)
                    } else {
                        throw e
                    }
                }
            }
            val existingSnap = docRef.get().awaitFirestore()
            if (existingSnap.exists()) {
                docRef.update(updateMap).awaitFirestore()
            } else {
                docRef.set(createMap).awaitFirestore()
            }
            knownExistingDocPaths.add(docRef.path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    private suspend fun batchUpsertByDocIds(
        colRef: CollectionReference,
        items: List<Triple<String, Map<String, Any>, Map<String, Any>>>
    ): Result<Unit> {
        if (items.isEmpty()) return Result.success(Unit)
        val distinctItems = items.distinctBy { it.first }
        return try {
            val unknownIds = distinctItems
                .map { it.first }
                .filter { !knownExistingDocPaths.contains(colRef.document(it).path) }
            val confirmedOnServer = mutableSetOf<String>()
            unknownIds.chunked(30).forEach { idChunk ->
                if (idChunk.isNotEmpty()) {
                    val snap = colRef.whereIn(FieldPath.documentId(), idChunk).get().awaitFirestore()
                    snap.documents.forEach { doc ->
                        knownExistingDocPaths.add(doc.reference.path)
                        confirmedOnServer.add(doc.id)
                    }
                }
            }

            distinctItems.chunked(350).forEach { chunk ->
                val batch = db.batch()
                val writtenRefs = mutableListOf<DocumentReference>()
                chunk.forEach { (docId, createMap, updateMap) ->
                    val docRef = colRef.document(docId)
                    val isExisting = knownExistingDocPaths.contains(docRef.path) || confirmedOnServer.contains(docId)
                    if (isExisting) {
                        batch.update(docRef, updateMap)
                    } else {
                        batch.set(docRef, createMap)
                    }
                    writtenRefs.add(docRef)
                }
                batch.commit().awaitFirestore()
                writtenRefs.forEach { knownExistingDocPaths.add(it.path) }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, colRef.path)
            Result.failure(e)
        }
    }

    suspend fun upsertUserProfile(email: String, displayName: String): Result<Unit> {
        var path = "users/unauthenticated/profile/account"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val docRef = userDoc(uid).collection("profile").document("account")
            path = docRef.path
            val cleanEmail = email.trim().take(200)
            val cleanName = displayName.trim().take(120)
            val nowMs = System.currentTimeMillis()
            val createMap = mapOf(
                "userId" to uid,
                "email" to cleanEmail,
                "displayName" to cleanName,
                "lastSyncAt" to nowMs,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val updateMap = mapOf(
                "email" to cleanEmail,
                "displayName" to cleanName,
                "lastSyncAt" to nowMs,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            upsertPreservingCreatedAt(docRef, createMap, updateMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun routerDocId(router: SavedRouterEntity): String {
        val cleanIp = router.ipAddress.trim()
        val prefix = if (router.isPlatformMode || router.connectionKind == "WEB_PORTAL") "p_" else "r_"
        return if (cleanIp.isNotBlank()) {
            FinanceCloudValidator.sanitizeFirestoreDocId("$prefix$cleanIp")
        } else {
            "router_${router.id}"
        }
    }

    suspend fun syncSavedRouter(router: SavedRouterEntity): Result<Unit> {
        var path = "users/unauthenticated/saved_routers"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val docId = routerDocId(router)
            val docRef = userDoc(uid).collection("saved_routers").document(docId)
            path = docRef.path
            val cleanName = router.name.trim().ifBlank { router.ipAddress.trim().ifBlank { "Router" } }.take(120)
            val cleanIp = router.ipAddress.trim().ifBlank { "0.0.0.0" }.take(200)
            val cleanPort = router.port.coerceIn(1, 65535).toLong()
            val cleanUser = router.username.trim().take(100)
            val plainPass = LocalSecretCipher.decryptLocal(router.password)
            val cleanPass = LocalSecretCipher.encryptForCloud(plainPass, uid).take(380).takeIf { it.isNotEmpty() }
            val lastConn = router.lastConnectedTime.coerceAtLeast(0L)
            val cleanKind = router.connectionKind.trim().takeIf {
                it in setOf("AUTO_MIKROTIK", "API_VIA_PLATFORM", "SESSION_EXTRACTED", "WEB_PORTAL")
            } ?: "AUTO_MIKROTIK"
            val cleanBaseUrl = router.platformBaseUrl.trim().take(500)
            val cleanEndpoints = router.platformEndpointsJson.take(50_000)
            val cleanInventorySync = router.inventorySyncedAt.coerceAtLeast(0L)

            val createMap = buildMap<String, Any> {
                put("userId", uid)
                put("localId", router.id.coerceAtLeast(0L))
                put("name", cleanName)
                put("ipAddress", cleanIp)
                put("port", cleanPort)
                put("username", cleanUser)
                if (cleanPass != null) put("password", cleanPass)
                put("useHttps", router.useHttps)
                put("lastConnectedTime", lastConn)
                put("connectionKind", cleanKind)
                put("platformBaseUrl", cleanBaseUrl)
                put("platformEndpointsJson", cleanEndpoints)
                put("platformMode", router.isPlatformMode)
                put("inventorySyncedAt", cleanInventorySync)
                put("createdAt", FieldValue.serverTimestamp())
                put("updatedAt", FieldValue.serverTimestamp())
            }
            val updateMap = buildMap<String, Any> {
                put("localId", router.id.coerceAtLeast(0L))
                put("name", cleanName)
                put("ipAddress", cleanIp)
                put("port", cleanPort)
                put("username", cleanUser)
                if (cleanPass != null) put("password", cleanPass)
                put("useHttps", router.useHttps)
                put("lastConnectedTime", lastConn)
                put("connectionKind", cleanKind)
                put("platformBaseUrl", cleanBaseUrl)
                put("platformEndpointsJson", cleanEndpoints)
                put("platformMode", router.isPlatformMode)
                put("inventorySyncedAt", cleanInventorySync)
                put("updatedAt", FieldValue.serverTimestamp())
            }
            upsertPreservingCreatedAt(docRef, createMap, updateMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteSavedRouter(router: SavedRouterEntity): Result<Unit> {
        var path = "users/unauthenticated/saved_routers"
        return try {
            val uid = requireUserId()
            val docId = routerDocId(router)
            val docRef = userDoc(uid).collection("saved_routers").document(docId)
            path = docRef.path
            docRef.delete().awaitFirestore()
            knownExistingDocPaths.remove(docRef.path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun routerInventoryDocId(ipOrKey: String, isPlatformMode: Boolean = false): String {
        val clean = ipOrKey.trim().ifBlank { "default" }
        val prefix = if (isPlatformMode) "inv_p_" else "inv_"
        return FinanceCloudValidator.sanitizeFirestoreDocId("$prefix$clean").take(128)
    }

    suspend fun syncRouterInventory(
        snapshot: RouterSnapshot,
        connectionKind: String = "AUTO_MIKROTIK",
        platformBaseUrl: String = "",
        platformEndpointsJson: String = "",
        isPlatformMode: Boolean = (connectionKind == "WEB_PORTAL" || connectionKind == "SESSION_EXTRACTED")
    ): Result<Unit> {
        if (snapshot.isDemo || snapshot.ipAddress.isBlank()) return Result.success(Unit)
        var path = "users/unauthenticated/router_inventories"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val docId = routerInventoryDocId(snapshot.ipAddress, isPlatformMode)
            val docRef = userDoc(uid).collection("router_inventories").document(docId)
            path = docRef.path

            val cleanIp = snapshot.ipAddress.trim().take(200)
            val cleanName = snapshot.routerName.trim().ifBlank { cleanIp }.take(120)
            val cleanKind = connectionKind.trim().takeIf {
                it in setOf("AUTO_MIKROTIK", "API_VIA_PLATFORM", "SESSION_EXTRACTED", "WEB_PORTAL")
            } ?: "AUTO_MIKROTIK"
            val cleanBaseUrl = platformBaseUrl.trim().take(500)
            val cleanEndpoints = platformEndpointsJson.take(50_000)

            // Multi-document chunking avoids silent card truncation beyond 620KB compressed payload
            val chunks = RouterCacheManager.serializeCardsChunks(snapshot.cards, maxChunkBytes = 620_000)
                .take(50)
            val primaryCardsJson = chunks.firstOrNull() ?: "[]"
            val chunkCount = chunks.size.coerceAtLeast(1).toLong()
            val profilesJson = RouterCacheManager.serializeProfilesJson(snapshot.profiles, maxBytes = 100_000)
            val nodesJson = RouterCacheManager.serializeNodesJson(snapshot.nodes, maxBytes = 100_000)
            val serversJson = RouterCacheManager.serializeServersJson(snapshot.servers, maxBytes = 50_000)
            val resourceJson = RouterCacheManager.serializeResourceJson(snapshot.resource).take(15_000)
            val ts = snapshot.timestamp.coerceAtLeast(1L)

            val createMap = mapOf(
                "userId" to uid,
                "routerKey" to docId,
                "routerIp" to cleanIp,
                "routerName" to cleanName,
                "connectionKind" to cleanKind,
                "platformBaseUrl" to cleanBaseUrl,
                "platformEndpointsJson" to cleanEndpoints,
                "cardsCount" to snapshot.cards.size.coerceIn(0, 100_000).toLong(),
                "profilesCount" to snapshot.profiles.size.coerceIn(0, 10_000).toLong(),
                "nodesCount" to snapshot.nodes.size.coerceIn(0, 10_000).toLong(),
                "chunkCount" to chunkCount,
                "cardsJson" to primaryCardsJson,
                "profilesJson" to profilesJson,
                "nodesJson" to nodesJson,
                "serversJson" to serversJson,
                "resourceJson" to resourceJson,
                "snapshotTimestamp" to ts,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val updateMap = mapOf(
                "routerKey" to docId,
                "routerIp" to cleanIp,
                "routerName" to cleanName,
                "connectionKind" to cleanKind,
                "platformBaseUrl" to cleanBaseUrl,
                "platformEndpointsJson" to cleanEndpoints,
                "cardsCount" to snapshot.cards.size.coerceIn(0, 100_000).toLong(),
                "profilesCount" to snapshot.profiles.size.coerceIn(0, 10_000).toLong(),
                "nodesCount" to snapshot.nodes.size.coerceIn(0, 10_000).toLong(),
                "chunkCount" to chunkCount,
                "cardsJson" to primaryCardsJson,
                "profilesJson" to profilesJson,
                "nodesJson" to nodesJson,
                "serversJson" to serversJson,
                "resourceJson" to resourceJson,
                "snapshotTimestamp" to ts,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val primaryRes = upsertPreservingCreatedAt(docRef, createMap, updateMap)
            if (primaryRes.isFailure) return primaryRes

            // Manage overflow chunks in chunks subcollection only when needed or stale chunks exist
            val chunksCol = docRef.collection("chunks")
            val neededOverflow = (1 until chunks.size)
            val existingChunkIds = if (chunkCount > 1L || knownExistingDocPaths.any { it.startsWith("${docRef.path}/chunks/") }) {
                runCatching { chunksCol.get().awaitFirestore().documents }.getOrDefault(emptyList()).map {
                    knownExistingDocPaths.add(it.reference.path)
                    it.id
                }.toSet()
            } else {
                emptySet()
            }
            if (chunks.size > 1 || existingChunkIds.isNotEmpty()) {
                val chunkBatch = db.batch()
                var ops = 0
                for (idx in neededOverflow) {
                    val cDocId = "chunk_$idx"
                    val cRef = chunksCol.document(cDocId)
                    if (existingChunkIds.contains(cDocId)) {
                        chunkBatch.update(
                            cRef,
                            mapOf(
                                "routerKey" to docId,
                                "chunkIndex" to idx.toLong(),
                                "chunkCount" to chunkCount,
                                "cardsJson" to chunks[idx],
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    } else {
                        chunkBatch.set(
                            cRef,
                            mapOf(
                                "userId" to uid,
                                "routerKey" to docId,
                                "chunkIndex" to idx.toLong(),
                                "chunkCount" to chunkCount,
                                "cardsJson" to chunks[idx],
                                "createdAt" to FieldValue.serverTimestamp(),
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                    knownExistingDocPaths.add(cRef.path)
                    ops++
                }
                existingChunkIds.filter { cid ->
                    val idx = cid.removePrefix("chunk_").toIntOrNull()
                    idx == null || idx !in neededOverflow
                }.forEach { staleId ->
                    val sRef = chunksCol.document(staleId)
                    chunkBatch.delete(sRef)
                    knownExistingDocPaths.remove(sRef.path)
                    ops++
                }
                if (ops > 0) {
                    chunkBatch.commit().awaitFirestore()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteRouterInventory(ipOrKey: String, isPlatformMode: Boolean = false): Result<Unit> {
        var path = "users/unauthenticated/router_inventories"
        return try {
            val uid = requireUserId()
            val docId = routerInventoryDocId(ipOrKey, isPlatformMode)
            val docRef = userDoc(uid).collection("router_inventories").document(docId)
            path = docRef.path
            runCatching {
                val chunkDocs = docRef.collection("chunks").get().awaitFirestore().documents
                if (chunkDocs.isNotEmpty()) {
                    val b = db.batch()
                    chunkDocs.forEach { d ->
                        b.delete(d.reference)
                        knownExistingDocPaths.remove(d.reference.path)
                    }
                    b.commit().awaitFirestore()
                }
            }
            docRef.delete().awaitFirestore()
            knownExistingDocPaths.remove(docRef.path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun syncPosAgent(agent: PosAgentEntity): Result<Unit> {
        var path = "users/unauthenticated/pos_agents"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            require(agent.id >= 0L) { "Agent ID must be non-negative" }
            val docId = "agent_${agent.id}"
            val docRef = userDoc(uid).collection("pos_agents").document(docId)
            path = docRef.path
            val cleanName = agent.name.trim().ifBlank { "موزع" }.take(120)
            val cleanPhone = agent.phone.trim().take(40)
            val cleanLocation = agent.location.trim().take(120)
            val cleanDiscount = agent.discountPercent.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0
            val cleanNotes = agent.notes.trim().take(500)
            val cleanCreated = agent.createdAt.coerceAtLeast(0L)

            val createMap = mapOf(
                "userId" to uid,
                "localId" to agent.id,
                "name" to cleanName,
                "phone" to cleanPhone,
                "location" to cleanLocation,
                "discountPercent" to cleanDiscount,
                "notes" to cleanNotes,
                "localCreatedAt" to cleanCreated,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val updateMap = mapOf(
                "localId" to agent.id,
                "name" to cleanName,
                "phone" to cleanPhone,
                "location" to cleanLocation,
                "discountPercent" to cleanDiscount,
                "notes" to cleanNotes,
                "localCreatedAt" to cleanCreated,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            upsertPreservingCreatedAt(docRef, createMap, updateMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deletePosAgent(agentId: Long): Result<Unit> {
        var path = "users/unauthenticated/pos_agents/agent_$agentId"
        return try {
            val uid = requireUserId()
            val docRef = userDoc(uid).collection("pos_agents").document("agent_$agentId")
            path = docRef.path
            docRef.delete().awaitFirestore()
            knownExistingDocPaths.remove(docRef.path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun syncPosPayment(payment: PosPaymentEntity): Result<Unit> {
        var path = "users/unauthenticated/pos_payments"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val docId = "pay_${payment.id}"
            val docRef = userDoc(uid).collection("pos_payments").document(docId)
            path = docRef.path
            val cleanAgentName = payment.agentName.trim().ifBlank { "موزع" }.take(120)
            val cleanAmount = payment.amount.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000_000_000.0) ?: 0.0
            val cleanDate = payment.paymentDate.coerceAtLeast(0L)
            val cleanNote = payment.paymentNote.trim().take(300)

            val createMap = mapOf(
                "userId" to uid,
                "localId" to payment.id.coerceAtLeast(0L),
                "agentLocalId" to payment.agentId.coerceAtLeast(0L),
                "agentName" to cleanAgentName,
                "amount" to cleanAmount,
                "paymentDate" to cleanDate,
                "paymentNote" to cleanNote,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val updateMap = mapOf(
                "localId" to payment.id.coerceAtLeast(0L),
                "agentLocalId" to payment.agentId.coerceAtLeast(0L),
                "agentName" to cleanAgentName,
                "amount" to cleanAmount,
                "paymentDate" to cleanDate,
                "paymentNote" to cleanNote,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            upsertPreservingCreatedAt(docRef, createMap, updateMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deletePosPayment(paymentId: Long): Result<Unit> {
        var path = "users/unauthenticated/pos_payments/pay_$paymentId"
        return try {
            val uid = requireUserId()
            val docRef = userDoc(uid).collection("pos_payments").document("pay_$paymentId")
            path = docRef.path
            docRef.delete().awaitFirestore()
            knownExistingDocPaths.remove(docRef.path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun syncPosCardAssignments(assignments: List<PosCardAssignmentEntity>): Result<Unit> {
        if (assignments.isEmpty()) return Result.success(Unit)
        var path = "users/unauthenticated/pos_card_assignments"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val colRef = userDoc(uid).collection("pos_card_assignments")
            path = colRef.path
            val targetDocIds = assignments.map { a ->
                val safeCard = FinanceCloudValidator.sanitizeFirestoreDocId(a.cardName)
                "asg_${a.agentId}_$safeCard".take(128)
            }.distinct()
            val existingDocs = mutableMapOf<String, DocumentSnapshot>()
            targetDocIds.chunked(30).forEach { idChunk ->
                if (idChunk.isNotEmpty()) {
                    val snap = colRef.whereIn(FieldPath.documentId(), idChunk).get().awaitFirestore()
                    snap.documents.forEach {
                        knownExistingDocPaths.add(it.reference.path)
                        existingDocs[it.id] = it
                    }
                }
            }

            val opsToWrite = mutableListOf<Pair<DocumentReference, Pair<Boolean, Map<String, Any>>>>()
            assignments.forEach { a ->
                val safeCard = FinanceCloudValidator.sanitizeFirestoreDocId(a.cardName)
                val docId = "asg_${a.agentId}_$safeCard".take(128)
                val docRef = colRef.document(docId)
                val cleanAgentName = a.agentName.trim().ifBlank { "موزع" }.take(120)
                val cleanCardName = a.cardName.trim().ifBlank { "card" }.take(120)
                val cleanBatch = a.batchId.trim().take(120)
                val cleanProfile = a.profileName.trim().take(120)
                val cleanPrice = a.priceAmount.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000_000_000.0) ?: 0.0
                val cleanDiscount = a.discountPercent.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0
                val cleanAssignedAt = a.assignedAt.coerceAtLeast(0L)
                val cleanSoldAt = a.soldAt.coerceAtLeast(0L)

                val existingDoc = existingDocs[docId]
                if (existingDoc != null) {
                    val sameSold = existingDoc.getBoolean("sold") == a.isSold
                    val sameSoldAt = existingDoc.getLong("soldAt") == cleanSoldAt
                    val sameAgentId = existingDoc.getLong("agentLocalId") == a.agentId.coerceAtLeast(0L)
                    val samePrice = kotlin.math.abs((existingDoc.getDouble("priceAmount") ?: 0.0) - cleanPrice) < 0.001
                    val sameDiscount = kotlin.math.abs((existingDoc.getDouble("discountPercent") ?: 0.0) - cleanDiscount) < 0.001
                    if (sameSold && sameSoldAt && sameAgentId && samePrice && sameDiscount) {
                        return@forEach
                    }
                    opsToWrite.add(
                        docRef to (true to mapOf(
                            "localId" to a.id.coerceAtLeast(0L),
                            "agentLocalId" to a.agentId.coerceAtLeast(0L),
                            "agentName" to cleanAgentName,
                            "cardName" to cleanCardName,
                            "batchId" to cleanBatch,
                            "profileName" to cleanProfile,
                            "priceAmount" to cleanPrice,
                            "discountPercent" to cleanDiscount,
                            "assignedAt" to cleanAssignedAt,
                            "sold" to a.isSold,
                            "soldAt" to cleanSoldAt,
                            "updatedAt" to FieldValue.serverTimestamp()
                        ))
                    )
                } else {
                    opsToWrite.add(
                        docRef to (false to mapOf(
                            "userId" to uid,
                            "localId" to a.id.coerceAtLeast(0L),
                            "agentLocalId" to a.agentId.coerceAtLeast(0L),
                            "agentName" to cleanAgentName,
                            "cardName" to cleanCardName,
                            "batchId" to cleanBatch,
                            "profileName" to cleanProfile,
                            "priceAmount" to cleanPrice,
                            "discountPercent" to cleanDiscount,
                            "assignedAt" to cleanAssignedAt,
                            "sold" to a.isSold,
                            "soldAt" to cleanSoldAt,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ))
                    )
                }
            }

            opsToWrite.chunked(350).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { (docRef, entry) ->
                    val (isUpdate, payload) = entry
                    if (isUpdate) {
                        batch.update(docRef, payload)
                    } else {
                        batch.set(docRef, payload)
                    }
                    knownExistingDocPaths.add(docRef.path)
                }
                batch.commit().awaitFirestore()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun syncPackagePricing(pricing: PackagePricingEntity): Result<Unit> {
        var path = "users/unauthenticated/package_pricing"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val cleanProfile = pricing.profileName.trim()
            require(cleanProfile.isNotEmpty()) { "Package profileName cannot be blank" }
            val docId = FinanceCloudValidator.sanitizeFirestoreDocId(cleanProfile)
            val docRef = userDoc(uid).collection("package_pricing").document(docId)
            path = docRef.path
            val cleanCost = pricing.costPrice.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000_000_000.0) ?: 0.0
            val cleanSale = pricing.salePrice.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000_000_000.0) ?: 0.0
            val cleanUpdated = pricing.updatedAt.coerceAtLeast(0L)

            val createMap = mapOf(
                "userId" to uid,
                "profileName" to cleanProfile.take(120),
                "costPrice" to cleanCost,
                "salePrice" to cleanSale,
                "localUpdatedAt" to cleanUpdated,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val updateMap = mapOf(
                "profileName" to cleanProfile.take(120),
                "costPrice" to cleanCost,
                "salePrice" to cleanSale,
                "localUpdatedAt" to cleanUpdated,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            upsertPreservingCreatedAt(docRef, createMap, updateMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun syncBatchHistory(batchEntity: BatchHistoryEntity): Result<Unit> {
        var path = "users/unauthenticated/batch_history"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val docId = FinanceCloudValidator.sanitizeFirestoreDocId(batchEntity.batchId)
            val docRef = userDoc(uid).collection("batch_history").document(docId)
            path = docRef.path
            val cleanBatchId = batchEntity.batchId.trim().ifBlank { docId }.take(120)
            val cleanName = batchEntity.name.trim().ifBlank { cleanBatchId }.take(150)
            val cleanProfile = batchEntity.profileName.trim().take(120)
            val cleanCount = batchEntity.cardCount.coerceIn(0, 100_000).toLong()
            val cleanPrice = batchEntity.price.trim().take(60)
            val cleanCardsJson = RouterCacheManager.compressTextIfLarge(batchEntity.cardsJson, maxBytes = 270_000)
            val cleanRouterIp = batchEntity.routerIp.trim().take(200)
            val cleanCreated = batchEntity.createdAt.coerceAtLeast(0L)

            val createMap = mapOf(
                "userId" to uid,
                "batchId" to cleanBatchId,
                "name" to cleanName,
                "profileName" to cleanProfile,
                "cardCount" to cleanCount,
                "price" to cleanPrice,
                "cardsJson" to cleanCardsJson,
                "routerIp" to cleanRouterIp,
                "localCreatedAt" to cleanCreated,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val updateMap = mapOf(
                "batchId" to cleanBatchId,
                "name" to cleanName,
                "profileName" to cleanProfile,
                "cardCount" to cleanCount,
                "price" to cleanPrice,
                "cardsJson" to cleanCardsJson,
                "routerIp" to cleanRouterIp,
                "localCreatedAt" to cleanCreated,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            upsertPreservingCreatedAt(docRef, createMap, updateMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteBatchHistory(batchId: String): Result<Unit> {
        var path = "users/unauthenticated/batch_history"
        return try {
            val uid = requireUserId()
            val docId = FinanceCloudValidator.sanitizeFirestoreDocId(batchId)
            val docRef = userDoc(uid).collection("batch_history").document(docId)
            path = docRef.path
            docRef.delete().awaitFirestore()
            knownExistingDocPaths.remove(docRef.path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun sessionArchiveDocId(sessionId: String): String =
        FinanceCloudValidator.sanitizeFirestoreDocId("sess_${sessionId.trim()}").take(128)

    suspend fun syncSessionArchives(sessions: List<SessionArchiveEntity>): Result<Unit> {
        if (sessions.isEmpty()) return Result.success(Unit)
        val uid = try {
            requireUserId().also { ensurePathCacheForUid(it) }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val colRef = userDoc(uid).collection("session_archive")
        val ops = sessions.take(200).mapNotNull { s ->
            val rawId = s.sessionId.trim()
            if (rawId.isBlank()) return@mapNotNull null
            val docId = sessionArchiveDocId(rawId)
            val cleanTs = s.timestamp.coerceAtLeast(0L)
            val updateMap = mapOf(
                "sessionId" to rawId.take(120),
                "username" to s.username.trim().take(120),
                "ipAddress" to s.ipAddress.trim().take(100),
                "macAddress" to s.macAddress.trim().take(64),
                "online" to s.isOnline,
                "loginTime" to s.loginTime.trim().take(80),
                "logoutTime" to s.logoutTime.trim().take(80),
                "duration" to s.duration.trim().take(60),
                "bytesIn" to s.bytesIn.coerceAtLeast(0L),
                "bytesOut" to s.bytesOut.coerceAtLeast(0L),
                "totalBytes" to s.totalBytes.coerceAtLeast(0L),
                "terminateReason" to s.terminateReason.trim().take(200),
                "profile" to s.profile.trim().take(120),
                "price" to s.price.trim().take(60),
                "nodeName" to s.nodeName.trim().take(120),
                "deviceModel" to s.deviceModel.trim().take(120),
                "deviceBrand" to s.deviceBrand.trim().take(80),
                "deviceCategory" to s.deviceCategory.trim().take(60),
                "packageLimitBytes" to s.packageLimitBytes.coerceAtLeast(0L),
                "quotaExhausted" to s.isQuotaExhausted,
                "localTimestamp" to cleanTs,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createMap = updateMap + mapOf(
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp()
            )
            Triple(docId, createMap, updateMap)
        }
        return batchUpsertByDocIds(colRef, ops)
    }

    fun loginHistoryDocId(entry: UserLoginHistoryEntity): String {
        val safeUser = FinanceCloudValidator.sanitizeFirestoreDocId(entry.username)
        return "lh_${entry.timestamp.coerceAtLeast(0L)}_$safeUser".take(128)
    }

    suspend fun syncUserLoginHistories(entries: List<UserLoginHistoryEntity>): Result<Unit> {
        if (entries.isEmpty()) return Result.success(Unit)
        val uid = try {
            requireUserId().also { ensurePathCacheForUid(it) }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val colRef = userDoc(uid).collection("user_login_history")
        val ops = entries.take(150).mapNotNull { e ->
            if (e.username.isBlank()) return@mapNotNull null
            val docId = loginHistoryDocId(e)
            val cleanTs = e.timestamp.coerceAtLeast(0L)
            val updateMap = mapOf(
                "historyKey" to docId,
                "username" to e.username.trim().take(120),
                "loginTime" to e.loginTime.trim().take(80),
                "logoutTime" to e.logoutTime.trim().take(80),
                "duration" to e.duration.trim().take(60),
                "bytesIn" to e.bytesIn.coerceAtLeast(0L),
                "bytesOut" to e.bytesOut.coerceAtLeast(0L),
                "totalBytes" to e.totalBytes.coerceAtLeast(0L),
                "ipAddress" to e.ipAddress.trim().take(100),
                "macAddress" to e.macAddress.trim().take(64),
                "deviceModel" to e.deviceModel.trim().take(120),
                "deviceBrand" to e.deviceBrand.trim().take(80),
                "deviceCategory" to e.deviceCategory.trim().take(60),
                "nodeName" to e.nodeName.trim().take(120),
                "profile" to e.profile.trim().take(120),
                "price" to e.price.trim().take(60),
                "terminateReason" to e.terminateReason.trim().take(200),
                "packageLimitBytes" to e.packageLimitBytes.coerceAtLeast(0L),
                "localTimestamp" to cleanTs,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createMap = updateMap + mapOf(
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp()
            )
            Triple(docId, createMap, updateMap)
        }
        return batchUpsertByDocIds(colRef, ops)
    }

    fun errorLogDocId(log: RouterErrorLogEntity): String {
        val safeOp = FinanceCloudValidator.sanitizeFirestoreDocId(log.operation)
        return "err_${log.timestamp.coerceAtLeast(0L)}_$safeOp".take(128)
    }

    suspend fun syncRouterErrorLogs(logs: List<RouterErrorLogEntity>): Result<Unit> {
        if (logs.isEmpty()) return Result.success(Unit)
        val uid = try {
            requireUserId().also { ensurePathCacheForUid(it) }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val colRef = userDoc(uid).collection("router_error_logs")
        val ops = logs.take(50).map { log ->
            val docId = errorLogDocId(log)
            val cleanTs = log.timestamp.coerceAtLeast(0L)
            val updateMap = mapOf(
                "errorKey" to docId,
                "localTimestamp" to cleanTs,
                "operation" to log.operation.trim().ifBlank { "ERROR" }.take(80),
                "errorMessage" to log.errorMessage.trim().take(500),
                "details" to log.details.trim().take(500),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createMap = updateMap + mapOf(
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp()
            )
            Triple(docId, createMap, updateMap)
        }
        return batchUpsertByDocIds(colRef, ops)
    }

    fun systemEventLogDocId(log: SystemEventLogEntity): String {
        val safeAct = FinanceCloudValidator.sanitizeFirestoreDocId(log.actionType).take(32)
        val safeTarget = FinanceCloudValidator.sanitizeFirestoreDocId(log.targetName).take(48)
        return "evt_${log.timestamp.coerceAtLeast(0L)}_${safeAct}_$safeTarget".take(128)
    }

    suspend fun syncSystemEventLogs(logs: List<SystemEventLogEntity>): Result<Unit> {
        if (logs.isEmpty()) return Result.success(Unit)
        val uid = try {
            requireUserId().also { ensurePathCacheForUid(it) }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val colRef = userDoc(uid).collection("system_event_logs")
        val ops = logs.take(100).map { log ->
            val docId = systemEventLogDocId(log)
            val cleanTs = log.timestamp.coerceAtLeast(0L)
            val updateMap = mapOf(
                "eventKey" to docId,
                "localTimestamp" to cleanTs,
                "actionType" to log.actionType.trim().ifBlank { "حدث" }.take(80),
                "targetType" to log.targetType.trim().take(80),
                "targetName" to log.targetName.trim().take(150),
                "description" to log.description.trim().take(600),
                "operatorUsername" to log.operatorUsername.trim().take(100),
                "routerIp" to log.routerIp.trim().take(200),
                "status" to log.status.trim().ifBlank { "SUCCESS" }.take(40),
                "details" to log.details.trim().take(600),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createMap = updateMap + mapOf(
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp()
            )
            Triple(docId, createMap, updateMap)
        }
        return batchUpsertByDocIds(colRef, ops)
    }

    fun routerTaskDocId(task: RouterTaskEntity): String {
        val safeType = FinanceCloudValidator.sanitizeFirestoreDocId(task.taskType).take(32)
        val safeCard = FinanceCloudValidator.sanitizeFirestoreDocId(task.cardName).take(48)
        return "tsk_${task.createdAt.coerceAtLeast(0L)}_${safeType}_$safeCard".take(128)
    }

    suspend fun syncRouterTasks(tasks: List<RouterTaskEntity>): Result<Unit> {
        if (tasks.isEmpty()) return Result.success(Unit)
        val uid = try {
            requireUserId().also { ensurePathCacheForUid(it) }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val colRef = userDoc(uid).collection("router_tasks")
        val ops = tasks.take(100).map { task ->
            val docId = routerTaskDocId(task)
            val cleanStatus = task.status.trim().takeIf {
                it in setOf("PENDING", "PROCESSING", "FAILED", "COMPLETED")
            } ?: "PENDING"
            val cleanMode = task.targetMode.trim().takeIf {
                it in setOf("API", "PLATFORM")
            } ?: "API"
            val updateMap = mapOf(
                "taskKey" to docId,
                "taskType" to task.taskType.trim().ifBlank { "EDIT_CARD" }.take(60),
                "cardId" to task.cardId.trim().take(120),
                "cardName" to task.cardName.trim().take(120),
                "payloadJson" to task.payloadJson.take(10_000),
                "localCreatedAt" to task.createdAt.coerceAtLeast(0L),
                "retryCount" to task.retryCount.coerceIn(0, 100).toLong(),
                "maxRetries" to task.maxRetries.coerceIn(1, 100).toLong(),
                "nextAttemptTimestamp" to task.nextAttemptTimestamp.coerceAtLeast(0L),
                "status" to cleanStatus,
                "lastError" to task.lastError.orEmpty().take(500),
                "routerIp" to task.routerIp.trim().take(200),
                "targetMode" to cleanMode,
                "actorUid" to task.actorUid.trim().take(128),
                "actorName" to task.actorName.trim().take(120),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createMap = updateMap + mapOf(
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp()
            )
            Triple(docId, createMap, updateMap)
        }
        return batchUpsertByDocIds(colRef, ops)
    }

    suspend fun syncMonthlyProfits(summaries: List<MonthlySalesSummary>): Result<Unit> {
        if (summaries.isEmpty()) return Result.success(Unit)
        var path = "users/unauthenticated/monthly_profits"
        return try {
            val uid = requireUserId()
            ensurePathCacheForUid(uid)
            val colRef = userDoc(uid).collection("monthly_profits")
            path = colRef.path
            val existingDocs = colRef.get().awaitFirestore().documents.associateBy {
                knownExistingDocPaths.add(it.reference.path)
                it.id
            }

            val batch = db.batch()
            var ops = 0
            for (summary in summaries) {
                val candidate = FinanceCloudValidator.validateMonthlySummaryForUpload(summary, uid) ?: continue
                val existingDoc = existingDocs[candidate.monthKey]
                val existingParsed = existingDoc?.let { parseMonthlyProfitDoc(it) }
                if (existingParsed != null) {
                    val existingHasData = existingParsed.totalRevenue > 0.0 ||
                        existingParsed.soldCardsCount > 0L ||
                        existingParsed.totalCardsCount > 0L ||
                        existingParsed.totalBytesConsumed > 0L
                    if (!candidate.hasMeaningfulData() && existingHasData) {
                        continue // Zero-clobber protection
                    }
                    if (candidate.isEquivalentToCloud(existingParsed)) {
                        continue // Skip unchanged writes
                    }
                    val updatePayload = candidate.toUpdateMap().toMutableMap().apply {
                        put("updatedAt", FieldValue.serverTimestamp())
                    }
                    batch.update(colRef.document(candidate.monthKey), updatePayload)
                    knownExistingDocPaths.add(colRef.document(candidate.monthKey).path)
                    ops++
                } else {
                    val createPayload = candidate.toCreateMap().toMutableMap().apply {
                        put("createdAt", FieldValue.serverTimestamp())
                        put("updatedAt", FieldValue.serverTimestamp())
                    }
                    batch.set(colRef.document(candidate.monthKey), createPayload)
                    knownExistingDocPaths.add(colRef.document(candidate.monthKey).path)
                    ops++
                }
            }
            if (ops > 0) {
                batch.commit().awaitFirestore()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun syncMonthlyProfitEntities(entities: List<MonthlyProfitRecordEntity>): Result<Unit> {
        if (entities.isEmpty()) return Result.success(Unit)
        val summaries = entities.map { entity ->
            val parsedBreakdown = RouterCacheManager.parsePackageBreakdownJson(entity.packageBreakdownJson)
            val resolvedBreakdown = if (parsedBreakdown.isNotEmpty()) {
                parsedBreakdown
            } else if (entity.topSellingProfile.isNotBlank()) {
                listOf(
                    MonthlyPackageSales(
                        packageName = entity.topSellingProfile,
                        cardsSold = entity.soldCardsCount,
                        totalRevenue = entity.totalRevenue,
                        netProfit = entity.netProfit,
                        sharePercentage = 100f
                    )
                )
            } else {
                emptyList()
            }
            MonthlySalesSummary(
                monthKey = entity.monthKey,
                monthName = entity.monthNameAr,
                totalRevenue = entity.totalRevenue,
                totalCost = entity.totalCost,
                netProfit = entity.netProfit,
                totalCardsSold = entity.soldCardsCount,
                totalCardsGenerated = entity.totalCardsCount,
                totalBytesConsumed = entity.totalBytesConsumed,
                packageBreakdown = resolvedBreakdown
            )
        }
        return syncMonthlyProfits(summaries)
    }

    private companion object {
        const val TAG = "FirestoreCloudSyncRepo"
    }
}
