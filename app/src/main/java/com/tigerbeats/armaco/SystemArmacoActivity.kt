package com.tigerbeats.armaco

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight

/**
 * Self-contained 1-screen host Activity for the MGarmac-o whole-device audio engine panel.
 * Can be launched from any button or notification tap without altering existing app navigation.
 */
class SystemArmacoActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        SystemArmacoEngine.initialize(this)

        val themeSpec = com.example.LiquidThemePalette.forContext(this)
        setContent {
            val accent = Color(themeSpec.accentColor)
            val bg = if (themeSpec.isLightSystemBars) Color(0xFF0C1220) else Color(themeSpec.windowBgColor)
            val surface = if (themeSpec.isLightSystemBars) Color(0xFF141B2D) else Color(themeSpec.surfaceStartColor)
            val darkScheme = darkColorScheme(
                primary = accent,
                background = bg,
                surface = surface,
                onBackground = Color(0xFFF1F5F9),
                onSurface = Color(0xFFF1F5F9)
            )
            MaterialTheme(colorScheme = darkScheme) {
                Scaffold(
                    containerColor = surface,
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    text = "MG ARMAC-O Audio",
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = { finish() },
                                    modifier = Modifier.testTag("mgarmaco_back_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Back"
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color(0xFF0C1220),
                                titleContentColor = Color(0xFFF1F5F9),
                                navigationIconContentColor = Color(0xFF38BDF8)
                            )
                        )
                    }
                ) { innerPadding ->
                    SystemArmacoControlContent(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }
            }
        }
    }
}
