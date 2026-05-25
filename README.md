# Authenticity — Document Liveness SDK (MVP)

## Architecture du projet

```
Authenticity/
├── build.gradle                          ← Root Gradle (versions plugins)
├── settings.gradle                       ← Module déclaration
├── gradle.properties
└── app/
    ├── build.gradle                      ← Dépendances (CameraX, OpenCV, Compose)
    └── src/main/
        ├── AndroidManifest.xml           ← Permission CAMERA
        └── java/com/authenticity/
            ├── MainActivity.kt           ← Entry point, navigation, permission
            ├── model/
            │   └── Models.kt             ← Enums + data classes (VerificationResult, etc.)
            ├── camera/
            │   ├── CameraAnalyzer.kt     ← ImageAnalysis.Analyzer (CameraX → OpenCV)
            │   └── LivenessViewModel.kt  ← ViewModel, state, challenge progression
            ├── detection/
            │   ├── DocumentDetector.kt   ← Détection rectangle document (OpenCV)
            │   ├── ReflectionAnalyzer.kt ← Analyse reflets spéculaires
            │   ├── ScreenSpoofDetector.kt← Détection écran (moiré, refresh bands)
            │   └── LivenessAnalyzer.kt   ← Agrégation → verdict final
            └── ui/
                ├── theme/
                │   └── Theme.kt          ← Material3 dark theme
                ├── components/
                │   ├── DocumentOverlay.kt    ← Canvas overlay caméra
                │   └── ChallengeInstructions.kt ← Instructions + progression
                └── screens/
                    ├── CameraScreen.kt   ← Écran caméra principal
                    └── ResultScreen.kt   ← Affichage verdict + scores
```

---

## Dépendances Gradle clés

| Bibliothèque | Version | Usage |
|---|---|---|
| `androidx.camera:camera-core` | 1.3.1 | CameraX preview + analyse |
| `org.opencv:opencv` | 4.8.0 | Détection rectangle, traitement image |
| `accompanist-permissions` | 0.33.2 | Gestion permission caméra Compose |
| `compose-bom` | 2023.10.01 | UI Jetpack Compose |
| `navigation-compose` | 2.7.5 | Navigation entre écrans |

> **Note OpenCV** : La dépendance `org.opencv:opencv:4.8.0` via Maven Central
> inclut les `.so` précompilés. Pas besoin de télécharger le SDK manuellement.

---

## Explication fichier par fichier

### `Models.kt`
Toutes les structures de données :
- `VerificationResult` : verdict final (REAL / SCREEN / PRINT / UNKNOWN)
- `ChallengeStep` : étapes du challenge (HOLD_STEADY → TILT_LEFT → TILT_RIGHT → ANALYZING)
- `FrameAnalysis` : résultat d'analyse d'une frame individuelle
- `LivenessSession` : accumulation de frames pendant le challenge
- `ScoreReport` : rapport complet avec tous les scores

### `DocumentDetector.kt`
Détecte le rectangle du document dans la frame :
1. Conversion BGR → Grayscale
2. GaussianBlur (réduction bruit)
3. Canny adaptatif (seuils basés sur la médiane)
4. Dilatation (fermer les gaps)
5. findContours → approxPolyDP → filtre quadrilatères
6. Score basé sur : surface, ratio aspect CIN (1.585), compacité

### `ReflectionAnalyzer.kt`
Analyse les reflets spéculaires :
1. Conversion BGR → HSV, extraction canal V (luminosité)
2. Seuillage à 200/255 → masque des pixels brillants
3. Morphologie (closing/opening) pour nettoyer
4. connectedComponentsWithStats → régions spéculaires distinctes
5. `computeSpecularDynamism()` : compare centroïde des reflets entre frames
6. `computeLightUniformity()` : coefficient de variation (écran = uniforme)
7. `computeTextureRichness()` : variance locale par blocs 16×16

### `ScreenSpoofDetector.kt`
Détecte l'affichage sur écran :
1. **Moiré** : analyse de périodicité des gradients Sobel (ligne par ligne)
2. **Refresh bands** : autocorrélation des moyennes de lignes horizontales
3. **Lumière uniforme** : variance globale + niveau de luminosité

