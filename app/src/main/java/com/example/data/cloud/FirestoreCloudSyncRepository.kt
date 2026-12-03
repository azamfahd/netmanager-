package com.example.data.cloud

import android.content.Context
import com.example.R
import com.example.data.local.BatchHistoryEntity
import com.example.data.local.MonthlyProfitRecordEntity
import com.example.data.local.PackagePricingEntity
import com.example.data.local.PosAgentEntity
import com.example.data.local.PosCardAssignmentEntity
import com.example.data.local.PosPaymentEntity
import com.example.data.local.RouterCacheManager
import com.example.data.local.RouterSnapshot
import com.example.data.local.SavedRouterEntity
import com.example.data.model.FinanceCloudValidator
import com.example.data.model.MonthlyPackageSales
import com.example.data.model.MonthlyPackageSalesCloud
import com.example.data.model.MonthlyProfitCloudRecord
import com.example.data.model.MonthlyProfitValidationResult
import com.example.data.model.MonthlySalesSummary
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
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

class FirestoreCloudSyncRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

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
        val path = "users/$uid/$collectionName"
        emitAll(
            userDoc(uid).collection(collectionName)
                .snapshots()
                .map { snapshot -> mapper(snapshot.documents) }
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
            val existingSnap = docRef.get().awaitFirestore()
            if (existingSnap.exists()) {
                docRef.update(updateMap).awaitFirestore()
            } else {
                docRef.set(createMap).awaitFirestore()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun upsertUserProfile(email: String, displayName: String): Result<Unit> {
        var path = "users/unauthenticated/profile/account"
        return try {
            val uid = requireUserId()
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
        return if (cleanIp.isNotBlank()) {
            FinanceCloudValidator.sanitizeFirestoreDocId("r_$cleanIp")
        } else {
            "router_${router.id}"
        }
    }

    suspend fun syncSavedRouter(router: SavedRouterEntity): Result<Unit> {
        var path = "users/unauthenticated/saved_routers"
        return try {
            val uid = requireUserId()
            val docId = routerDocId(router)
            val docRef = userDoc(uid).collection("saved_routers").document(docId)
            path = docRef.path
            val cleanName = router.name.trim().ifBlank { router.ipAddress.trim().ifBlank { "Router" } }.take(120)
            val cleanIp = router.ipAddress.trim().ifBlank { "0.0.0.0" }.take(200)
            val cleanPort = router.port.coerceIn(1, 65535).toLong()
            val cleanUser = router.username.trim().take(100)
            val cleanPass = router.password.take(200).takeIf { it.isNotEmpty() }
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
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun routerInventoryDocId(ipOrKey: String): String {
        val clean = ipOrKey.trim().ifBlank { "default" }
        return FinanceCloudValidator.sanitizeFirestoreDocId("inv_$clean").take(128)
    }

    suspend fun syncRouterInventory(
        snapshot: RouterSnapshot,
        connectionKind: String = "AUTO_MIKROTIK",
        platformBaseUrl: String = "",
        platformEndpointsJson: String = ""
    ): Result<Unit> {
        if (snapshot.isDemo || snapshot.ipAddress.isBlank()) return Result.success(Unit)
        var path = "users/unauthenticated/router_inventories"
        return try {
            val uid = requireUserId()
            val docId = routerInventoryDocId(snapshot.ipAddress)
            val docRef = userDoc(uid).collection("router_inventories").document(docId)
            path = docRef.path

            val cleanIp = snapshot.ipAddress.trim().take(200)
            val cleanName = snapshot.routerName.trim().ifBlank { cleanIp }.take(120)
            val cleanKind = connectionKind.trim().takeIf {
                it in setOf("AUTO_MIKROTIK", "API_VIA_PLATFORM", "SESSION_EXTRACTED", "WEB_PORTAL")
            } ?: "AUTO_MIKROTIK"
            val cleanBaseUrl = platformBaseUrl.trim().take(500)
            val cleanEndpoints = platformEndpointsJson.take(50_000)

            // Guard combined document size safely below 1 MiB limit
            val cardsJson = RouterCacheManager.serializeCardsJson(snapshot.cards, maxBytes = 650_000)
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
                "cardsJson" to cardsJson,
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
                "cardsJson" to cardsJson,
                "profilesJson" to profilesJson,
                "nodesJson" to nodesJson,
                "serversJson" to serversJson,
                "resourceJson" to resourceJson,
                "snapshotTimestamp" to ts,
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

    suspend fun deleteRouterInventory(ipOrKey: String): Result<Unit> {
        var path = "users/unauthenticated/router_inventories"
        return try {
            val uid = requireUserId()
            val docId = routerInventoryDocId(ipOrKey)
            val docRef = userDoc(uid).collection("router_inventories").document(docId)
            path = docRef.path
            docRef.delete().awaitFirestore()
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
            val colRef = userDoc(uid).collection("pos_card_assignments")
            path = colRef.path
            val existingDocs = colRef.get().awaitFirestore().documents.associateBy { it.id }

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
            val docId = FinanceCloudValidator.sanitizeFirestoreDocId(batchEntity.batchId)
            val docRef = userDoc(uid).collection("batch_history").document(docId)
            path = docRef.path
            val cleanBatchId = batchEntity.batchId.trim().ifBlank { docId }.take(120)
            val cleanName = batchEntity.name.trim().ifBlank { cleanBatchId }.take(150)
            val cleanProfile = batchEntity.profileName.trim().take(120)
            val cleanCount = batchEntity.cardCount.coerceIn(0, 100_000).toLong()
            val cleanPrice = batchEntity.price.trim().take(60)
            val cleanCreated = batchEntity.createdAt.coerceAtLeast(0L)

            val createMap = mapOf(
                "userId" to uid,
                "batchId" to cleanBatchId,
                "name" to cleanName,
                "profileName" to cleanProfile,
                "cardCount" to cleanCount,
                "price" to cleanPrice,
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
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun syncMonthlyProfits(summaries: List<MonthlySalesSummary>): Result<Unit> {
        if (summaries.isEmpty()) return Result.success(Unit)
        var path = "users/unauthenticated/monthly_profits"
        return try {
            val uid = requireUserId()
            val colRef = userDoc(uid).collection("monthly_profits")
            path = colRef.path
            val existingDocs = colRef.get().awaitFirestore().documents.associateBy { it.id }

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
                    ops++
                } else {
                    val createPayload = candidate.toCreateMap().toMutableMap().apply {
                        put("createdAt", FieldValue.serverTimestamp())
                        put("updatedAt", FieldValue.serverTimestamp())
                    }
                    batch.set(colRef.document(candidate.monthKey), createPayload)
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
            MonthlySalesSummary(
                monthKey = entity.monthKey,
                monthName = entity.monthNameAr,
                totalRevenue = entity.totalRevenue,
                totalCost = entity.totalCost,
                netProfit = entity.netProfit,
                totalCardsSold = entity.soldCardsCount,
                totalCardsGenerated = entity.totalCardsCount,
                totalBytesConsumed = entity.totalBytesConsumed,
                packageBreakdown = if (entity.topSellingProfile.isNotBlank()) {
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
            )
        }
        return syncMonthlyProfits(summaries)
    }
}
