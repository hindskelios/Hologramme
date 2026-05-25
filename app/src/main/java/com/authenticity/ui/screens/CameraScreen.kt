package com.authenticity.ui.screens

import android.content.Context
import android.util.Log
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.authenticity.camera.LivenessUiState
import com.authenticity.camera.LivenessViewModel
import com.authenticity.model.ChallengeStep
import com.authenticity.ui.components.ChallengeInstructions
import com.authenticity.ui.components.DocumentOverlay
import com.authenticity.ui.theme.DarkBackground
import java.util.concurrent.Executors

@Composable
fun CameraScreen(
    onVerificationComplete: (com.authenticity.model.ScoreReport) -> Unit,
    viewModel: LivenessViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val currentStep by viewModel.currentStep.collectAsState()
    val documentDetected by viewModel.documentDetected.collectAsState()
    val progressPercent by viewModel.progressPercent.collectAsState()
    val latestFrame by viewModel.latestFrameAnalysis.collectAsState()

    LaunchedEffect(uiState) {
        if (uiState is LivenessUiState.Done) {
            onVerificationComplete((uiState as LivenessUiState.Done).report)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(DarkBackground)) {
        CameraPreview(
            context = context,
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize()
        )

        DocumentOverlay(
            isDocumentDetected = documentDetected,
            currentStep = currentStep,
            hologramRegions = latestFrame?.hologramRegions.orEmpty(),
            showHologramFocus = latestFrame?.hologramActivityDetected == true,
            modifier = Modifier.fillMaxSize()
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color.Black.copy(alpha = 0.5f))
                .padding(top = 48.dp, bottom = 16.dp, start = 20.dp, end = 20.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "AUTHENTICITY",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp
                )
                Text(
                    text = "Vérification du document",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.5f))
                .padding(bottom = 32.dp)
        ) {
            Column {
                ChallengeInstructions(
                    currentStep = currentStep,
                    isDocumentDetected = documentDetected,
                    progressPercent = progressPercent
                )

                if (uiState is LivenessUiState.Idle) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.startChallenge() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 32.dp),
//                        enabled = documentDetected
                        enabled = true
                    ) {
                        Text("Démarrer la vérification")
                    }
                }

                if (uiState is LivenessUiState.Analyzing) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFFF9A825)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Calcul du verdict...",
                            color = Color.White,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraPreview(
    context: Context,
    viewModel: LivenessViewModel,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    
    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            }

            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                try {
                    val cameraProvider = cameraProviderFuture.get()

                    val preview = Preview.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                        .build()
                        .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                    val imageAnalysis = ImageAnalysis.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build()

                    val cameraAnalyzer = viewModel.buildCameraAnalyzer()
                    imageAnalysis.setAnalyzer(analysisExecutor, cameraAnalyzer)

                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageAnalysis
                    )
                } catch (e: Exception) {
                    Log.e("CameraScreen", "Bind caméra échoué: ${e.message}", e)
                }
            }, ContextCompat.getMainExecutor(ctx))

            previewView
        },
        modifier = modifier
    )
}
