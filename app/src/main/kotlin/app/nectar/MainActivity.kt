package app.nectar

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import app.nectar.ui.NectarApp
import app.nectar.ui.NectarTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sessionManager = (application as NectarApplication).sessionManager
        setContent {
            NectarTheme {
                NectarApp(viewModel { AppViewModel(sessionManager) })
            }
        }
    }
}
