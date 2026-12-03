package com.example.ui.screens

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
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import com.example.data.cloud.ActivationRequestStatus
import com.example.data.cloud.CloudSubscriptionRecord
import com.example.data.cloud.ExpirationReason
import com.example.data.cloud.GoogleAuthManager
import com.example.data.cloud.LicenseUiState
import com.example.data.cloud.MILLIS_PER_DAY
import com.example.data.cloud.SubscriptionPlanOption
import com.example.ui.theme.StatusActiveGreen
import com.example.ui.theme.StatusErrorRed
import com.example.ui.theme.StatusWarningAmber
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatRemainingDurationAr(remainingMs: Long): String {
    if (remainingMs <= 0L) return "منتهية"
    val totalMinutes = remainingMs / 60_000L
    val days = totalMinutes / (60L * 24L)
    val hours = (totalMinutes % (60L * 24L)) / 60L
    val minutes = totalMinutes % 60L
    return when {
        days >= 2 -> "$days أيام و $hours ساعة"
        days == 1L -> "يوم واحد و $hours ساعة"
        hours > 0L -> "$hours ساعة و $minutes دقيقة"
        else -> "${minutes.coerceAtLeast(1L)} دقيقة"
    }
}

fun formatLicenseDateAr(epochMs: Long): String {
    val fmt = SimpleDateFormat("dd/MM/yyyy • hh:mm a", Locale("ar", "SA"))
    return fmt.format(Date(epochMs))
}

@Composable
fun LicenseCheckingScreen(
    email: String,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.widthIn(max = 420.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = "التحقق من الترخيص",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }
                CircularProgressIndicator(strokeWidth = 3.dp)
                Text(
                    text = "جاري التحقق من حالة الاشتراك والترخيص...",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                if (email.isNotBlank()) {
                    Text(
                        text = email,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = onSignOut,
                    modifier = Modifier.testTag("checking_sign_out_btn")
                ) {
                    Text("تبديل الحساب")
                }
            }
        }
    }
}

