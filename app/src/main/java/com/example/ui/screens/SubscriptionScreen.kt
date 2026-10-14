package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val BgPrimary = Color(0xFF0A0E1A)
private val BgCard = Color(0xFF141A2A)
private val BgCardElevated = Color(0xFF1A2340)
private val BorderSubtle = Color(0xFF2A3655)
private val TextPrimary = Color(0xFFF8FAFC)
private val TextSecondary = Color(0xFF94A3B8)
private val TextMuted = Color(0xFF64748B)
private val AccentNavy = Color(0xFF1E3A5F)
private val AccentGold = Color(0xFFC5A059)
private val AccentGoldDark = Color(0xFF8B7355)
private val SuccessGreen = Color(0xFF059669)
private val SuccessBg = Color(0xFF064E3B)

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
    var showPaymentDialog by remember { mutableStateOf(false) }
    var selectedPlan by remember { mutableStateOf("") }
    var selectedPlanName by remember { mutableStateOf("") }
    var selectedPlanPrice by remember { mutableStateOf("") }
    var selectedPlanPeriod by remember { mutableStateOf("") }
    val paySnackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirmCancel by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { viewModel.checkSubscriptionStatus() }

    Scaffold(
        containerColor = BgPrimary,
        snackbarHost = { SnackbarHost(paySnackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("الاشتراك المهني", fontWeight = FontWeight.Bold, color = TextPrimary, fontSize = 18.sp)
                        Text("GhassanStore Business", fontSize = 12.sp, color = TextMuted, letterSpacing = 0.5.sp)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BgPrimary)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {

            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(BgCard)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.BusinessCenter, null, tint = AccentGold, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    if (isPremium) "اشتراكك النشط" else "طوّر أعمالك مع GhassanStore",
                    fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextPrimary, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (isPremium) "إدارة اشتراكك المهني"
                    else "حلول مصممة للتجار المحترفين — نمو، مصداقية، وأداء",
                    fontSize = 14.sp, color = TextSecondary, textAlign = TextAlign.Center, lineHeight = 20.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            if (isPremium) {
                ProfessionalActiveBanner(planId = subscriptionPlan) { confirmCancel = subscriptionPlan }
            }

            if (!isPremium) {
                ProfessionalFreeCard()
            }

            Text("اختر خطة النمو", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary, modifier = Modifier.padding(top = 8.dp))

            ProfessionalPlanCard(
                title = "الاحترافية الشهرية",
                subtitle = "للتجار النشطين",
                price = "49",
                period = "MAD / شهر",
                badge = "الخيار المهني",
                isRecommended = true,
                isCurrent = isPremium && subscriptionPlan == "premium_monthly",
                accent = AccentNavy,
                features = listOf(
                    "إزالة كاملة للإعلانات",
                    "انتشار الريلز ×3 (خوارزمية ذات أولوية)",
                    "لوحة تحليلات احترافية (مبيعات، زوار، تحويل)",
                    "مساعد AI لتحليل السوق والتسعير",
                    "دعم فني بأولوية (24 ساعة)",
                    "شارة تاجر موثق"
                ),
                onSubscribe = {
                    selectedPlan = "premium_monthly"; selectedPlanName = "الاحترافية الشهرية"; selectedPlanPrice = "49"; selectedPlanPeriod = "MAD / شهر"
                    showPaymentDialog = true
                }
            )

            ProfessionalPlanCard(
                title = "المؤسسة السنوية",
                subtitle = "للمؤسسات والعلامات الطموحة",
                price = "499",
                period = "MAD / سنة",
                badge = "توفير 182 درهم — 31% خصم",
                isRecommended = false,
                isCurrent = isPremium && subscriptionPlan == "premium_yearly",
                accent = AccentGoldDark,
                features = listOf(
                    "كل مزايا الاحترافية الشهرية",
                    "توفير 15.2 درهم/شهر مقابل الشهري",
                    "دعم مخصص 24/7 (هاتف + واتساب)",
                    "شارة ذهبية للمؤسسات",
                    "وصول غير محدود لنماذج AI المتقدمة",
                    "تقارير AI شهرية + توصيات نمو",
                    "أولوية في الحملات الترويجية",
                    "نسخ احتياطي سحابي يومي"
                ),
                onSubscribe = {
                    selectedPlan = "premium_yearly"; selectedPlanName = "المؤسسة السنوية"; selectedPlanPrice = "499"; selectedPlanPeriod = "MAD / سنة"
                    showPaymentDialog = true
                }
            )

            ProfessionalTrustBar()

            Spacer(Modifier.height(16.dp))
        }

        if (showPaymentDialog) {
            ProfessionalPaymentDialog(
                planName = selectedPlanName,
                planPrice = selectedPlanPrice,
                planPeriod = selectedPlanPeriod,
                onDismiss = { showPaymentDialog = false },
                onConfirm = {
                    viewModel.initiatePayPalPayment(
                        context = context,
                        planId = selectedPlan,
                        onSuccess = { showPaymentDialog = false },
                        onError = { msg ->
                            showPaymentDialog = false
                            scope.launch { paySnackbar.showSnackbar(msg) }
                        }
                    )
                }
            )
        }

        if (confirmCancel != null) {
            AlertDialog(
                onDismissRequest = { confirmCancel = null },
                title = { Text("إلغاء الاشتراك") },
                text = { Text("هل تريد فعلاً إلغاء اشتراكك؟ ستفقد مزايا الخطة الاحترافية.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmCancel = null
                        viewModel.cancelSubscription()
                        scope.launch { paySnackbar.showSnackbar("تم إلغاء الاشتراك") }
                    }) { Text("إلغاء الاشتراك", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmCancel = null }) { Text("تراجع") }
                }
            )
        }
    }
}

