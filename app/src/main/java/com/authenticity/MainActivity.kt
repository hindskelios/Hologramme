package com.authenticity

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.authenticity.camera.LivenessViewModel
import com.authenticity.model.ScoreReport
import com.authenticity.ui.screens.CameraScreen
import com.authenticity.ui.screens.ResultScreen
import com.authenticity.ui.theme.AuthenticityTheme
import com.authenticity.ui.theme.DarkBackground
import com.google.accompanist.permissions.*
import org.opencv.android.OpenCVLoader

/**
 * MainActivity
 *
 * Point d'entrée de l'application.
 * - Initialise OpenCV
 * - Gère la permission caméra (Accompanist)
 * - Navigation entre : PermissionScreen → CameraScreen → ResultScreen
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialisation OpenCV - Using initDebug() for local library initialization
        if (!OpenCVLoader.initDebug()) {
            Log.e("MainActivity", "OpenCV initialization failed!")
        } else {
            Log.d("MainActivity", "OpenCV initialized: ${OpenCVLoader.OPENCV_VERSION}")
        }

        setContent {
            AuthenticityTheme {
                AuthenticityApp()
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Navigation principale
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun AuthenticityApp() {
    val cameraPermissionState = rememberPermissionState(android.Manifest.permission.CAMERA)

    // Partager le ViewModel entre CameraScreen et navigation
    val livenessViewModel: LivenessViewModel = viewModel()

    // État de navigation local (pas de NavController pour garder le projet simple)
    var currentScreen by remember { mutableStateOf(Screen.CAMERA) }
    var lastReport by remember { mutableStateOf<ScoreReport?>(null) }

    // Demander la permission au démarrage
    LaunchedEffect(Unit) {
        cameraPermissionState.launchPermissionRequest()
    }

    when {
        cameraPermissionState.status.isGranted -> {
            AnimatedContent(
                targetState = currentScreen,
                transitionSpec = {
                    if (targetState == Screen.RESULT) {
                        slideInHorizontally { it } + fadeIn() togetherWith
                                slideOutHorizontally { -it } + fadeOut()
                    } else {
                        slideInHorizontally { -it } + fadeIn() togetherWith
                                slideOutHorizontally { it } + fadeOut()
                    }
                },
                label = "navigation"
            ) { screen ->
                when (screen) {
                    Screen.CAMERA -> CameraScreen(
                        viewModel = livenessViewModel,
                        onVerificationComplete = { report ->
                            lastReport = report
                            currentScreen = Screen.RESULT
                        }
                    )
                    Screen.RESULT -> {
                        lastReport?.let { report ->
                            ResultScreen(
                                report = report,
                                onRetry = {
                                    livenessViewModel.reset()
                                    currentScreen = Screen.CAMERA
                                }
                            )
                        }
                    }
                }
            }
        }

        cameraPermissionState.status.shouldShowRationale -> {
            PermissionRationaleScreen {
                cameraPermissionState.launchPermissionRequest()
            }
        }

        else -> {
            PermissionDeniedScreen {
                cameraPermissionState.launchPermissionRequest()
            }
        }
    }
}

enum class Screen { CAMERA, RESULT }

// ─────────────────────────────────────────────────────────────────────────────
// Écrans de permission
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun PermissionRationaleScreen(onRequest: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text("📷", fontSize = 64.sp)
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Permission Caméra Requise",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Authenticity a besoin d'accéder à la caméra pour analyser votre document d'identité.",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(32.dp))
            Button(onClick = onRequest) {
                Text("Autoriser la caméra")
            }
        }
    }
}

@Composable
private fun PermissionDeniedScreen(onRequest: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text("🚫", fontSize = 64.sp)
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Accès Caméra Refusé",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Veuillez autoriser la caméra dans les paramètres de l'application.",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(32.dp))
            Button(onClick = onRequest) {
                Text("Réessayer")
            }
        }
    }
}
