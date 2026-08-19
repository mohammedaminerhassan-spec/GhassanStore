package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ui.theme.*
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ── Design tokens ─────────────────────────────────────────────────────────────
private val PurpleGrad   = listOf(Color(0xFF7C3AED), Color(0xFF6366F1))
private val GoldGrad     = listOf(Color(0xFFF59E0B), Color(0xFFF97316))
private val DarkBg       = Color(0xFF070B19)
private val CardDark     = Color(0xFF0F1020)
private val Muted        = Color(0xFF94A3B8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionScreen(
    viewModel: ShopViewModel,
    authViewModel: AuthViewModel,
    onBack: () -> Unit
) {
    val isPremium by viewModel.isPremium.collectAsState()
    val subscriptionPlan by viewModel.subscriptionPlan.collectAsState()
    val context = LocalContext.current
    var showPaymentDialog by remember { mutableStateOf(false) }
    var paymentStep by remember { mutableStateOf(PaymentStep.CONFIRM) }
    var selectedPlan by remember { mutableStateOf("") }
    var selectedPlanName by remember { mutableStateOf("") }
    var selectedPlanPrice by remember { mutableStateOf("") }
    var selectedPlanPeriod by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        viewModel.checkSubscriptionStatus()
        animProgress.animateTo(1f, animationSpec = spring(dampingRatio = 0.7f, stiffness = 180f))
    }

    // Shimmer animation
    val shimmer = rememberInfiniteTransition(label = "shimmer")
    val shimmerX by shimmer.animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(2000, easing = LinearEasing)),
        label = "shimmer_x"
    )

    Scaffold(
        containerColor = DarkBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "الاشتراكات المميزة",
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {

            // ── Ambient background glows ─────────────────────────────────────
            Box(
                modifier = Modifier
                    .size(400.dp)
                    .align(Alignment.TopCenter)
                    .offset(y = (-80).dp)
                    .blur(120.dp)
                    .background(
                        Brush.radialGradient(
                            listOf(Color(0xFF7C3AED).copy(alpha = 0.35f), Color.Transparent)
                        ), CircleShape
                    )
            )
            Box(
                modifier = Modifier
                    .size(300.dp)
                    .align(Alignment.BottomStart)
                    .offset(x = (-60).dp, y = 60.dp)
                    .blur(100.dp)
                    .background(
                        Brush.radialGradient(
                            listOf(Color(0xFFF59E0B).copy(alpha = 0.2f), Color.Transparent)
                        ), CircleShape
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // ── Hero header ───────────────────────────────────────────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = animProgress.value
                            translationY = (1f - animProgress.value) * 60f
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(80.dp)
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(0xFF7C3AED).copy(alpha = 0.4f), Color.Transparent)
                                    ), CircleShape
                                )
                                .border(
                                    1.5.dp,
                                    Brush.linearGradient(PurpleGrad.map { it.copy(alpha = 0.7f) }),
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.WorkspacePremium,
                                contentDescription = null,
                                tint = Color(0xFF7C3AED),
                                modifier = Modifier.size(38.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = if (isPremium) "اشتراكك مفعّل ✓" else "ارتقِ بتجربتك",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (isPremium) "استمتع بجميع الميزات المميزة"
                            else "اختر الباقة التي تناسب احتياجاتك",
                            fontSize = 14.sp,
                            color = Muted,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                // Active subscription banner
                if (isPremium) {
                    ActiveSubscriptionBanner(planId = subscriptionPlan, animProgress = animProgress) {
                        viewModel.cancelSubscription()
                    }
                }

                // Free tier card (shown only when not premium)
                if (!isPremium) {
                    FreeTierCard(animProgress = animProgress)
                }

                // ── Premium Monthly ────────────────────────────────────────────
                PremiumCard(
                    title = "بريميوم شهري",
                    price = "49",
                    period = "درهم / شهر",
                    badge = "⭐ الأكثر شعبية",
                    gradientColors = PurpleGrad,
                    shimmerX = shimmerX,
                    features = listOf(
                        "إيقاف الإعلانات المزعجة",
                        "انتشار الريلز مضاعف 3x",
                        "لوحة إحصائيات احترافية",
                        "روبوت AI للتحليل والنصائح",
                        "دعم فني ذو أولوية",
                        "شارة التوثيق المميزة"
                    ),
                    isPopular = true,
                    isCurrentPlan = isPremium && subscriptionPlan == "premium_monthly",
                    animProgress = animProgress,
                    index = 0,
                    onSubscribe = {
                        selectedPlan = "premium_monthly"
                        selectedPlanName = "بريميوم شهري"
                        selectedPlanPrice = "49"
                        selectedPlanPeriod = "درهم / شهر"
                        paymentStep = PaymentStep.CONFIRM
                        showPaymentDialog = true
                    }
                )

                // ── Gold Yearly ────────────────────────────────────────────────
                PremiumCard(
                    title = "ذهبي سنوي",
                    price = "499",
                    period = "درهم / سنة",
                    badge = "🏆 أفضل قيمة — وفر 40%",
                    gradientColors = GoldGrad,
                    shimmerX = shimmerX,
                    features = listOf(
                        "جميع ميزات البريميوم",
                        "توفير 40% مقارنة بالشهري",
                        "دعم فني 24/7",
                        "شارة التوثيق الذهبية",
                        "وصول AI متقدم بلا حدود",
                        "إحصائيات AI متقدمة",
                        "تخفيضات خاصة على الترويج",
                        "نسخ احتياطي سحابي"
                    ),
                    isPopular = false,
                    isCurrentPlan = isPremium && subscriptionPlan == "premium_yearly",
                    animProgress = animProgress,
                    index = 1,
                    onSubscribe = {
                        selectedPlan = "premium_yearly"
                        selectedPlanName = "ذهبي سنوي"
                        selectedPlanPrice = "499"
                        selectedPlanPeriod = "درهم / سنة"
                        paymentStep = PaymentStep.CONFIRM
                        showPaymentDialog = true
                    }
                )

                // PayPal security notice
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0D1117))
                        .border(1.dp, Color(0xFF1E3A5F), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Security,
                        contentDescription = null,
                        tint = Color(0xFF4CAF50),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("دفع آمن عبر PayPal", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF4CAF50))
                        Text("لن نحفظ أي بيانات بنكية — PayPal يتولى كل شيء", fontSize = 11.sp, color = Muted)
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        // ── Payment Confirm Dialog (centered card: plan name + price + confirm) ──
        if (showPaymentDialog) {
            PaymentConfirmDialog(
                planName = selectedPlanName,
                planPrice = selectedPlanPrice,
                planPeriod = selectedPlanPeriod,
                paymentStep = paymentStep,
                onDismiss = {
                    showPaymentDialog = false
                    paymentStep = PaymentStep.CONFIRM
                },
                onConfirm = {
                    paymentStep = PaymentStep.PROCESSING
                    scope.launch {
                        delay(900)
                        viewModel.activatePremium(selectedPlan)
                        authViewModel.refreshPremiumStatus()
                        paymentStep = PaymentStep.SUCCESS
                    }
                },
                onDone = {
                    showPaymentDialog = false
                    paymentStep = PaymentStep.CONFIRM
                }
            )
        }
    }
}

