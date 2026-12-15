package com.omilite.app.ui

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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omilite.app.ui.screens.DeviceScreen
import com.omilite.app.ui.screens.SettingsScreen
import com.omilite.app.ui.screens.SummaryScreen
import com.omilite.app.ui.screens.TodayScreen
import com.omilite.app.ui.theme.OmiColors

private data class RootTab(val label: String, val icon: ImageVector)

/** 安卓版 Yuyin 的四个页签：设备（含录音控制）/ 今日 / 总结 / 设置。 */
private val rootTabs: List<RootTab> = listOf(
    RootTab("设备", Icons.Filled.Home),
    RootTab("今日", Icons.Filled.List),
    RootTab("总结", Icons.Filled.Star),
    RootTab("设置", Icons.Filled.Settings)
)

/**
 * Single-activity Compose root.
 *
 * Navigation is deliberately hand rolled (no navigation-compose dependency): the app only has four
 * tabs, so a `when` on the selected tab is enough. Tab content cross-fades and the selected tab
 * icon/label colour animates smoothly. Each tab keeps its own saveable state (scroll position,
 * selected day, ...) through [rememberSaveableStateHolder].
 */
@Composable
fun AppRoot() {
    val holder = rememberSaveableStateHolder()
    var selectedTab by rememberSaveable { mutableStateOf(0) }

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
                            onClick = { selectedTab = index },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = itemColor,
                                    modifier = Modifier.size(22.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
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
            Crossfade(
                targetState = selectedTab,
                animationSpec = tween(durationMillis = 180)
            ) { tab ->
                holder.SaveableStateProvider(tab) {
                    when (tab) {
                        0 -> DeviceScreen()
                        1 -> TodayScreen()
                        2 -> SummaryScreen()
                        else -> SettingsScreen()
                    }
                }
            }
        }
    }
}
