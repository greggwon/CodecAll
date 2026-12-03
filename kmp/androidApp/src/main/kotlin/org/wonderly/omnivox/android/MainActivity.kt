package org.wonderly.omnivox.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import org.wonderly.omnivox.MicPermission
import org.wonderly.omnivox.Store
import org.wonderly.omnivox.ui.App

class MainActivity : ComponentActivity() {
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        MicPermission.granted = {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }
        MicPermission.request = { askMic.launch(Manifest.permission.RECORD_AUDIO) }
        enableEdgeToEdge()
        setContent { App() }
    }
}
