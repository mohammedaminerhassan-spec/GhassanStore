package com.example.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.GsCard
import com.example.ui.components.OfflineBanner
import com.example.ui.components.PrimaryButton
import com.example.ui.components.AppRadius
import com.example.ui.components.AppSpacing
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Fallback only, used when the server plan list is empty/unavailable.
// Primary source is PayPalRepository.getPlans() via ShopViewModel
// (loaded in LaunchedEffect below); keep these in sync with
// PAYPAL_MONTHLY_AMOUNT / PAYPAL_YEARLY_AMOUNT on the backend until the
// server list is verified end-to-end.
private const val MONTHLY_PRICE_MAD = 49.0
private const val YEARLY_PRICE_MAD = 499.0
private const val MONTHS_PER_YEAR = 12
// Derived, never hardcoded: 49*12-499 = 89 MAD saved, 15% off, 7.4 MAD/month.
private val YEARLY_SAVINGS_MAD = MONTHLY_PRICE_MAD * MONTHS_PER_YEAR - YEARLY_PRICE_MAD
private val YEARLY_SAVINGS_PCT =
    (YEARLY_SAVINGS_MAD / (MONTHLY_PRICE_MAD * MONTHS_PER_YEAR) * 100).roundToInt()
private val YEARLY_SAVINGS_PER_MONTH = YEARLY_SAVINGS_MAD / MONTHS_PER_YEAR
private val YEARLY_SAVINGS_PER_MONTH_TEXT =
    "%.1f".format(java.util.Locale.US, YEARLY_SAVINGS_PER_MONTH)

private data class Plan(
    val id: String,
    val title: String,
    val subtitle: String,
    val price: String,
    val period: String,
    val badge: String?,
    val features: List<String>,
    val recommended: Boolean
)

private val PLANS = listOf(
    Plan(
        id = "premium_monthly",
        title = "الاحترافية الشهرية",
        subtitle = "للتجار النشطين",
        price = "49",
        period = "MAD / شهر",
        badge = "الخيار المهني",
        recommended = true,
        features = listOf(
            "إزالة كاملة للإعلانات",
            "انتشار الريلز ×3 (خوارزمية ذات أولوية)",
            "لوحة تحليلات احترافية (مبيعات، زوار، تحويل)",
            "مساعد AI لتحليل السوق والتسعير",
            "دعم فني بأولوية (24 ساعة)",
            "شارة تاجر موثق"
        )
    ),
    Plan(
        id = "premium_yearly",
        title = "المؤسسة السنوية",
        subtitle = "للمؤسسات والعلامات الطموحة",
        price = "499",
        period = "MAD / سنة",
        badge = "توفير ${YEARLY_SAVINGS_MAD.toInt()} درهم — $YEARLY_SAVINGS_PCT% خصم",
        recommended = false,
        features = listOf(
            "كل مزايا الاحترافية الشهرية",
            "توفير $YEARLY_SAVINGS_PER_MONTH_TEXT درهم/شهر مقابل الشهري",
            "دعم مخصص 24/7 (هاتف + واتساب)",
            "شارة ذهبية للمؤسسات",
            "وصول غير محدود لنماذج AI المتقدمة",
            "تقارير AI شهرية + توصيات نمو",
            "أولوية في الحملات الترويجية",
            "نسخ احتياطي سحابي يومي"
        )
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionScreen(
    viewModel: ShopViewModel,
    authViewModel: AuthViewModel,
    onBack: () -> Unit
) {
    val isPremium by viewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionPlan by viewModel.subscriptionPlan.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var selectedPlan by remember { mutableStateOf<Plan?>(null) }
    var confirmCancel by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.checkSubscriptionStatus()
        viewModel.loadSubscriptionPlans()
    }
    val serverPlans by viewModel.subscriptionPlans.collectAsStateWithLifecycle()
    val displayPlans = serverPlans.mapNotNull { sp ->
        val local = PLANS.firstOrNull { it.id == sp.id }
        Plan(
            id = sp.id,
            title = sp.name.ifBlank { local?.title ?: sp.id },
            subtitle = local?.subtitle ?: "",
            price = if (sp.price % 1.0 == 0.0) sp.price.toInt().toString() else sp.price.toString(),
            period = when (sp.interval) {
                "month" -> "MAD / شهر"
                "year" -> "MAD / سنة"
                else -> local?.period ?: ""
            },
            badge = local?.badge,
            features = sp.features.ifEmpty { local?.features ?: emptyList() },
            recommended = sp.id == "premium_monthly"
        )
    }.ifEmpty { PLANS }

    // A payment needs the server. Show the shared offline banner (the same
    // behaviour as dashboard/chat) and keep the action disabled while offline.
    val isOffline by com.example.ui.components.rememberIsOffline()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "الاشتراك المهني",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "GhassanStore Business",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
        ) {
            OfflineBanner(isOffline = isOffline, onRetry = {
                viewModel.checkSubscriptionStatus()
            })

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(56.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.BusinessCenter,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                Text(
                    text = if (isPremium) "اشتراكك النشط" else "طوّر أعمالك مع GhassanStore",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = if (isPremium) "إدارة اشتراكك المهني"
                    else "حلول مصممة للتجار المحترفين — نمو، مصداقية، وأداء",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            if (isPremium) {
                ActiveSubscriptionCard(planId = subscriptionPlan, onCancel = { confirmCancel = true })
            } else {
                FreePlanCard()
            }

            Text(
                text = "اختر خطة النمو",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = AppSpacing.sm)
            )

            displayPlans.forEach { plan ->
                PlanCard(
                    plan = plan,
                    isCurrent = isPremium && subscriptionPlan == plan.id,
                    isOffline = isOffline,
                    onSubscribe = { selectedPlan = plan }
                )
            }

            SecurityNote()
            Spacer(Modifier.height(AppSpacing.lg))
        }
    }

    selectedPlan?.let { plan ->
        PaymentConfirmationDialog(
            plan = plan,
            onDismiss = { selectedPlan = null },
            onConfirm = {
                viewModel.initiatePayPalPayment(
                    context = context,
                    planId = plan.id,
                    onSuccess = { selectedPlan = null },
                    onError = { msg ->
                        selectedPlan = null
                        scope.launch { snackbar.showSnackbar(msg) }
                    }
                )
            }
        )
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("إلغاء الاشتراك", style = MaterialTheme.typography.titleMedium) },
            text = { Text("هل تريد فعلاً إلغاء اشتراكك؟ ستفقد مزايا الخطة الاحترافية.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = false
                    viewModel.cancelSubscription { ok ->
                        scope.launch {
                            snackbar.showSnackbar(
                                if (ok) "تم إلغاء الاشتراك"
                                else "تعذر إلغاء الاشتراك، تحقق من الاتصال وحاول مرة أخرى"
                            )
                        }
                    }
                }) { Text("إلغاء الاشتراك", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("تراجع") } }
        )
    }
}

