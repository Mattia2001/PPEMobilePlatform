package it.polito.ppemobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import android.util.Log
import androidx.lifecycle.lifecycleScope
import it.polito.ppemobile.storage.StorageManager
import it.polito.ppemobile.ui.navigation.AppNavigation
import it.polito.ppemobile.ui.theme.PPEMobilePlatformTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { StorageManager(applicationContext).recoverInterruptedAcquisitions() }
                .onFailure { Log.e("PPE-Recovery", "Could not recover an interrupted acquisition", it) }
        }
        enableEdgeToEdge()

        setContent {
            PPEMobilePlatformTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize()
                ) { innerPadding ->
                    AppNavigation(
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}
