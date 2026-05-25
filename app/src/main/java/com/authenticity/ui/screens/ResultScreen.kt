package com.authenticity.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.authenticity.model.ScoreReport
import com.authenticity.model.VerificationResult
import com.authenticity.ui.theme.*

/**
 * ResultScreen
 *
 * Affiche le rapport complet de la vérification.
 */
@Composable
fun ResultScreen(
    report: ScoreReport,
    onRetry: () -> Unit
) {
    val scrollState = rememberScrollState()

    val style = when (report.result) {
        VerificationResult.REAL_PHYSICAL_DOCUMENT -> ResultStyle(
            bg = Color(0xFF0D2410),
            primary = AuthenticityGreenLight,
            icon = "✅",
            title = "Document Physique Réel"
        )
        VerificationResult.SUSPICIOUS_SCREEN -> ResultStyle(
            bg = Color(0xFF2A1200),
            primary = AuthenticityOrange,
            icon = "🖥️",
            title = "Probable Affichage Écran"
        )
        VerificationResult.SUSPICIOUS_PRINT -> ResultStyle(
            bg = Color(0xFF2A0000),
            primary = AuthenticityRed,
            icon = "🖨️",
            title = "Probable Copie Imprimée"
        )
        VerificationResult.MANUAL_REVIEW -> ResultStyle(
            bg = Color(0xFF1A1A2E),
            primary = AuthenticityBlueLight,
            icon = "🔎",
            title = "Revue Manuelle"
        )
        VerificationResult.FAILED_CHALLENGE -> ResultStyle(
            bg = Color(0xFF2A0000),
            primary = AuthenticityRed,
            icon = "❌",
            title = "Challenge Échoué"
        )
        VerificationResult.UNKNOWN -> ResultStyle(
            bg = Color(0xFF1A1A2E),
            primary = AuthenticityBlueLight,
            icon = "❓",
            title = "Indéterminé"
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .verticalScroll(scrollState),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        // ── Header ────────────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.4f))
                .padding(top = 52.dp, bottom = 20.dp)
        ) {
            Text(
                text = "RÉSULTAT",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        Spacer(modifier = Modifier.height(32.dp))

        // ── Verdict principal ─────────────────────────────────────────────────
        VerdictCard(
            icon = style.icon,
            title = style.title,
            primaryColor = style.primary,
            backgroundColor = style.bg,
            confidence = report.confidenceScore
        )

        Spacer(modifier = Modifier.height(24.dp))

        // ── Détails des scores ────────────────────────────────────────────────
        ScoreDetailsCard(report = report)

        Spacer(modifier = Modifier.height(16.dp))

        // ── Message de verdict ────────────────────────────────────────────────
        VerdictDetailsCard(details = report.verdictDetails)

        if (report.verdictDetails.contains("Qualité insuffisante", ignoreCase = true)) {
            Spacer(modifier = Modifier.height(12.dp))
            QualityHintCard()
        }

        Spacer(modifier = Modifier.height(32.dp))

        // ── Boutons d'action ──────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onRetry,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AuthenticityBlue
                )
            ) {
                Text("🔄 Recommencer", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(48.dp))
    }
}

@Composable
private fun QualityHintCard() {
    Box(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AuthenticityOrange.copy(alpha = 0.12f))
            .border(1.dp, AuthenticityOrange.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Text(
            text = "Conseils : stabilisez le document, améliorez la lumière et rapprochez la carte avant de relancer l'analyse.",
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 13.sp,
            lineHeight = 20.sp
        )
    }
}

@Composable
private fun VerdictCard(
    icon: String,
    title: String,
    primaryColor: Color,
    backgroundColor: Color,
    confidence: Float
) {
    val animatedProgress by animateFloatAsState(
        targetValue = confidence,
        animationSpec = tween(1000, easing = EaseOut),
        label = "confidence"
    )

    Box(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(backgroundColor)
            .border(1.dp, primaryColor.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Icône dans un cercle
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(primaryColor.copy(alpha = 0.15f))
                    .border(2.dp, primaryColor.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(text = icon, fontSize = 36.sp)
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = title,
                color = primaryColor,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Barre de confiance
            Text(
                text = "Confiance : ${(animatedProgress * 100).toInt()}%",
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = animatedProgress,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = primaryColor,
                trackColor = Color.White.copy(alpha = 0.1f)
            )
        }
    }
}

@Composable
private fun ScoreDetailsCard(report: ScoreReport) {
    Box(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(DarkCard)
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
            .padding(20.dp)
    ) {
        Column {
            Text(
                text = "Détails de l'analyse",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Spacer(modifier = Modifier.height(16.dp))

            ScoreRow("Optical Flow",      report.opticalFlowScore,         true,  "Divergence reflets vs coins doc")
            ScoreRow("Consistance temp.",  report.temporalScore,            true,  "Stabilité des signaux dans le temps")
            ScoreRow("Corrélation IMU",    report.imuCorrelationScore,      true,  "Mouvement device vs flot visuel")
            ScoreRow("Perspective",        report.perspectiveScore,         true,  "Déformation géométrique réelle")
            ScoreRow("Score challenge",    report.challengeScore,           true,  "Réussite du challenge guidé")
            ScoreRow("Reflets dynamiques", report.reflectionDynamismScore,  true,  "Variation des reflets (hologramme)")
            ScoreRow("Risque écran",       report.screenSpoofScore,         false, "Élevé = suspect écran")

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Frames analysées : ${report.framesAnalyzed}",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun ScoreRow(
    label: String,
    score: Float,
    goodHigh: Boolean,
    tooltip: String
) {
    val displayScore = if (label == "Reflets dynamiques") score.coerceAtMost(0.95f) else score
    val isGood = if (goodHigh) displayScore > 0.4f else displayScore < 0.4f
    val barColor = when {
        label == "Reflets dynamiques" && score > 0.90f -> AuthenticityOrange
        isGood -> AuthenticityGreenLight
        else -> AuthenticityOrange
    }

    val animatedScore by animateFloatAsState(
        targetValue = displayScore,
        animationSpec = tween(800, easing = EaseOut),
        label = "score_$label"
    )

    Column(modifier = Modifier.padding(vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
            Text(
                text = "${(displayScore * 100).toInt()}%",
                color = barColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = animatedScore,
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = barColor,
            trackColor = Color.White.copy(alpha = 0.1f)
        )
        Text(
            text = tooltip,
            color = Color.White.copy(alpha = 0.4f),
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun VerdictDetailsCard(details: String) {
    Box(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Text(
            text = details,
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 13.sp,
            lineHeight = 20.sp
        )
    }
}

private data class ResultStyle(
    val bg: Color,
    val primary: Color,
    val icon: String,
    val title: String
)
