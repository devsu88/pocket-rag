package com.pocketrag.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.data.preferences.UserPreferences
import com.pocketrag.app.ui.navigation.PocketRagNavHost
import com.pocketrag.app.ui.theme.PocketRagTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var preferencesRepository: PreferencesRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs by preferencesRepository.preferencesFlow.collectAsStateWithLifecycle(
                initialValue = UserPreferences(),
            )
            PocketRagTheme(dynamicColor = prefs.useDynamicColor) {
                PocketRagNavHost()
            }
        }
    }
}
