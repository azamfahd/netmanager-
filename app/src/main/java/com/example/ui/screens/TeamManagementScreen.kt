package com.example.ui.screens

import android.widget.Toast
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.example.data.cloud.CloudWorkspaceActivity
import com.example.data.cloud.CloudWorkspaceInvite
import com.example.data.cloud.CloudWorkspaceMember
import com.example.data.cloud.SettlementStatus
import com.example.data.cloud.WorkspaceMemberStatus
import com.example.data.cloud.WorkspacePermission
import com.example.data.cloud.WorkspaceRoleTemplate
import com.example.data.local.SavedRouterEntity
import com.example.data.model.HotspotCard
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

private val teamMoneyFmt = DecimalFormat("#,##0.##")

@Composable
fun TeamManagementScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val workspaceScope by viewModel.workspaceScope.collectAsStateWithLifecycle()
    val invites by viewModel.workspaceInvites.collectAsStateWithLifecycle()
    val members by viewModel.workspaceMembers.collectAsStateWithLifecycle()
    val settlements by viewModel.workspaceSettlements.collectAsStateWithLifecycle()
    val activities by viewModel.workspaceActivities.collectAsStateWithLifecycle()
    val savedRouters by viewModel.savedRouters.collectAsStateWithLifecycle()
    val allCards by viewModel.cards.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()

    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var editingInvite by remember { mutableStateOf<CloudWorkspaceInvite?>(null) }
    var quotaTargetMember by remember { mutableStateOf<CloudWorkspaceMember?>(null) }
    var settlementActionTarget by remember { mutableStateOf<Pair<CloudSettlementRequest, Boolean>?>(null) }
    var togglingInviteId by remember { mutableStateOf<String?>(null) }

    val pendingSettlementsCount = remember(settlements) {
        settlements.count { SettlementStatus.fromRaw(it.status) == SettlementStatus.PENDING }
    }
    val totalTeamCustody = remember(members) {
        members.sumOf { member ->
            val factor = 1.0 - (member.discountPercent.coerceIn(0.0, 100.0) / 100.0)
            (member.totalSoldAmount * factor - member.totalSettledAmount).coerceAtLeast(0.0)
        }
    }
    val totalTeamSold = remember(members) { members.sumOf { it.totalSoldAmount } }

    val membersByUid = remember(members) { members.associateBy { it.memberUid } }
    val membersByEmail = remember(members) {
        members.associateBy { it.memberEmail.trim().lowercase(Locale.US) }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp)
    ) {
        // Hero Summary Card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("team_management_hero_card"),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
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
                                    imageVector = Icons.Default.ManageAccounts,
                                    contentDescription = "إدارة الفريق والصناديق",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "إدارة الفريق والصناديق",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "دعوة موظفين وموزعين بصلاحيات مخصصة وصناديق مستقلة",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Button(
                            onClick = {
                                editingInvite = null
                                showInviteDialog = true
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("invite_workspace_member_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PersonAdd,
                                contentDescription = "دعوة عضو جديد",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("دعوة عضو", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TeamKpiTile(
                            label = "الأعضاء / الدعوات",
                            value = "${members.size} / ${invites.size}",
                            accent = RouterBlue,
                            modifier = Modifier.weight(1f)
                        )
                        TeamKpiTile(
                            label = "إجمالي المبيعات",
                            value = teamMoneyFmt.format(totalTeamSold),
                            accent = StatusActiveGreen,
                            modifier = Modifier.weight(1f)
                        )
                        TeamKpiTile(
                            label = "عهدة غير موردة",
                            value = teamMoneyFmt.format(totalTeamCustody),
                            accent = if (totalTeamCustody > 0.0) StatusWarningAmber else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Sub-Tabs
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                TabRow(
                    selectedTabIndex = selectedSubTab,
                    containerColor = Color.Transparent,
                    divider = {}
                ) {
                    Tab(
                        selected = selectedSubTab == 0,
                        onClick = { selectedSubTab = 0 },
                        modifier = Modifier.testTag("team_tab_members"),
                        text = { Text("الأعضاء (${invites.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    )
                    Tab(
                        selected = selectedSubTab == 1,
                        onClick = { selectedSubTab = 1 },
                        modifier = Modifier.testTag("team_tab_settlements"),
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("التوريدات", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                if (pendingSettlementsCount > 0) {
                                    Badge(containerColor = StatusErrorRed) {
                                        Text("$pendingSettlementsCount", fontSize = 9.sp, color = Color.White)
                                    }
                                }
                            }
                        }
                    )
                    Tab(
                        selected = selectedSubTab == 2,
                        onClick = { selectedSubTab = 2 },
                        modifier = Modifier.testTag("team_tab_activity"),
                        text = { Text("السجل (${activities.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    )
                }
            }
        }

        when (selectedSubTab) {
            0 -> {
                if (invites.isEmpty()) {
                    item {
                        EmptyStateComponent(
                            icon = Icons.Default.Group,
                            title = "لا يوجد أعضاء في فريقك بعد",
                            description = "أضف موظفين أو موزعين باستخدام بريدهم في Google أو كود دعوة وحدد لهم الصلاحيات وسقف الصندوق."
                        )
                    }
                } else {
                    items(invites, key = { it.id }) { invite ->
                        val linkedMember = invite.memberUid.takeIf { it.isNotBlank() }?.let { membersByUid[it] }
                            ?: membersByEmail[invite.memberEmail.trim().lowercase(Locale.US)]
                        WorkspaceMemberCard(
                            invite = invite,
                            member = linkedMember,
                            savedRouters = savedRouters,
                            isToggling = togglingInviteId == invite.id,
                            onCopyCode = { code ->
                                clipboard.setText(AnnotatedString(code))
                                Toast.makeText(context, "تم نسخ كود الدعوة: $code", Toast.LENGTH_SHORT).show()
                            },
                            onEditClick = {
                                editingInvite = invite
                                showInviteDialog = true
                            },
                            onAssignQuotaClick = { member ->
                                quotaTargetMember = member
                            },
                            onToggleStatus = { enable ->
                                togglingInviteId = invite.id
                                scope.launch {
                                    val res = viewModel.toggleWorkspaceMemberStatus(
                                        inviteId = invite.id,
                                        memberUid = linkedMember?.memberUid ?: invite.memberUid,
                                        enable = enable
                                    )
                                    togglingInviteId = null
                                    Toast.makeText(
                                        context,
                                        res.fold(
                                            onSuccess = { if (enable) "تم تفعيل صلاحية العضو" else "تم إيقاف صلاحية العضو" },
                                            onFailure = { it.localizedMessage ?: "تعذر تحديث الحالة" }
                                        ),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                    }
                }
            }

            1 -> {
                if (settlements.isEmpty()) {
                    item {
                        EmptyStateComponent(
                            icon = Icons.Default.AccountBalanceWallet,
                            title = "لا توجد طلبات توريد حالياً",
                            description = "عندما يرسل أي موزع أو موظف طلب توريد مبلغ من صندوقه الخاص سيظهر هنا للاعتماد."
                        )
                    }
                } else {
                    items(settlements, key = { it.id }) { req ->
                        OwnerSettlementRequestCard(
                            request = req,
                            onApprove = { settlementActionTarget = req to true },
                            onReject = { settlementActionTarget = req to false }
                        )
                    }
                }
            }

            2 -> {
                if (activities.isEmpty()) {
                    item {
                        EmptyStateComponent(
                            icon = Icons.Default.History,
                            title = "سجل الفريق فارغ",
                            description = "تُسجَّل هنا مبيعات الأعضاء وعملياتهم وطلبات التوريد بشكل تلقائي."
                        )
                    }
                } else {
                    items(activities, key = { it.id }) { activity ->
                        WorkspaceActivityCard(activity = activity)
                    }
                }
            }
        }
    }

    if (showInviteDialog) {
        val defaultWorkspaceName = remember(invites, workspaceScope) {
            invites.firstOrNull()?.workspaceName?.takeIf { it.isNotBlank() }
                ?: workspaceScope.workspaceName.takeIf { it.isNotBlank() }
                ?: "شبكتي"
        }
        InviteOrEditMemberDialog(
            existingInvite = editingInvite,
            existingMember = editingInvite?.let { inv ->
                inv.memberUid.takeIf { it.isNotBlank() }?.let { membersByUid[it] }
                    ?: membersByEmail[inv.memberEmail.trim().lowercase(Locale.US)]
            },
            defaultWorkspaceName = defaultWorkspaceName,
            savedRouters = savedRouters,
            onDismiss = {
                showInviteDialog = false
                editingInvite = null
            },
            onSave = { wsName, email, displayName, code, role, perms, routerKeys, creditLimit, enforced, discount ->
                viewModel.saveWorkspaceMemberInvite(
                    workspaceName = wsName,
                    memberEmail = email,
                    memberDisplayName = displayName,
                    inviteCode = code,
                    roleTemplate = role,
                    permissions = perms,
                    allowedRouterKeys = routerKeys,
                    creditLimit = creditLimit,
                    creditLimitEnforced = enforced,
                    discountPercent = discount
                )
            }
        )
    }

    quotaTargetMember?.let { member ->
        AssignQuotaToMemberDialog(
            member = member,
            availableCards = allCards.filter { !it.isExpired && !it.disabled },
            profileNames = profiles.map { it.name },
            onDismiss = { quotaTargetMember = null },
            onAssign = { selected ->
                viewModel.assignQuotaCardsToWorkspaceMember(member, selected)
            }
        )
    }

    settlementActionTarget?.let { (request, approve) ->
        ProcessSettlementDialog(
            request = request,
            approve = approve,
            onDismiss = { settlementActionTarget = null },
            onConfirm = { note ->
                viewModel.processWorkspaceSettlementRequest(request, approve, note)
            }
        )
    }
}

@Composable
private fun TeamKpiTile(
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
            verticalArrangement = Arrangement.spacedBy(3.dp)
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun WorkspaceMemberCard(
    invite: CloudWorkspaceInvite,
    member: CloudWorkspaceMember?,
    savedRouters: List<SavedRouterEntity>,
    isToggling: Boolean,
    onCopyCode: (String) -> Unit,
    onEditClick: () -> Unit,
    onAssignQuotaClick: (CloudWorkspaceMember) -> Unit,
    onToggleStatus: (Boolean) -> Unit
) {
    val effectiveStatus = WorkspaceMemberStatus.fromRaw(member?.status ?: invite.status)
    val role = WorkspaceRoleTemplate.fromKey(member?.roleTemplate ?: invite.roleTemplate)
    val permissions = (member?.permissions ?: invite.permissions)
    val allowedKeys = (member?.allowedRouterKeys ?: invite.allowedRouterKeys)
    val creditLimit = member?.creditLimit ?: invite.creditLimit
    val creditEnforced = member?.creditLimitEnforced ?: invite.creditLimitEnforced
    val discountPercent = member?.discountPercent ?: invite.discountPercent

    val soldAmount = member?.totalSoldAmount ?: 0.0
    val settledAmount = member?.totalSettledAmount ?: 0.0
    val dueAmount = (soldAmount * (1.0 - (discountPercent.coerceIn(0.0, 100.0) / 100.0)) - settledAmount)
        .coerceAtLeast(0.0)
    val assignedCount = (member?.assignedCardsCount ?: 0L).toInt()
    val soldCount = (member?.soldCardsCount ?: 0L).toInt()
    val remainingQuota = (assignedCount - soldCount).coerceAtLeast(0)

    val routerScopeText = remember(allowedKeys, savedRouters) {
        if (allowedKeys.isEmpty() || allowedKeys.contains("*")) {
            "كل الراوترات"
        } else {
            val names = allowedKeys.map { key ->
                savedRouters.firstOrNull { it.ipAddress.equals(key, ignoreCase = true) }?.name ?: key
            }
            names.joinToString(" • ")
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("workspace_member_card_${invite.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            when (effectiveStatus) {
                WorkspaceMemberStatus.ACTIVE -> MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                WorkspaceMemberStatus.INVITED -> RouterBlue.copy(alpha = 0.35f)
                else -> StatusErrorRed.copy(alpha = 0.35f)
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = (member?.memberDisplayName ?: invite.memberDisplayName).ifBlank { invite.memberEmail },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = invite.memberEmail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val (statusLabel, statusType) = when (effectiveStatus) {
                    WorkspaceMemberStatus.ACTIVE -> "مفعل" to StatusType.SUCCESS
                    WorkspaceMemberStatus.INVITED -> "بانتظار الدخول" to StatusType.INFO
                    WorkspaceMemberStatus.SUSPENDED -> "موقوف" to StatusType.ERROR
                    WorkspaceMemberStatus.REVOKED -> "ملغي" to StatusType.ERROR
                }
                StatusPill(text = statusLabel, type = statusType)
            }

            // Role, Permissions Count, Router Scope & Invite Code Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                ) {
                    Text(
                        text = role.titleAr,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = "${permissions.size} صلاحية",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                if (discountPercent > 0.0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = StatusActiveGreen.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = "عمولة ${teamMoneyFmt.format(discountPercent)}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusActiveGreen,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (invite.inviteCode.isNotBlank()) {
                    Surface(
                        onClick = { onCopyCode(invite.inviteCode) },
                        shape = RoundedCornerShape(8.dp),
                        color = RouterBlue.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, RouterBlue.copy(alpha = 0.35f)),
                        modifier = Modifier.testTag("copy_invite_code_${invite.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "نسخ كود الدعوة",
                                tint = RouterBlue,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = invite.inviteCode,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = RouterBlue
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Router,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "نطاق الراوترات: $routerScopeText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (member != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "المتبقي بالحصة: $remainingQuota / $assignedCount كرت",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "المستحق للتوريد: ${teamMoneyFmt.format(dueAmount)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (dueAmount > 0.0) StatusWarningAmber else StatusActiveGreen
                            )
                        }
                        if (creditEnforced && creditLimit > 0.0) {
                            val ratio = (dueAmount / creditLimit).toFloat().coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { ratio },
                                color = if (dueAmount >= creditLimit) StatusErrorRed else MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                text = "سقف الصندوق: ${teamMoneyFmt.format(dueAmount)} / ${teamMoneyFmt.format(creditLimit)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = if (dueAmount >= creditLimit) StatusErrorRed else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (member != null) {
                    FilledTonalButtonCompat(
                        label = "إسناد كروت",
                        icon = Icons.Default.ConfirmationNumber,
                        onClick = { onAssignQuotaClick(member) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("assign_quota_btn_${invite.id}")
                    )
                }

                OutlinedButton(
                    onClick = onEditClick,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("edit_member_btn_${invite.id}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("الصلاحيات", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                val isCurrentlyEnabled = effectiveStatus == WorkspaceMemberStatus.ACTIVE ||
                    effectiveStatus == WorkspaceMemberStatus.INVITED
                OutlinedButton(
                    onClick = { onToggleStatus(!isCurrentlyEnabled) },
                    enabled = !isToggling,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (isCurrentlyEnabled) StatusErrorRed else StatusActiveGreen
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("toggle_member_status_${invite.id}")
                ) {
                    if (isToggling) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = if (isCurrentlyEnabled) Icons.Default.Lock else Icons.Default.VerifiedUser,
                            contentDescription = if (isCurrentlyEnabled) "إيقاف العضو" else "تفعيل العضو",
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isCurrentlyEnabled) "إيقاف" else "تفعيل",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FilledTonalButtonCompat(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    androidx.compose.material3.FilledTonalButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun OwnerSettlementRequestCard(
    request: CloudSettlementRequest,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val status = SettlementStatus.fromRaw(request.status)
    val timeFmt = remember { SimpleDateFormat("dd/MM hh:mm a", Locale("ar", "SA")) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("owner_settlement_card_${request.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            when (status) {
                SettlementStatus.PENDING -> StatusWarningAmber.copy(alpha = 0.55f)
                SettlementStatus.APPROVED -> StatusActiveGreen.copy(alpha = 0.4f)
                SettlementStatus.REJECTED -> StatusErrorRed.copy(alpha = 0.35f)
            }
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
                        text = request.memberName.ifBlank { request.memberEmail },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = request.memberEmail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = teamMoneyFmt.format(request.amount),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (request.note.isNotBlank()) {
                Text(
                    text = "ملاحظة الموزع: ${request.note}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (pillText, pillType) = when (status) {
                    SettlementStatus.PENDING -> "بانتظار الاعتماد" to StatusType.WARNING
                    SettlementStatus.APPROVED -> "تم الاستلام والاعتماد" to StatusType.SUCCESS
                    SettlementStatus.REJECTED -> "مرفوض" to StatusType.ERROR
                }
                StatusPill(text = pillText, type = pillType)

                val dateMs = request.createdAt?.toDate()?.time
                if (dateMs != null) {
                    Text(
                        text = timeFmt.format(Date(dateMs)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (request.ownerNote.isNotBlank()) {
                Text(
                    text = "ملاحظتك: ${request.ownerNote}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (status == SettlementStatus.PENDING) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onApprove,
                        colors = ButtonDefaults.buttonColors(containerColor = StatusActiveGreen),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("approve_settlement_${request.id}")
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("اعتماد واستلام", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onReject,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = StatusErrorRed),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("reject_settlement_${request.id}")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("رفض", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceActivityCard(activity: CloudWorkspaceActivity) {
    val timeFmt = remember { SimpleDateFormat("dd/MM hh:mm a", Locale("ar", "SA")) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${activity.actorName.ifBlank { activity.actorEmail }} (${activity.actorRole})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (activity.amount > 0.0) {
                    Text(
                        text = teamMoneyFmt.format(activity.amount),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = StatusActiveGreen
                    )
                }
            }
            Text(
                text = activity.description.ifBlank { "${activity.actionType}: ${activity.targetName}" },
                style = MaterialTheme.typography.bodySmall
            )
            val ts = activity.createdAt?.toDate()?.time
            if (ts != null) {
                Text(
                    text = timeFmt.format(Date(ts)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun InviteOrEditMemberDialog(
    existingInvite: CloudWorkspaceInvite?,
    existingMember: CloudWorkspaceMember?,
    defaultWorkspaceName: String,
    savedRouters: List<SavedRouterEntity>,
    onDismiss: () -> Unit,
    onSave: suspend (
        workspaceName: String,
        memberEmail: String,
        memberDisplayName: String,
        inviteCode: String,
        roleTemplate: WorkspaceRoleTemplate,
        permissions: Set<WorkspacePermission>,
        allowedRouterKeys: List<String>,
        creditLimit: Double,
        creditLimitEnforced: Boolean,
        discountPercent: Double
    ) -> Result<CloudWorkspaceInvite>
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var workspaceName by remember {
        mutableStateOf(existingInvite?.workspaceName?.ifBlank { defaultWorkspaceName } ?: defaultWorkspaceName)
    }
    var memberEmail by remember { mutableStateOf(existingInvite?.memberEmail.orEmpty()) }
    var displayName by remember {
        mutableStateOf(existingMember?.memberDisplayName ?: existingInvite?.memberDisplayName.orEmpty())
    }
    var inviteCode by remember {
        mutableStateOf(
            existingInvite?.inviteCode?.ifBlank { generateShortInviteCode() }
                ?: generateShortInviteCode()
        )
    }
    var selectedRole by remember {
        mutableStateOf(
            WorkspaceRoleTemplate.fromKey(existingMember?.roleTemplate ?: existingInvite?.roleTemplate)
                .takeIf { existingInvite != null } ?: WorkspaceRoleTemplate.DISTRIBUTOR
        )
    }
    var selectedPermissions by remember {
        val raw = existingMember?.permissions ?: existingInvite?.permissions
        val parsed = raw?.mapNotNull { WorkspacePermission.fromKey(it) }?.toSet()
        mutableStateOf(
            if (!parsed.isNullOrEmpty()) parsed else WorkspaceRoleTemplate.DISTRIBUTOR.defaultPermissions
        )
    }
    val initialRouterKeys = remember(existingMember, existingInvite) {
        existingMember?.allowedRouterKeys ?: existingInvite?.allowedRouterKeys ?: listOf("*")
    }
    var allowAllRouters by remember {
        mutableStateOf(initialRouterKeys.isEmpty() || initialRouterKeys.contains("*"))
    }
    var selectedRouterIps by remember {
        mutableStateOf(initialRouterKeys.filter { it != "*" }.toSet())
    }
    var creditLimitText by remember {
        val v = existingMember?.creditLimit ?: existingInvite?.creditLimit ?: 0.0
        mutableStateOf(if (v > 0.0) teamMoneyFmt.format(v).replace(",", "") else "")
    }
    var creditLimitEnforced by remember {
        mutableStateOf(existingMember?.creditLimitEnforced ?: existingInvite?.creditLimitEnforced ?: false)
    }
    var discountText by remember {
        val d = existingMember?.discountPercent ?: existingInvite?.discountPercent ?: 0.0
        mutableStateOf(if (d > 0.0) teamMoneyFmt.format(d).replace(",", "") else "")
    }
    var isSaving by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = if (existingInvite == null) "دعوة عضو / موزع جديد" else "تعديل صلاحيات العضو",
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = workspaceName,
                    onValueChange = { workspaceName = it },
                    label = { Text("اسم الشبكة / مساحة العمل") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = memberEmail,
                    onValueChange = { memberEmail = it },
                    enabled = existingInvite == null,
                    label = { Text("بريد Google للعضو") },
                    placeholder = { Text("employee@gmail.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invite_member_email_input")
                )

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("الاسم الظاهر (مثال: موزع السوق)") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inviteCode,
                        onValueChange = { inviteCode = it.uppercase(Locale.US) },
                        label = { Text("كود الدعوة (اختياري)") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { inviteCode = generateShortInviteCode() },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text("توليد", fontSize = 12.sp)
                    }
                }

                HorizontalDivider()

                Text("قالب الدور الوظيفي:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    WorkspaceRoleTemplate.entries.forEach { role ->
                        FilterChip(
                            selected = selectedRole == role,
                            onClick = {
                                selectedRole = role
                                if (role != WorkspaceRoleTemplate.CUSTOM) {
                                    selectedPermissions = role.defaultPermissions
                                }
                            },
                            label = { Text(role.titleAr, fontSize = 11.sp) }
                        )
                    }
                }
                Text(
                    text = selectedRole.subtitleAr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                Text("الصندوق والسقف المالي:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { creditLimitEnforced = !creditLimitEnforced },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("تفعيل سقف البيع (حد العهدة)", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = creditLimitEnforced,
                        onCheckedChange = { creditLimitEnforced = it }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = creditLimitText,
                        onValueChange = { creditLimitText = it },
                        enabled = creditLimitEnforced,
                        label = { Text("سقف الصندوق") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = discountText,
                        onValueChange = { discountText = it },
                        label = { Text("نسبة العمولة %") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    )
                }

                HorizontalDivider()

                Text("نطاق الراوترات المسموح:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { allowAllRouters = !allowAllRouters },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("السماح بجميع الراوترات (*)", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = allowAllRouters, onCheckedChange = { allowAllRouters = it })
                }
                if (!allowAllRouters) {
                    if (savedRouters.isEmpty()) {
                        Text(
                            text = "لا توجد راوترات محفوظة حالياً؛ قم بالاتصال براوتر أولاً أو فعّل خيار الكل.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        savedRouters.forEach { router ->
                            val isChecked = selectedRouterIps.contains(router.ipAddress)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedRouterIps = if (isChecked) {
                                            selectedRouterIps - router.ipAddress
                                        } else {
                                            selectedRouterIps + router.ipAddress
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedRouterIps = if (checked) {
                                            selectedRouterIps + router.ipAddress
                                        } else {
                                            selectedRouterIps - router.ipAddress
                                        }
                                    }
                                )
                                Column {
                                    Text(router.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                    Text(router.ipAddress, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                Text("تفاصيل الصلاحيات (${selectedPermissions.size}):", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                WorkspacePermission.entries.forEach { perm ->
                    val checked = selectedPermissions.contains(perm)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedRole = WorkspaceRoleTemplate.CUSTOM
                                selectedPermissions = if (checked) selectedPermissions - perm else selectedPermissions + perm
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isNowChecked ->
                                selectedRole = WorkspaceRoleTemplate.CUSTOM
                                selectedPermissions = if (isNowChecked) selectedPermissions + perm else selectedPermissions - perm
                            }
                        )
                        Column {
                            Text(perm.titleAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text(perm.descriptionAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (errorMsg != null) {
                    Text(
                        text = errorMsg.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusErrorRed,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val limitVal = creditLimitText.trim().toDoubleOrNull() ?: 0.0
                    val discountVal = discountText.trim().toDoubleOrNull() ?: 0.0
                    val routerKeys = if (allowAllRouters || selectedRouterIps.isEmpty()) {
                        listOf("*")
                    } else {
                        selectedRouterIps.toList()
                    }
                    isSaving = true
                    errorMsg = null
                    scope.launch {
                        val res = onSave(
                            workspaceName.trim().ifBlank { "شبكتي" },
                            memberEmail.trim(),
                            displayName.trim(),
                            inviteCode.trim(),
                            selectedRole,
                            selectedPermissions,
                            routerKeys,
                            limitVal,
                            creditLimitEnforced,
                            discountVal
                        )
                        isSaving = false
                        res.onSuccess {
                            Toast.makeText(context, "تم حفظ صلاحيات العضو والدعوة بنجاح", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }.onFailure { err ->
                            errorMsg = err.localizedMessage ?: "تعذر حفظ البيانات"
                        }
                    }
                },
                enabled = !isSaving && memberEmail.isNotBlank(),
                modifier = Modifier.testTag("save_member_invite_btn")
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("حفظ وإرسال")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun AssignQuotaToMemberDialog(
    member: CloudWorkspaceMember,
    availableCards: List<HotspotCard>,
    profileNames: List<String>,
    onDismiss: () -> Unit,
    onAssign: suspend (List<HotspotCard>) -> Result<Int>
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selectedProfile by remember { mutableStateOf<String?>(null) }
    var selectedCardIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isAssigning by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val filteredCards = remember(availableCards, selectedProfile) {
        if (selectedProfile == null) availableCards
        else availableCards.filter { it.profile.equals(selectedProfile, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(
                text = "إسناد حصة كروت إلى ${member.memberDisplayName.ifBlank { member.memberEmail }}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (availableCards.isEmpty()) {
                    Text(
                        text = "لا توجد كروت جاهزة للبيع في الراوتر المتصل حالياً. اتصل بالراوتر أو قم بجلب الكروت أولاً.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusWarningAmber
                    )
                } else {
                    if (profileNames.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = selectedProfile == null,
                                onClick = { selectedProfile = null },
                                label = { Text("الكل (${availableCards.size})", fontSize = 11.sp) }
                            )
                            profileNames.forEach { pName ->
                                val count = availableCards.count { it.profile.equals(pName, ignoreCase = true) }
                                if (count > 0) {
                                    FilterChip(
                                        selected = selectedProfile == pName,
                                        onClick = { selectedProfile = pName },
                                        label = { Text("$pName ($count)", fontSize = 11.sp) }
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "المحدد: ${selectedCardIds.size} كرت",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                selectedCardIds = selectedCardIds + filteredCards.take(20).map { it.name }
                            }) {
                                Text("تحديد 20", fontSize = 11.sp)
                            }
                            TextButton(onClick = { selectedCardIds = emptySet() }) {
                                Text("مسح", fontSize = 11.sp)
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(230.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filteredCards.take(150), key = { it.name }) { card ->
                            val isSelected = selectedCardIds.contains(card.name)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                    )
                                    .clickable {
                                        selectedCardIds = if (isSelected) selectedCardIds - card.name else selectedCardIds + card.name
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { checked ->
                                            selectedCardIds = if (checked) selectedCardIds + card.name else selectedCardIds - card.name
                                        }
                                    )
                                    Column {
                                        Text(
                                            text = card.name,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp
                                        )
                                        Text(
                                            text = card.profile,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (card.price.isNotBlank()) {
                                    Text(
                                        text = card.price,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = StatusActiveGreen
                                    )
                                }
                            }
                        }
                    }
                }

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
                    val chosen = availableCards.filter { selectedCardIds.contains(it.name) }
                    isAssigning = true
                    errorMsg = null
                    scope.launch {
                        val res = onAssign(chosen)
                        isAssigning = false
                        res.onSuccess { count ->
                            Toast.makeText(context, "تم إسناد $count كرت بنجاح", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }.onFailure { err ->
                            errorMsg = err.localizedMessage ?: "تعذر إسناد الكروت"
                        }
                    }
                },
                enabled = !isAssigning && selectedCardIds.isNotEmpty()
            ) {
                if (isAssigning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("إسناد (${selectedCardIds.size})")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isAssigning) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun ProcessSettlementDialog(
    request: CloudSettlementRequest,
    approve: Boolean,
    onDismiss: () -> Unit,
    onConfirm: suspend (String) -> Result<Unit>
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var ownerNote by remember { mutableStateOf("") }
    var isProcessing by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(18.dp),
        title = {
            Text(
                text = if (approve) "اعتماد واستلام مبلغ التوريد" else "رفض طلب التوريد",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("العضو: ${request.memberName.ifBlank { request.memberEmail }}")
                Text(
                    text = "المبلغ: ${teamMoneyFmt.format(request.amount)}",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                OutlinedTextField(
                    value = ownerNote,
                    onValueChange = { ownerNote = it },
                    label = { Text("ملاحظة الاعتماد أو سبب الرفض (اختياري)") },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    isProcessing = true
                    scope.launch {
                        val res = onConfirm(ownerNote.trim())
                        isProcessing = false
                        res.onSuccess {
                            Toast.makeText(
                                context,
                                if (approve) "تم اعتماد التوريد وتحديث الصندوق" else "تم رفض طلب التوريد",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDismiss()
                        }.onFailure { err ->
                            Toast.makeText(context, err.localizedMessage ?: "فشلت العملية", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                enabled = !isProcessing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (approve) StatusActiveGreen else StatusErrorRed
                )
            ) {
                Text(if (approve) "تأكيد الاستلام" else "تأكيد الرفض")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isProcessing) {
                Text("تراجع")
            }
        }
    )
}

private fun generateShortInviteCode(): String {
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val suffix = (1..4).map { alphabet.random() }.joinToString("")
    return "NM-$suffix"
}
