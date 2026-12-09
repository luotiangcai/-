package com.omilite.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.omilite.app.ui.AppRoot
import com.omilite.app.ui.theme.OmiLiteTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OmiLiteTheme {
                AppRoot()
            }
        }
    }
}
