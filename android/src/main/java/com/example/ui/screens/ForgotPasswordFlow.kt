package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.viewmodel.AuthViewModel
import kotlinx.coroutines.launch

private val FpPurple = Color(0xFF8B5CF6)
private val FpPurpleDeep = Color(0xFF7C3AED)
private val FpFieldBg = Color(0x35000000)
private val FpStroke = Color.White.copy(alpha = 0.28f)

@Composable
fun ForgotPasswordFlow(
    step: Int,
    email: String,
    onEmailChange: (String) -> Unit,
    onStepChange: (Int) -> Unit,
    authViewModel: AuthViewModel,
    onBackToLogin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLoading by authViewModel.isLoading.collectAsStateWithLifecycle()
    var code by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).background(Color(0xFF1A1730))
                    .border(1.dp, FpStroke, CircleShape)
                    .clickable(MutableInteractionSource(), null) {
                        if (step > 1) onStepChange(step - 1) else onBackToLogin()
                    },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
            Text("استعادة الحساب", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            Box(
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(FpPurple.copy(alpha = .18f))
                    .border(1.dp, FpPurple.copy(alpha = .35f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("$step / 3", color = FpPurple, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.height(20.dp))
        FpStepDots(step)
        Spacer(Modifier.height(22.dp))
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 4 } togetherWith
                    fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { -it / 4 }
            }, label = "forgot_password_step"
        ) { current ->
            when (current) {
                1 -> FpStepEmail(email, onEmailChange, isLoading) {
                    val target = email.trim()
                    if (!android.util.Patterns.EMAIL_ADDRESS.matcher(target).matches()) {
                        android.widget.Toast.makeText(context, "الرجاء إدخال بريد إلكتروني صحيح", android.widget.Toast.LENGTH_SHORT).show()
                        return@FpStepEmail
                    }
                    scope.launch {
                        if (authViewModel.requestPasswordReset(target)) {
                            android.widget.Toast.makeText(context, "تم إرسال رمز الاستعادة إلى بريدك الإلكتروني", android.widget.Toast.LENGTH_LONG).show()
                            onStepChange(2)
                        } else {
                            android.widget.Toast.makeText(context, "تعذر إرسال الرمز حالياً. حاول مرة أخرى لاحقاً.", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
                2 -> FpStepCode(code, { code = it.filter(Char::isDigit).take(6) }, isLoading) {
                    if (code.length != 6) {
                        android.widget.Toast.makeText(context, "أدخل الرمز المكون من 6 أرقام", android.widget.Toast.LENGTH_SHORT).show()
                    } else scope.launch {
                        if (authViewModel.verifyPasswordReset(email.trim(), code)) onStepChange(3)
                        else android.widget.Toast.makeText(context, "الرمز غير صحيح أو منتهي الصلاحية", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                3 -> FpStepNewPassword(newPassword, { newPassword = it }, confirmPassword, { confirmPassword = it }, isLoading) {
                    if (newPassword.length < 8) {
                        android.widget.Toast.makeText(context, "كلمة المرور يجب أن تحتوي على 8 أحرف على الأقل", android.widget.Toast.LENGTH_SHORT).show()
                    } else if (newPassword != confirmPassword) {
                        android.widget.Toast.makeText(context, "كلمتا المرور غير متطابقتين", android.widget.Toast.LENGTH_SHORT).show()
                    } else scope.launch {
                        if (authViewModel.updatePassword(email.trim(), newPassword)) {
                            android.widget.Toast.makeText(context, "تم تغيير كلمة المرور بنجاح", android.widget.Toast.LENGTH_LONG).show()
                            onBackToLogin()
                        } else android.widget.Toast.makeText(context, "تعذر تغيير كلمة المرور", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}

@Composable private fun FpStepDots(current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..3).forEach { s ->
            Box(Modifier.height(6.dp).width(if (s == current) 28.dp else 8.dp).clip(RoundedCornerShape(50)).background(
                if (s <= current) Brush.horizontalGradient(listOf(Color(0xFFAB3CF7), FpPurpleDeep))
                else Brush.horizontalGradient(listOf(Color(0xFF2A2350), Color(0xFF2A2350)))
            ))
        }
    }
}

@Composable private fun FpStepEmail(email: String, onEmailChange: (String) -> Unit, isLoading: Boolean, onSend: () -> Unit) {
    FpStepShell(Icons.Default.Email, "أدخل بريدك الإلكتروني", "سنرسل لك رمزاً مؤقتاً لإعادة تعيين كلمة المرور") {
        FpOutlinedField(email, onEmailChange, "البريد الإلكتروني", { Icon(Icons.Default.Email, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) })
        Spacer(Modifier.height(6.dp)); FpPrimaryButton("إرسال الرمز", isLoading, onSend)
    }
}

@Composable private fun FpStepCode(code: String, onCode: (String) -> Unit, isLoading: Boolean, onVerify: () -> Unit) {
    FpStepShell(Icons.Default.Key, "أدخل رمز التحقق", "أدخل الرمز المكون من 6 أرقام الذي أرسلناه إلى بريدك") {
        FpOutlinedField(code, onCode, "123456", { Icon(Icons.Default.Key, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) })
        Spacer(Modifier.height(6.dp)); FpPrimaryButton("تحقق من الرمز", isLoading, onVerify)
    }
}

@Composable private fun FpStepNewPassword(password: String, onPassword: (String) -> Unit, confirm: String, onConfirm: (String) -> Unit, isLoading: Boolean, onSave: () -> Unit) {
    FpStepShell(Icons.Default.Lock, "كلمة مرور جديدة", "اختر كلمة مرور قوية لا تقل عن 8 أحرف") {
        FpOutlinedField(password, onPassword, "كلمة المرور الجديدة", { Icon(Icons.Default.Lock, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) }, visualTransformation = PasswordVisualTransformation())
        FpOutlinedField(confirm, onConfirm, "تأكيد كلمة المرور", { Icon(Icons.Default.Lock, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) }, visualTransformation = PasswordVisualTransformation())
        Spacer(Modifier.height(6.dp)); FpPrimaryButton("حفظ كلمة المرور", isLoading, onSave)
    }
}

@Composable private fun FpStepShell(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(70.dp).clip(CircleShape).background(Brush.radialGradient(listOf(FpPurpleDeep.copy(.4f), Color(0xFF1A1730)))), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = FpPurple, modifier = Modifier.size(34.dp))
        }
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(subtitle, color = Color(0xFF9090AA), fontSize = 13.sp, textAlign = TextAlign.Center)
        content()
    }
}

@Composable private fun FpOutlinedField(value: String, onValueChange: (String) -> Unit, placeholder: String, leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null, visualTransformation: VisualTransformation = VisualTransformation.None) {
    OutlinedTextField(value, onValueChange, modifier = Modifier.fillMaxWidth().height(58.dp), placeholder = { Text(placeholder, color = Color.White.copy(.65f), fontSize = 14.sp) }, leadingIcon = leadingIcon, trailingIcon = trailingIcon, visualTransformation = visualTransformation, singleLine = true, shape = RoundedCornerShape(16.dp), colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = FpPurple.copy(.65f), unfocusedBorderColor = FpStroke, focusedContainerColor = FpFieldBg, unfocusedContainerColor = FpFieldBg, focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = FpPurple))
}

@Composable private fun FpPrimaryButton(text: String, isLoading: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(54.dp).shadow(16.dp, RoundedCornerShape(18.dp), ambientColor = FpPurple.copy(.45f), spotColor = FpPurpleDeep.copy(.35f)).clip(RoundedCornerShape(18.dp)).background(Brush.horizontalGradient(if(isLoading) listOf(Color(0xFF4C3A7A),Color(0xFF3D2D6B)) else listOf(Color(0xFFAB3CF7),FpPurpleDeep,Color(0xFF6366F1)))).clickable(MutableInteractionSource(), null, enabled=!isLoading){onClick()}, contentAlignment=Alignment.Center){ if(isLoading) CircularProgressIndicator(color=Color.White.copy(.8f),strokeWidth=2.5.dp,modifier=Modifier.size(24.dp)) else Text(text,color=Color.White,fontWeight=FontWeight.Bold,fontSize=15.sp) }
}
