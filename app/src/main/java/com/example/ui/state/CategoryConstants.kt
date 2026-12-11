package com.example.ui.state

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/** One catalog category: Arabic storage name + icon + accent color. */
data class CatalogCategory(
    val name: String,
    val icon: ImageVector,
    val color: Color
)

/**
 * THE single shared category list (35 entries incl. "الكل").
 *
 * Previously three divergent lists existed: CategoriesBrowserScreen had
 * its own 35-entry CatalogCategoryDef list, AddProductScreen had a
 * different 15-name list (with names like "أدوات"/"صحة وجمال" that no
 * browser filter could ever match), and HomeScreen had a featured 5.
 * All three now consume this object so a product can never be created
 * under a category the catalog cannot filter by.
 */
object CategoryConstants {
    val ALL: List<CatalogCategory> = listOf(
        CatalogCategory("الكل", Icons.Default.Apps, Color(0xFF6366F1)),
        CatalogCategory("سيارات", Icons.Default.DirectionsCar, Color(0xFF8B5CF6)),
        CatalogCategory("دراجات", Icons.Default.TwoWheeler, Color(0xFF7C3AED)),
        CatalogCategory("عقارات", Icons.Default.Apartment, Color(0xFFF59E0B)),
        CatalogCategory("منازل", Icons.Default.Home, Color(0xFFD97706)),
        CatalogCategory("أثاث", Icons.Default.Chair, Color(0xFFB45309)),
        CatalogCategory("ديكور", Icons.Default.Weekend, Color(0xFFCA8A04)),
        CatalogCategory("هواتف", Icons.Default.PhoneAndroid, Color(0xFF0EA5E9)),
        CatalogCategory("حواسيب", Icons.Default.LaptopMac, Color(0xFF2563EB)),
        CatalogCategory("إلكترونيات", Icons.Default.Devices, Color(0xFF3B82F6)),
        CatalogCategory("كاميرات", Icons.Default.PhotoCamera, Color(0xFF0284C7)),
        CatalogCategory("سماعات", Icons.Default.Headphones, Color(0xFF4F46E5)),
        CatalogCategory("ساعات", Icons.Default.Watch, Color(0xFFEC4899)),
        CatalogCategory("مجوهرات", Icons.Default.Diamond, Color(0xFFF43F5E)),
        CatalogCategory("ملابس رجالية", Icons.Default.Man, Color(0xFF10B981)),
        CatalogCategory("ملابس نسائية", Icons.Default.Woman, Color(0xFFDB2777)),
        CatalogCategory("ملابس أطفال", Icons.Default.ChildFriendly, Color(0xFF06B6D4)),
        CatalogCategory("أحذية", Icons.Default.IceSkating, Color(0xFF14B8A6)),
        CatalogCategory("حقائب", Icons.Default.WorkOutline, Color(0xFF0D9488)),
        CatalogCategory("جمال وعطور", Icons.Default.Spa, Color(0xFFE11D48)),
        CatalogCategory("عناية بالبشرة", Icons.Default.FaceRetouchingNatural, Color(0xFFF472B6)),
        CatalogCategory("صحة ولياقة", Icons.Default.HealthAndSafety, Color(0xFF16A34A)),
        CatalogCategory("رياضة", Icons.Default.FitnessCenter, Color(0xFF22C55E)),
        CatalogCategory("ألعاب فيديو", Icons.Default.SportsEsports, Color(0xFFA855F7)),
        CatalogCategory("كتب وقرطاسية", Icons.Default.Book, Color(0xFF0369A1)),
        CatalogCategory("أدوات منزلية", Icons.Default.CleaningServices, Color(0xFFEA580C)),
        CatalogCategory("مطبخ", Icons.Default.Kitchen, Color(0xFFDC2626)),
        CatalogCategory("أجهزة كهرومنزلية", Icons.Default.LocalLaundryService, Color(0xFF2563EB)),
        CatalogCategory("مستلزمات أطفال", Icons.Default.ChildCare, Color(0xFF0891B2)),
        CatalogCategory("حيوانات أليفة", Icons.Default.Pets, Color(0xFF84CC16)),
        CatalogCategory("بناء وأدوات", Icons.Default.Handyman, Color(0xFF64748B)),
        CatalogCategory("منتجات غذائية", Icons.Default.Restaurant, Color(0xFF65A30D)),
        CatalogCategory("تحف وهدايا", Icons.Default.CardGiftcard, Color(0xFF9333EA)),
        CatalogCategory("خدمات", Icons.Default.Build, Color(0xFF475569)),
        CatalogCategory("أخرى", Icons.Default.Category, Color(0xFF6D28D9))
    )

    /** Names only (excludes the "الكل" pseudo-category), for pickers. */
    val NAMES: List<String> = ALL.filter { it.name != "الكل" }.map { it.name }

    fun byName(name: String): CatalogCategory? = ALL.firstOrNull { it.name == name }
}
