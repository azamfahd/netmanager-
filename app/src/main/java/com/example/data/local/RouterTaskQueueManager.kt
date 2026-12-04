package com.example.data.local

import android.content.Context
import android.util.Log
import com.example.data.model.HotspotActiveUser
import com.example.data.model.HotspotCard
import com.example.data.model.HotspotProfile
import com.example.data.network.MikrotikRepository
import com.example.data.network.PlatformBridgeEngine
import com.example.data.network.PlatformEndpointMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

data class QueueProcessingResult(
    val processedCount: Int = 0,
    val successCount: Int = 0,
    val failedCount: Int = 0,
    val remainingPendingCount: Int = 0,
    val message: String = ""
)

class RouterTaskQueueManager(
    private val appDao: AppDao,
    private val appContext: Context? = null,
    private val onTaskPersisted: ((RouterTaskEntity) -> Unit)? = null
) {
    private val TAG = "RouterTaskQueue"
    private val queueMutex = Mutex()

    private val _isProcessing = MutableStateFlow(false)
    val isProcessing: StateFlow<Boolean> = _isProcessing.asStateFlow()

    private val _lastProcessResult = MutableStateFlow<QueueProcessingResult?>(null)
    val lastProcessResult: StateFlow<QueueProcessingResult?> = _lastProcessResult.asStateFlow()

    suspend fun enqueueAddCard(
        card: HotspotCard,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (card.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(card.name, RouterTaskEntity.TYPE_CREATE_CARD)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce CREATE_CARD failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createAddCardTask(card, routerIp, targetMode)
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued CREATE_CARD task #$insertedId for card ${card.name} ($targetMode)")
            insertedId
        }
    }

    /**
     * Enqueue a card edit/update operation to be executed on the router or platform.
     */
    suspend fun enqueueEditCard(
        card: HotspotCard,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (card.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(card.name, RouterTaskEntity.TYPE_EDIT_CARD)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce EDIT_CARD failed: ${e.message}")
                }
            }

            val task = RouterTaskEntity.createEditTask(card, routerIp, targetMode)
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued EDIT_CARD task #$insertedId for card ${card.name} ($targetMode)")
            insertedId
        }
    }

    /**
     * Enqueue a card deletion operation to be executed on the router or platform.
     */
    suspend fun enqueueDeleteCard(
        cardId: String,
        cardName: String,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            // Deleting a card supersedes all pending edits/toggles/reactivations/creations for this card
            if (cardName.isNotBlank()) {
                try {
                    appDao.deleteTasksByCardName(cardName)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce DELETE_CARD failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createDeleteTask(cardId, cardName, routerIp, targetMode)
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued DELETE_CARD task #$insertedId for card $cardName ($targetMode)")
            insertedId
        }
    }

    /**
     * Enqueue a toggle disabled operation (coalesces previous pending toggle for same card).
     */
    suspend fun enqueueToggleDisabled(
        cardId: String,
        cardName: String,
        targetDisabled: Boolean,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (cardName.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(cardName, RouterTaskEntity.TYPE_TOGGLE_CARD)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce TOGGLE_CARD failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createToggleTask(cardId, cardName, targetDisabled, routerIp, targetMode)
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued TOGGLE_CARD task #$insertedId for card $cardName ($targetMode)")
            insertedId
        }
    }

    /**
     * Enqueue a card reactivation operation (coalesces duplicates).
     */
    suspend fun enqueueReactivateCard(
        card: HotspotCard,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (card.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(card.name, RouterTaskEntity.TYPE_REACTIVATE_CARD)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce REACTIVATE_CARD failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createReactivateTask(card, routerIp, targetMode)
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued REACTIVATE_CARD task #$insertedId for card ${card.name} ($targetMode)")
            insertedId
        }
    }

    /**
     * Enqueue a card verification and activation operation (coalesces duplicates).
     */
    suspend fun enqueueVerifyAndActivateCard(
        card: HotspotCard,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (card.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(card.name, RouterTaskEntity.TYPE_VERIFY_ACTIVATE_CARD)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce VERIFY_ACTIVATE_CARD failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createVerifyActivateTask(card, routerIp, targetMode)
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued VERIFY_ACTIVATE_CARD task #$insertedId for card ${card.name} ($targetMode)")
            insertedId
        }
    }

    suspend fun enqueueAddProfile(
        profile: HotspotProfile,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (profile.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(profile.name, RouterTaskEntity.TYPE_ADD_PROFILE)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce ADD_PROFILE failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createAddProfileTask(
                name = profile.name,
                sharedUsers = profile.sharedUsers,
                rateLimit = profile.rateLimit,
                sessionTimeout = profile.sessionTimeout,
                keepaliveTimeout = profile.keepaliveTimeout,
                price = profile.price,
                source = profile.source,
                routerIp = routerIp,
                targetMode = targetMode
            )
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued ADD_PROFILE task #$insertedId for ${profile.name} ($targetMode)")
            insertedId
        }
    }

    suspend fun enqueueUpdateProfile(
        profile: HotspotProfile,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (profile.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(profile.name, RouterTaskEntity.TYPE_UPDATE_PROFILE)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce UPDATE_PROFILE failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createUpdateProfileTask(
                profileId = profile.id,
                name = profile.name,
                sharedUsers = profile.sharedUsers,
                rateLimit = profile.rateLimit,
                sessionTimeout = profile.sessionTimeout,
                keepaliveTimeout = profile.keepaliveTimeout,
                source = profile.source,
                routerIp = routerIp,
                targetMode = targetMode
            )
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued UPDATE_PROFILE task #$insertedId for ${profile.name} ($targetMode)")
            insertedId
        }
    }

    suspend fun enqueueDeleteProfile(
        profile: HotspotProfile,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (profile.name.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(profile.name, RouterTaskEntity.TYPE_DELETE_PROFILE)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce DELETE_PROFILE failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createDeleteProfileTask(
                profileId = profile.id,
                name = profile.name,
                source = profile.source,
                routerIp = routerIp,
                targetMode = targetMode
            )
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued DELETE_PROFILE task #$insertedId for ${profile.name} ($targetMode)")
            insertedId
        }
    }

    suspend fun enqueueKickUser(
        user: HotspotActiveUser,
        routerIp: String = "",
        targetMode: String = RouterTaskEntity.MODE_API
    ): Long {
        return withContext(Dispatchers.IO) {
            if (user.user.isNotBlank()) {
                try {
                    appDao.deletePendingTasksByCardAndType(user.user, RouterTaskEntity.TYPE_KICK_USER)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Coalesce KICK_USER failed: ${e.message}")
                }
            }
            val task = RouterTaskEntity.createKickUserTask(
                userId = user.id,
                username = user.user,
                address = user.address,
                macAddress = user.macAddress,
                routerIp = routerIp,
                targetMode = targetMode
            )
            val insertedId = appDao.insertTask(task)
            onTaskPersisted?.invoke(task.copy(id = insertedId))
            Log.d(TAG, "Enqueued KICK_USER task #$insertedId for ${user.user} ($targetMode)")
            insertedId
        }
    }

    /**
     * Process pending tasks in queue using Exponential Backoff retry mechanism.
     * Only processes tasks where nextAttemptTimestamp <= current system time.
     */
    suspend fun processPendingTasks(repository: MikrotikRepository): QueueProcessingResult {
        return withContext(Dispatchers.IO) {
            if (!queueMutex.tryLock()) {
                Log.d(TAG, "Queue processing already in progress, skipping concurrent run.")
                return@withContext QueueProcessingResult(message = "المعالجة قيد التشغيل بالفعل")
            }

            _isProcessing.value = true
            var successCount = 0
            var failedCount = 0
            var processedCount = 0

            try {
                val now = System.currentTimeMillis()
                val tasks = appDao.getPendingTasksReady(now)

                if (tasks.isEmpty()) {
                    val totalPending = appDao.getPendingTaskCount()
                    val result = QueueProcessingResult(
                        processedCount = 0,
                        remainingPendingCount = totalPending,
                        message = if (totalPending > 0) "المهام المعلقة قيد انتظار موعد إعادة المحاولة التالي" else "طابور المهام فارغ"
                    )
                    _lastProcessResult.value = result
                    return@withContext result
                }

                Log.d(TAG, "Found ${tasks.size} ready pending tasks to process.")

                for (task in tasks) {
                    processedCount++
                    appDao.updateTaskStatus(task.id, RouterTaskEntity.STATUS_PROCESSING)

                    val execResult = executeTaskOnRouter(task, repository)
                    if (execResult.isSuccess) {
                        successCount++
                        appDao.deleteTaskById(task.id)
                        Log.d(TAG, "Task #${task.id} (${task.taskType}) completed successfully and removed from queue.")
                    } else {
                        failedCount++
                        val errorMsg = execResult.exceptionOrNull()?.message ?: "خطأ غير محدد في الراوتر"
                        val nextRetry = task.retryCount + 1

                        if (nextRetry >= task.maxRetries) {
                            Log.w(TAG, "Task #${task.id} exceeded max retries ($nextRetry/${task.maxRetries}). Marking as FAILED.")
                            val failedTask = task.copy(
                                status = RouterTaskEntity.STATUS_FAILED,
                                retryCount = nextRetry,
                                lastError = errorMsg
                            )
                            appDao.updateTask(failedTask)
                            onTaskPersisted?.invoke(failedTask)
                        } else {
                            val nextAttemptTime = RouterTaskEntity.calculateNextAttempt(nextRetry)
                            val delaySeconds = (nextAttemptTime - System.currentTimeMillis()) / 1000
                            Log.d(TAG, "Task #${task.id} failed: $errorMsg. Scheduled retry #$nextRetry after ${delaySeconds}s (Exponential Backoff).")
                            val retriedTask = task.copy(
                                status = RouterTaskEntity.STATUS_PENDING,
                                retryCount = nextRetry,
                                nextAttemptTimestamp = nextAttemptTime,
                                lastError = errorMsg
                            )
                            appDao.updateTask(retriedTask)
                            onTaskPersisted?.invoke(retriedTask)
                        }
                    }
                }

                val remainingPending = appDao.getPendingTaskCount()
                val summaryMessage = when {
                    processedCount == 0 -> "لا توجد عمليات مؤجلة جاهزة"
                    failedCount == 0 -> "تم تنفيذ $successCount عملية على الراوتر بنجاح!"
                    successCount == 0 -> "تعذر تنفيذ $failedCount عملية، سيتم إعادة المحاولة تلقائياً"
                    else -> "تم تنفيذ $successCount عملية بنجاح، وتأجيل $failedCount للمحاولة لاحقاً"
                }

                val finalResult = QueueProcessingResult(
                    processedCount = processedCount,
                    successCount = successCount,
                    failedCount = failedCount,
                    remainingPendingCount = remainingPending,
                    message = summaryMessage
                )
                _lastProcessResult.value = finalResult
                finalResult
            } catch (e: Exception) {
                Log.e(TAG, "Error while processing router task queue: ${e.message}", e)
                val result = QueueProcessingResult(
                    processedCount = processedCount,
                    successCount = successCount,
                    failedCount = failedCount,
                    remainingPendingCount = appDao.getPendingTaskCount(),
                    message = "خطأ أثناء معالجة الطابور: ${e.message}"
                )
                _lastProcessResult.value = result
                result
            } finally {
                _isProcessing.value = false
                queueMutex.unlock()
            }
        }
    }

    /**
     * Executes an individual task against either a custom Platform HTTP bridge (MODE_PLATFORM)
     * or MikrotikRepository (MODE_API).
     */
    private suspend fun executeTaskOnRouter(task: RouterTaskEntity, repository: MikrotikRepository): Result<Boolean> {
        return try {
            if (task.targetMode == RouterTaskEntity.MODE_PLATFORM) {
                val savedRouter = if (task.routerIp.isNotBlank()) {
                    appDao.getSavedRouterByIpAndMode(task.routerIp, true)
                        ?: appDao.getSavedRouterByIp(task.routerIp)
                } else null
                val lookupHost = savedRouter?.platformBaseUrl?.ifBlank { savedRouter.ipAddress } ?: task.routerIp
                val savedBridge = appContext?.let { ctx ->
                    if (lookupHost.isNotBlank()) WebPortalCacheManager.loadBridgeConfig(ctx, lookupHost) else null
                }
                val baseUrl = savedRouter?.platformBaseUrl?.takeIf { it.isNotBlank() }
                    ?: savedBridge?.platformHost?.takeIf { it.isNotBlank() }?.let { "https://$it" }
                    ?: ""
                if (baseUrl.isBlank()) {
                    return Result.failure(Exception("رابط المنصة غير متوفر لتنفيذ العملية المؤجلة"))
                }
                val endpointsRaw = savedBridge?.endpointsJson?.ifBlank { null }
                    ?: savedRouter?.platformEndpointsJson.orEmpty()
                val endpointMap = PlatformEndpointMap.fromJsonString(endpointsRaw)
                return PlatformBridgeEngine.executePlatformMutation(
                    baseUrl = baseUrl,
                    endpointMap = endpointMap,
                    cookieHeader = savedBridge?.cookieHeader.orEmpty(),
                    authTokensJson = savedBridge?.authTokensJson.orEmpty(),
                    taskType = task.taskType,
                    payloadJson = task.payloadJson
                )
            }

            when (task.taskType) {
                RouterTaskEntity.TYPE_CREATE_CARD -> {
                    val card = RouterTaskEntity.parseCardFromPayload(task.payloadJson)
                        ?: return Result.failure(Exception("تعذر استخراج بيانات الكرت الجديد"))
                    repository.addSingleCard(card)
                }
                RouterTaskEntity.TYPE_EDIT_CARD -> {
                    val card = RouterTaskEntity.parseCardFromPayload(task.payloadJson)
                        ?: return Result.failure(Exception("تعذر استخراج بيانات الكرت من الحمولة المحفوظة"))
                    repository.updateCard(card)
                }
                RouterTaskEntity.TYPE_DELETE_CARD -> {
                    repository.deleteCard(task.cardId, task.cardName)
                }
                RouterTaskEntity.TYPE_TOGGLE_CARD -> {
                    val json = JSONObject(task.payloadJson)
                    val targetDisabled = json.optBoolean("disabled", false)
                    val currentDisabled = !targetDisabled
                    repository.toggleCardDisabled(task.cardId, currentDisabled, task.cardName)
                }
                RouterTaskEntity.TYPE_REACTIVATE_CARD -> {
                    val card = RouterTaskEntity.parseCardFromPayload(task.payloadJson)
                        ?: return Result.failure(Exception("تعذر استخراج بيانات الكرت للإعادة"))
                    repository.reactivateCard(card)
                }
                RouterTaskEntity.TYPE_VERIFY_ACTIVATE_CARD -> {
                    val card = RouterTaskEntity.parseCardFromPayload(task.payloadJson)
                        ?: return Result.failure(Exception("تعذر استخراج بيانات الكرت للتفعيل"))
                    repository.verifyAndActivateCard(card)
                }
                RouterTaskEntity.TYPE_ADD_PROFILE -> {
                    val json = JSONObject(task.payloadJson)
                    val profile = HotspotProfile(
                        id = json.optString("id", task.cardId),
                        name = json.optString("name", task.cardName),
                        sharedUsers = json.optInt("sharedUsers", 1),
                        rateLimit = json.optString("rateLimit", ""),
                        sessionTimeout = json.optString("sessionTimeout", "1d"),
                        keepaliveTimeout = json.optString("keepaliveTimeout", "5m"),
                        price = json.optString("price", ""),
                        source = json.optString("source", "hotspot")
                    )
                    repository.createProfile(profile)
                }
                RouterTaskEntity.TYPE_UPDATE_PROFILE -> {
                    val json = JSONObject(task.payloadJson)
                    val profile = HotspotProfile(
                        id = json.optString("id", task.cardId),
                        name = json.optString("name", task.cardName),
                        sharedUsers = json.optInt("sharedUsers", 1),
                        rateLimit = json.optString("rateLimit", ""),
                        sessionTimeout = json.optString("sessionTimeout", "1d"),
                        keepaliveTimeout = json.optString("keepaliveTimeout", "5m"),
                        source = json.optString("source", "hotspot")
                    )
                    repository.updateProfile(profile)
                }
                RouterTaskEntity.TYPE_DELETE_PROFILE -> {
                    val json = JSONObject(task.payloadJson)
                    val profile = HotspotProfile(
                        id = json.optString("id", task.cardId),
                        name = json.optString("name", task.cardName),
                        source = json.optString("source", "hotspot")
                    )
                    repository.deleteProfile(profile)
                }
                RouterTaskEntity.TYPE_KICK_USER -> {
                    val json = JSONObject(task.payloadJson)
                    val user = HotspotActiveUser(
                        id = json.optString("id", task.cardId),
                        user = json.optString("user", task.cardName),
                        address = json.optString("address", ""),
                        macAddress = json.optString("macAddress", ""),
                        uptime = "0s",
                        bytesIn = 0L,
                        bytesOut = 0L
                    )
                    repository.kickUser(user)
                }
                else -> {
                    Result.failure(Exception("نوع المهمة غير معروف: ${task.taskType}"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Force retry all tasks immediately (includes previously FAILED tasks and resets retry counters).
     */
    suspend fun forceRetryAllPending(repository: MikrotikRepository): QueueProcessingResult {
        return withContext(Dispatchers.IO) {
            try {
                val allTasks = appDao.getAllRetryableTasks()
                val now = System.currentTimeMillis()
                for (t in allTasks) {
                    appDao.updateTask(
                        t.copy(
                            status = RouterTaskEntity.STATUS_PENDING,
                            retryCount = 0,
                            nextAttemptTimestamp = now,
                            lastError = null
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "forceRetryAllPending reset failed: ${e.message}")
            }
            processPendingTasks(repository)
        }
    }

    /**
     * Clear all completed and failed tasks.
     */
    suspend fun clearCompletedAndFailedTasks() {
        withContext(Dispatchers.IO) {
            appDao.clearCompletedTasks()
        }
    }
}
