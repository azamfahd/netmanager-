package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.cloud.ActivationRequestStatus
import com.example.data.cloud.AdminSubscriptionFilter
import com.example.data.cloud.CloudSubscriptionRecord
import com.example.data.cloud.LicenseStatus
import com.example.data.cloud.MILLIS_PER_DAY
import com.example.data.cloud.SubscriptionPlanOption
import com.example.ui.theme.StatusActiveGreen
import com.example.ui.theme.StatusErrorRed
import com.example.ui.theme.StatusWarningAmber
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminSubscriptionsDialog(
    subscriptions: List<CloudSubscriptionRecord>,
    onApproveOrExtend: suspend (targetUid: String, days: Int, label: String, adminNote: String, extendIfActive: Boolean) -> Result<Unit>,
    onRejectRequest: suspend (targetUid: String, adminNote: String) -> Result<Unit>,
    onSetSuspended: suspend (targetUid: String, suspended: Boolean, adminNote: String) -> Result<Unit>,
    onGrantFreshTrial: suspend (targetUid: String, days: Int, adminNote: String) -> Result<Unit>,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(AdminSubscriptionFilter.PENDING) }
    var targetForApproval by remember { mutableStateOf<CloudSubscriptionRecord?>(null) }
    var targetForRejection by remember { mutableStateOf<CloudSubscriptionRecord?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    val nowMs = System.currentTimeMillis()
    val pendingCount = subscriptions.count { it.parsedRequestStatus() == ActivationRequestStatus.PENDING }
    val activeCount = subscriptions.count { isEffectiveActive(it, nowMs) }
    val trialCount = subscriptions.count { isEffectiveTrial(it, nowMs) }
    val expiredOrSuspendedCount = subscriptions.count {
        !isEffectiveActive(it, nowMs) && !isEffectiveTrial(it, nowMs)
    }

    val filtered = remember(subscriptions, searchQuery, selectedFilter, nowMs) {
        val q = searchQuery.trim().lowercase()
        subscriptions.filter { rec ->
            val matchesQuery = q.isEmpty() ||
                rec.displayName.lowercase().contains(q) ||
                rec.email.lowercase().contains(q) ||
                rec.contactPhone.lowercase().contains(q)
            val matchesTab = when (selectedFilter) {
                AdminSubscriptionFilter.PENDING -> rec.parsedRequestStatus() == ActivationRequestStatus.PENDING
                AdminSubscriptionFilter.ACTIVE -> isEffectiveActive(rec, nowMs)
                AdminSubscriptionFilter.TRIAL -> isEffectiveTrial(rec, nowMs)
                AdminSubscriptionFilter.EXPIRED_OR_SUSPENDED -> !isEffectiveActive(rec, nowMs) && !isEffectiveTrial(rec, nowMs)
                AdminSubscriptionFilter.ALL -> true
            }
            matchesQuery && matchesTab
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("admin_dashboard_close_btn")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.AdminPanelSettings,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "لوحة تحكم المالك — الاشتراكات",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "إدارة طلبات التفعيل والتراخيص (${subscriptions.size} مستخدم)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdminMetricCard("طلبات معلقة", pendingCount, StatusWarningAmber, Modifier.weight(1f))
                    AdminMetricCard("نشط", activeCount, StatusActiveGreen, Modifier.weight(1f))
                    AdminMetricCard("تجربة", trialCount, MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                    AdminMetricCard("منتهي/موقوف", expiredOrSuspendedCount, StatusErrorRed, Modifier.weight(1f))
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("بحث بالاسم أو البريد الإلكتروني أو الهاتف...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "مسح البحث")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .testTag("admin_search_input")
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdminSubscriptionFilter.entries.forEach { tab ->
                        val count = when (tab) {
                            AdminSubscriptionFilter.PENDING -> pendingCount
                            AdminSubscriptionFilter.ACTIVE -> activeCount
                            AdminSubscriptionFilter.TRIAL -> trialCount
                            AdminSubscriptionFilter.EXPIRED_OR_SUSPENDED -> expiredOrSuspendedCount
                            AdminSubscriptionFilter.ALL -> subscriptions.size
                        }
                        FilterChip(
                            selected = selectedFilter == tab,
                            onClick = { selectedFilter = tab },
                            label = { Text("${tab.titleAr} ($count)", fontSize = 12.sp) },
                            modifier = Modifier.testTag("admin_filter_${tab.name.lowercase()}")
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.HourglassTop,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(44.dp)
                            )
                            Text(
                                text = "لا توجد حسابات أو طلبات مطابقة في هذا التصنيف",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filtered, key = { it.userId.ifBlank { it.id } }) { record ->
                            val targetUid = record.userId.ifBlank { record.id }
                            AdminUserSubscriptionCard(
                                record = record,
                                nowMs = nowMs,
                                enabled = !isBusy,
                                onApproveClick = { targetForApproval = record },
                                onRejectClick = { targetForRejection = record },
                                onToggleSuspend = { suspend ->
                                    isBusy = true
                                    scope.launch {
                                        val res = onSetSuspended(
                                            targetUid,
                                            suspend,
                                            if (suspend) "تم إيقاف الحساب من لوحة المدير" else "تمت إعادة التفعيل من لوحة المدير"
                                        )
                                        isBusy = false
                                        snackbarHostState.showSnackbar(
                                            if (res.isSuccess) {
                                                if (suspend) "تم إيقاف الحساب" else "تم رفع الإيقاف عن الحساب"
                                            } else {
                                                res.exceptionOrNull()?.localizedMessage ?: "فشلت العملية"
                                            }
                                        )
                                    }
                                },
                                onGrantTrial = {
                                    isBusy = true
                                    scope.launch {
                                        val res = onGrantFreshTrial(
                                            targetUid,
                                            3,
                                            "منح فترة تجريبية جديدة (3 أيام)"
                                        )
                                        isBusy = false
                                        snackbarHostState.showSnackbar(
                                            if (res.isSuccess) "تم منح 3 أيام تجريبية جديدة" else "تعذر منح الفترة التجريبية"
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    targetForApproval?.let { rec ->
        val uid = rec.userId.ifBlank { rec.id }
        AdminApproveDurationDialog(
            record = rec,
            isCurrentlyActive = isEffectiveActive(rec, nowMs),
            onConfirm = { days, label, note, extendIfActive ->
                targetForApproval = null
                isBusy = true
                scope.launch {
                    val res = onApproveOrExtend(uid, days, label, note, extendIfActive)
                    isBusy = false
                    snackbarHostState.showSnackbar(
                        if (res.isSuccess) {
                            "تم تفعيل اشتراك ${rec.displayName.ifBlank { rec.email }} لمدة $days يوم"
                        } else {
                            res.exceptionOrNull()?.localizedMessage ?: "تعذر حفظ التفعيل"
                        }
                    )
                }
            },
            onDismiss = { targetForApproval = null }
        )
    }

    targetForRejection?.let { rec ->
        val uid = rec.userId.ifBlank { rec.id }
        AdminRejectRequestDialog(
            record = rec,
            onConfirm = { reason ->
                targetForRejection = null
                isBusy = true
                scope.launch {
                    val res = onRejectRequest(uid, reason)
                    isBusy = false
                    snackbarHostState.showSnackbar(
                        if (res.isSuccess) "تم رفض الطلب وإبلاغ المستخدم" else "تعذر رفض الطلب"
                    )
                }
            },
            onDismiss = { targetForRejection = null }
        )
    }
}

private fun isEffectiveActive(record: CloudSubscriptionRecord, nowMs: Long): Boolean {
    val exp = record.subscriptionExpiresAt?.toDate()?.time ?: return false
    return record.parsedLicenseStatus() == LicenseStatus.ACTIVE && exp > nowMs
}

private fun isEffectiveTrial(record: CloudSubscriptionRecord, nowMs: Long): Boolean {
    if (record.parsedLicenseStatus() != LicenseStatus.TRIAL) return false
    val started = record.trialStartedAt?.toDate()?.time ?: return false
    val ends = started + record.trialDays.coerceAtLeast(0L) * MILLIS_PER_DAY
    return ends > nowMs
}

@Composable
private fun AdminMetricCard(
    label: String,
    count: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = color
            )
            Text(
                text = label,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AdminUserSubscriptionCard(
    record: CloudSubscriptionRecord,
    nowMs: Long,
    enabled: Boolean,
    onApproveClick: () -> Unit,
    onRejectClick: () -> Unit,
    onToggleSuspend: (Boolean) -> Unit,
    onGrantTrial: () -> Unit
) {
    val active = isEffectiveActive(record, nowMs)
    val trial = isEffectiveTrial(record, nowMs)
    val suspended = record.parsedLicenseStatus() == LicenseStatus.SUSPENDED
    val isPending = record.parsedRequestStatus() == ActivationRequestStatus.PENDING

    val (statusLabel, statusTint) = when {
        suspended -> "موقوف" to StatusErrorRed
        active -> "اشتراك نشط" to StatusActiveGreen
        trial -> "فترة تجريبية" to MaterialTheme.colorScheme.primary
        else -> "منتهي" to StatusErrorRed
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_user_card_${record.userId}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isPending) 1.5.dp else 1.dp,
            color = if (isPending) StatusWarningAmber else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.displayName.ifBlank { "مستخدم NetManager" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = record.email.ifBlank { record.userId },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = statusTint.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, statusTint.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = statusLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusTint,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (active) {
                val expMs = record.subscriptionExpiresAt?.toDate()?.time ?: 0L
                Text(
                    text = "الباقة: ${record.approvedPlanLabel.ifBlank { "${record.approvedPlanDays} يوم" }} • متبقي ${formatRemainingDurationAr(expMs - nowMs)} (حتى ${formatLicenseDateAr(expMs)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = StatusActiveGreen
                )
            } else if (trial) {
                val started = record.trialStartedAt?.toDate()?.time ?: nowMs
                val ends = started + record.trialDays * MILLIS_PER_DAY
                Text(
                    text = "متبقي في التجربة: ${formatRemainingDurationAr(ends - nowMs)} (تنتهي ${formatLicenseDateAr(ends)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                val expMs = record.subscriptionExpiresAt?.toDate()?.time
                    ?: ((record.trialStartedAt?.toDate()?.time ?: 0L) + record.trialDays * MILLIS_PER_DAY).takeIf { it > 0L }
                if (expMs != null) {
                    Text(
                        text = "انتهى بتاريخ: ${formatLicenseDateAr(expMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusErrorRed
                    )
                }
            }

            if (isPending) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StatusWarningAmber.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "طلب تفعيل جديد: ${record.requestedPlanLabel.ifBlank { "${record.requestedDays} يوم" }}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = StatusWarningAmber
                        )
                        if (record.contactPhone.isNotBlank()) {
                            Text(
                                text = "الهاتف/واتساب: ${record.contactPhone}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (record.requestNote.isNotBlank()) {
                            Text(
                                text = "ملاحظة المستخدم: ${record.requestNote}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            } else if (record.contactPhone.isNotBlank() || record.adminNote.isNotBlank()) {
                if (record.contactPhone.isNotBlank()) {
                    Text(
                        text = "الهاتف: ${record.contactPhone}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (record.adminNote.isNotBlank()) {
                    Text(
                        text = "ملاحظة الإدارة: ${record.adminNote}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onApproveClick,
                    enabled = enabled,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("admin_approve_btn_${record.userId}")
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (active) "تمديد" else "موافقة وتفعيل", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                if (isPending) {
                    OutlinedButton(
                        onClick = onRejectClick,
                        enabled = enabled,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("admin_reject_btn_${record.userId}")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, tint = StatusErrorRed, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("رفض", fontSize = 12.sp, color = StatusErrorRed)
                    }
                }

                OutlinedButton(
                    onClick = { onToggleSuspend(!suspended) },
                    enabled = enabled,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("admin_suspend_btn_${record.userId}")
                ) {
                    Icon(
                        imageVector = if (suspended) Icons.Default.PlayArrow else Icons.Default.Block,
                        contentDescription = null,
                        tint = if (suspended) StatusActiveGreen else StatusErrorRed,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (suspended) "فك الإيقاف" else "إيقاف",
                        fontSize = 12.sp,
                        color = if (suspended) StatusActiveGreen else StatusErrorRed
                    )
                }

                if (!active && !trial && !suspended) {
                    OutlinedButton(
                        onClick = onGrantTrial,
                        enabled = enabled,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("admin_grant_trial_btn_${record.userId}")
                    ) {
                        Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("منح 3 أيام", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminApproveDurationDialog(
    record: CloudSubscriptionRecord,
    isCurrentlyActive: Boolean,
    onConfirm: (days: Int, label: String, adminNote: String, extendIfActive: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultDays = record.requestedDays.takeIf { it > 0L }?.toInt() ?: 30
    var daysText by remember { mutableStateOf(defaultDays.toString()) }
    var labelText by remember {
        mutableStateOf(record.requestedPlanLabel.ifBlank { "$defaultDays يوم" })
    }
    var noteText by remember { mutableStateOf("تمت الموافقة والتفعيل") }
    var extendExisting by remember { mutableStateOf(isCurrentlyActive) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text("تفعيل اشتراك: ${record.displayName.ifBlank { record.email }}", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("اختر مدة سريعة أو أدخل عدد الأيام:", style = MaterialTheme.typography.labelMedium)

                SubscriptionPlanOption.entries.forEach { opt ->
                    val chosen = daysText.toIntOrNull() == opt.days
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                daysText = opt.days.toString()
                                labelText = opt.fullLabelAr
                            }
                    ) {
                        Text(
                            text = opt.fullLabelAr,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = daysText,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() }.take(4)
                        daysText = filtered
                        val num = filtered.toIntOrNull()
                        if (num != null) {
                            labelText = SubscriptionPlanOption.entries.firstOrNull { it.days == num }?.fullLabelAr
                                ?: "$num يوم"
                        }
                    },
                    label = { Text("عدد الأيام (1 إلى 3650)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = noteText,
                    onValueChange = { if (it.length <= 250) noteText = it },
                    label = { Text("ملاحظة للمشترك (اختياري)") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (isCurrentlyActive) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { extendExisting = !extendExisting }
                    ) {
                        Checkbox(checked = extendExisting, onCheckedChange = { extendExisting = it })
                        Text(
                            text = "إضافة الأيام على تاريخ الانتهاء الحالي",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        },
        confirmButton = {
            val parsedDays = daysText.toIntOrNull()?.coerceIn(1, 3650) ?: 0
            Button(
                onClick = { onConfirm(parsedDays, labelText, noteText, extendExisting) },
                enabled = parsedDays >= 1
            ) {
                Text("اعتماد وتفعيل")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun AdminRejectRequestDialog(
    record: CloudSubscriptionRecord,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var reason by remember { mutableStateOf("يرجى التواصل مع الإدارة لتأكيد السداد وإعادة المحاولة.") }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = { Text("رفض طلب التفعيل", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("المستخدم: ${record.email}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = reason,
                    onValueChange = { if (it.length <= 300) reason = it },
                    label = { Text("سبب الرفض") },
                    maxLines = 3,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(reason) },
                colors = ButtonDefaults.buttonColors(containerColor = StatusErrorRed)
            ) {
                Text("تأكيد الرفض")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        }
    )
}
