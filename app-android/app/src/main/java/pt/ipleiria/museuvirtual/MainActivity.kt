package pt.ipleiria.museuvirtual

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import pt.ipleiria.museuvirtual.ui.AppGraph
import pt.ipleiria.museuvirtual.ui.MuseuApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(applicationContext)
        enableEdgeToEdge()
        AppGraph.init(this)
        setContent { MuseuApp() }
    }
}