// ── Premium Credit-Card Style Plan Card ───────────────────────────────────────
@Composable
private fun PremiumCard(
    title: String,
    price: String,
    period: String,
    badge: String,
    gradientColors: List<Color>,
    shimmerX: Float,
    features: List<String>,
    isPopular: Boolean,
    isCurrentPlan: Boolean,
    animProgress: Animatable<Float, AnimationVector1D>,
    index: Int,
    onSubscribe: () -> Unit
) {
    val delayOffset = index * 80f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = animProgress.value
                translationY = (1f - animProgress.value) * (100f + delayOffset)
            }
            .shadow(
                elevation = if (isPopular) 20.dp else 8.dp,
                shape = RoundedCornerShape(28.dp),
                spotColor = gradientColors.first().copy(alpha = 0.5f)
            )
            .clip(RoundedCornerShape(28.dp))
            .background(CardDark)
            .border(
                width = if (isPopular) 1.5.dp else 1.dp,
                brush = Brush.linearGradient(
                    if (isPopular) gradientColors
                    else gradientColors.map { it.copy(alpha = 0.3f) }
                ),
                shape = RoundedCornerShape(28.dp)
            )
    ) {
        // Glassmorphism shimmer overlay
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            gradientColors.first().copy(alpha = 0.18f),
                            gradientColors.last().copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        start = androidx.compose.ui.geometry.Offset(0f, 0f),
                        end = androidx.compose.ui.geometry.Offset(1000f, 1000f)
                    )
                )
        )

        Column(modifier = Modifier.padding(26.dp)) {
            // Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Brush.linearGradient(gradientColors))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(badge, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                if (isPopular) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = null,
                        tint = gradientColors.first(),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(modifier = Modifier.height(6.dp))

            // Price row
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    price,
                    fontSize = 48.sp,
                    fontWeight = FontWeight.Black,
                    color = gradientColors.first()
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    period,
                    fontSize = 14.sp,
                    color = Muted,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            Divider(
                color = Color.White.copy(alpha = 0.08f),
                modifier = Modifier.padding(vertical = 16.dp)
            )

            // Features
            features.forEach { feature ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .background(
                                Brush.radialGradient(
                                    listOf(gradientColors.first().copy(alpha = 0.25f), Color.Transparent)
                                ), CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = gradientColors.first(),
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(feature, color = Color(0xFFCBD5E1), fontSize = 14.sp)
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // CTA Button
            if (isCurrentPlan) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1A1A25))
                        .border(1.dp, Color(0xFF4CAF50).copy(alpha = 0.4f), RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF4CAF50), modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("الباقة الحالية", color = Color(0xFF4CAF50), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .shadow(12.dp, RoundedCornerShape(18.dp), spotColor = gradientColors.first().copy(alpha = 0.6f))
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(gradientColors))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSubscribe() },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // PayPal-like icon
                        Icon(
                            Icons.Default.Payments,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "اشترك عبر PayPal",
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                    }
                }
            }
        }
    }
}

