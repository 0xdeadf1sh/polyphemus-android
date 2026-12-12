package com.polyphemus.feature.twin

/** The intro's direction of the twin: written by the UI thread, read once per frame by GL. */
class TwinStage internal constructor() {
    /** 0: nothing drawn; 1: the whole body. Between, a wire front leads a fill front upward. */
    @Volatile var build = 0f

    /** Height looked at, as a share of stature up from the floor. */
    @Volatile var focus = 0.5f
    @Volatile var zoom = 1f
    @Volatile var yaw = 0f
    @Volatile var pitch = 0.12f

    /** Gains on the heart and the vessels; 1 is the panel's own. */
    @Volatile var heart = 0f
    @Volatile var vessels = 0f

    /** 0..1: the nerves, and the head thinned to show the brain. */
    @Volatile var nerves = 0f
    @Volatile var brain = 0f

    /** A bright band across the skin at this share of stature; below 0, none. */
    @Volatile var sweep = -1f

    /** Each change sends one wave out through the body from the heart. */
    @Volatile var pulses = 0

    /** A height on the body's axis the overlay anchors to, as a share of stature. */
    @Volatile var probe = 0.5f

    /** NDC x, y of the floor point, the crown and [probe]; valid once [marked]. */
    val marks = FloatArray(6)
    @Volatile var marked = false
}
