package com.example.ui.screens
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.AuthViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditProfileScreen(
    profileViewModel: ProfileViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val user by profileViewModel.currentProfile.collectAsStateWithLifecycle(initialValue = null)
    val isSaving by profileViewModel.isLoading.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // The screen used to render empty fields because nothing ever loaded the
    // profile, and "Save" then wrote "" over the real name and phone.
    LaunchedEffect(currentUser?.id) {
        currentUser?.id?.let { profileViewModel.loadCurrentProfile(it) }
    }
    val scrollState = rememberScrollState()
    var name by remember(user?.id) { mutableStateOf(user?.name ?: "") }
    var phone by remember(user?.id) { mutableStateOf(user?.phone ?: "") }
    var location by remember { mutableStateOf("الدار البيضاء، المغرب") }
    var avatarUri by remember(user?.id) { mutableStateOf(user?.avatarUri ?: "") }
    var coverUri by remember(user?.id) { mutableStateOf(user?.coverUri ?: "") }
    val avatarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { avatarUri = it.toString() } }
    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { coverUri = it.toString() } }
    fun saveProfile() {
        if (isSaving) return
        if (user == null) {
            // Never send blank fields while the profile is still loading: that
            // is what erased the account name and phone.
            Toast.makeText(context, "جاري تحميل الملف الشخصي...", Toast.LENGTH_SHORT).show()
            return
        }
        profileViewModel.updateProfile(name, phone, avatarUri, coverUri) { ok ->
            Toast.makeText(
                context,
                if (!ok) "تعذر تحديث الملف الشخصي"
                else if (lang == AppLanguage.ENGLISH) "Profile updated!" else "تم تحديث الملف الشخصي!",
                Toast.LENGTH_SHORT
            ).show()
            if (ok) onBack()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (lang == AppLanguage.ENGLISH) "Edit Profile" else "تعديل الملف الشخصي",
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "رجوع",
                            tint = LocalAppColors.current.onBackground
                        )
                    }
                },
                actions = {
                    TextButton(
                        enabled = user != null && !isSaving,
                        onClick = { saveProfile() }
                    ) {
                        Text(
                            text = if (lang == AppLanguage.ENGLISH) "Save" else "حفظ",
                            color = BrandLight,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = LocalAppColors.current.background
                )
            )
        },
        containerColor = LocalAppColors.current.background
    ) { innerPadding ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { coverPicker.launch("image/*") }
            ) {
                if (coverUri.isNotEmpty()) {
                    AsyncImage(
                        model = coverUri,
                        contentDescription = "غلاف الملف الشخصي",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(Color(0xFF6366F1), Color(0xFF8B5CF6), Color(0xFF1E1B4B))
                                )
                            )
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .size(36.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = "تغيير الغلاف",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .offset(y = (-40).dp)
                    .size(100.dp)
                    .background(Color(0xFF0B0F19), CircleShape)
                    .padding(4.dp)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF8B5CF6), Color(0xFF10B981))
                        ),
                        CircleShape
                    )
                    .padding(4.dp)
                    .background(Color.White, CircleShape)
                    .clip(CircleShape)
                    .clickable { avatarPicker.launch("image/*") },
                contentAlignment = Alignment.Center
            ) {
                if (avatarUri.isNotEmpty()) {
                    AsyncImage(
                        model = avatarUri,
                        contentDescription = "صورة الملف الشخصي",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(LocalAppColors.current.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = LocalAppColors.current.onSurfaceMuted,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(28.dp)
                        .background(BrandLight, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = "تغيير الصورة",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(y = (-24).dp)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                EditProfileField(
                    label = if (lang == AppLanguage.ENGLISH) "Name" else "الاسم",
                    value = name,
                    onValueChange = { name = it },
                    icon = Icons.Default.Person
                )
                EditProfileField(
                    label = if (lang == AppLanguage.ENGLISH) "Phone" else "رقم الهاتف",
                    value = phone,
                    onValueChange = { phone = it },
                    icon = Icons.Default.Phone
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            PrimaryButton(
                text = if (lang == AppLanguage.ENGLISH) "Save Changes" else "حفظ التغييرات",
                onClick = { saveProfile() },
                enabled = !isSaving,
                isLoading = isSaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(50.dp)
            )
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}
@Composable
private fun EditProfileField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isMultiline: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = LocalAppColors.current.onSurfaceMuted
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            leadingIcon = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = LocalAppColors.current.onSurfaceMuted,
                    modifier = Modifier.size(20.dp)
                )
            },
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = BrandLight,
                unfocusedBorderColor = LocalAppColors.current.border,
                focusedContainerColor = LocalAppColors.current.surface,
                unfocusedContainerColor = LocalAppColors.current.surface,
                focusedTextColor = LocalAppColors.current.onSurface,
                unfocusedTextColor = LocalAppColors.current.onSurface,
                cursorColor = BrandLight
            ),
            shape = RoundedCornerShape(AppRadius.md),
            minLines = if (isMultiline) 3 else 1,
            maxLines = if (isMultiline) 5 else 1
        )
    }
}