// ── Active Subscription Banner ─────────────────────────────────────────────────
@Composable
private fun ActiveSubscriptionBanner(
    planId: String,
    animProgress: Animatable<Float, AnimationVector1D>,
    onCancel: () -> Unit
) {
    val planDisplayName = when (planId) {
        "premium_monthly" -> "بريميوم شهري"
        "premium_yearly" -> "ذهبي سنوي"
        else -> planId
    }
    val isGold = planId == "premium_yearly"
    val colors = if (isGold) GoldGrad else listOf(Color(0xFF10B981), Color(0xFF059669))

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = animProgress.value }
            .shadow(8.dp, RoundedCornerShape(22.dp), spotColor = colors.first().copy(alpha = 0.4f))
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(colors.map { it.copy(alpha = 0.15f) }))
            .border(1.dp, Brush.linearGradient(colors.map { it.copy(alpha = 0.5f) }), RoundedCornerShape(22.dp))
            .padding(20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(Brush.radialGradient(listOf(colors.first().copy(alpha = 0.3f), Color.Transparent)), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (isGold) Icons.Default.EmojiEvents else Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = colors.first(),
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("الباقة $planDisplayName مفعّلة", fontWeight = FontWeight.Bold, color = colors.first(), fontSize = 15.sp)
                Text("جميع الميزات المميزة متاحة لك", fontSize = 12.sp, color = Muted)
            }
        }
    }
}