### `LivenessAnalyzer.kt`
Agrège tous les signaux → verdict final :
- Garde un historique des `ReflectionResult` et `ScreenDetectionResult`
- `computeVerdict()` applique les règles de décision :
  - screenScore > 0.50 → SUSPICIOUS_SCREEN
  - reflectionDynamism > 0.15 + texture > 0.25 → REAL_PHYSICAL_DOCUMENT
  - dynamism < 0.08 + texture < 0.25 → SUSPICIOUS_PRINT
  - sinon → UNKNOWN

### `CameraAnalyzer.kt`
Pont CameraX ↔ OpenCV :
- Reçoit `ImageProxy` (YUV_420_888)
- Convertit en Mat OpenCV BGR via NV21
- Applique la rotation selon `imageInfo.rotationDegrees`
- Throttle à 1 frame sur 3 (performance)
- Notifie le ViewModel via callbacks

### `LivenessViewModel.kt`
State machine du challenge :
- Gère la progression HOLD_STEADY → TILT_LEFT → TILT_RIGHT → ANALYZING
- Avance d'étape si `time >= 2500ms` ET `frames valides >= 8`
- Expose `StateFlow` pour l'UI Compose
- Appelle `LivenessAnalyzer.computeVerdict()` à la fin

### `CameraScreen.kt`
Écran caméra composé de :
- `AndroidView` avec `PreviewView` (CameraX)
- `DocumentOverlay` (Canvas dessiné par-dessus)
- `ChallengeInstructions` (bandeau bas)
- Bouton démarrer (visible seulement si document détecté)

### `ResultScreen.kt`
Affiche le rapport final :
- Icône + titre du verdict (couleur selon résultat)
- Barre de confiance animée
- Détails des 4 scores avec barres de progression
- Explication textuelle du verdict
- Bouton recommencer

---

## Méthodes de détection — Résumé

```
DOCUMENT PHYSIQUE (CIN/CINE)
├── Hologramme/plastique brillant → zones spéculaires détectées
├── En inclinant → centroïde des reflets se déplace → dynamisme élevé
└── Texture riche (micro-impressions, relief) → variance locale élevée

ÉCRAN
├── Grille de pixels → pattern moiré (périodicité gradients)
├── Rafraîchissement → bandes horizontales périodiques
└── Auto-éclairant → lumière très uniforme (faible variance)

PHOTOCOPIE / IMPRESSION
├── Surface mate → absence de reflets spéculaires
├── En inclinant → reflets ne changent pas → dynamisme nul
└── Texture plate (imprimée) → faible variance locale
```

---

## Limitations du MVP

1. **Éclairage critique** : nécessite un éclairage directionnel pour créer des reflets.
   En lumière diffuse ou faible, les reflets sont absents même sur un vrai document.

2. **OpenCV sans GPU** : traitement CPU → peut être lent sur appareils anciens.
   Optimisation possible avec OpenCL/GPU via `UMat`.

3. **Seuils empiriques** : les seuils (0.15 pour dynamisme, 0.25 pour texture)
   sont des estimations initiales. Un calibrage sur données réelles est nécessaire.

4. **Détection rectangle imparfaite** : si le fond est similaire au document,
   `approxPolyDP` peut rater ou trouver de faux rectangles.

5. **Orientation** : le ratio aspect 1.585 suppose le document en paysage.
   En portrait (90°), le ratio s'inverse → gérer les deux cas.

6. **Papier glacé** : certaines photocopies sur papier glacé peuvent avoir
   des reflets qui trompent l'analyseur.

7. **Pas de Machine Learning** : une approche CNN serait plus robuste,
   mais c'est un choix délibéré du MVP.

---

## Améliorations post-MVP

### Court terme
- [ ] Calibrage des seuils sur 50+ documents réels/faux testés
- [ ] Support orientation portrait de la CIN
- [ ] Feedback visuel des zones spéculaires détectées (overlay coloré)
- [ ] Score de qualité image (flou, surexposition) avant d'analyser

### Moyen terme
- [ ] Analyse HOG/LBP pour détecter la texture fine des hologrammes
- [ ] Détection de subpixels (zoom numérique + analyse fréquentielle)
- [ ] Challenge d'éclairage : demander à l'utilisateur de changer la lumière
- [ ] Module NFC pour CINEs avec puce (vérification cryptographique)

