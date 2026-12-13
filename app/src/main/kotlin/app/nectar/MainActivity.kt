package app.nectar

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.nectar.ui.NectarApp
import app.nectar.ui.NectarTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val controller = (application as NectarApplication).sessionController
        setContent {
            NectarTheme {
                NectarApp(controller)
            }
        }
    }
}
