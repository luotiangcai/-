package com.omilite.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.omilite.app.ui.screens.RecallState
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.omilite.app.repo.RecordingRepository
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omilite.app.ui.screens.ConversationDetailScreen
import com.omilite.app.ui.screens.DeviceScreen
import com.omilite.app.ui.screens.RecordScreen
import com.omilite.app.ui.screens.SettingsScreen
import com.omilite.app.ui.screens.SummaryScreen
import com.omilite.app.ui.screens.TimelineScreen
import com.omilite.app.ui.theme.OmiColors

private data class RootTab(val label: String, val icon: ImageVector)

private val rootTabs: List<RootTab> = listOf(
    RootTab("设备", Icons.Filled.Home),
    RootTab("录音", Icons.Filled.PlayArrow),
    RootTab("记录", Icons.Filled.List),
    RootTab("总结", Icons.Filled.Star),
    RootTab("设置", Icons.Filled.Settings)
)

/**
 * Single-activity Compose root.
 *
 * Navigation is deliberately hand rolled (no navigation-compose dependency): the app only has five
 * tabs plus a conversation detail screen, so a `when` on the selected tab and a nullable
 * conversation id is enough. The system back button closes the detail view before it leaves the
 * activity. Tab content cross-fades and the selected tab label/icon colour animates smoothly.
 */
@Composable
fun AppRoot() {
    val recording by remember {
        RecordingRepository.state.map { it.recording }.distinctUntilChanged()
    }.collectAsState(RecordingRepository.state.value.recording)
    val holder = rememberSaveableStateHolder()
    val recall = remember { RecallState() }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    // Empty string means "no detail page open"; rememberSaveable supports strings on every API level.
    var conversationId by rememberSaveable { mutableStateOf("") }

    BackHandler(enabled = conversationId.isNotEmpty()) { conversationId = "" }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            Column {
                HorizontalDivider(thickness = 1.dp, color = OmiColors.cardBorder)
                NavigationBar(
                    containerColor = OmiColors.cardBg,
                    tonalElevation = 0.dp
                ) {
                    rootTabs.forEachIndexed { index, tab ->
                        val selected = selectedTab == index
                        val itemColor by animateColorAsState(
                            targetValue = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            animationSpec = tween(durationMillis = 200)
                        )
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (index != 2) {
                                    recall.reset()
                                    recall.query = ""
                                }
                                selectedTab = index
                                conversationId = ""
                            },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = if (index == 1 && recording) OmiColors.recordRed else itemColor,
                                    modifier = Modifier.size(22.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = if (index == 1 && recording) "录音中" else tab.label,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = itemColor,
                                    maxLines = 1
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (conversationId.isNotEmpty()) {
                ConversationDetailScreen(
                    conversationId = conversationId,
                    onBack = { conversationId = "" }
                )
            } else {
                Crossfade(
                    targetState = selectedTab,
                    animationSpec = tween(durationMillis = 180)
                ) { tab ->
                    holder.SaveableStateProvider(tab) {
                        when (tab) {
                            0 -> DeviceScreen()
                            1 -> RecordScreen { selectedTab = 0 }
                            2 -> TimelineScreen(recall, onOpenConversation = { id -> conversationId = id })
                            3 -> SummaryScreen(onOpenConversation = { id -> conversationId = id })
                            else -> SettingsScreen()
                        }
                    }
                }
            }
        }
    }
}
