package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import com.example.data.cloud.CloudSyncUiState
import com.example.data.cloud.GoogleAuthManager
import com.example.data.cloud.GuestTrialSummary
import com.example.data.cloud.PendingActivationDraft
import com.example.data.cloud.SubscriptionPlanOption
import com.example.ui.theme.StatusActiveGreen
import com.example.ui.theme.StatusErrorRed
import com.example.ui.theme.StatusWarningAmber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AuthScreen(
    onAuthSuccess: () -> Unit,
    onStartGuestTrial: () -> Unit = {},
    guestTrialSummary: GuestTrialSummary? = null,
    onStageActivationDraft: (PendingActivationDraft?) -> Unit = {},
    onStageInviteCode: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val isOAuthConfigured = remember(context) { GoogleAuthManager.isGoogleSignInConfigured(context) }

    var selectedPlan by remember { mutableStateOf(SubscriptionPlanOption.MONTH_1) }
    var contactPhone by remember { mutableStateOf("") }
    var requestNote by remember { mutableStateOf("") }
    var stagedDraft by remember { mutableStateOf<PendingActivationDraft?>(null) }
    var showInviteCodeCard by remember { mutableStateOf(false) }
    var inviteCodeInput by remember { mutableStateOf("") }

    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = stagedDraft != null && !isLoading) {
        stagedDraft = null
        onStageActivationDraft(null)
        errorMessage = null
    }

    fun launchGoogleContinue() {
        isLoading = true
        errorMessage = null
        GoogleAuthManager.onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            scope = scope,
            onAuthSuccess = {
                isLoading = false
                onAuthSuccess()
            },
            onAuthError = { msg ->
                isLoading = false
                errorMessage = msg
            },
            onAuthCancelled = {
                isLoading = false
                errorMessage = "إذا اخترت حسابك ولم يتم إكمال الدخول، فالسبب هو عدم إضافة بصمة SHA-1 الخاصة بنسخة التطبيق في Firebase Console."
            }
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudSync,
                        contentDescription = "شاشة الترحيب والتفعيل",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }

                Text(
                    text = "مرحباً بك في NetManager",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = if (stagedDraft == null) {
                        "جرّب البرنامج مجاناً لمدة 3 أيام فوراً، أو اطلب التفعيل وحدد مدة الاشتراك للبدء."
                    } else {
                        "الخطوة الأخيرة: أكمل المتابعة بحساب Google لإرسال طلب التفعيل للمدير."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                if (errorMessage != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StatusErrorRed.copy(alpha = 0.1f),
                        border = BorderStroke(1.dp, StatusErrorRed.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "خطأ",
                                tint = StatusErrorRed
                            )
                            Text(
                                text = errorMessage ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = StatusErrorRed
                            )
                        }
                    }
                }

                AnimatedContent(
                    targetState = stagedDraft,
                    label = "welcome_activation_step"
                ) { activeDraft ->
                    if (activeDraft == null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            val isGuestTrialExpired = guestTrialSummary?.isExpired == true
                            if (isGuestTrialExpired) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = StatusErrorRed.copy(alpha = 0.09f),
                                    border = BorderStroke(1.dp, StatusErrorRed.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "انتهت الفترة التجريبية المجانية (3 أيام) على هذا الجهاز. أرسل طلب التفعيل أدناه للمتابعة.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StatusErrorRed,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = onStartGuestTrial,
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("start_guest_trial_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (guestTrialSummary != null) {
                                            "متابعة التجربة (${formatRemainingDurationAr(guestTrialSummary.remainingMs)})"
                                        } else {
                                            "فتح البرنامج للتجربة 3 أيام"
                                        },
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = "طلب التفعيل والاشتراك",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "اختر مدة الاشتراك المطلوبة وأرسل طلب التفعيل للإدارة:",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    val planRows = SubscriptionPlanOption.entries.chunked(2)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        planRows.forEach { rowPlans ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                rowPlans.forEach { option ->
                                                    val selected = selectedPlan == option
                                                    Surface(
                                                        shape = RoundedCornerShape(12.dp),
                                                        color = if (selected) {
                                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                                        } else {
                                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                                        },
                                                        border = BorderStroke(
                                                            width = if (selected) 1.5.dp else 1.dp,
                                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                                        ),
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(RoundedCornerShape(12.dp))
                                                            .clickable(enabled = !isLoading) { selectedPlan = option }
                                                            .testTag("welcome_plan_${option.key}")
                                                    ) {
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(horizontal = 10.dp, vertical = 10.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.SpaceBetween
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text(
                                                                    text = option.titleAr,
                                                                    style = MaterialTheme.typography.titleSmall,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                                )
                                                                Text(
                                                                    text = "${option.days} يوم",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                )
                                                            }
                                                            if (selected) {
                                                                Icon(
                                                                    imageVector = Icons.Default.CheckCircle,
                                                                    contentDescription = "محدد",
                                                                    tint = MaterialTheme.colorScheme.primary,
                                                                    modifier = Modifier.size(18.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    OutlinedTextField(
                                        value = contactPhone,
                                        onValueChange = { if (it.length <= 40) contactPhone = it },
                                        label = { Text("رقم الهاتف / الواتساب (اختياري)") },
                                        leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null) },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("welcome_phone_input")
                                    )

                                    OutlinedTextField(
                                        value = requestNote,
                                        onValueChange = { if (it.length <= 300) requestNote = it },
                                        label = { Text("اسم الشبكة أو ملاحظة للمدير (اختياري)") },
                                        maxLines = 2,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("welcome_note_input")
                                    )

                                    Button(
                                        onClick = {
                                            errorMessage = null
                                            val draft = PendingActivationDraft(
                                                plan = selectedPlan,
                                                contactPhone = contactPhone.trim(),
                                                requestNote = requestNote.trim()
                                            )
                                            onStageActivationDraft(draft)
                                            stagedDraft = draft
                                        },
                                        enabled = !isLoading,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(50.dp)
                                            .testTag("welcome_submit_activation_btn")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Send,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("طلب التفعيل وإرسال الطلب", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            TextButton(
                                onClick = {
                                    onStageActivationDraft(null)
                                    onStageInviteCode(inviteCodeInput.trim())
                                    launchGoogleContinue()
                                },
                                enabled = !isLoading,
                                modifier = Modifier.testTag("welcome_existing_account_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AccountCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isLoading) "جاري المتابعة..." else "لديك حساب مفعّل أو دعوة موظف/موزع؟ دخول Google",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showInviteCodeCard = !showInviteCodeCard },
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "انضمام لفريق شبكة عبر كود الدعوة (اختياري)",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = if (showInviteCodeCard) "إخفاء" else "إدخال كود",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (showInviteCodeCard) {
                                        OutlinedTextField(
                                            value = inviteCodeInput,
                                            onValueChange = { inviteCodeInput = it.uppercase(Locale.US).take(24) },
                                            label = { Text("كود الدعوة (مثال: NM-ABCD)") },
                                            singleLine = true,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("auth_invite_code_input")
                                        )
                                        Button(
                                            onClick = {
                                                onStageActivationDraft(null)
                                                onStageInviteCode(inviteCodeInput.trim())
                                                launchGoogleContinue()
                                            },
                                            enabled = !isLoading,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(46.dp)
                                                .testTag("auth_join_with_invite_btn")
                                        ) {
                                            Text(
                                                text = if (isLoading) "جاري الدخول..." else "متابعة بحساب Google والانضمام للشبكة",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = StatusActiveGreen,
                                    modifier = Modifier.size(44.dp)
                                )
                                Text(
                                    text = "تم تجهيز طلب التفعيل",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "المدة المطلوبة: ${activeDraft.plan.fullLabelAr}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        if (activeDraft.contactPhone.isNotBlank()) {
                                            Text(
                                                text = "رقم التواصل: ${activeDraft.contactPhone}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                        if (activeDraft.requestNote.isNotBlank()) {
                                            Text(
                                                text = "الملاحظة: ${activeDraft.requestNote}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }

                                if (!isOAuthConfigured) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = StatusWarningAmber.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, StatusWarningAmber.copy(alpha = 0.45f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "تنبيه: يرجى التأكد من تفعيل Google Sign-In وإضافة بصمة SHA-1 في Firebase لإتمام المتابعة.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = StatusWarningAmber,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }

                                Text(
                                    text = "اضغط على «المتابعة» الآن لتسجيل الدخول بحساب Google، وسيتم إرسال طلبك فوراً إلى مدير النظام مع إمكانية متابعة حالته.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )

                                Button(
                                    onClick = {
                                        onStageActivationDraft(activeDraft)
                                        launchGoogleContinue()
                                    },
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("welcome_continue_after_request_btn")
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text("جاري المتابعة وإرسال الطلب...", fontWeight = FontWeight.Bold)
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.AccountCircle,
                                            contentDescription = null,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("المتابعة بحساب Google وإرسال الطلب", fontWeight = FontWeight.Bold)
                                    }
                                }

                                OutlinedButton(
                                    onClick = {
                                        stagedDraft = null
                                        onStageActivationDraft(null)
                                        errorMessage = null
                                    },
                                    enabled = !isLoading,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp)
                                        .testTag("welcome_edit_request_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("تعديل طلب التفعيل", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudBenefitRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun CloudSyncTopBarChip(
    syncUiState: CloudSyncUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (label, icon, tint) = when (syncUiState) {
        is CloudSyncUiState.Synced -> Triple("سحابة متزامنة", Icons.Default.CloudDone, StatusActiveGreen)
        is CloudSyncUiState.Syncing -> Triple("مزامنة...", Icons.Default.CloudSync, MaterialTheme.colorScheme.primary)
        is CloudSyncUiState.Error -> Triple("خطأ سحابي", Icons.Default.ErrorOutline, StatusErrorRed)
        is CloudSyncUiState.SignedOut -> Triple("وضع محلي", Icons.Default.CloudOff, StatusWarningAmber)
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = tint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.4f)),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag("cloud_sync_chip")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = tint,
                maxLines = 1
            )
        }
    }
}

@Composable
fun CloudSyncStatusDialog(
    syncUiState: CloudSyncUiState,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
    onSignedInSuccess: () -> Unit,
    onDismiss: () -> Unit,
    licenseUiState: com.example.data.cloud.LicenseUiState? = null,
    isOwnerAdmin: Boolean = false,
    onOpenRequestActivation: (() -> Unit)? = null,
    onOpenAdminDashboard: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    var isSigningIn by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }

    val timeFormatter = remember { SimpleDateFormat("hh:mm a • dd/MM", Locale("ar", "SA")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CloudSync,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text("حالة المزامنة والاشتراك", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "المشروع المرتبط: netmanager25",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )

                when (licenseUiState) {
                    is com.example.data.cloud.LicenseUiState.AdminBypass -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "حساب المدير والمالك (وصول دائم ومستثنى)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                if (isOwnerAdmin && onOpenAdminDashboard != null) {
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onOpenAdminDashboard()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("فتح لوحة إدارة الاشتراكات")
                                    }
                                }
                            }
                        }
                    }
                    is com.example.data.cloud.LicenseUiState.TrialActive -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (licenseUiState.isGuestTrial) {
                                        "تجربة مجانية بدون حساب • متبقي ${formatRemainingDurationAr(licenseUiState.remainingMs)}"
                                    } else {
                                        "فترة تجريبية مجانية • متبقي ${formatRemainingDurationAr(licenseUiState.remainingMs)}"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (!licenseUiState.isGuestTrial && onOpenRequestActivation != null) {
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onOpenRequestActivation()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("طلب تفعيل الاشتراك")
                                    }
                                }
                            }
                        }
                    }
                    is com.example.data.cloud.LicenseUiState.SubscriptionActive -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StatusActiveGreen.copy(alpha = 0.1f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "اشتراك نشط (${licenseUiState.record.approvedPlanLabel.ifBlank { "مفعل" }}) • متبقي ${formatRemainingDurationAr(licenseUiState.remainingMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = StatusActiveGreen
                                )
                                if (onOpenRequestActivation != null) {
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onOpenRequestActivation()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("طلب تمديد / تجديد")
                                    }
                                }
                            }
                        }
                    }
                    is com.example.data.cloud.LicenseUiState.WorkspaceMemberActive -> {
                        val ws = licenseUiState.scope
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "عضو فريق في: ${ws.workspaceName.ifBlank { "مساحة عمل" }}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "الدور: ${ws.roleTemplate.titleAr} • المالك: ${ws.ownerEmail}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "صلاحية اشتراك الشبكة متبقية: ${formatRemainingDurationAr(licenseUiState.remainingMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StatusActiveGreen,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    else -> Unit
                }

                when (syncUiState) {
                    is CloudSyncUiState.Synced -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = StatusActiveGreen.copy(alpha = 0.1f),
                            border = BorderStroke(1.dp, StatusActiveGreen.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "متصل بحساب: ${syncUiState.userEmail.ifBlank { syncUiState.userName }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "آخر مزامنة: ${timeFormatter.format(Date(syncUiState.summary.lastSyncedAtMs))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        HorizontalDivider()
                        Text(
                            text = "السجلات المتزامنة مع Firestore:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        SyncCountRow("الراوترات المحفوظة", syncUiState.summary.savedRoutersCount)
                        SyncCountRow("نقاط البيع والموزعون", syncUiState.summary.posAgentsCount)
                        SyncCountRow("سندات القبض والدفعات", syncUiState.summary.posPaymentsCount)
                        SyncCountRow("تخصيصات كروت الموزعين", syncUiState.summary.posAssignmentsCount)
                        SyncCountRow("تسعير الباقات", syncUiState.summary.packagePricingsCount)
                        SyncCountRow("الأرباح الشهرية", syncUiState.summary.monthlyProfitsCount)
                        SyncCountRow("سجل دفعات الكروت", syncUiState.summary.batchHistoryCount)
                    }

                    is CloudSyncUiState.Syncing -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("جاري مزامنة البيانات مع السحابة...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    is CloudSyncUiState.Error -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StatusErrorRed.copy(alpha = 0.1f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = syncUiState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = StatusErrorRed,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    is CloudSyncUiState.SignedOut -> {
                        Text(
                            text = "التطبيق يعمل حالياً في الوضع المحلي فقط. سجّل الدخول بحساب Google لتفعيل النسخ الاحتياطي والمزامنة السحابية عبر أجهزتك.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (authError != null) {
                    Text(
                        text = authError ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusErrorRed
                    )
                }
            }
        },
        confirmButton = {
            if (syncUiState is CloudSyncUiState.SignedOut) {
                Button(
                    onClick = {
                        isSigningIn = true
                        authError = null
                        GoogleAuthManager.onGoogleSignInClicked(
                            context = context,
                            credentialManager = credentialManager,
                            scope = scope,
                            onAuthSuccess = {
                                isSigningIn = false
                                onSignedInSuccess()
                            },
                            onAuthError = { msg ->
                                isSigningIn = false
                                authError = msg
                            },
                            onAuthCancelled = {
                                isSigningIn = false
                            }
                        )
                    },
                    enabled = !isSigningIn,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("dialog_google_sign_in_button")
                ) {
                    if (isSigningIn) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("تسجيل الدخول بـ Google")
                    }
                }
            } else {
                Button(
                    onClick = onSyncNow,
                    enabled = syncUiState !is CloudSyncUiState.Syncing,
                    modifier = Modifier.testTag("dialog_sync_now_button")
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("مزامنة الآن")
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (syncUiState !is CloudSyncUiState.SignedOut) {
                    TextButton(
                        onClick = {
                            onSignOut()
                            onDismiss()
                        },
                        modifier = Modifier.testTag("dialog_sign_out_button")
                    ) {
                        Icon(
                            Icons.Default.Logout,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = StatusErrorRed
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("خروج", color = StatusErrorRed)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("إغلاق")
                }
            }
        }
    )
}

@Composable
private fun SyncCountRow(label: String, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}
