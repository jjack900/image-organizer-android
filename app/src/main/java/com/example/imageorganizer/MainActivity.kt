package com.example.imageorganizer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.imageorganizer.ui.AppNavigation
import com.example.imageorganizer.ui.theme.ImageOrganizerTheme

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
