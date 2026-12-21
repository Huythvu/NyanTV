package com.nyantv.ui.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.nyantv.viewmodel.AppViewModel

private data class Destination(val icon: ImageVector, val title: String, val hint: String, val route: String)

private val groups = listOf(
    "Watching" to listOf(
        Destination(Icons.Filled.VideoSettings, "Player", "Servers, quality and subtitles", "player"),
        Destination(Icons.Filled.Extension, "Extensions", "Install and organize sources", "extensions"),
        Destination(Icons.Filled.History, "Watch history", "Review or remove episodes", "watch_history"),
    ),
    "Personalization" to listOf(
        Destination(Icons.Filled.Person, "Accounts", "AniList and MyAnimeList", "accounts"),
        Destination(Icons.Filled.TrackChanges, "Tracking", "Progress and sync", "tracking"),
        Destination(Icons.Filled.Palette, "Theme", "Colors and appearance", "theme"),
    ),
)

@Composable
fun SettingsScreen(vm: AppViewModel, navController: NavController) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            TextButton(onClick = { navController.navigate("settings/about") }) { Text("About") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 720.dp
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                groups.forEach { (heading, destinations) ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(heading, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        destinations.chunked(if (wide) 3 else 1).forEach { row ->
                            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                row.forEach { destination ->
                                    SettingsTile(destination, Modifier.weight(1f).fillMaxHeight()) {
                                        navController.navigate("settings/${destination.route}")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTile(item: Destination, modifier: Modifier, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = modifier,
        interactionSource = interactions,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (focused) colors.primary else colors.surfaceContainer,
            contentColor = if (focused) colors.onPrimary else colors.onSurface,
        ),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(item.icon, null, tint = if (focused) colors.onPrimary else colors.primary)
            Column {
                Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(item.hint, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.8f))
            }
        }
    }
}