@Composable
private fun ProfessionalPlanCard(
    title: String, subtitle: String, price: String, period: String, badge: String,
    isRecommended: Boolean, isCurrent: Boolean, accent: Color, features: List<String>, onSubscribe: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BgCard)
            .border(1.dp, if (isRecommended) accent.copy(alpha = 0.4f) else BorderSubtle, RoundedCornerShape(16.dp))
            .padding(20.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(subtitle, fontSize = 12.sp, color = TextMuted, letterSpacing = 0.3.sp)
            }
            Box(
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (isRecommended) accent else BgCardElevated).border(1.dp, BorderSubtle, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(badge, color = if (isRecommended) Color.White else TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(price, fontSize = 36.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Spacer(Modifier.width(8.dp))
            Text(period, fontSize = 13.sp, color = TextMuted, modifier = Modifier.padding(bottom = 6.dp))
        }
        HorizontalDivider(color = BorderSubtle, modifier = Modifier.padding(vertical = 16.dp))
        features.forEach { f ->
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(vertical = 5.dp)) {
                Icon(Icons.Default.Check, null, tint = SuccessGreen, modifier = Modifier.size(16.dp).padding(top = 2.dp))
                Spacer(Modifier.width(10.dp))
                Text(f, color = TextSecondary, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(18.dp))
        if (isCurrent) {
            Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(SuccessBg).border(1.dp, SuccessGreen.copy(alpha = 0.3f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Verified, null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp)); Text("الخطة الحالية", color = SuccessGreen, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        } else {
            Button(
                onClick = onSubscribe, modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (isRecommended) AccentNavy else BgCardElevated, contentColor = TextPrimary)
            ) {
                Icon(Icons.Default.Lock, null, modifier = Modifier.size(16.dp), tint = if (isRecommended) Color.White else TextSecondary)
                Spacer(Modifier.width(8.dp))
                Text("الاشتراك عبر PayPal — دفع آمن", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            Text("فاتورة PayPal رسمية • إلغاء في أي وقت", fontSize = 11.sp, color = TextMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
private fun ProfessionalActiveBanner(planId: String, onCancel: () -> Unit) {
    val name = when (planId) { "premium_monthly" -> "الاحترافية الشهرية"; "premium_yearly" -> "المؤسسة السنوية"; else -> planId }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SuccessBg).border(1.dp, SuccessGreen.copy(0.3f), RoundedCornerShape(12.dp)).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.VerifiedUser, null, tint = SuccessGreen, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("اشتراك نشط — $name", fontWeight = FontWeight.Bold, color = SuccessGreen, fontSize = 14.sp)
                Text("يتم تجديد الفوترة تلقائياً • يمكنك الإلغاء في أي وقت", fontSize = 12.sp, color = TextSecondary)
            }
        }
    }
}

@Composable
private fun ProfessionalFreeCard() {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(BgCard).border(1.dp, BorderSubtle, RoundedCornerShape(12.dp)).padding(16.dp)
    ) {
        Text("الخطة المجانية", fontWeight = FontWeight.SemiBold, color = TextPrimary, fontSize = 14.sp)
        Spacer(Modifier.height(10.dp))
        listOf("حتى 10 منتجات", "تصفح الريلز", "بحث أساسي", "دعم المجتمع").forEach { f ->
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Check, null, tint = TextMuted, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(8.dp)); Text(f, color = TextMuted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ProfessionalTrustBar() {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF0D1B2A)).border(1.dp, Color(0xFF1E3A5F).copy(0.5f), RoundedCornerShape(12.dp)).padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Icon(Icons.Default.Security, null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("دفع آمن ومشفر عبر PayPal", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SuccessGreen)
        }
        Spacer(Modifier.height(6.dp))
        Text("لا نحفظ بيانات بطاقتك البنكية مطلقاً — تتم المعالجة مباشرة عبر PayPal بتشفير TLS 1.3. فاتورة رسمية وتأكيد فوري بعد الدفع. إلغاء بنقرة واحدة من الإعدادات.", fontSize = 11.sp, color = TextMuted, textAlign = TextAlign.Center, lineHeight = 16.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            TrustBadge("PayPal") ; TrustBadge("SSL TLS 1.3") ; TrustBadge("إلغاء فوري")
        }
    }
}

@Composable private fun TrustBadge(t: String) {
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(BgCard).border(1.dp, BorderSubtle, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(t, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary, letterSpacing = 0.5.sp)
    }
}

@Composable
private fun ProfessionalPaymentDialog(planName: String, planPrice: String, planPeriod: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var agreed by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BgCard).border(1.dp, BorderSubtle, RoundedCornerShape(16.dp)).padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(AccentNavy), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Filled.ReceiptLong, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("تأكيد الدفع — PayPal", fontWeight = FontWeight.Bold, color = TextPrimary, fontSize = 16.sp)
                    Text("معاملة حقيقية — سيتم اقتطاع المبلغ فوراً", fontSize = 12.sp, color = Color(0xFFF59E0B))
                }
            }
            HorizontalDivider(color = BorderSubtle, modifier = Modifier.padding(vertical = 16.dp))

            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(BgPrimary).border(1.dp, BorderSubtle, RoundedCornerShape(10.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("الخطة", color = TextMuted, fontSize = 13.sp); Text(planName, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("المبلغ الإجمالي", color = TextMuted, fontSize = 13.sp); Text("$planPrice $planPeriod", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("طريقة الدفع", color = TextMuted, fontSize = 13.sp); Text("PayPal (آمن)", color = SuccessGreen, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("الفوترة", color = TextMuted, fontSize = 13.sp); Text(if (planPrice == "49") "شهرية متجددة" else "سنوية متجددة", color = TextSecondary, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(14.dp))

            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (agreed) SuccessBg.copy(alpha = 0.5f) else BgPrimary).border(1.dp, if (agreed) SuccessGreen.copy(0.4f) else BorderSubtle, RoundedCornerShape(8.dp)).clickable { agreed = !agreed }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = agreed, onCheckedChange = { agreed = it }, colors = CheckboxDefaults.colors(checkedColor = SuccessGreen))
                Spacer(Modifier.width(8.dp))
                Text("أوافق على الاشتراك وأفهم أنه سيتم اقتطاع $planPrice $planPeriod عبر PayPal فوراً، مع تجديد تلقائي يمكن إلغاؤه في أي وقت من الإعدادات.", fontSize = 11.sp, color = TextSecondary, lineHeight = 15.sp, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onConfirm, enabled = agreed, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentNavy, disabledContainerColor = BgCardElevated, contentColor = Color.White, disabledContentColor = TextMuted)
            ) {
                Icon(Icons.Default.Lock, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text("تأكيد وادفع عبر PayPal — $planPrice $planPeriod", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("إلغاء", color = TextMuted) }
            Text("سيتم تحويلك إلى PayPal لإتمام الدفع بأمان. التفعيل فوري بعد تأكيد PayPal و webhook.", fontSize = 10.sp, color = TextMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}
