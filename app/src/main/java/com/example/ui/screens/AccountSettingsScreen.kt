package com.example.ui.screens
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.data.ai.remote.UserDto
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.ShopViewModel
import com.example.core.localization.Localization
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSettingsScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    shopViewModel: ShopViewModel = hiltViewModel(),
    onBack: () -> Unit = {}
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var accountInfo by remember { mutableStateOf<UserDto?>(null) }
    var accountLoading by remember { mutableStateOf(true) }
    var accountLoadFailed by remember { mutableStateOf(false) }
    var accountRetryKey by remember { mutableIntStateOf(0) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deletePassword by remember { mutableStateOf("") }
    // NOT saveable: a saveable flag re-fired deleteAccount() from
    // LaunchedEffect after process death with the password already reset
    // to "" — a destructive replay with wrong credentials.
    var isDeleting by remember { mutableStateOf(false) }
    LaunchedEffect(accountRetryKey) {
        accountLoading = true
        accountLoadFailed = false
        accountInfo = try {
            shopViewModel.fetchCurrentAccount()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        accountLoading = false
        if (accountInfo == null) accountLoadFailed = true
    }
    // Provider is only claimed once the account actually loaded; defaulting
    // to "email" mislabelled Google/Facebook users during load/failure.
    val provider = accountInfo?.authProvider
    val providerLabel = when (provider) {
        "google" -> Localization.getString("login_method_google", lang)
        "facebook" -> Localization.getString("login_method_facebook", lang)
        "email" -> Localization.getString("login_method_email", lang)
        else -> null
    }
    LaunchedEffect(isDeleting) {
        if (!isDeleting) return@LaunchedEffect
        kotlinx.coroutines.delay(15_000)
        if (isDeleting) {
            // Watchdog: never leave the delete button stuck in "deleting"
            // if the VM never emits a result.
            isDeleting = false
            deletePassword = ""
            Toast.makeText(context, Localization.getString("delete_account_failed", lang), Toast.LENGTH_LONG).show()
        }
    }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text(Localization.getString("account_settings", lang), fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (accountLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(36.dp), color = Color(0xFF8B5CF6))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "…",
                            fontSize = 18.sp,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    } else if (accountLoadFailed) {
                        Text(
                            text = "تعذر تحميل بيانات الحساب",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = LocalAppColors.current.onBackground
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = { accountRetryKey++ }) {
                            Text("إعادة المحاولة")
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .background(
                                    Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFF4F46E5))),
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            val avatarUrl = accountInfo?.resolvedAvatar?.takeIf { it.isNotBlank() }
                            if (avatarUrl != null) {
                                coil3.compose.AsyncImage(
                                    model = com.example.ui.components.rememberThumbRequest(
                                        com.example.core.util.MediaUtils.resolveMediaUrl(avatarUrl), 192
                                    ),
                                    contentDescription = accountInfo?.name ?: "",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                )
                            } else {
                                Text(
                                    text = (accountInfo?.name ?: "؟").take(1).uppercase(),
                                    color = Color.White,
                                    fontWeight = FontWeight.Black,
                                    fontSize = 28.sp
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = accountInfo?.name ?: "—",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = LocalAppColors.current.onBackground
                        )
                        Text(
                            text = accountInfo?.email ?: "—",
                            fontSize = 13.sp,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                        providerLabel?.let { label ->
                            Spacer(Modifier.height(10.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = Color(0xFF8B5CF6),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = Localization.getString("login_method", lang) + ": " + label,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF8B5CF6)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = Localization.getString("danger_zone", lang),
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFFEF4444),
                modifier = Modifier.padding(start = 4.dp)
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = Localization.getString("delete_account", lang),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground
                    )
                    Text(
                        text = Localization.getString("delete_account_desc", lang),
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = { showDeleteDialog = true },
                        enabled = !isDeleting,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (isDeleting) Localization.getString("deleting", lang)
                            else Localization.getString("delete_account_btn", lang),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { if (!isDeleting) showDeleteDialog = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = Localization.getString("delete_account_confirm", lang),
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
            },
            text = {
                Column {
                    Text(
                        text = Localization.getString("delete_account_confirm_desc", lang),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                    Spacer(Modifier.height(12.dp))
                    // Step-up: password accounts must re-enter their password.
                    // Social-only accounts don't get the field at all (the
                    // backend skips the check for them); showing an empty
                    // password box to a Google user only confused them.
                    if (provider == "email" || provider == null) {
                        OutlinedTextField(
                            value = deletePassword,
                            onValueChange = { deletePassword = it },
                            label = { Text(Localization.getString("password_hint", lang).takeIf { it != "password_hint" } ?: "كلمة المرور") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(
                            text = "سيتم تأكيد الحذف عبر حسابك المرتبط (${providerLabel ?: provider}) دون كلمة مرور.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteDialog = false
                        isDeleting = true
                        // Direct call from the click handler (the password is
                        // still in memory here); no effect-driven replay.
                        authViewModel.deleteAccount(deletePassword.ifBlank { null })
                    },
                    enabled = provider != "email" && provider != null || deletePassword.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(Localization.getString("yes", lang), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showDeleteDialog = false },
                    enabled = !isDeleting,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalAppColors.current.onSurfaceMuted)
                ) {
                    Text(Localization.getString("no", lang))
                }
            }
        )
    }
    val accountDeleted by authViewModel.accountDeleted.collectAsStateWithLifecycle()
    // (Deletion is invoked directly from the confirm button above — an
    // effect keyed on the flag replayed it after process death.)
    LaunchedEffect(accountDeleted) {
        if (accountDeleted == true) {
            Toast.makeText(context, Localization.getString("account_deleted", lang), Toast.LENGTH_LONG).show()
        } else if (accountDeleted == false && isDeleting) {
            isDeleting = false
            deletePassword = ""
            Toast.makeText(context, Localization.getString("delete_account_failed", lang), Toast.LENGTH_LONG).show()
        }
    }
}
