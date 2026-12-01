package ru.garickbox.gor4akovnet

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(applicationContext)
        setContent {
            Gor4akovTheme {
                Gor4akovRootApp(prefs)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Gor4akovRootApp(prefs: Prefs) {
    var tab by remember { mutableIntStateOf(0) }
    var passport by remember { mutableStateOf<RouterPassport?>(null) }
    var showHelp by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = DeckColors.Bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DeckColors.Card),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Gor4akovNET",
                            color = DeckColors.Emerald,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                        passport?.let {
                            StatusTag(it.model, DeckColors.Sky)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showHelp = true }) {
                        Icon(Icons.Outlined.HelpOutline, contentDescription = "Справка", tint = DeckColors.Text)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = DeckColors.Card) {
                val items = listOf(
                    Triple("Инструкция", Icons.Outlined.MenuBook, 0),
                    Triple("Монитор", Icons.Outlined.MonitorHeart, 1)
                )
                items.forEach { (label, icon, idx) ->
                    NavigationBarItem(
                        selected = tab == idx,
                        onClick = { tab = idx },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DeckColors.Emerald,
                            selectedTextColor = DeckColors.Emerald,
                            indicatorColor = DeckColors.Emerald.copy(alpha = 0.14f)
                        )
                    )
                }
            }
        }
    ) { pad ->
        Box(modifier = Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> GuideWizardScreen(
                    prefs = prefs,
                    passport = passport,
                    onPassportUpdated = { passport = it },
                    onOpenMonitor = { tab = 1 }
                )
                else -> MonitorPanelScreen(
                    prefs = prefs,
                    passport = passport
                )
            }
        }
    }

    if (showHelp) {
        HelpDialog { showHelp = false }
    }
}
