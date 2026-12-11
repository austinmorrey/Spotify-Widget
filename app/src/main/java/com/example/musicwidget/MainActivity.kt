package com.example.musicwidget

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.example.musicwidget.ui.theme.MusicWidgetTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var signedIn by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var usageGranted by mutableStateOf(false)
    private var clientIdInput by mutableStateOf("")

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        signedIn = SpotifyAuth.isSignedIn(this)
        clientIdInput = SpotifyAuth.clientId(this)
        handleRedirect(intent)

        // The service's notification is hidden unless this is granted. The service works either way.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)

        if (signedIn) PlayerService.start(this)

        enableEdgeToEdge()
        setContent {
            MusicWidgetTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { inner ->
                    Column(
                        modifier = Modifier.padding(inner).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            when {
                                signedIn -> "Connected to Spotify. Add the widget from your home screen's widget picker."
                                else -> "Not connected to Spotify yet. Create an app in the Spotify developer dashboard " +
                                    "(developer.spotify.com/dashboard), tick \"Web API\", add the redirect URI below to it, " +
                                    "then paste its Client ID here."
                            }
                        )
                        if (message.isNotEmpty()) Text(message)
                        if (!usageGranted) {
                            Text("Optional: allow Usage access so the widget refreshes the moment you return to the home screen. Find this app in the list and switch it on.")
                            OutlinedButton(onClick = {
                                startActivity(
                                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, "package:$packageName".toUri())
                                )
                            }) { Text("Open Usage access settings") }
                        }
                        if (!signedIn) {
                            Text("Redirect URI to add in the dashboard:")
                            SelectionContainer { Text(SpotifyAuth.REDIRECT_URI) }
                            OutlinedTextField(
                                value = clientIdInput,
                                onValueChange = { clientIdInput = it.trim() },
                                label = { Text("Spotify Client ID") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                enabled = clientIdInput.isNotBlank(),
                                onClick = {
                                    SpotifyAuth.setClientId(this@MainActivity, clientIdInput)
                                    SpotifyAuth.beginLogin(this@MainActivity)
                                },
                            ) { Text("Connect Spotify") }
                        } else {
                            OutlinedButton(onClick = {
                                SpotifyAuth.signOut(this@MainActivity)
                                stopService(Intent(this@MainActivity, PlayerService::class.java))
                                signedIn = false
                                WidgetRenderer.fullUpdate(this@MainActivity)
                            }) { Text("Disconnect") }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        usageGranted = UsageAccess.granted(this)   // may have just been switched on in Settings
    }

    // singleTask: Spotify's login page sends the browser back here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleRedirect(intent)
    }

    private fun handleRedirect(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "com.example.musicwidget") return
        i.data = null   // so a rotation doesn't try to use the same code twice
        lifecycleScope.launch {
            val ok = SpotifyAuth.finishLogin(this@MainActivity, data)
            signedIn = ok
            message = if (ok) "" else "Login failed or was cancelled. Try again."
            if (ok) {
                NowPlayingStore.epoch++
                PlayerService.nudge(this@MainActivity)
            }
        }
    }
}
