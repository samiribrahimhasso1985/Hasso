package com.fx3studio.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Filter
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.ai.AiStudioScreen
import com.fx3studio.app.ui.camera.CameraScreen
import com.fx3studio.app.ui.customers.CustomerDetailScreen
import com.fx3studio.app.ui.customers.CustomersScreen
import com.fx3studio.app.ui.editor.EditorScreen
import com.fx3studio.app.ui.filters.FiltersScreen
import com.fx3studio.app.ui.gallery.GalleryScreen
import com.fx3studio.app.ui.home.HomeScreen
import com.fx3studio.app.ui.lighting.LightingScreen
import com.fx3studio.app.ui.live.LiveStudioScreen
import com.fx3studio.app.ui.print.PrintScreen
import com.fx3studio.app.ui.settings.SettingsScreen
import com.fx3studio.app.ui.share.ShareScreen
import com.fx3studio.app.ui.theme.StudioTheme

enum class Dest(val route: String, val label: Int, val icon: ImageVector) {
    HOME("home", R.string.nav_home, Icons.Default.Dashboard),
    CAMERA("camera", R.string.nav_camera, Icons.Default.PhotoCamera),
    LIVE("live", R.string.nav_live, Icons.Default.Videocam),
    EDITOR("editor", R.string.nav_editor, Icons.Default.Tune),
    AI("ai", R.string.nav_ai, Icons.Default.AutoAwesome),
    DIRECTOR("director", R.string.nav_director, Icons.Default.Psychology),
    AI_CONNECT("aiconnect", R.string.nav_ai_connect, Icons.Default.Hub),
    FILTERS("filters", R.string.nav_filters, Icons.Default.Filter),
    GALLERY("gallery", R.string.nav_gallery, Icons.Default.Collections),
    CUSTOMERS("customers", R.string.nav_customers, Icons.Default.People),
    PRINT("print", R.string.nav_print, Icons.Default.Print),
    SETTINGS("settings", R.string.nav_settings, Icons.Default.Settings),
    LIGHTING("lighting", R.string.nav_lighting, Icons.Default.Lightbulb),
    SHARE("share", R.string.nav_share, Icons.Default.QrCode2),
}

/** Navigation actions passed down to screens. */
class Navigator(private val nav: NavHostController) {
    fun go(d: Dest) = nav.navigate(d.route) { launchSingleTop = true; popUpTo(Dest.HOME.route) { saveState = true }; restoreState = true }
    fun editor(photoId: Long) = nav.navigate("editor?photoId=$photoId") { launchSingleTop = true }
    fun ai(photoId: Long) = nav.navigate("ai?photoId=$photoId") { launchSingleTop = true }
    fun customer(id: Long) = nav.navigate("customer/$id")
    fun director(photoId: Long?) = nav.navigate("director?photoId=${photoId ?: -1}") { launchSingleTop = true }
    fun background(photoId: Long, preselected: String? = null) = nav.navigate("background/$photoId?bg=${preselected ?: ""}")
    fun share(ids: List<Long>) = nav.navigate("share?ids=${ids.joinToString(",")}")
    fun print(ids: List<Long>) = nav.navigate("print?ids=${ids.joinToString(",")}")
    fun back() = nav.popBackStack()
}

@Composable
fun StudioApp(container: AppContainer, openCameraOnStart: Boolean) {
    val settings by container.settings.collectAsStateWithLifecycle()
    StudioTheme(settings.theme) {
        val nav = rememberNavController()
        val navigator = Navigator(nav)
        val entry by nav.currentBackStackEntryAsState()
        val current = entry?.destination?.route?.substringBefore('?')?.substringBefore('/')
        LaunchedEffect(openCameraOnStart) { if (openCameraOnStart) navigator.go(Dest.CAMERA) }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                NavigationRail(Modifier.fillMaxHeight().width(104.dp), containerColor = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(8.dp))
                        Dest.entries.forEach { d ->
                            val selected = current == d.route || (d == Dest.CUSTOMERS && current == "customer")
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigator.go(d) },
                                icon = { Icon(d.icon, contentDescription = stringResource(d.label), modifier = Modifier.size(26.dp)) },
                                label = { Text(stringResource(d.label), fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(nav, startDestination = Dest.HOME.route) {
                        composable(Dest.HOME.route) { HomeScreen(container, navigator) }
                        composable(Dest.CAMERA.route) { CameraScreen(container, navigator) }
                        composable(Dest.LIVE.route) { LiveStudioScreen(container, navigator) }
                        composable("editor?photoId={photoId}", arguments = listOf(navArgument("photoId") { type = NavType.LongType; defaultValue = -1L })) {
                            EditorScreen(container, navigator, it.arguments?.getLong("photoId")?.takeIf { id -> id > 0 })
                        }
                        composable("ai?photoId={photoId}", arguments = listOf(navArgument("photoId") { type = NavType.LongType; defaultValue = -1L })) {
                            AiStudioScreen(container, navigator, it.arguments?.getLong("photoId")?.takeIf { id -> id > 0 })
                        }
                        composable(Dest.FILTERS.route) { FiltersScreen(container, navigator) }
                        composable(Dest.GALLERY.route) { GalleryScreen(container, navigator) }
                        composable(Dest.CUSTOMERS.route) { CustomersScreen(container, navigator) }
                        composable("customer/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) {
                            CustomerDetailScreen(container, navigator, it.arguments!!.getLong("id"))
                        }
                        composable("print?ids={ids}", arguments = listOf(navArgument("ids") { type = NavType.StringType; defaultValue = "" })) {
                            PrintScreen(container, navigator, parseIds(it.arguments?.getString("ids")))
                        }
                        composable("share?ids={ids}", arguments = listOf(navArgument("ids") { type = NavType.StringType; defaultValue = "" })) {
                            ShareScreen(container, navigator, parseIds(it.arguments?.getString("ids")))
                        }
                        composable(Dest.SETTINGS.route) { SettingsScreen(container) }
                        composable(Dest.LIGHTING.route) { LightingScreen(container) }
                        composable(Dest.AI_CONNECT.route) { com.fx3studio.app.ui.aiconnect.AiConnectionCenterScreen(container) }
                        composable("director?photoId={photoId}", arguments = listOf(navArgument("photoId") { type = NavType.LongType; defaultValue = -1L })) {
                            com.fx3studio.app.ui.director.AiDirectorScreen(container, navigator, it.arguments?.getLong("photoId")?.takeIf { id -> id > 0 })
                        }
                        composable("background/{photoId}?bg={bg}", arguments = listOf(navArgument("photoId") { type = NavType.LongType }, navArgument("bg") { type = NavType.StringType; defaultValue = "" })) {
                            com.fx3studio.app.ui.background.BackgroundRoute(container, navigator, it.arguments!!.getLong("photoId"), it.arguments?.getString("bg")?.ifBlank { null })
                        }
                    }
                }
            }
        }
    }
}

private fun parseIds(s: String?): List<Long> = s.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }
