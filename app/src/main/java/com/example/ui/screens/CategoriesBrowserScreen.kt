package com.example.ui.screens
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.database.ProductEntity
import com.example.ui.theme.*
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.AuthViewModel
import com.example.core.localization.AppLanguage
import androidx.hilt.navigation.compose.hiltViewModel

data class CategoryNode(
    val name: String,
    val icon: ImageVector,
    val color: Color,
    val products: List<ProductEntity>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesBrowserScreen(
    productViewModel: ProductViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val products by productViewModel.products.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val categories = remember(products) {
        listOf(
            CategoryNode("سيارات", Icons.Default.DirectionsCar, Color(0xFF8B5CF6), products.filter { it.category == "سيارات" }),
            CategoryNode("إلكترونيات", Icons.Default.PhoneAndroid, Color(0xFF3B82F6), products.filter { it.category == "إلكترونيات" }),
            CategoryNode("ملابس", Icons.Default.Checkroom, Color(0xFF10B981), products.filter { it.category == "ملابس" }),
            CategoryNode("منازل", Icons.Default.Home, Color(0xFFF59E0B), products.filter { it.category == "منازل" }),
            CategoryNode("ساعات", Icons.Default.Watch, Color(0xFFEC4899), products.filter { it.category == "ساعات" })
        )
    }

    var expandedCategory by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "تصفح الفئات",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 18.sp
                        )
                        Text(
                            text = "${products.size} منتج متاح",
                            fontSize = 12.sp,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "رجوع",
                            tint = Color.White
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
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(categories, key = { it.name }) { category ->
                TreeCategoryItem(
                    category = category,
                    isExpanded = expandedCategory == category.name,
                    onToggle = {
                        expandedCategory = if (expandedCategory == category.name) null else category.name
                    },
                    onProductClick = { product ->
                        val phone = product.merchantPhone.ifEmpty { "2127857264" }
                        val msg = "مرحباً، أنا مهتم بـ ${product.title}"
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(
                                "https://api.whatsapp.com/send?phone=$phone&text=${java.net.URLEncoder.encode(msg, "UTF-8")}"
                            ))
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    }
                )
            }
        }
    }
}

@Composable
private fun TreeCategoryItem(
    category: CategoryNode,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    onProductClick: (ProductEntity) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
    ) {
        Column {
            // Category header (tree node)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Expand/collapse arrow
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = LocalAppColors.current.onSurfaceMuted,
                    modifier = Modifier.size(18.dp)
                )

                // Category icon
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(category.color.copy(alpha = 0.15f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = category.icon,
                        contentDescription = null,
                        tint = category.color,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Category name
                Text(
                    text = category.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )

                // Product count badge
                Box(
                    modifier = Modifier
                        .background(category.color.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "${category.products.size}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = category.color
                    )
                }
            }

            // Products list (tree children)
            if (isExpanded && category.products.isNotEmpty()) {
                HorizontalDivider(color = LocalAppColors.current.border, modifier = Modifier.padding(horizontal = 14.dp))
                category.products.forEach { product ->
                    ProductTreeItem(
                        product = product,
                        categoryColor = category.color,
                        onClick = { onProductClick(product) }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            } else if (isExpanded && category.products.isEmpty()) {
                HorizontalDivider(color = LocalAppColors.current.border, modifier = Modifier.padding(horizontal = 14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 42.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = LocalAppColors.current.onSurfaceMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "لا توجد منتجات في هذه الفئة",
                        fontSize = 12.sp,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun ProductTreeItem(
    product: ProductEntity,
    categoryColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(start = 42.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Product thumbnail
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(LocalAppColors.current.surfaceVariant)
        ) {
            if (product.logoUri.isNotEmpty() && product.logoUri != "default_logo") {
                AsyncImage(
                    model = product.logoUri,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(listOf(LocalAppColors.current.surfaceVariant, LocalAppColors.current.border))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = product.title.take(1).uppercase(),
                        color = categoryColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            }
        }

        // Product info
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = product.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${product.price.toInt()} ${product.currency}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = categoryColor
            )
        }

        // Arrow indicator
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = LocalAppColors.current.onSurfaceDim,
            modifier = Modifier.size(14.dp)
        )
    }
}
