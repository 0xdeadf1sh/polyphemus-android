package com.polyphemus.core.design

/** Where every part of the eye settles, on the 32-wide grid of [PolyphemusEye]. */
data class EyePose(
    /** How far each lid stands off the middle; 1 is the resting eye. */
    val upper: Float = 1f,
    val lower: Float = 1f,
    /** Raises the right end of the upper lid and drops the left. */
    val brow: Float = 0f,
    val iris: Float = 1f,
    /** Width of the slit; 1 is the resting slit. */
    val slit: Float = 1f,
    val gazeX: Float = 0f,
    val gazeY: Float = 0f,
    /** How far the gaze wanders by itself, and the seconds it stays in one place. */
    val wander: Float = 2.4f,
    val wanderS: Float = 2.4f,
    val bracketTilt: Float = 0f,
    val bracketScale: Float = 1f,
    /** Seconds between blinks. */
    val blinkS: Float = 5f,
    val breathS: Float = 3.2f,
    /** A quick tremble, and a slower bounce. */
    val shake: Float = 0f,
    val bounce: Float = 0f,
    /** Speed of the scan lines, and how bright they are. */
    val scan: Float = 1.5f,
    val scanGlow: Float = 0.18f,
    /** 0 the theme's primary colour, 1 its error colour. */
    val alarm: Float = 0f,
    val glow: Float = 1f,
) {
    /** Moves [k] of the way to [t]; above 1 it overshoots. */
    internal fun toward(t: EyePose, k: Float): EyePose {
        fun m(a: Float, b: Float) = a + (b - a) * k
        return EyePose(
            m(upper, t.upper), m(lower, t.lower), m(brow, t.brow), m(iris, t.iris), m(slit, t.slit),
            m(gazeX, t.gazeX), m(gazeY, t.gazeY), m(wander, t.wander), m(wanderS, t.wanderS),
            m(bracketTilt, t.bracketTilt), m(bracketScale, t.bracketScale), m(blinkS, t.blinkS),
            m(breathS, t.breathS), m(shake, t.shake), m(bounce, t.bounce), m(scan, t.scan),
            m(scanGlow, t.scanGlow), m(alarm, t.alarm), m(glow, t.glow),
        )
    }
}

/** The split of [PolyphemusEye] is not here: it means "no usable reading" and nothing else. */
enum class EyeMood(val pose: EyePose) {
    NEUTRAL(EyePose()),
    CURIOUS(
        EyePose(
            upper = 1.15f, lower = 1.05f, brow = 0.8f, iris = 1.12f, slit = 1.5f, gazeY = -0.8f,
            wander = 3.6f, wanderS = 1.3f, bracketTilt = 5f,
        ),
    ),
    CONFUSED(
        EyePose(
            upper = 0.95f, lower = 0.8f, brow = 2.4f, iris = 0.85f, wander = 4.2f, wanderS = 0.7f,
            bracketTilt = -13f, blinkS = 1.7f,
        ),
    ),
    SKEPTICAL(
        EyePose(
            upper = 0.38f, lower = 0.7f, brow = 1.3f, iris = 0.9f, slit = 0.7f, gazeX = 3.4f,
            wander = 0.3f, bracketTilt = 4f, blinkS = 9f,
        ),
    ),
    SURPRISED(
        EyePose(
            upper = 1.5f, lower = 1.4f, iris = 0.6f, slit = 0.6f, wander = 0.4f, bracketScale = 1.06f,
            blinkS = 11f, bounce = 0.4f,
        ),
    ),
    WORRIED(
        EyePose(
            upper = 0.85f, lower = 1.15f, brow = -2.2f, iris = 0.85f, gazeY = 1.2f, wander = 1.8f,
            wanderS = 0.9f, blinkS = 2.2f, breathS = 1.4f, shake = 0.12f, alarm = 0.35f,
        ),
    ),
    PLEASED(
        EyePose(
            upper = 0.95f, lower = 0.35f, iris = 1.1f, slit = 1.5f, wander = 1.2f, breathS = 4f,
            bounce = 0.25f, glow = 1.15f,
        ),
    ),
    EXCITED(
        EyePose(
            upper = 1.3f, lower = 0.75f, iris = 1.28f, slit = 2.2f, wanderS = 0.6f, bracketScale = 1.05f,
            breathS = 0.9f, bounce = 1.1f, scan = 6f, scanGlow = 0.35f, glow = 1.3f,
        ),
    ),
    AMUSED(
        EyePose(
            upper = 0.6f, lower = 0.3f, brow = 0.9f, iris = 1.1f, slit = 1.4f, gazeX = 1.4f,
            wander = 0.8f, bracketTilt = 4f, bounce = 0.55f,
        ),
    ),
    APOLOGETIC(
        EyePose(
            upper = 0.62f, lower = 0.95f, brow = -1.6f, iris = 0.95f, gazeX = -1.2f, gazeY = 2.4f,
            wander = 0.8f, bracketTilt = -4f, blinkS = 2.8f, glow = 0.75f,
        ),
    ),
    DETERMINED(
        EyePose(
            upper = 0.62f, lower = 0.62f, brow = -0.9f, slit = 0.8f, wander = 0.2f, bracketScale = 0.96f,
            blinkS = 12f, scan = 4f, scanGlow = 0.3f, glow = 1.2f,
        ),
    ),
    WAKING(
        EyePose(
            upper = 0.3f, lower = 0.3f, iris = 0.8f, gazeY = 1f, wander = 0.6f, breathS = 4.5f,
            blinkS = 1.6f, glow = 0.7f,
        ),
    ),
    LISTENING(
        EyePose(
            upper = 1.1f, lower = 1.1f, iris = 1.15f, slit = 1.7f, wander = 0f, breathS = 1.1f,
            blinkS = 8f, bracketScale = 1.04f,
        ),
    ),
    THINKING(
        EyePose(
            upper = 0.8f, lower = 0.9f, iris = 0.95f, gazeX = 2.2f, gazeY = -2.2f, wander = 1f,
            wanderS = 1.1f, scan = 9f, scanGlow = 0.45f,
        ),
    ),
    SPEAKING(EyePose(lower = 0.95f, iris = 1.05f, slit = 1.2f, wander = 0.8f, breathS = 0.7f)),
    SLEEPING(
        EyePose(
            upper = 0.03f, lower = 0.03f, iris = 0.7f, wander = 0f, breathS = 5.5f, blinkS = 1_000f,
            scan = 0f, scanGlow = 0f, glow = 0.45f,
        ),
    ),
    ANNOYED(
        EyePose(
            upper = 0.28f, lower = 0.55f, brow = -1.4f, iris = 0.8f, slit = 0.5f, wander = 0f,
            bracketScale = 0.93f, blinkS = 14f, shake = 0.3f, alarm = 0.55f,
        ),
    ),

    /** Poked once too often. */
    SHUT(
        EyePose(
            upper = 0.02f, lower = 0.02f, brow = -0.6f, iris = 0.7f, wander = 0f, bracketScale = 0.9f,
            blinkS = 1_000f, scanGlow = 0f, alarm = 0.3f, glow = 0.7f,
        ),
    ),
}
