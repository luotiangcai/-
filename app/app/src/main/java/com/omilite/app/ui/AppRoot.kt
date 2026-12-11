package com.omilite.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.omilite.app.ui.screens.ConversationDetailScreen
import com.omilite.app.ui.screens.DeviceScreen
import com.omilite.app.ui.screens.RecordScreen
import com.omilite.app.ui.screens.SettingsScreen
import com.omilite.app.ui.screens.SummaryScreen
import com.omilite.app.ui.screens.TimelineScreen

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
 * activity.
 */
@Composable
fun AppRoot() {
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    // Empty string means "no detail page open"; rememberSaveable supports strings on every API level.
    var conversationId by rememberSaveable { mutableStateOf("") }

    BackHandler(enabled = conversationId.isNotEmpty()) { conversationId = "" }

    Scaffold(
        bottomBar = {
            NavigationBar {
                rootTabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = {
                            selectedTab = index
                            conversationId = ""
                        },
                        icon = { Icon(imageVector = tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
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
                when (selectedTab) {
                    0 -> DeviceScreen()
                    1 -> RecordScreen()
                    2 -> TimelineScreen(onOpenConversation = { id -> conversationId = id })
                    3 -> SummaryScreen(onOpenConversation = { id -> conversationId = id })
                    else -> SettingsScreen()
                }
            }
        }
    }
}