### Long terme
- [ ] MobileNet léger pour classifier document physique vs faux (TFLite)
- [ ] Intégration dans le SDK OCR KYC existant comme `LivenessModule`
- [ ] Analytics : taux de vrais/faux positifs par type de document
- [ ] Modèle adversarial pour améliorer la robustesse contre les attaques

---

## Guide de test

### 1. Vrai document (CIN/CINE physique)
**Procédure :**
1. Tenir la CIN à ~25-30cm de la caméra
2. S'assurer qu'il y a une source lumineuse directionnelle (lampe de côté)
3. Suivre les instructions : tenir → incliner gauche → incliner droite
4. Observer : les reflets dorés/argentés du hologramme doivent se déplacer

**Attendu :** `REAL_PHYSICAL_DOCUMENT` avec confiance > 60%

**Signes de bon fonctionnement :**
- `specularRegionCount` > 0 pendant HOLD_STEADY
- `reflectionDynamismScore` > 0.20 pendant TILT_LEFT/RIGHT

---

### 2. Document affiché sur écran (laptop/tablet)
**Procédure :**
1. Afficher une photo HD de CIN sur un écran d'ordinateur
2. Pointer la caméra du téléphone vers l'écran
3. Maintenir le téléphone stable

**Attendu :** `SUSPICIOUS_SCREEN` avec moireScore > 0.40

**Signes de bon fonctionnement :**
- `moireScore` élevé (interférence pixel caméra vs écran)
- `lightUniformityScore` élevé (écran auto-éclairant)
- `refreshBandScore` visible si l'écran a un refresh rate bas

**Conseil test :** Tester sur deux types d'écrans (LCD et OLED) car les signatures sont différentes.

---

### 3. Photocopie (noir & blanc ou couleur)
**Procédure :**
1. Photocopier la CIN sur une photocopieuse standard
2. Tenir la copie devant la caméra comme un vrai document
3. Incliner selon les instructions

**Attendu :** `SUSPICIOUS_PRINT`

**Signes de bon fonctionnement :**
- `specularRegionCount` = 0 ou très faible
- `reflectionDynamismScore` < 0.05 (reflets statiques)
- `textureScore` faible

---

### 4. Photo imprimée (couleur laser/jet d'encre)
**Procédure :**
1. Imprimer une photo couleur de CIN sur imprimante couleur
2. Tester en bonne lumière pour que la différence de texture soit détectable

**Attendu :** `SUSPICIOUS_PRINT` (similaire à la photocopie)

**Note :** Une impression laser couleur sur papier glacé peut être plus difficile
à distinguer d'un vrai document en MVP. C'est une limitation connue.

---

## Débogage et logs

Filtrer les logs Android par tag :
```
adb logcat -s "DocumentDetector:V" "ReflectionAnalyzer:V" "LivenessAnalyzer:V" "CameraAnalyzer:V"
```

Métriques à surveiller en temps réel :
- `documentConfidence` : doit être > 0.3 pour que le document soit "détecté"
- `specularRegionCount` : 1-5 pour un vrai document sous bonne lumière
- `moireScore` : doit bondir > 0.4 face à un écran

---

## Intégration future dans le SDK OCR KYC

```kotlin
// Dans votre SDK OCR existant, ajouter :
class KycSdk {
    private val livenessModule = AuthenticityLivenessModule()  // ce projet

    fun startVerification(
        onLivenessResult: (VerificationResult) -> Unit,
        onOcrResult: (DocumentData) -> Unit
    ) {
        // Étape 1 : vérification liveness (ce projet)
        livenessModule.verify { result ->
            if (result == VerificationResult.REAL_PHYSICAL_DOCUMENT) {
                // Étape 2 : OCR (votre SDK existant)
                startOcr(onOcrResult)
            } else {
                onLivenessResult(result)
            }
        }
    }
}
```

L'interface publique à exposer depuis ce projet :
```kotlin
interface LivenessModule {
    fun startSession(config: LivenessConfig): LivenessSession
    fun analyzeFrame(frame: Mat): FrameAnalysis
    fun getVerdict(session: LivenessSession): ScoreReport
    fun reset()
}
```