@Composable
fun TrialOrExpiryBanner(
    licenseUiState: LicenseUiState,
    onRequestActivationClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (licenseUiState) {
        is LicenseUiState.TrialActive -> {
            val remainingText = formatRemainingDurationAr(licenseUiState.remainingMs)
            val isPending = licenseUiState.record.parsedRequestStatus() == ActivationRequestStatus.PENDING
            val accent = if (licenseUiState.remainingMs < MILLIS_PER_DAY) StatusWarningAmber else MaterialTheme.colorScheme.primary
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("trial_status_banner"),
                shape = RoundedCornerShape(14.dp),
                color = accent.copy(alpha = 0.11f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AccessTime,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "فترة تجريبية مجانية • متبقي $remainingText",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    licenseUiState.isGuestTrial ->
                                        "تجربة بدون تسجيل دخول • تنتهي ${formatLicenseDateAr(licenseUiState.trialEndsAtMs)}"
                                    isPending ->
                                        "طلب التفعيل (${licenseUiState.record.requestedPlanLabel}) قيد المراجعة"
                                    else ->
                                        "تنتهي تلقائياً بتاريخ ${formatLicenseDateAr(licenseUiState.trialEndsAtMs)}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onRequestActivationClick,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        modifier = Modifier.testTag("banner_activate_now_btn")
                    ) {
                        Text(
                            text = if (isPending) "حالة الطلب" else "تفعيل الآن",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        is LicenseUiState.SubscriptionActive -> {
            if (licenseUiState.remainingMs <= 3L * MILLIS_PER_DAY) {
                val remainingText = formatRemainingDurationAr(licenseUiState.remainingMs)
                Surface(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("expiring_soon_banner"),
                    shape = RoundedCornerShape(14.dp),
                    color = StatusWarningAmber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, StatusWarningAmber.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.HourglassTop,
                                contentDescription = null,
                                tint = StatusWarningAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "اشتراكك ينتهي خلال $remainingText",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = StatusWarningAmber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onRequestActivationClick,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("banner_renew_btn")
                        ) {
                            Text("تجديد", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        is LicenseUiState.WorkspaceMemberActive -> {
            if (licenseUiState.scope.isOverCreditLimit) {
                Surface(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("credit_limit_warning_banner"),
                    shape = RoundedCornerShape(14.dp),
                    color = StatusErrorRed.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, StatusErrorRed.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = StatusErrorRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "تم بلوغ سقف الصندوق المالي (${licenseUiState.scope.creditLimit.toInt()}). يرجى إرسال طلب توريد من تبويب «صندوقي».",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = StatusErrorRed
                        )
                    }
                }
            }
        }

        else -> Unit
    }
}

@Composable
fun SubscriptionGateScreen(
    userEmail: String,
    userName: String,
    licenseUiState: LicenseUiState,
    onRefreshStatus: suspend () -> Result<Unit>,
    onSubmitRequest: suspend (SubscriptionPlanOption, String, String) -> Result<Unit>,
    onSignOut: () -> Unit,
    onRedeemInviteCode: (suspend (String) -> Result<String>)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }

    val lockedState = licenseUiState as? LicenseUiState.Locked
    val errorState = licenseUiState as? LicenseUiState.Error
    val record = lockedState?.record
    val isGuestMode = lockedState?.isGuestMode == true
    val isWorkspaceLocked = lockedState?.reason == ExpirationReason.PARENT_SUBSCRIPTION_ENDED ||
        lockedState?.reason == ExpirationReason.MEMBER_SUSPENDED

    val initialPlan = remember(record?.requestedPlanKey) {
        SubscriptionPlanOption.fromKey(record?.requestedPlanKey) ?: SubscriptionPlanOption.MONTH_1
    }
    var selectedPlan by remember(initialPlan) { mutableStateOf(initialPlan) }
    var contactPhone by remember(record?.contactPhone) { mutableStateOf(record?.contactPhone.orEmpty()) }
    var requestNote by remember(record?.requestNote) { mutableStateOf(record?.requestNote.orEmpty()) }
    var inviteCodeInput by remember { mutableStateOf("") }
    var isRedeemingInvite by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }
    var isSigningIn by remember { mutableStateOf(false) }

    val headerTint = when {
        errorState != null -> StatusWarningAmber
        lockedState?.reason == ExpirationReason.ACCOUNT_SUSPENDED ||
            lockedState?.reason == ExpirationReason.MEMBER_SUSPENDED ||
            lockedState?.reason == ExpirationReason.PARENT_SUBSCRIPTION_ENDED -> StatusErrorRed
        else -> StatusErrorRed
    }

    val headline = when {
        errorState != null -> "تعذر التحقق من الترخيص"
        lockedState?.reason == ExpirationReason.PARENT_SUBSCRIPTION_ENDED ->
            "انتهى اشتراك صاحب الشبكة الرئيسية"
        lockedState?.reason == ExpirationReason.MEMBER_SUSPENDED ->
            "تم إيقاف صلاحيتك من صاحب الشبكة"
        lockedState?.reason == ExpirationReason.ACCOUNT_SUSPENDED -> "تم إيقاف الحساب مؤقتاً"
        lockedState?.reason == ExpirationReason.SUBSCRIPTION_ENDED -> "انتهت مدة اشتراكك"
        else -> "انتهت الفترة التجريبية (3 أيام)"
    }

    val wsNameLabel = lockedState?.blockedWorkspaceName?.takeIf { it.isNotBlank() } ?: "الشبكة الرئيسية"
    val subtitle = when {
        errorState != null -> errorState.message
        isGuestMode ->
            "انتهت مهلة التجربة المجانية بدون حساب (3 أيام). بياناتك محفوظة بالكامل على جهازك؛ سجّل الدخول بحساب Google الآن لإرسال طلب التفعيل للمدير."
        lockedState?.reason == ExpirationReason.PARENT_SUBSCRIPTION_ENDED ->
            "انتهى الاشتراك الأساسي لمساحة العمل ($wsNameLabel). تواصل مع صاحب الشبكة لتجديد اشتراكه، وسيعمل حسابك وصندوقك تلقائياً فور التجديد."
        lockedState?.reason == ExpirationReason.MEMBER_SUSPENDED ->
            "تم تعليق صلاحية حسابك في مساحة العمل ($wsNameLabel) من قِبل مدير الشبكة. تواصل معه لإعادة تفعيل الصلاحية."
        lockedState?.reason == ExpirationReason.ACCOUNT_SUSPENDED ->
            "تم إيقاف صلاحية الاستخدام لهذا الحساب من قِبل الإدارة. يمكنك التواصل أو إرسال طلب إعادة تفعيل."
        lockedState?.reason == ExpirationReason.SUBSCRIPTION_ENDED ->
            "انتهت مدة الباقة السابقة. جميع بياناتك وإعداداتك محفوظة بأمان؛ اختر مدة التجديد وأرسل طلب التفعيل لإعادة فتح التطبيق فوراً."
        else ->
            "انتهت مهلة التجربة المجانية ذات الـ 3 أيام. بياناتك وسجلاتك محفوظة بالكامل؛ اختر مدة الاشتراك المطلوبة وأرسل طلب التفعيل للمدير."
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            headerTint.copy(alpha = 0.08f),
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(headerTint.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (errorState != null) Icons.Default.ErrorOutline else Icons.Default.Lock,
                        contentDescription = headline,
                        tint = headerTint,
                        modifier = Modifier.size(36.dp)
                    )
                }

                Text(
                    text = headline,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = userName.ifBlank { "حساب المستخدم" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = userEmail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val expMs = lockedState?.expiredAtMs
                            if (expMs != null && expMs > 0L) {
                                Text(
                                    text = "تاريخ الانتهاء: ${formatLicenseDateAr(expMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = headerTint
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (record != null && record.parsedRequestStatus() == ActivationRequestStatus.PENDING) {
                    PendingRequestStatusCard(record = record)
                } else if (record != null && record.parsedRequestStatus() == ActivationRequestStatus.REJECTED && record.adminNote.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StatusErrorRed.copy(alpha = 0.09f),
                        border = BorderStroke(1.dp, StatusErrorRed.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "ملاحظة الإدارة على الطلب السابق:",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = StatusErrorRed
                            )
                            Text(
                                text = record.adminNote,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                } else if (record != null && record.adminNote.isNotBlank() && lockedState?.reason == ExpirationReason.ACCOUNT_SUSPENDED) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StatusErrorRed.copy(alpha = 0.09f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "سبب الإيقاف: ${record.adminNote}",
                            style = MaterialTheme.typography.bodySmall,
                            color = StatusErrorRed,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (errorState == null && isGuestMode) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "لإرسال طلب التفعيل وفتح التطبيق",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "سجّل الدخول بحساب Google لتتمكن من اختيار مدة الاشتراك (شهر، 3 أشهر، 6 أشهر، أو سنة) وإرسال الطلب للمدير فوراً.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    isSigningIn = true
                                    GoogleAuthManager.onGoogleSignInClicked(
                                        context = context,
                                        credentialManager = credentialManager,
                                        scope = scope,
                                        onAuthSuccess = {
                                            isSigningIn = false
                                        },
                                        onAuthError = { msg ->
                                            isSigningIn = false
                                            scope.launch {
                                                snackbarHostState.showSnackbar(msg)
                                            }
                                        },
                                        onAuthCancelled = {
                                            isSigningIn = false
                                        }
                                    )
                                },
                                enabled = !isSigningIn,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("guest_gate_google_sign_in_btn")
                            ) {
                                if (isSigningIn) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("جاري تسجيل الدخول...", fontWeight = FontWeight.Bold)
                                } else {
                                    Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("تسجيل الدخول بحساب Google وطلب التفعيل", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                } else if (errorState == null && !isWorkspaceLocked) {
                    ActivationPlanRequestFormCard(
                        selectedPlan = selectedPlan,
                        onSelectPlan = { selectedPlan = it },
                        contactPhone = contactPhone,
                        onPhoneChange = { contactPhone = it },
                        requestNote = requestNote,
                        onNoteChange = { requestNote = it },
                        isSubmitting = isSubmitting,
                        buttonLabel = if (record?.parsedRequestStatus() == ActivationRequestStatus.PENDING) {
                            "تحديث طلب التفعيل"
                        } else {
                            "إرسال طلب التفعيل للمدير"
                        },
                        onSubmit = {
                            isSubmitting = true
                            scope.launch {
                                val res = onSubmitRequest(selectedPlan, contactPhone, requestNote)
                                isSubmitting = false
                                snackbarHostState.showSnackbar(
                                    if (res.isSuccess) {
                                        "تم إرسال طلب التفعيل (${selectedPlan.fullLabelAr}) بنجاح. سيُفتح التطبيق تلقائياً فور موافقة المدير."
                                    } else {
                                        res.exceptionOrNull()?.localizedMessage ?: "تعذر إرسال الطلب، تأكد من اتصال الإنترنت."
                                    }
                                )
                            }
                        }
                    )
                }

                if (errorState == null && !isGuestMode && onRedeemInviteCode != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "هل لديك كود دعوة من صاحب شبكة مفعّلة؟",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            OutlinedTextField(
                                value = inviteCodeInput,
                                onValueChange = { inviteCodeInput = it.uppercase(Locale.US).take(24) },
                                label = { Text("كود الدعوة (مثال: NM-ABCD)") },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gate_invite_code_input")
                            )
                            OutlinedButton(
                                onClick = {
                                    isRedeemingInvite = true
                                    scope.launch {
                                        val res = onRedeemInviteCode(inviteCodeInput.trim())
                                        isRedeemingInvite = false
                                        snackbarHostState.showSnackbar(
                                            res.fold(
                                                onSuccess = { wsName -> "تم الانضمام لمساحة العمل: $wsName" },
                                                onFailure = { it.localizedMessage ?: "كود الدعوة غير صالح" }
                                            )
                                        )
                                    }
                                },
                                enabled = !isRedeemingInvite && inviteCodeInput.isNotBlank(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("gate_redeem_invite_btn")
                            ) {
                                if (isRedeemingInvite) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("تفعيل عبر كود الدعوة", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!isGuestMode) {
                        OutlinedButton(
                            onClick = {
                                isRefreshing = true
                                scope.launch {
                                    val res = onRefreshStatus()
                                    isRefreshing = false
                                    if (res.isFailure) {
                                        snackbarHostState.showSnackbar(
                                            res.exceptionOrNull()?.localizedMessage ?: "تعذر التحديث الآن"
                                        )
                                    } else {
                                        snackbarHostState.showSnackbar("تم تحديث حالة الاشتراك من السحابة")
                                    }
                                }
                            },
                            enabled = !isRefreshing && !isSubmitting,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("license_refresh_btn")
                        ) {
                            if (isRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("تحديث الحالة", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onSignOut,
                        enabled = !isSubmitting && !isSigningIn,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("license_sign_out_btn")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Logout,
                            contentDescription = null,
                            tint = StatusErrorRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isGuestMode) "العودة لشاشة الترحيب" else "تبديل الحساب",
                            color = StatusErrorRed,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingRequestStatusCard(record: CloudSubscriptionRecord) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StatusWarningAmber.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, StatusWarningAmber.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pending_request_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.HourglassTop,
                    contentDescription = null,
                    tint = StatusWarningAmber
                )
                Text(
                    text = "طلب التفعيل قيد المراجعة",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = StatusWarningAmber
                )
            }
            Text(
                text = "المدة المطلوبة: ${record.requestedPlanLabel.ifBlank { "${record.requestedDays} يوم" }}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold
            )
            if (record.requestNote.isNotBlank()) {
                Text(
                    text = "ملاحظتك: ${record.requestNote}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "بمجرد موافقة مدير النظام سيُفتح التطبيق تلقائياً وتعود كافة بياناتك للعمل.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ActivationPlanRequestFormCard(
    selectedPlan: SubscriptionPlanOption,
    onSelectPlan: (SubscriptionPlanOption) -> Unit,
    contactPhone: String,
    onPhoneChange: (String) -> Unit,
    requestNote: String,
    onNoteChange: (String) -> Unit,
    isSubmitting: Boolean,
    buttonLabel: String,
    onSubmit: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "اختر مدة الاشتراك المطلوبة",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            SubscriptionPlanOption.entries.forEach { option ->
                val isSelected = selectedPlan == option
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    },
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !isSubmitting) { onSelectPlan(option) }
                        .testTag("plan_option_${option.key}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = option.titleAr,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = option.subtitleAr,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "محدد",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = contactPhone,
                onValueChange = { if (it.length <= 40) onPhoneChange(it) },
                label = { Text("رقم الهاتف / الواتساب (اختياري)") },
                leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("activation_phone_input")
            )

            OutlinedTextField(
                value = requestNote,
                onValueChange = { if (it.length <= 300) onNoteChange(it) },
                label = { Text("ملاحظة لمدير النظام (اسم الشبكة / مرجع الدفع)") },
                maxLines = 3,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("activation_note_input")
            )

            Button(
                onClick = onSubmit,
                enabled = !isSubmitting,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("submit_activation_request_btn")
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("جاري إرسال الطلب...", fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(buttonLabel, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun RequestActivationDialog(
    licenseUiState: LicenseUiState,
    onSubmitRequest: suspend (SubscriptionPlanOption, String, String) -> Result<Unit>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val isGuestTrial = (licenseUiState as? LicenseUiState.TrialActive)?.isGuestTrial == true
    val currentRecord = when (licenseUiState) {
        is LicenseUiState.TrialActive -> licenseUiState.record
        is LicenseUiState.SubscriptionActive -> licenseUiState.record
        is LicenseUiState.Locked -> licenseUiState.record
        else -> null
    }
    var selectedPlan by remember(currentRecord?.requestedPlanKey) {
        mutableStateOf(SubscriptionPlanOption.fromKey(currentRecord?.requestedPlanKey) ?: SubscriptionPlanOption.MONTH_1)
    }
    var contactPhone by remember(currentRecord?.contactPhone) {
        mutableStateOf(currentRecord?.contactPhone.orEmpty())
    }
    var requestNote by remember(currentRecord?.requestNote) {
        mutableStateOf(currentRecord?.requestNote.orEmpty())
    }
    var isSubmitting by remember { mutableStateOf(false) }
    var isSigningIn by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var isSuccess by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(
                text = if (isGuestTrial) "تفعيل الاشتراك الدائم" else "طلب تفعيل / تجديد الاشتراك",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isGuestTrial && licenseUiState is LicenseUiState.TrialActive) {
                    Text(
                        text = "أنت تستخدم وضع التجربة المجانية بدون حساب • متبقي ${formatRemainingDurationAr(licenseUiState.remainingMs)}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "لطلب تفعيل باقة شهرية أو سنوية وربطها مع مدير النظام، سجّل الدخول بحساب Google أولاً (جميع بياناتك المحلية ستظل محفوظة).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (feedbackMessage != null) {
                        Text(
                            text = feedbackMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = StatusErrorRed,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    if (currentRecord != null && currentRecord.parsedRequestStatus() == ActivationRequestStatus.PENDING) {
                        PendingRequestStatusCard(record = currentRecord)
                    }

                    when (licenseUiState) {
                        is LicenseUiState.TrialActive -> {
                            Text(
                                text = "الفترة التجريبية متبقي منها: ${formatRemainingDurationAr(licenseUiState.remainingMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        is LicenseUiState.SubscriptionActive -> {
                            Text(
                                text = "اشتراكك الحالي ساري حتى: ${formatLicenseDateAr(licenseUiState.expiresAtMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = StatusActiveGreen,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        else -> Unit
                    }

                    HorizontalDivider()

                    SubscriptionPlanOption.entries.forEach { option ->
                        val selected = selectedPlan == option
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = !isSubmitting) { selectedPlan = option }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = option.fullLabelAr,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                                if (selected) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = contactPhone,
                        onValueChange = { if (it.length <= 40) contactPhone = it },
                        label = { Text("رقم الهاتف / الواتساب (اختياري)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = requestNote,
                        onValueChange = { if (it.length <= 300) requestNote = it },
                        label = { Text("ملاحظة للمدير") },
                        maxLines = 2,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (feedbackMessage != null) {
                        Text(
                            text = feedbackMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isSuccess) StatusActiveGreen else StatusErrorRed,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (isGuestTrial) {
                Button(
                    onClick = {
                        isSigningIn = true
                        feedbackMessage = null
                        GoogleAuthManager.onGoogleSignInClicked(
                            context = context,
                            credentialManager = credentialManager,
                            scope = scope,
                            onAuthSuccess = {
                                isSigningIn = false
                                onDismiss()
                            },
                            onAuthError = { msg ->
                                isSigningIn = false
                                feedbackMessage = msg
                            },
                            onAuthCancelled = {
                                isSigningIn = false
                            }
                        )
                    },
                    enabled = !isSigningIn,
                    modifier = Modifier.testTag("guest_dialog_google_sign_in_btn")
                ) {
                    Text(if (isSigningIn) "جاري التسجيل..." else "تسجيل الدخول بـ Google")
                }
            } else {
                Button(
                    onClick = {
                        isSubmitting = true
                        feedbackMessage = null
                        scope.launch {
                            val res = onSubmitRequest(selectedPlan, contactPhone, requestNote)
                            isSubmitting = false
                            isSuccess = res.isSuccess
                            feedbackMessage = if (res.isSuccess) {
                                "تم إرسال طلب التفعيل بنجاح للمدير"
                            } else {
                                res.exceptionOrNull()?.localizedMessage ?: "تعذر إرسال الطلب"
                            }
                        }
                    },
                    enabled = !isSubmitting
                ) {
                    Text(if (isSubmitting) "جاري الإرسال..." else "إرسال الطلب")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
fun AdminDashboardTopBarButton(
    pendingCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)),
        modifier = modifier.testTag("owner_admin_dashboard_btn")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.AdminPanelSettings,
                contentDescription = "لوحة إدارة الاشتراكات",
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = if (pendingCount > 0) "الإدارة ($pendingCount)" else "الإدارة",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 1
            )
        }
    }
}