// ── Free Tier Card ─────────────────────────────────────────────────────────────
@Composable
private fun FreeTierCard(animProgress: Animatable<Float, AnimationVector1D>) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = animProgress.value; translationY = (1f - animProgress.value) * 40f }
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF0C0C18))
            .border(1.dp, Color(0xFF2A2A3A), RoundedCornerShape(22.dp))
            .padding(20.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Person, contentDescription = null, tint = Color(0xFF555577), modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("الباقة المجانية", fontWeight = FontWeight.Bold, color = Color(0xFF888888), fontSize = 15.sp)
            }
            Spacer(modifier = Modifier.height(12.dp))
            listOf("نشر المنتجات (حتى 10)", "مشاهدة الريلز", "بحث أساسي", "دعم عادي").forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                    Icon(Icons.Default.Check, null, tint = Color(0xFF444455), modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(f, color = Color(0xFF666677), fontSize = 13.sp)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text("ترقية لفتح جميع الميزات ↓", fontSize = 12.sp, color = Color(0xFF7C3AED), fontWeight = FontWeight.Medium)
        }
    }
}

// ── Payment States ─────────────────────────────────────────────────────────────
enum class PaymentStep { CONFIRM, PROCESSING, SUCCESS }

@Composable
private fun PaymentConfirmDialog(
    planName: String,
    planPrice: String,
    planPeriod: String,
    paymentStep: PaymentStep,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onDone: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(24.dp, RoundedCornerShape(28.dp), spotColor = PurpleGrad.first().copy(alpha = 0.4f))
                .clip(RoundedCornerShape(28.dp))
                .background(CardDark)
                .border(1.dp, Brush.linearGradient(PurpleGrad.map { it.copy(alpha = 0.5f) }), RoundedCornerShape(28.dp))
                .padding(24.dp)
        ) {
            when (paymentStep) {
                PaymentStep.CONFIRM -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .background(Brush.radialGradient(listOf(Color(0xFF7C3AED).copy(alpha = 0.35f), Color.Transparent)), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .background(Brush.linearGradient(PurpleGrad), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.WorkspacePremium, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            "تأكيد الاشتراك",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "باقة $planName",
                            fontSize = 14.sp,
                            color = Muted
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        // Price block
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.White.copy(alpha = 0.04f))
                                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
                                .padding(vertical = 18.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    planPrice,
                                    fontSize = 44.sp,
                                    fontWeight = FontWeight.Black,
                                    color = Color(0xFF7C3AED)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    planPeriod,
                                    fontSize = 15.sp,
                                    color = Muted,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "اشتراك تجريبي — تُفعَّل جميع الميزات المميزة فوراً",
                                fontSize = 12.sp,
                                color = Muted
                            )
                        }

                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = onConfirm,
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF4CAF50),
                                contentColor = Color.White
                            )
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("تأكيد الاشتراك", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        TextButton(onClick = onDismiss) {
                            Text("إلغاء", color = Muted, fontSize = 14.sp)
                        }
                    }
                }

                PaymentStep.PROCESSING -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp)
                    ) {
                        CircularProgressIndicator(color = PurpleGrad.first(), strokeWidth = 3.dp, modifier = Modifier.size(46.dp))
                        Spacer(modifier = Modifier.height(20.dp))
                        Text("جاري تفعيل اشتراكك...", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("باقة $planName", fontSize = 13.sp, color = Muted)
                    }
                }

                PaymentStep.SUCCESS -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(84.dp)
                                .background(Brush.radialGradient(listOf(Color(0xFF4CAF50).copy(alpha = 0.25f), Color.Transparent)), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF4CAF50), modifier = Modifier.size(52.dp))
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("تم تفعيل الاشتراك بنجاح! 🎉", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, textAlign = TextAlign.Center)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "جميع الميزات المميزة أصبحت متاحة لك الآن",
                            fontSize = 14.sp,
                            color = Muted,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = onDone,
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF4CAF50),
                                contentColor = Color.White
                            )
                        ) { Text("رائع!", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
                    }
                }
            }
        }
    }
}
