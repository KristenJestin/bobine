package org.bobine.app

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { BobineTheme { App() } }
    }
}

/** Open a file, or the film playing. `start` is a film already open: the emulator's tests pass one. */
@Composable
fun App(start: Uri? = null) {
    var playing by rememberSaveable { mutableStateOf(start) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) playing = uri
    }
    val film = playing
    if (film == null) {
        Home(onOpen = { picker.launch(arrayOf("video/*")) })
    } else {
        key(film) { PlayerScreen(film, onClose = { playing = null }) }
    }
}

@Composable
fun Home(onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Ink).safeDrawingPadding(),
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Bobine", color = Cream, fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
        Button(onClick = onOpen) { Text("Open a file") }
    }
}
