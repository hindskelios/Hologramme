package com.authenticity.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.authenticity.model.ChallengeStep
import com.authenticity.ui.theme.*

/**
 * ChallengeInstructions
 *
 * Bandeau d'instructions affiché en bas de l'écran caméra.
 * Donne les instructions à l'utilisateur pour chaque étape du challenge.
 */
@Composable
fun ChallengeInstructions(
    currentStep: ChallengeStep,
    isDocumentDetected: Boolean,
    progressPercent: Float,
    modifier: Modifier = Modifier
) {
    val instruction = getInstruction(currentStep, isDocumentDetected)
    val stepColor = getStepColor(currentStep, isDocumentDetected)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Barre de progression
        LinearProgressIndicator(
            progress = progressPercent,
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = stepColor,
            trackColor = Color.White.copy(alpha = 0.2f)
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Indicateur d'étape
        StepIndicator(currentStep = currentStep)

        Spacer(modifier = Modifier.height(10.dp))

        // Instruction principale
        AnimatedContent(
            targetState = instruction,
            transitionSpec = {
                fadeIn(tween(300)) togetherWith fadeOut(tween(300))
            },
            label = "instruction"
        ) { text ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    lineHeight = 22.sp
                )
            }
        }
    }
}

@Composable
private fun StepIndicator(currentStep: ChallengeStep) {
    val steps = listOf(
        ChallengeStep.HOLD_STILL,
        ChallengeStep.TILT_LEFT,
        ChallengeStep.TILT_RIGHT,
        ChallengeStep.MOVE_CLOSER,
        ChallengeStep.MOVE_AWAY
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        steps.forEachIndexed { index, step ->
            val isActive = step == currentStep
            val isDone = steps.indexOf(currentStep) > index

            Box(
                modifier = Modifier
                    .size(if (isActive) 10.dp else 8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        when {
                            isDone -> AuthenticityGreenLight
                            isActive -> AuthenticityGold
                            else -> Color.White.copy(alpha = 0.3f)
                        }
                    )
            )
        }
    }
}

private fun getInstruction(step: ChallengeStep, docDetected: Boolean): String {
    if (!docDetected && step != ChallengeStep.ANALYZING && step != ChallengeStep.DONE) {
        return "📄 Placez votre CIN/CINE dans le cadre"
    }
    return when (step) {
        ChallengeStep.HOLD_STILL, ChallengeStep.HOLD_STEADY ->
            "✋ Tenez le document immobile\nface à la caméra"
        ChallengeStep.TILT_LEFT ->
            "◀️ Inclinez lentement\nle document vers la gauche"
        ChallengeStep.TILT_RIGHT ->
            "▶️ Inclinez lentement\nle document vers la droite"
        ChallengeStep.ANALYZING ->
            "🔍 Analyse en cours...\nVeuillez patienter"
        ChallengeStep.DONE ->
            "✅ Analyse terminée"
        ChallengeStep.MOVE_CLOSER ->
            "🔜 Rapprochez le document\nde la caméra lentement"
        ChallengeStep.MOVE_AWAY ->
            "🔙 Éloignez le document\nde la caméra lentement"
    }
}

private fun getStepColor(step: ChallengeStep, docDetected: Boolean): Color {
    if (!docDetected) return AuthenticityBlueLight
    return when (step) {
        ChallengeStep.HOLD_STILL, ChallengeStep.HOLD_STEADY -> AuthenticityBlueLight
        ChallengeStep.TILT_LEFT, ChallengeStep.TILT_RIGHT -> AuthenticityGold
        ChallengeStep.ANALYZING -> AuthenticityGold
        ChallengeStep.DONE -> AuthenticityGreenLight
        ChallengeStep.MOVE_CLOSER, ChallengeStep.MOVE_AWAY -> AuthenticityGold
    }
}
