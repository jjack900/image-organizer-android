package com.jack.imageorganizer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.jack.imageorganizer.ui.AppNavigation
import com.jack.imageorganizer.ui.theme.ImageOrganizerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ImageOrganizerTheme {
                AppNavigation()
            }
        }
    }
}
