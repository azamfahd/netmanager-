package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.data.model.HotspotCard
import org.json.JSONObject

@Entity(
    tableName = "router_task_queue",
    indices = [
        Index(value = ["status"]),
        Index(value = ["nextAttemptTimestamp"]),
        Index(value = ["status", "nextAttemptTimestamp"]),
        Index(value = ["cardName"]),
        Index(value = ["createdAt"])
    ]
)
data class RouterTaskEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val taskType: String, // TYPE_EDIT_CARD, TYPE_DELETE_CARD, TYPE_TOGGLE_CARD, TYPE_REACTIVATE_CARD, TYPE_CREATE_CARD, TYPE_ADD_PROFILE, TYPE_UPDATE_PROFILE, TYPE_DELETE_PROFILE, TYPE_KICK_USER
    val cardId: String,
    val cardName: String,
    val payloadJson: String,
    val createdAt: Long = System.currentTimeMillis(),
    val retryCount: Int = 0,
    val maxRetries: Int = 8,
    val nextAttemptTimestamp: Long = System.currentTimeMillis(),
    val status: String = STATUS_PENDING, // PENDING, PROCESSING, FAILED, COMPLETED
    val lastError: String? = null,
    val routerIp: String = "",
    val targetMode: String = MODE_API, // API or PLATFORM
    val actorUid: String = "",
    val actorName: String = ""
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_PROCESSING = "PROCESSING"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_COMPLETED = "COMPLETED"

        const val MODE_API = "API"
        const val MODE_PLATFORM = "PLATFORM"

        const val TYPE_EDIT_CARD = "EDIT_CARD"
        const val TYPE_DELETE_CARD = "DELETE_CARD"
        const val TYPE_TOGGLE_CARD = "TOGGLE_CARD"
        const val TYPE_REACTIVATE_CARD = "REACTIVATE_CARD"
        const val TYPE_VERIFY_ACTIVATE_CARD = "VERIFY_ACTIVATE_CARD"
        const val TYPE_CREATE_CARD = "CREATE_CARD"
        const val TYPE_ADD_PROFILE = "ADD_PROFILE"
        const val TYPE_UPDATE_PROFILE = "UPDATE_PROFILE"
        const val TYPE_DELETE_PROFILE = "DELETE_PROFILE"
        const val TYPE_KICK_USER = "KICK_USER"

        /**
         * Calculates exponential backoff delay based on retryCount:
         * Attempt 0 -> 2 seconds
         * Attempt 1 -> 4 seconds
         * Attempt 2 -> 8 seconds
         * Attempt 3 -> 16 seconds
         * Attempt 4 -> 32 seconds
         * Attempt 5+ -> max 60 seconds
         */
        fun calculateNextAttempt(retryCount: Int, baseDelayMs: Long = 2000L, maxDelayMs: Long = 60_000L): Long {
            val shift = retryCount.coerceIn(0, 6)
            val delay = (baseDelayMs * (1L shl shift)).coerceAtMost(maxDelayMs)
            return System.currentTimeMillis() + delay
        }

        private fun cardToJson(card: HotspotCard): JSONObject = JSONObject().apply {
            put("id", card.id)
            put("name", card.name)
            put("password", card.password)
            put("profile", card.profile)
            put("comment", card.comment)
            put("disabled", card.disabled)
            put("limitUptime", card.limitUptime)
            put("limitBytesTotal", card.limitBytesTotal)
            put("price", card.price)
            put("cardType", card.cardType)
        }

        fun createAddCardTask(
            card: HotspotCard,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            return RouterTaskEntity(
                taskType = TYPE_CREATE_CARD,
                cardId = card.id,
                cardName = card.name,
                payloadJson = cardToJson(card).toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createEditTask(
            card: HotspotCard,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            return RouterTaskEntity(
                taskType = TYPE_EDIT_CARD,
                cardId = card.id,
                cardName = card.name,
                payloadJson = cardToJson(card).toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createDeleteTask(
            cardId: String,
            cardName: String,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = JSONObject().apply {
                put("id", cardId)
                put("name", cardName)
            }
            return RouterTaskEntity(
                taskType = TYPE_DELETE_CARD,
                cardId = cardId,
                cardName = cardName,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createToggleTask(
            cardId: String,
            cardName: String,
            targetDisabled: Boolean,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = JSONObject().apply {
                put("id", cardId)
                put("name", cardName)
                put("disabled", targetDisabled)
            }
            return RouterTaskEntity(
                taskType = TYPE_TOGGLE_CARD,
                cardId = cardId,
                cardName = cardName,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createReactivateTask(
            card: HotspotCard,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = cardToJson(card.copy(disabled = false))
            return RouterTaskEntity(
                taskType = TYPE_REACTIVATE_CARD,
                cardId = card.id,
                cardName = card.name,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createVerifyActivateTask(
            card: HotspotCard,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = cardToJson(card.copy(disabled = false))
            return RouterTaskEntity(
                taskType = TYPE_VERIFY_ACTIVATE_CARD,
                cardId = card.id,
                cardName = card.name,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createAddProfileTask(
            name: String,
            sharedUsers: Int,
            rateLimit: String,
            sessionTimeout: String,
            keepaliveTimeout: String,
            price: String,
            source: String,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = JSONObject().apply {
                put("name", name)
                put("sharedUsers", sharedUsers)
                put("rateLimit", rateLimit)
                put("sessionTimeout", sessionTimeout)
                put("keepaliveTimeout", keepaliveTimeout)
                put("price", price)
                put("source", source)
            }
            return RouterTaskEntity(
                taskType = TYPE_ADD_PROFILE,
                cardId = name,
                cardName = name,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createUpdateProfileTask(
            profileId: String,
            name: String,
            sharedUsers: Int,
            rateLimit: String,
            sessionTimeout: String,
            keepaliveTimeout: String,
            source: String,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = JSONObject().apply {
                put("id", profileId)
                put("name", name)
                put("sharedUsers", sharedUsers)
                put("rateLimit", rateLimit)
                put("sessionTimeout", sessionTimeout)
                put("keepaliveTimeout", keepaliveTimeout)
                put("source", source)
            }
            return RouterTaskEntity(
                taskType = TYPE_UPDATE_PROFILE,
                cardId = profileId,
                cardName = name,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createDeleteProfileTask(
            profileId: String,
            name: String,
            source: String,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = JSONObject().apply {
                put("id", profileId)
                put("name", name)
                put("source", source)
            }
            return RouterTaskEntity(
                taskType = TYPE_DELETE_PROFILE,
                cardId = profileId,
                cardName = name,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun createKickUserTask(
            userId: String,
            username: String,
            address: String,
            macAddress: String,
            routerIp: String = "",
            targetMode: String = MODE_API
        ): RouterTaskEntity {
            val json = JSONObject().apply {
                put("id", userId)
                put("user", username)
                put("address", address)
                put("macAddress", macAddress)
            }
            return RouterTaskEntity(
                taskType = TYPE_KICK_USER,
                cardId = userId,
                cardName = username,
                payloadJson = json.toString(),
                status = STATUS_PENDING,
                routerIp = routerIp,
                targetMode = targetMode
            )
        }

        fun parseCardFromPayload(payloadJson: String): HotspotCard? {
            return try {
                val json = JSONObject(payloadJson)
                HotspotCard(
                    id = json.optString("id", ""),
                    name = json.optString("name", ""),
                    password = json.optString("password", ""),
                    profile = json.optString("profile", "default"),
                    comment = json.optString("comment", ""),
                    disabled = json.optBoolean("disabled", false),
                    limitUptime = json.optString("limitUptime", ""),
                    limitBytesTotal = json.optLong("limitBytesTotal", 0L),
                    price = json.optString("price", ""),
                    cardType = json.optString("cardType", "hotspot")
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
