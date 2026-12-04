package com.example.data.cloud

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.local.AppDao
import com.example.data.local.LocalSecretCipher
import com.example.data.local.RouterCacheManager
import com.example.data.local.RouterSnapshot
import com.example.data.local.SavedRouterEntity
import com.example.data.local.WorkspaceMemberCacheEntity
import com.example.data.local.WorkspaceQuotaCardEntity
import com.example.data.local.WorkspaceSettlementCacheEntity
import com.example.data.model.HotspotCard
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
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
import java.security.MessageDigest
import java.util.Date
import java.util.Locale
import java.util.UUID

class FirestoreWorkspaceRepository(
    private val context: Context,
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUid(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("يجب تسجيل الدخول بحساب Google أولاً.")
    }

    private fun workspaceDoc(ownerUid: String): DocumentReference =
        db.collection("workspaces").document(ownerUid)

    fun safeDocId(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        return cleaned.take(120).ifBlank { "id_${sha256Short(raw)}" }
    }

    private fun sha256Short(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(20)
    }

    fun inviteDocId(ownerUid: String, memberEmail: String): String {
        val cleanEmail = memberEmail.trim().lowercase(Locale.US)
        return "inv_${sha256Short("${ownerUid}_$cleanEmail")}"
    }

    fun quotaDocId(memberUid: String, routerIpOrKey: String, cardName: String): String {
        return "q_${sha256Short("${memberUid}_${routerIpOrKey.trim().lowercase(Locale.US)}_${cardName.trim()}")}"
    }

    fun sharedRouterDocId(routerIpOrKey: String, isPlatformMode: Boolean = false): String {
        val prefix = if (isPlatformMode) "p_" else "r_"
        return safeDocId("$prefix${routerIpOrKey.trim()}")
    }

    fun generateInviteCode(): String {
        val digits = (1000..9999).random()
        return "NM-$digits"
    }

    // -------------------------------------------------------------------------
    // Real-time Listeners (Owner)
    // -------------------------------------------------------------------------

    fun observeOwnerInvites(ownerUid: String): Flow<List<CloudWorkspaceInvite>> = flow {
        val currentUid = requireUid()
        check(currentUid == ownerUid) { "Refusing stale owner invites listener." }
        val col = db.collection("workspace_invites").whereEqualTo("ownerUid", ownerUid)
        val path = "workspace_invites"
        emitAll(
            col.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudWorkspaceInvite::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }.sortedByDescending { it.updatedAt?.toDate()?.time ?: 0L }
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, ownerUid)
                }
        )
    }

    fun observeWorkspaceMembers(ownerUid: String): Flow<List<CloudWorkspaceMember>> = flow {
        val currentUid = requireUid()
        check(currentUid == ownerUid) { "Refusing stale workspace members listener." }
        val col = workspaceDoc(ownerUid).collection("members")
        val path = col.path
        emitAll(
            col.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudWorkspaceMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }.sortedByDescending { it.updatedAt?.toDate()?.time ?: 0L }
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, ownerUid)
                }
        )
    }

    fun observeSettlementRequestsByOwner(ownerUid: String): Flow<List<CloudSettlementRequest>> = flow {
        val currentUid = requireUid()
        check(currentUid == ownerUid) { "Refusing stale settlement listener." }
        val col = workspaceDoc(ownerUid).collection("settlement_requests")
        val path = col.path
        emitAll(
            col.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudSettlementRequest::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }.sortedWith(
                        compareByDescending<CloudSettlementRequest> {
                            SettlementStatus.fromRaw(it.status) == SettlementStatus.PENDING
                        }.thenByDescending {
                            it.createdAt?.toDate()?.time ?: 0L
                        }
                    )
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, ownerUid)
                }
        )
    }

    fun observeMemberActivities(ownerUid: String): Flow<List<CloudWorkspaceActivity>> = flow {
        val currentUid = requireUid()
        check(currentUid == ownerUid) { "Refusing stale activity listener." }
        val col = workspaceDoc(ownerUid).collection("member_activity")
        val path = col.path
        emitAll(
            col.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudWorkspaceActivity::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }.take(150)
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, ownerUid)
                }
        )
    }

    // -------------------------------------------------------------------------
    // Real-time Listeners (Sub-User)
    // -------------------------------------------------------------------------

    fun observeOwnMembership(ownerUid: String, memberUid: String): Flow<CloudWorkspaceMember?> = flow {
        val currentUid = requireUid()
        check(currentUid == memberUid) { "Refusing stale own membership listener." }
        val docRef = workspaceDoc(ownerUid).collection("members").document(memberUid)
        val path = docRef.path
        emitAll(
            docRef.snapshots()
                .map { snap ->
                    if (!snap.exists()) null
                    else snap.toObject(CloudWorkspaceMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.GET, path, memberUid)
                }
        )
    }

    fun observeOwnInvite(inviteId: String, memberUid: String): Flow<CloudWorkspaceInvite?> = flow {
        val currentUid = requireUid()
        check(currentUid == memberUid) { "Refusing stale invite listener." }
        val docRef = db.collection("workspace_invites").document(inviteId)
        val path = docRef.path
        emitAll(
            docRef.snapshots()
                .map { snap ->
                    if (!snap.exists()) null
                    else snap.toObject(CloudWorkspaceInvite::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.GET, path, memberUid)
                }
        )
    }

    fun observeOwnQuotaCards(ownerUid: String, memberUid: String): Flow<List<CloudAssignedQuotaCard>> = flow {
        val currentUid = requireUid()
        check(currentUid == memberUid) { "Refusing stale quota listener." }
        val query = workspaceDoc(ownerUid).collection("assigned_quotas")
            .whereEqualTo("memberUid", memberUid)
        val path = "workspaces/$ownerUid/assigned_quotas"
        emitAll(
            query.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudAssignedQuotaCard::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }.sortedByDescending { it.assignedAt }
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, memberUid)
                }
        )
    }

    fun observeOwnSettlements(ownerUid: String, memberUid: String): Flow<List<CloudSettlementRequest>> = flow {
        val currentUid = requireUid()
        check(currentUid == memberUid) { "Refusing stale own settlement listener." }
        val query = workspaceDoc(ownerUid).collection("settlement_requests")
            .whereEqualTo("memberUid", memberUid)
        val path = "workspaces/$ownerUid/settlement_requests"
        emitAll(
            query.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudSettlementRequest::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, memberUid)
                }
        )
    }

    fun observeAllowedSharedRouters(ownerUid: String, memberUid: String): Flow<List<CloudSharedRouter>> = flow {
        val currentUid = requireUid()
        check(currentUid == memberUid) { "Refusing stale shared router listener." }
        val query = workspaceDoc(ownerUid).collection("shared_routers")
            .whereArrayContains("allowedMemberUids", memberUid)
        val path = "workspaces/$ownerUid/shared_routers"
        emitAll(
            query.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudSharedRouter::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, memberUid)
                }
        )
    }

    fun observeAllowedSharedInventories(ownerUid: String, memberUid: String): Flow<List<CloudSharedInventory>> = flow {
        val currentUid = requireUid()
        check(currentUid == memberUid) { "Refusing stale shared inventory listener." }
        val query = workspaceDoc(ownerUid).collection("shared_inventories")
            .whereArrayContains("allowedMemberUids", memberUid)
        val path = "workspaces/$ownerUid/shared_inventories"
        emitAll(
            query.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull {
                        it.toObject(CloudSharedInventory::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }
                }
                .catch { error ->
                    unwrapAndLog(error, OperationType.LIST, path, memberUid)
                }
        )
    }

    suspend fun fetchSharedInventoryChunks(ownerUid: String, routerDocId: String): List<CloudInventoryChunk> {
        if (ownerUid.isBlank() || routerDocId.isBlank()) return emptyList()
        val path = "workspaces/$ownerUid/shared_inventories/$routerDocId/chunks"
        return try {
            requireUid()
            val snap = workspaceDoc(ownerUid)
                .collection("shared_inventories")
                .document(routerDocId)
                .collection("chunks")
                .get()
                .awaitFirestore()
            snap.documents.mapNotNull {
                it.toObject(CloudInventoryChunk::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }.sortedBy { it.chunkIndex }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("FirestoreWorkspaceRepo", "fetchSharedInventoryChunks failed at $path: ${e.message}")
            emptyList()
        }
    }

    // -------------------------------------------------------------------------
    // Owner Actions: Invites, Permissions, Quotas, Settlements, Shared Routers
    // -------------------------------------------------------------------------

    suspend fun createOrUpdateMemberInvite(
        ownerUid: String,
        ownerEmail: String,
        ownerDisplayName: String,
        workspaceName: String,
        memberEmailRaw: String,
        memberDisplayName: String,
        inviteCodeInput: String,
        roleTemplate: WorkspaceRoleTemplate,
        permissions: Set<WorkspacePermission>,
        allowedRouterKeys: List<String>,
        creditLimit: Double,
        creditLimitEnforced: Boolean,
        discountPercent: Double,
        parentLicenseStatus: LicenseStatus,
        parentExpiresAtMs: Long
    ): Result<CloudWorkspaceInvite> {
        val cleanEmail = memberEmailRaw.trim().lowercase(Locale.US).take(200)
        if (!cleanEmail.contains("@") || cleanEmail.length < 4) {
            return Result.failure(IllegalArgumentException("يرجى إدخال بريد Google صحيح للعضو"))
        }
        val docId = inviteDocId(ownerUid, cleanEmail)
        val inviteRef = db.collection("workspace_invites").document(docId)
        val path = inviteRef.path

        return try {
            val uid = requireUid()
            check(uid == ownerUid) { "Only workspace owner can manage invites." }
            val existingSnap = inviteRef.get().awaitFirestore()
            val existingInvite = existingSnap.toObject(
                CloudWorkspaceInvite::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )

            val cleanWorkspace = workspaceName.trim().ifBlank { "مساحة عمل NetManager" }.take(120)
            val cleanMemberName = memberDisplayName.trim()
                .ifBlank { cleanEmail.substringBefore("@").ifBlank { "عضو الفريق" } }
                .take(120)
            val cleanCode = inviteCodeInput.trim().uppercase(Locale.US)
                .ifBlank { existingInvite?.inviteCode?.takeIf { it.isNotBlank() } ?: generateInviteCode() }
                .take(32)
            val permKeys = permissions.map { it.key }.distinct().take(20)
            val routerKeys = allowedRouterKeys
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .ifEmpty { listOf("*") }
                .take(50)
            val boundedCredit = creditLimit.coerceIn(0.0, 1_000_000_000.0)
            val boundedDiscount = discountPercent.coerceIn(0.0, 100.0)
            val effectiveExpiresMs = parentExpiresAtMs.coerceAtLeast(0L)

            if (!existingSnap.exists()) {
                val payload = mapOf(
                    "ownerUid" to ownerUid,
                    "ownerEmail" to ownerEmail.trim().take(200),
                    "ownerDisplayName" to ownerDisplayName.trim().take(120),
                    "workspaceName" to cleanWorkspace,
                    "memberEmail" to cleanEmail,
                    "memberDisplayName" to cleanMemberName,
                    "memberUid" to "",
                    "inviteCode" to cleanCode,
                    "roleTemplate" to roleTemplate.key,
                    "permissions" to permKeys,
                    "allowedRouterKeys" to routerKeys,
                    "creditLimit" to boundedCredit,
                    "creditLimitEnforced" to creditLimitEnforced,
                    "discountPercent" to boundedDiscount,
                    "status" to WorkspaceMemberStatus.INVITED.name,
                    "parentLicenseStatus" to parentLicenseStatus.name,
                    "parentExpiresAtMs" to effectiveExpiresMs,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                inviteRef.set(payload).awaitFirestore()
            } else {
                val nextStatus = if (existingInvite?.memberUid.isNullOrBlank()) {
                    WorkspaceMemberStatus.INVITED.name
                } else if (existingInvite?.status == WorkspaceMemberStatus.REVOKED.name) {
                    WorkspaceMemberStatus.ACTIVE.name
                } else {
                    existingInvite?.status ?: WorkspaceMemberStatus.ACTIVE.name
                }
                val batch = db.batch()
                batch.update(
                    inviteRef,
                    mapOf(
                        "ownerEmail" to ownerEmail.trim().take(200),
                        "ownerDisplayName" to ownerDisplayName.trim().take(120),
                        "workspaceName" to cleanWorkspace,
                        "memberDisplayName" to cleanMemberName,
                        "inviteCode" to cleanCode,
                        "roleTemplate" to roleTemplate.key,
                        "permissions" to permKeys,
                        "allowedRouterKeys" to routerKeys,
                        "creditLimit" to boundedCredit,
                        "creditLimitEnforced" to creditLimitEnforced,
                        "discountPercent" to boundedDiscount,
                        "status" to nextStatus,
                        "parentLicenseStatus" to parentLicenseStatus.name,
                        "parentExpiresAtMs" to effectiveExpiresMs,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                val claimedMemberUid = existingInvite?.memberUid.orEmpty()
                if (claimedMemberUid.isNotBlank()) {
                    val memberRef = workspaceDoc(ownerUid).collection("members").document(claimedMemberUid)
                    batch.update(
                        memberRef,
                        mapOf(
                            "memberDisplayName" to cleanMemberName,
                            "workspaceName" to cleanWorkspace,
                            "roleTemplate" to roleTemplate.key,
                            "permissions" to permKeys,
                            "allowedRouterKeys" to routerKeys,
                            "creditLimit" to boundedCredit,
                            "creditLimitEnforced" to creditLimitEnforced,
                            "discountPercent" to boundedDiscount,
                            "status" to if (nextStatus == WorkspaceMemberStatus.INVITED.name) WorkspaceMemberStatus.ACTIVE.name else nextStatus,
                            "parentLicenseStatus" to parentLicenseStatus.name,
                            "parentExpiresAtMs" to effectiveExpiresMs,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                batch.commit().awaitFirestore()
            }

            val finalSnap = inviteRef.get().awaitFirestore()
            val saved = finalSnap.toObject(
                CloudWorkspaceInvite::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: CloudWorkspaceInvite(
                id = docId,
                ownerUid = ownerUid,
                ownerEmail = ownerEmail.trim(),
                ownerDisplayName = ownerDisplayName.trim(),
                workspaceName = cleanWorkspace,
                memberEmail = cleanEmail,
                memberDisplayName = cleanMemberName,
                memberUid = existingInvite?.memberUid.orEmpty(),
                inviteCode = cleanCode,
                roleTemplate = roleTemplate.key,
                permissions = permKeys,
                allowedRouterKeys = routerKeys,
                creditLimit = boundedCredit,
                creditLimitEnforced = creditLimitEnforced,
                discountPercent = boundedDiscount,
                status = existingInvite?.status ?: WorkspaceMemberStatus.INVITED.name,
                parentLicenseStatus = parentLicenseStatus.name,
                parentExpiresAtMs = effectiveExpiresMs
            )
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun setMemberStatus(
        ownerUid: String,
        inviteId: String,
        memberUid: String,
        status: WorkspaceMemberStatus
    ): Result<Unit> {
        val inviteRef = db.collection("workspace_invites").document(inviteId)
        val path = inviteRef.path
        return try {
            val uid = requireUid()
            check(uid == ownerUid) { "Only workspace owner can change member status." }
            val batch = db.batch()
            if (inviteId.isNotBlank()) {
                val inviteStatus = if (memberUid.isBlank() && status == WorkspaceMemberStatus.ACTIVE) {
                    WorkspaceMemberStatus.INVITED.name
                } else {
                    status.name
                }
                batch.update(
                    inviteRef,
                    mapOf(
                        "status" to inviteStatus,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            if (memberUid.isNotBlank()) {
                val memberRef = workspaceDoc(ownerUid).collection("members").document(memberUid)
                batch.update(
                    memberRef,
                    mapOf(
                        "status" to status.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().awaitFirestore()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun syncOwnerLicenseToTeam(
        ownerUid: String,
        licenseStatus: LicenseStatus,
        expiresAtMs: Long
    ) {
        try {
            if (auth.currentUser?.uid != ownerUid) return
            val safeExpires = expiresAtMs.coerceAtLeast(0L)
            val invites = db.collection("workspace_invites")
                .whereEqualTo("ownerUid", ownerUid)
                .get()
                .awaitFirestore()
            val members = workspaceDoc(ownerUid).collection("members")
                .get()
                .awaitFirestore()
            if (invites.isEmpty && members.isEmpty) return

            val batch = db.batch()
            var ops = 0
            invites.documents.forEach { doc ->
                val curStatus = doc.getString("parentLicenseStatus")
                val curExp = doc.getLong("parentExpiresAtMs") ?: -1L
                if (curStatus != licenseStatus.name || curExp != safeExpires) {
                    batch.update(
                        doc.reference,
                        mapOf(
                            "parentLicenseStatus" to licenseStatus.name,
                            "parentExpiresAtMs" to safeExpires,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    ops++
                }
            }
            members.documents.forEach { doc ->
                val curStatus = doc.getString("parentLicenseStatus")
                val curExp = doc.getLong("parentExpiresAtMs") ?: -1L
                if (curStatus != licenseStatus.name || curExp != safeExpires) {
                    batch.update(
                        doc.reference,
                        mapOf(
                            "parentLicenseStatus" to licenseStatus.name,
                            "parentExpiresAtMs" to safeExpires,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    ops++
                }
            }
            if (ops > 0) {
                batch.commit().awaitFirestore()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("FirestoreWorkspaceRepo", "syncOwnerLicenseToTeam mirror skipped: ${e.message}")
        }
    }

    suspend fun assignQuotaCardsToMember(
        ownerUid: String,
        member: CloudWorkspaceMember,
        routerKey: String,
        routerIp: String,
        cardsWithPrice: List<Pair<HotspotCard, Double>>
    ): Result<Int> {
        if (cardsWithPrice.isEmpty()) return Result.success(0)
        val memberRef = workspaceDoc(ownerUid).collection("members").document(member.memberUid)
        val path = "workspaces/$ownerUid/assigned_quotas"
        return try {
            val uid = requireUid()
            check(uid == ownerUid) { "Only workspace owner can assign card quotas." }
            val nowMs = System.currentTimeMillis()
            var totalAddedAmount = 0.0
            var totalAddedCount = 0

            cardsWithPrice.chunked(350).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { (card, price) ->
                    val safePrice = price.coerceIn(0.0, 1_000_000_000.0)
                    val docId = quotaDocId(member.memberUid, routerIp.ifBlank { routerKey }, card.name)
                    val qRef = workspaceDoc(ownerUid).collection("assigned_quotas").document(docId)
                    batch.set(
                        qRef,
                        mapOf(
                            "ownerUid" to ownerUid,
                            "memberUid" to member.memberUid,
                            "memberEmail" to member.memberEmail.take(200),
                            "memberName" to member.memberDisplayName.take(120),
                            "routerKey" to routerKey.take(128),
                            "routerIp" to routerIp.ifBlank { routerKey }.take(200),
                            "cardName" to card.name.trim().take(120),
                            "cardPassword" to card.password.take(120),
                            "profileName" to card.profile.take(120),
                            "batchId" to card.comment.take(120),
                            "priceAmount" to safePrice,
                            "discountPercent" to member.discountPercent.coerceIn(0.0, 100.0),
                            "sold" to false,
                            "soldAt" to 0L,
                            "assignedAt" to nowMs,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    totalAddedAmount += safePrice
                    totalAddedCount += 1
                }
                batch.commit().awaitFirestore()
            }

            db.runTransaction { tx ->
                val snap = tx.get(memberRef)
                val curAssigned = snap.getDouble("totalAssignedAmount") ?: member.totalAssignedAmount
                val curCount = snap.getLong("assignedCardsCount") ?: member.assignedCardsCount
                tx.update(
                    memberRef,
                    mapOf(
                        "totalAssignedAmount" to (curAssigned + totalAddedAmount),
                        "assignedCardsCount" to (curCount + totalAddedCount),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.awaitFirestore()

            Result.success(totalAddedCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun processSettlementRequest(
        ownerUid: String,
        request: CloudSettlementRequest,
        approve: Boolean,
        ownerNote: String
    ): Result<Unit> {
        val reqRef = workspaceDoc(ownerUid).collection("settlement_requests").document(request.id)
        val memberRef = workspaceDoc(ownerUid).collection("members").document(request.memberUid)
        val path = reqRef.path
        return try {
            val uid = requireUid()
            check(uid == ownerUid) { "Only workspace owner can confirm cashbox settlements." }
            val cleanNote = ownerNote.trim().take(300)
            val targetStatus = if (approve) SettlementStatus.APPROVED.name else SettlementStatus.REJECTED.name

            db.runTransaction { tx ->
                val reqSnap = tx.get(reqRef)
                if (!reqSnap.exists()) throw IllegalStateException("طلب التوريد غير موجود")
                val curStatus = reqSnap.getString("status")
                if (curStatus != SettlementStatus.PENDING.name) {
                    throw IllegalStateException("تمت معالجة هذا الطلب مسبقاً")
                }
                val memberSnap = if (approve) tx.get(memberRef) else null

                tx.update(
                    reqRef,
                    mapOf(
                        "status" to targetStatus,
                        "ownerNote" to cleanNote,
                        "processedAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                if (approve && memberSnap != null && memberSnap.exists()) {
                    val curSettled = memberSnap.getDouble("totalSettledAmount") ?: 0.0
                    tx.update(
                        memberRef,
                        mapOf(
                            "totalSettledAmount" to (curSettled + request.amount),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.awaitFirestore()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun publishSharedRouterAndInventory(
        ownerUid: String,
        router: SavedRouterEntity,
        snapshot: RouterSnapshot?,
        members: List<CloudWorkspaceMember>
    ) {
        try {
            if (auth.currentUser?.uid != ownerUid) return
            if (router.ipAddress.isBlank()) return
            val routerKey = router.ipAddress.trim()
            val allowedUids = members
                .filter { member ->
                    WorkspaceMemberStatus.fromRaw(member.status) == WorkspaceMemberStatus.ACTIVE &&
                        (member.allowedRouterKeys.isEmpty() ||
                            member.allowedRouterKeys.contains("*") ||
                            member.allowedRouterKeys.any {
                                it.equals(routerKey, ignoreCase = true) ||
                                    it.equals(router.name.trim(), ignoreCase = true)
                            })
                }
                .map { it.memberUid }
                .filter { it.isNotBlank() }
                .distinct()
                .take(60)

            val plainPass = LocalSecretCipher.decryptLocal(router.password)
            val cloudPass = LocalSecretCipher.encryptForCloud(plainPass, ownerUid).take(380)
            val isPlatform = router.isPlatformMode || router.connectionKind == "WEB_PORTAL" || router.connectionKind == "SESSION_EXTRACTED"
            val docId = sharedRouterDocId(routerKey, isPlatform)
            val routerRef = workspaceDoc(ownerUid).collection("shared_routers").document(docId)
            val existingRouter = routerRef.get().awaitFirestore()
            val routerPayload = mutableMapOf<String, Any>(
                "ownerUid" to ownerUid,
                "routerKey" to routerKey.take(128),
                "name" to router.name.ifBlank { routerKey }.take(120),
                "ipAddress" to router.ipAddress.take(200),
                "port" to router.port.toLong().coerceIn(1L, 65535L),
                "username" to router.username.take(100),
                "password" to cloudPass,
                "useHttps" to router.useHttps,
                "connectionKind" to router.connectionKind.ifBlank { "AUTO_MIKROTIK" },
                "platformBaseUrl" to router.platformBaseUrl.take(500),
                "platformEndpointsJson" to router.platformEndpointsJson.take(50000),
                "platformMode" to router.isPlatformMode,
                "allowedMemberUids" to allowedUids,
                "lastSyncedAt" to router.lastConnectedTime.coerceAtLeast(0L),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!existingRouter.exists()) {
                routerPayload["createdAt"] = FieldValue.serverTimestamp()
                routerRef.set(routerPayload).awaitFirestore()
            } else {
                routerPayload.remove("ownerUid")
                routerRef.update(routerPayload).awaitFirestore()
            }

            if (snapshot != null && !snapshot.isDemo) {
                val invRef = workspaceDoc(ownerUid).collection("shared_inventories").document(docId)
                val existingInv = invRef.get().awaitFirestore()
                val chunks = RouterCacheManager.serializeCardsChunks(snapshot.cards, maxChunkBytes = 620_000)
                    .take(50)
                val primaryCardsJson = chunks.firstOrNull() ?: "[]"
                val chunkCount = chunks.size.coerceAtLeast(1).toLong()
                val profilesJson = RouterCacheManager.serializeProfilesJson(snapshot.profiles, maxBytes = 120_000)
                val nodesJson = RouterCacheManager.serializeNodesJson(snapshot.nodes, maxBytes = 120_000)
                val serversJson = RouterCacheManager.serializeServersJson(snapshot.servers, maxBytes = 60_000)
                val resourceJson = RouterCacheManager.serializeResourceJson(snapshot.resource).take(16_000)

                val invPayload = mutableMapOf<String, Any>(
                    "ownerUid" to ownerUid,
                    "routerKey" to routerKey.take(128),
                    "routerIp" to router.ipAddress.take(200),
                    "routerName" to snapshot.routerName.ifBlank { router.name }.take(120),
                    "connectionKind" to router.connectionKind.ifBlank { "AUTO_MIKROTIK" },
                    "platformBaseUrl" to router.platformBaseUrl.take(500),
                    "platformEndpointsJson" to router.platformEndpointsJson.take(50000),
                    "cardsCount" to snapshot.cards.size.toLong(),
                    "profilesCount" to snapshot.profiles.size.toLong(),
                    "nodesCount" to snapshot.nodes.size.toLong(),
                    "chunkCount" to chunkCount,
                    "cardsJson" to primaryCardsJson,
                    "profilesJson" to profilesJson,
                    "nodesJson" to nodesJson,
                    "serversJson" to serversJson,
                    "resourceJson" to resourceJson,
                    "allowedMemberUids" to allowedUids,
                    "snapshotTimestamp" to snapshot.timestamp.coerceAtLeast(0L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!existingInv.exists()) {
                    invPayload["createdAt"] = FieldValue.serverTimestamp()
                    invRef.set(invPayload).awaitFirestore()
                } else {
                    invPayload.remove("ownerUid")
                    invRef.update(invPayload).awaitFirestore()
                }

                // Write or clean overflow chunks in subcollection
                val chunksCol = invRef.collection("chunks")
                val existingChunkDocs = runCatching { chunksCol.get().awaitFirestore().documents }.getOrDefault(emptyList())
                val existingChunkIds = existingChunkDocs.map { it.id }.toSet()
                val neededOverflowIndices = (1 until chunks.size)
                val writeBatch = db.batch()
                var batchOps = 0
                for (idx in neededOverflowIndices) {
                    val cDocId = "chunk_$idx"
                    val cRef = chunksCol.document(cDocId)
                    if (existingChunkIds.contains(cDocId)) {
                        writeBatch.update(
                            cRef,
                            mapOf(
                                "routerKey" to routerKey.take(128),
                                "chunkIndex" to idx.toLong(),
                                "chunkCount" to chunkCount,
                                "cardsJson" to chunks[idx],
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    } else {
                        writeBatch.set(
                            cRef,
                            mapOf(
                                "userId" to ownerUid,
                                "routerKey" to routerKey.take(128),
                                "chunkIndex" to idx.toLong(),
                                "chunkCount" to chunkCount,
                                "cardsJson" to chunks[idx],
                                "createdAt" to FieldValue.serverTimestamp(),
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                    batchOps++
                }
                val staleIds = existingChunkIds.filter { cid ->
                    val idx = cid.removePrefix("chunk_").toIntOrNull()
                    idx == null || idx !in neededOverflowIndices
                }
                staleIds.forEach { staleId ->
                    writeBatch.delete(chunksCol.document(staleId))
                    batchOps++
                }
                if (batchOps > 0) {
                    writeBatch.commit().awaitFirestore()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("FirestoreWorkspaceRepo", "publishSharedRouterAndInventory failed for ${router.ipAddress}: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Sub-User Actions: Binding Lookup, Claiming, Settlements, Sales
    // -------------------------------------------------------------------------

    sealed interface WorkspaceLookupResult {
        data object NoMembership : WorkspaceLookupResult
        data class FoundBinding(val binding: CloudMemberBinding) : WorkspaceLookupResult
        data class FoundInvite(val invite: CloudWorkspaceInvite) : WorkspaceLookupResult
        data class InvalidInviteCode(val message: String) : WorkspaceLookupResult
    }

    suspend fun findBindingOrInvitesForUser(
        uid: String,
        email: String,
        optionalInviteCode: String = ""
    ): Result<WorkspaceLookupResult> {
        val cleanEmail = email.trim().lowercase(Locale.US)
        val cleanCode = optionalInviteCode.trim().uppercase(Locale.US)
        return try {
            val currentUid = requireUid()
            check(currentUid == uid) { "Auth UID mismatch." }

            // 1) If an explicit invite code was entered, check email-matching invites first
            if (cleanEmail.isNotBlank()) {
                val invitesSnap = db.collection("workspace_invites")
                    .whereEqualTo("memberEmail", cleanEmail)
                    .get()
                    .awaitFirestore()

                val invites = invitesSnap.documents.mapNotNull {
                    it.toObject(CloudWorkspaceInvite::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }.filter {
                    WorkspaceMemberStatus.fromRaw(it.status) != WorkspaceMemberStatus.REVOKED
                }

                if (cleanCode.isNotBlank()) {
                    val codeMatch = invites.firstOrNull {
                        it.inviteCode.trim().equals(cleanCode, ignoreCase = true)
                    }
                    return if (codeMatch != null) {
                        Result.success(WorkspaceLookupResult.FoundInvite(codeMatch))
                    } else {
                        Result.success(
                            WorkspaceLookupResult.InvalidInviteCode(
                                "كود الدعوة غير مطابق للبريد ($cleanEmail) أو انتهت صلاحيته."
                            )
                        )
                    }
                }

                val bindingSnap = db.collection("member_bindings").document(uid).get().awaitFirestore()
                if (bindingSnap.exists()) {
                    val binding = bindingSnap.toObject(
                        CloudMemberBinding::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                    if (binding != null && WorkspaceMemberStatus.fromRaw(binding.status) != WorkspaceMemberStatus.REVOKED) {
                        return Result.success(WorkspaceLookupResult.FoundBinding(binding))
                    }
                }

                val bestInvite = invites.firstOrNull {
                    WorkspaceMemberStatus.fromRaw(it.status) == WorkspaceMemberStatus.ACTIVE
                } ?: invites.firstOrNull()
                if (bestInvite != null) {
                    return Result.success(WorkspaceLookupResult.FoundInvite(bestInvite))
                }
            } else {
                val bindingSnap = db.collection("member_bindings").document(uid).get().awaitFirestore()
                if (bindingSnap.exists()) {
                    val binding = bindingSnap.toObject(
                        CloudMemberBinding::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                    if (binding != null && WorkspaceMemberStatus.fromRaw(binding.status) != WorkspaceMemberStatus.REVOKED) {
                        return Result.success(WorkspaceLookupResult.FoundBinding(binding))
                    }
                }
            }

            Result.success(WorkspaceLookupResult.NoMembership)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "workspace_invites")
            Result.failure(e)
        }
    }

    suspend fun claimInviteAndBind(
        uid: String,
        email: String,
        displayName: String,
        invite: CloudWorkspaceInvite
    ): Result<CloudWorkspaceMember> {
        val inviteRef = db.collection("workspace_invites").document(invite.id)
        val memberRef = workspaceDoc(invite.ownerUid).collection("members").document(uid)
        val bindingRef = db.collection("member_bindings").document(uid)
        return try {
            val currentUid = requireUid()
            check(currentUid == uid) { "Auth UID mismatch claiming invite." }

            val cleanDisplay = displayName.trim()
                .ifBlank { invite.memberDisplayName }
                .ifBlank { email.substringBefore("@").ifBlank { "عضو" } }
                .take(120)

            val existingMemberSnap = memberRef.get().awaitFirestore()
            val existingBindingSnap = bindingRef.get().awaitFirestore()

            val batch = db.batch()
            if (invite.memberUid != uid || invite.status != WorkspaceMemberStatus.ACTIVE.name) {
                batch.update(
                    inviteRef,
                    mapOf(
                        "memberUid" to uid,
                        "memberDisplayName" to cleanDisplay,
                        "status" to WorkspaceMemberStatus.ACTIVE.name,
                        "claimedAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            if (!existingMemberSnap.exists()) {
                batch.set(
                    memberRef,
                    mapOf(
                        "ownerUid" to invite.ownerUid,
                        "memberUid" to uid,
                        "inviteId" to invite.id,
                        "memberEmail" to invite.memberEmail.ifBlank { email.trim().lowercase(Locale.US) },
                        "memberDisplayName" to cleanDisplay,
                        "workspaceName" to invite.workspaceName,
                        "roleTemplate" to invite.roleTemplate,
                        "permissions" to invite.permissions,
                        "allowedRouterKeys" to invite.allowedRouterKeys,
                        "creditLimit" to invite.creditLimit,
                        "creditLimitEnforced" to invite.creditLimitEnforced,
                        "discountPercent" to invite.discountPercent,
                        "totalAssignedAmount" to 0.0,
                        "totalSoldAmount" to 0.0,
                        "totalSettledAmount" to 0.0,
                        "assignedCardsCount" to 0L,
                        "soldCardsCount" to 0L,
                        "status" to WorkspaceMemberStatus.ACTIVE.name,
                        "parentLicenseStatus" to invite.parentLicenseStatus,
                        "parentExpiresAtMs" to invite.parentExpiresAtMs,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            if (!existingBindingSnap.exists()) {
                batch.set(
                    bindingRef,
                    mapOf(
                        "memberUid" to uid,
                        "ownerUid" to invite.ownerUid,
                        "inviteId" to invite.id,
                        "workspaceName" to invite.workspaceName,
                        "roleTemplate" to invite.roleTemplate,
                        "status" to WorkspaceMemberStatus.ACTIVE.name,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            } else {
                batch.update(
                    bindingRef,
                    mapOf(
                        "ownerUid" to invite.ownerUid,
                        "inviteId" to invite.id,
                        "workspaceName" to invite.workspaceName,
                        "roleTemplate" to invite.roleTemplate,
                        "status" to WorkspaceMemberStatus.ACTIVE.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            batch.commit().awaitFirestore()
            val refreshed = memberRef.get().awaitFirestore()
            val member = refreshed.toObject(
                CloudWorkspaceMember::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: throw IllegalStateException("تعذر قراءة بيانات العضو بعد ربط الدعوة.")
            Result.success(member)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, memberRef.path)
            Result.failure(e)
        }
    }

    suspend fun fetchMemberAndInviteSnapshot(
        ownerUid: String,
        memberUid: String,
        inviteId: String
    ): Result<Pair<CloudWorkspaceMember?, CloudWorkspaceInvite?>> {
        return try {
            val mSnap = workspaceDoc(ownerUid).collection("members").document(memberUid).get().awaitFirestore()
            val iSnap = if (inviteId.isNotBlank()) {
                db.collection("workspace_invites").document(inviteId).get().awaitFirestore()
            } else null

            val member = mSnap.toObject(CloudWorkspaceMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val invite = iSnap?.toObject(CloudWorkspaceInvite::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            Result.success(member to invite)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "workspaces/$ownerUid/members/$memberUid")
            Result.failure(e)
        }
    }

    suspend fun submitSettlementRequest(
        scope: WorkspaceSessionScope,
        amount: Double,
        note: String
    ): Result<CloudSettlementRequest> {
        val reqId = "stl_${UUID.randomUUID().toString().replace("-", "").take(18)}"
        val reqRef = workspaceDoc(scope.ownerUid).collection("settlement_requests").document(reqId)
        val path = reqRef.path
        return try {
            val uid = requireUid()
            check(uid == scope.memberUid) { "Member UID mismatch submitting settlement." }
            val boundedAmount = amount.coerceIn(0.01, 1_000_000_000.0)
            val cleanNote = note.trim().take(300)
            reqRef.set(
                mapOf(
                    "ownerUid" to scope.ownerUid,
                    "memberUid" to uid,
                    "memberEmail" to scope.memberEmail.take(200),
                    "memberName" to scope.memberDisplayName.ifBlank { "الموزع" }.take(120),
                    "amount" to boundedAmount,
                    "note" to cleanNote,
                    "status" to SettlementStatus.PENDING.name,
                    "ownerNote" to "",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).awaitFirestore()

            logWorkspaceActivity(
                scope = scope,
                actionType = "طلب توريد صندوق",
                targetName = "${boundedAmount.toInt()}",
                description = "إرسال طلب توريد مبلغ $boundedAmount${if (cleanNote.isNotBlank()) " • $cleanNote" else ""}",
                amount = boundedAmount
            )

            Result.success(
                CloudSettlementRequest(
                    id = reqId,
                    ownerUid = scope.ownerUid,
                    memberUid = uid,
                    memberEmail = scope.memberEmail,
                    memberName = scope.memberDisplayName,
                    amount = boundedAmount,
                    note = cleanNote,
                    status = SettlementStatus.PENDING.name,
                    createdAt = Timestamp(Date())
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun syncSubUserCardSale(
        scope: WorkspaceSessionScope,
        quotaId: String?,
        cardName: String,
        profileName: String,
        salePrice: Double,
        soldAtMs: Long,
        offlineQueued: Boolean
    ): Result<Unit> {
        val ownerUid = scope.ownerUid
        val memberUid = scope.memberUid
        val memberRef = workspaceDoc(ownerUid).collection("members").document(memberUid)
        return try {
            val uid = requireUid()
            check(uid == memberUid) { "Member UID mismatch recording sale." }

            if (!quotaId.isNullOrBlank()) {
                val qRef = workspaceDoc(ownerUid).collection("assigned_quotas").document(quotaId)
                val qSnap = qRef.get().awaitFirestore()
                if (qSnap.exists() && qSnap.getBoolean("sold") == false) {
                    qRef.update(
                        mapOf(
                            "sold" to true,
                            "soldAt" to soldAtMs.coerceAtLeast(1L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).awaitFirestore()
                }
            }

            val safePrice = salePrice.coerceAtLeast(0.0)
            db.runTransaction { tx ->
                val snap = tx.get(memberRef)
                if (snap.exists()) {
                    val curSold = snap.getDouble("totalSoldAmount") ?: 0.0
                    val curCount = snap.getLong("soldCardsCount") ?: 0L
                    tx.update(
                        memberRef,
                        mapOf(
                            "totalSoldAmount" to (curSold + safePrice),
                            "soldCardsCount" to (curCount + 1L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.awaitFirestore()

            logWorkspaceActivity(
                scope = scope,
                actionType = if (offlineQueued) "بيع أوفلاين من الحصة" else "بيع وتفعيل كرت",
                targetName = cardName,
                description = "كرت $cardName • باقة $profileName (${safePrice.toInt()})",
                amount = safePrice
            )

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, memberRef.path)
            Result.failure(e)
        }
    }

    suspend fun logWorkspaceActivity(
        scope: WorkspaceSessionScope,
        actionType: String,
        targetName: String,
        description: String,
        amount: Double = 0.0
    ) {
        if (!scope.isSubUser || scope.ownerUid.isBlank() || scope.memberUid.isBlank()) return
        val actId = "act_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val actRef = workspaceDoc(scope.ownerUid).collection("member_activity").document(actId)
        try {
            if (auth.currentUser?.uid != scope.memberUid) return
            actRef.set(
                mapOf(
                    "ownerUid" to scope.ownerUid,
                    "actorUid" to scope.memberUid,
                    "actorEmail" to scope.memberEmail.take(200),
                    "actorName" to scope.memberDisplayName.ifBlank { scope.memberEmail.substringBefore("@") }.take(120),
                    "actorRole" to scope.roleTemplate.key,
                    "actionType" to actionType.take(80),
                    "targetName" to targetName.take(120),
                    "description" to description.take(400),
                    "amount" to amount.coerceIn(0.0, 1_000_000_000.0),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).awaitFirestore()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Non-blocking audit log
        }
    }

    // -------------------------------------------------------------------------
    // Local Room Cache Helpers for Offline Sub-User Enforcement
    // -------------------------------------------------------------------------

    suspend fun saveLocalMemberCache(dao: AppDao, scope: WorkspaceSessionScope, serverNowMs: Long) {
        if (!scope.isSubUser || scope.memberUid.isBlank()) return
        dao.insertOrUpdateWorkspaceMemberCache(
            WorkspaceMemberCacheEntity(
                memberUid = scope.memberUid,
                ownerUid = scope.ownerUid,
                ownerEmail = scope.ownerEmail,
                workspaceName = scope.workspaceName,
                memberEmail = scope.memberEmail,
                memberDisplayName = scope.memberDisplayName,
                inviteId = scope.inviteId,
                roleTemplate = scope.roleTemplate.key,
                permissionsCsv = scope.permissions.joinToString(",") { it.key },
                allowedRouterKeysCsv = scope.allowedRouterKeys.joinToString(","),
                creditLimit = scope.creditLimit,
                creditLimitEnforced = scope.creditLimitEnforced,
                discountPercent = scope.discountPercent,
                totalAssignedAmount = scope.totalAssignedAmount,
                totalSoldAmount = scope.totalSoldAmount,
                totalSettledAmount = scope.totalSettledAmount,
                assignedCardsCount = scope.assignedCardsCount,
                soldCardsCount = scope.soldCardsCount,
                memberStatus = scope.memberStatus.name,
                parentLicenseStatus = scope.parentLicenseStatus.name,
                parentExpiresAtMs = scope.parentExpiresAtMs,
                lastVerifiedServerMs = serverNowMs,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun loadLocalMemberCache(dao: AppDao, memberUid: String): WorkspaceSessionScope? {
        val cached = dao.getWorkspaceMemberCache(memberUid) ?: return null
        val perms = cached.permissionsCsv
            .split(",")
            .mapNotNull { WorkspacePermission.fromKey(it) }
            .toSet()
        val routers = cached.allowedRouterKeysCsv
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()
            .ifEmpty { setOf("*") }
        return WorkspaceSessionScope(
            isSubUser = true,
            ownerUid = cached.ownerUid,
            ownerEmail = cached.ownerEmail,
            workspaceName = cached.workspaceName,
            memberUid = cached.memberUid,
            memberEmail = cached.memberEmail,
            memberDisplayName = cached.memberDisplayName,
            roleTemplate = WorkspaceRoleTemplate.fromKey(cached.roleTemplate),
            permissions = perms,
            allowedRouterKeys = routers,
            creditLimit = cached.creditLimit,
            creditLimitEnforced = cached.creditLimitEnforced,
            discountPercent = cached.discountPercent,
            totalAssignedAmount = cached.totalAssignedAmount,
            totalSoldAmount = cached.totalSoldAmount,
            totalSettledAmount = cached.totalSettledAmount,
            assignedCardsCount = cached.assignedCardsCount,
            soldCardsCount = cached.soldCardsCount,
            memberStatus = WorkspaceMemberStatus.fromRaw(cached.memberStatus),
            parentLicenseStatus = LicenseStatus.fromRaw(cached.parentLicenseStatus),
            parentExpiresAtMs = cached.parentExpiresAtMs,
            inviteId = cached.inviteId
        )
    }

    suspend fun cacheQuotaCards(dao: AppDao, memberUid: String, cloudCards: List<CloudAssignedQuotaCard>) {
        val localById = dao.getWorkspaceQuotaCardsSync(memberUid).associateBy { it.quotaId }
        val merged = cloudCards.map { card ->
            val existingLocal = localById[card.id]
            val localUnsyncedSold = existingLocal?.sold == true && existingLocal.pendingCloudSync && !card.sold
            WorkspaceQuotaCardEntity(
                quotaId = card.id,
                ownerUid = card.ownerUid,
                memberUid = card.memberUid,
                routerKey = card.routerKey,
                routerIp = card.routerIp,
                cardName = card.cardName,
                cardPassword = card.cardPassword,
                profileName = card.profileName,
                batchId = card.batchId,
                priceAmount = card.priceAmount,
                discountPercent = card.discountPercent,
                sold = card.sold || localUnsyncedSold,
                soldAt = if (localUnsyncedSold) existingLocal!!.soldAt else card.soldAt,
                assignedAt = card.assignedAt,
                pendingCloudSync = localUnsyncedSold
            )
        }
        dao.insertOrUpdateWorkspaceQuotaCards(merged)
    }

    suspend fun cacheSettlements(dao: AppDao, items: List<CloudSettlementRequest>) {
        val entities = items.map { req ->
            WorkspaceSettlementCacheEntity(
                requestId = req.id,
                ownerUid = req.ownerUid,
                memberUid = req.memberUid,
                memberEmail = req.memberEmail,
                memberName = req.memberName,
                amount = req.amount,
                note = req.note,
                status = req.status,
                ownerNote = req.ownerNote,
                createdAtMs = req.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
                processedAtMs = req.processedAt?.toDate()?.time ?: 0L
            )
        }
        dao.insertOrUpdateWorkspaceSettlements(entities)
    }

    private fun unwrapAndLog(error: Throwable, op: OperationType, path: String, expectedUid: String) {
        val fsError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsError == null && error is CancellationException) throw error
        val ex = fsError ?: (error as? Exception)
        if (ex != null && auth.currentUser?.uid == expectedUid) {
            handleFirestoreError(ex, op, path)
        }
        throw error
    }
}
