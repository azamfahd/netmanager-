package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.cloud.CloudSettlementRequest
import com.example.data.cloud.SettlementStatus
import com.example.data.cloud.WorkspacePermission
import com.example.data.local.WorkspaceQuotaCardEntity
import com.example.ui.components.EmptyStateComponent
import com.example.ui.components.StatusPill
import com.example.ui.components.StatusType
import com.example.ui.theme.RouterBlue
import com.example.ui.theme.StatusActiveGreen
import com.example.ui.theme.StatusErrorRed
import com.example.ui.theme.StatusWarningAmber
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.launch
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val cashboxMoneyFmt = DecimalFormat("#,##0.##")

@Composable
fun MemberCashboxScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val workspaceScope by viewModel.workspaceScope.collectAsStateWithLifecycle()
    val ownQuotaCards by viewModel.ownQuotaCards.collectAsStateWithLifecycle()
    val settlements by viewModel.workspaceSettlements.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var quotaFilter by remember { mutableIntStateOf(0) } // 0: available, 1: sold, 2: all
    var searchQuery by remember { mutableStateOf("") }
    var showSettlementDialog by remember { mutableStateOf(false) }

    val availableCount = remember(ownQuotaCards) { ownQuotaCards.count { !it.sold } }
    val soldCount = remember(ownQuotaCards) { ownQuotaCards.count { it.sold } }
    val pendingSyncCount = remember(ownQuotaCards) { ownQuotaCards.count { it.pendingCloudSync } }

    val filteredQuotaCards = remember(ownQuotaCards, quotaFilter, searchQuery) {
        ownQuotaCards.filter { item ->
            val matchFilter = when (quotaFilter) {
                0 -> !item.sold
                1 -> item.sold
                else -> true
            }
            val q = searchQuery.trim()
            val matchQuery = q.isBlank() ||
                item.cardName.contains(q, ignoreCase = true) ||
                item.profileName.contains(q, ignoreCase = true)
            matchFilter && matchQuery
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp)
    ) {
        // Workspace & Cashbox Hero Card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("member_cashbox_hero_card"),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                    MaterialTheme.colorScheme.surface
                                )
                            )
                        )
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AccountBalanceWallet,
                                    contentDescription = "صندوقي المالي",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "صندوقي • ${workspaceScope.workspaceName.ifBlank { "مساحة الفريق" }}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "الدور: ${workspaceScope.roleTemplate.titleAr} • المالك: ${workspaceScope.ownerEmail}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (pendingSyncCount > 0) {
                            Surface(
                                onClick = { viewModel.syncCloudNow() },
                                shape = RoundedCornerShape(10.dp),
                                color = StatusWarningAmber.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, StatusWarningAmber.copy(alpha = 0.45f)),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.CloudUpload,
                                        contentDescription = "مزامنة مبيعات أوفلاين",
                                        tint = StatusWarningAmber,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "$pendingSyncCount معلقة",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = StatusWarningAmber
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CashboxStatBox(
                            label = "كروت متاحة",
                            value = "$availableCount",
                            accent = RouterBlue,
                            modifier = Modifier.weight(1f)
                        )
                        CashboxStatBox(
                            label = "إجمالي المبيعات",
                            value = cashboxMoneyFmt.format(workspaceScope.totalSoldAmount),
                            accent = StatusActiveGreen,
                            modifier = Modifier.weight(1f)
                        )
                        CashboxStatBox(
                            label = "صافي المستحق",
                            value = cashboxMoneyFmt.format(workspaceScope.netCustodyDue),
                            accent = if (workspaceScope.isOverCreditLimit) StatusErrorRed else StatusWarningAmber,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (workspaceScope.discountPercent > 0.0 || workspaceScope.totalSettledAmount > 0.0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "إجمالي التوريد المعتمد: ${cashboxMoneyFmt.format(workspaceScope.totalSettledAmount)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusActiveGreen,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (workspaceScope.discountPercent > 0.0) {
                                Text(
                                    text = "عمولتك: ${cashboxMoneyFmt.format(workspaceScope.discountPercent)}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    if (workspaceScope.creditLimitEnforced && workspaceScope.creditLimit > 0.0) {
                        val ratio = (workspaceScope.netCustodyDue / workspaceScope.creditLimit)
                            .toFloat()
                            .coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "سقف الصندوق المسموح",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${cashboxMoneyFmt.format(workspaceScope.netCustodyDue)} / ${cashboxMoneyFmt.format(workspaceScope.creditLimit)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (workspaceScope.isOverCreditLimit) StatusErrorRed else MaterialTheme.colorScheme.primary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { ratio },
                                color = if (workspaceScope.isOverCreditLimit) StatusErrorRed else MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            if (workspaceScope.isOverCreditLimit) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = StatusErrorRed,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "تم بلوغ سقف البيع! أرسل طلب توريد لصاحب الشبكة لمتابعة البيع.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StatusErrorRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = { showSettlementDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("submit_cashbox_settlement_btn")
                    ) {
                        Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("طلب توريد نقدي لصاحب الشبكة", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Tabs
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color.Transparent,
                    divider = {}
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        modifier = Modifier.testTag("cashbox_tab_quota"),
                        text = { Text("كروت الحصة ($availableCount)", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        modifier = Modifier.testTag("cashbox_tab_settlements"),
                        text = { Text("سجل التوريدات (${settlements.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    )
                }
            }
        }

        when (selectedTab) {
            0 -> {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("بحث في كروت الحصة...", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = quotaFilter == 0,
                                onClick = { quotaFilter = 0 },
                                label = { Text("متاحة للبيع ($availableCount)") }
                            )
                            FilterChip(
                                selected = quotaFilter == 1,
                                onClick = { quotaFilter = 1 },
                                label = { Text("مباعة ($soldCount)") }
                            )
                            FilterChip(
                                selected = quotaFilter == 2,
                                onClick = { quotaFilter = 2 },
                                label = { Text("الكل (${ownQuotaCards.size})") }
                            )
                        }
                    }
                }

                if (filteredQuotaCards.isEmpty()) {
                    item {
                        EmptyStateComponent(
                            icon = Icons.Default.ConfirmationNumber,
                            title = "لا توجد كروت في هذا القسم",
                            description = "عندما يسند لك صاحب الشبكة كروتاً جديدة ستظهر هنا ويمكنك بيعها حتى بدون إنترنت."
                        )
                    }
                } else {
                    items(filteredQuotaCards, key = { it.quotaId }) { quota ->
                        QuotaCardCashboxItem(
                            quota = quota,
                            canSell = workspaceScope.hasPermission(WorkspacePermission.SELL_CARDS) &&
                                !workspaceScope.isOverCreditLimit,
                            onSell = { viewModel.sellQuotaCardFromCashbox(quota) },
                            onCopy = {
                                val textToCopy = if (quota.cardPassword.isNotBlank() && quota.cardPassword != quota.cardName) {
                                    "الكرت: ${quota.cardName}\nالرمز: ${quota.cardPassword}"
                                } else {
                                    quota.cardName
                                }
                                clipboard.setText(AnnotatedString(textToCopy))
                                Toast.makeText(context, "تم نسخ بيانات الكرت", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
            }

            1 -> {
                if (settlements.isEmpty()) {
                    item {
                        EmptyStateComponent(
                            icon = Icons.Default.Payments,
                            title = "لا توجد عمليات توريد مسجلة",
                            description = "استخدم زر «طلب توريد نقدي» أعلاه لإرسال إشعار بتوريد المبالغ المحصلة إلى المالك."
                        )
                    }
                } else {
                    items(settlements, key = { it.id }) { req ->
                        MemberSettlementHistoryCard(request = req)
                    }
                }
            }
        }
    }

    if (showSettlementDialog) {
        SubmitMemberSettlementDialog(
            suggestedAmount = workspaceScope.netCustodyDue,
            onDismiss = { showSettlementDialog = false },
            onSubmit = { amount, note ->
                viewModel.submitMyCashboxSettlementRequest(amount, note)
            }
        )
    }
}

@Composable
private fun CashboxStatBox(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.ExtraBold,
                color = accent,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun QuotaCardCashboxItem(
    quota: WorkspaceQuotaCardEntity,
    canSell: Boolean,
    onSell: () -> Unit,
    onCopy: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("quota_card_item_${quota.quotaId}"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (quota.sold) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = quota.cardName,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (quota.sold) {
                        StatusPill(
                            text = if (quota.pendingCloudSync) "مباع (محلي)" else "مباع",
                            type = if (quota.pendingCloudSync) StatusType.WARNING else StatusType.SUCCESS
                        )
                    } else {
                        StatusPill(text = "جاهز", type = StatusType.INFO)
                    }
                }
                Text(
                    text = "الباقة: ${quota.profileName} • السعر: ${cashboxMoneyFmt.format(quota.priceAmount)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (quota.routerIp.isNotBlank()) {
                    Text(
                        text = "الراوتر: ${quota.routerIp}",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onCopy,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "نسخ الكرت",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (!quota.sold) {
                    Button(
                        onClick = onSell,
                        enabled = canSell,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("sell_quota_card_btn_${quota.quotaId}")
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("بيع", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberSettlementHistoryCard(request: CloudSettlementRequest) {
    val status = SettlementStatus.fromRaw(request.status)
    val timeFmt = remember { SimpleDateFormat("dd/MM hh:mm a", Locale("ar", "SA")) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "توريد مبلغ ${cashboxMoneyFmt.format(request.amount)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                val (label, type) = when (status) {
                    SettlementStatus.PENDING -> "قيد المراجعة" to StatusType.WARNING
                    SettlementStatus.APPROVED -> "معتمد" to StatusType.SUCCESS
                    SettlementStatus.REJECTED -> "مرفوض" to StatusType.ERROR
                }
                StatusPill(text = label, type = type)
            }
            if (request.note.isNotBlank()) {
                Text(
                    text = "ملاحظتك: ${request.note}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (request.ownerNote.isNotBlank()) {
                Text(
                    text = "رد صاحب الشبكة: ${request.ownerNote}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status == SettlementStatus.REJECTED) StatusErrorRed else StatusActiveGreen,
                    fontWeight = FontWeight.SemiBold
                )
            }
            val dateMs = request.createdAt?.toDate()?.time
            if (dateMs != null) {
                Text(
                    text = timeFmt.format(Date(dateMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SubmitMemberSettlementDialog(
    suggestedAmount: Double,
    onDismiss: () -> Unit,
    onSubmit: suspend (Double, String) -> Result<CloudSettlementRequest>
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var amountText by remember {
        mutableStateOf(if (suggestedAmount > 0.0) cashboxMoneyFmt.format(suggestedAmount).replace(",", "") else "")
    }
    var note by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(18.dp),
        title = { Text("طلب توريد نقدي", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "أدخل المبلغ المسلم لصاحب الشبكة. سيتم خصمه من رصيد عهدتك فور اعتماد المالك.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("المبلغ المورد") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cashbox_settlement_amount_input")
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("ملاحظة (رقم الحوالة / التسليم اليدوي)") },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorMsg != null) {
                    Text(
                        text = errorMsg.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusErrorRed
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val amount = amountText.trim().toDoubleOrNull() ?: 0.0
                    if (amount <= 0.0) {
                        errorMsg = "يرجى إدخال مبلغ صحيح أكبر من صفر"
                        return@Button
                    }
                    isSubmitting = true
                    errorMsg = null
                    scope.launch {
                        val res = onSubmit(amount, note.trim())
                        isSubmitting = false
                        res.onSuccess {
                            Toast.makeText(context, "تم إرسال طلب التوريد للمالك", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }.onFailure { err ->
                            errorMsg = err.localizedMessage ?: "تعذر إرسال الطلب"
                        }
                    }
                },
                enabled = !isSubmitting,
                modifier = Modifier.testTag("confirm_cashbox_settlement_btn")
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("إرسال الطلب")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) {
                Text("إلغاء")
            }
        }
    )
}