@Composable
private fun ActiveSubscriptionCard(planId: String, onCancel: () -> Unit) {
    val name = when (planId) {
        "premium_monthly" -> "الاحترافية الشهرية"
        "premium_yearly" -> "المؤسسة السنوية"
        else -> planId.ifBlank { "الخطة المهنية" }
    }
    GsCard(containerColor = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(AppSpacing.lg), verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
                Icon(
                    Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        "اشتراك نشط — $name",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        "يتم تجديد الفوترة تلقائياً • يمكنك الإلغاء في أي وقت",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
            }
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) { Text("إلغاء الاشتراك") }
        }
    }
}

@Composable
private fun FreePlanCard() {
    GsCard {
        Column(Modifier.padding(AppSpacing.lg), verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            Text("الخطة المجانية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            listOf("حتى 10 منتجات", "تصفح الريلز", "بحث أساسي", "دعم المجتمع").forEach { feature ->
                FeatureRow(Icons.Default.Check, feature, enabled = false)
            }
        }
    }
}

@Composable
private fun PlanCard(plan: Plan, isCurrent: Boolean, isOffline: Boolean, onSubscribe: () -> Unit) {
    GsCard(
        containerColor = if (plan.recommended) MaterialTheme.colorScheme.surfaceVariant
        else MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(AppSpacing.lg), verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(plan.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        plan.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                plan.badge?.let {
                    AssistChip(onClick = {}, label = { Text(it, style = MaterialTheme.typography.labelSmall) })
                }
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                Text(plan.price, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Text(
                    plan.period,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = AppSpacing.sm)
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            plan.features.forEach { FeatureRow(Icons.Default.CheckCircle, it, enabled = true) }
            if (isCurrent) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.md),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        Modifier.padding(AppSpacing.md),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Verified, contentDescription = null)
                        Spacer(Modifier.width(AppSpacing.sm))
                        Text("الخطة الحالية", fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                PrimaryButton(
                    text = if (isOffline) "الاشتراك يتطلب اتصالاً بالإنترنت" else "الاشتراك عبر PayPal — دفع آمن",
                    onClick = onSubscribe,
                    enabled = !isOffline,
                    icon = Icons.Default.Lock
                )
            }
        }
    }
}

@Composable
private fun FeatureRow(icon: ImageVector, text: String, enabled: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) LocalAppColors.current.success else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SecurityNote() {
    GsCard(containerColor = MaterialTheme.colorScheme.secondaryContainer) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Security, contentDescription = null)
                Spacer(Modifier.width(AppSpacing.sm))
                Text(
                    "دفع آمن ومشفر عبر PayPal",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                "لا نحفظ بيانات بطاقتك البنكية مطلقاً — تتم المعالجة مباشرة عبر PayPal. فاتورة رسمية وتأكيد فوري بعد الدفع.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun PaymentConfirmationDialog(plan: Plan, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var agreed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = null) },
        title = { Text("تأكيد الدفع — PayPal", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
                Text(
                    "معاملة حقيقية — سيتم اقتطاع المبلغ فوراً",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                GsCard(containerColor = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.padding(AppSpacing.md), verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                        SummaryRow("الخطة", plan.title)
                        SummaryRow("المبلغ الإجمالي", "${plan.price} ${plan.period}")
                        SummaryRow("طريقة الدفع", "PayPal (آمن)")
                        SummaryRow("الفوترة", if (plan.id == "premium_monthly") "شهرية متجددة" else "سنوية متجددة")
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.sm))
                        .padding(AppSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                    Text(
                        "أوافق على الاشتراك وأفهم أنه سيتم اقتطاع ${plan.price} ${plan.period} عبر PayPal فوراً، مع تجديد تلقائي يمكن إلغاؤه في أي وقت.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = agreed) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(AppSpacing.sm))
                Text("تأكيد وادفع — ${plan.price} ${plan.period}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}
