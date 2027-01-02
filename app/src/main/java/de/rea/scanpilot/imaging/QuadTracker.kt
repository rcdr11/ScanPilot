package de.rea.scanpilot.imaging

/**
 * Beruhigt den Rahmen im Kamerabild. Die Erkennung schwankt von Bild zu Bild um ein paar Pixel, bei gewölbten
 * Buchkanten auch mehr. Der gezeigte Rahmen bleibt deshalb liegen, bis sich das Blatt wirklich bewegt, und folgt dann weich.
 */
class QuadTracker {
    enum class State { LOST, JUMPED, MOVING, STEADY }

    /** Der gezeigte Rahmen. */
    var shown: Quad? = null
        private set
    private val recent = ArrayDeque<Quad>()
    private var missed = 0
    private var far = 0
    private var candidate: Quad? = null
    private var following = false

    /** Vergisst den Rahmen, etwa wenn das Handy gedreht wurde und die alten Punkte woanders lägen. */
    fun reset() {
        shown = null
        recent.clear()
        missed = 0
        far = 0
        candidate = null
        following = false
    }

    fun update(found: Quad?): State {
        val current = shown
        if (found == null) {
            // Einzelne Aussetzer überbrücken, sonst blinkt der Rahmen.
            if (++missed < PATIENCE && current != null) return if (following) State.MOVING else State.STEADY
            shown = null
            following = false
            recent.clear()
            far = 0
            return State.LOST
        }
        missed = 0
        if (current == null) {
            recent.clear()
            recent += found
            shown = found
            following = true
            return State.MOVING
        }
        if (found.maxDistance(current) > JUMP) {
            // Ausreißer sind Fehler der Erkennung. Erst wenn mehrere nacheinander zueinander passen, liegt da ein neues Blatt.
            far = if (candidate?.let { found.maxDistance(it) < JUMP } == true) far + 1 else 1
            candidate = found
            if (far < (if (following) CONFIRM_MOVING else CONFIRM)) return if (following) State.MOVING else State.STEADY
            far = 0
            recent.clear()
            recent += found
            shown = found
            following = true
            return State.JUMPED
        }
        far = 0
        recent += found
        if (recent.size > WINDOW) recent.removeFirst()
        val calm = median(WINDOW)
        val distance = calm.maxDistance(current)
        if (distance > START) following = true else if (distance < STOP) following = false
        // In Bewegung hinkt der ruhige Mittelwert hinterher; dann zählen nur die letzten Bilder.
        val target = median(QUICK).takeIf { following && it.maxDistance(calm) > START } ?: calm
        val share = if (following) FOLLOW else CREEP
        fun toward(a: Pt, b: Pt) = Pt(a.x + (b.x - a.x) * share, a.y + (b.y - a.y) * share)
        shown = Quad(
            toward(current.tl, target.tl), toward(current.tr, target.tr), toward(current.br, target.br), toward(current.bl, target.bl),
        )
        return if (following) State.MOVING else State.STEADY
    }

    private fun median(frames: Int): Quad {
        val last = recent.takeLast(frames)
        fun of(pick: (Quad) -> Pt) = Pt(middle(last.map { pick(it).x }), middle(last.map { pick(it).y }))
        return Quad(of { it.tl }, of { it.tr }, of { it.br }, of { it.bl })
    }

    private fun middle(values: List<Float>) = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    private companion object {
        const val WINDOW = 9
        const val QUICK = 3
        const val PATIENCE = 4
        const val CONFIRM = 6
        const val CONFIRM_MOVING = 3
        const val JUMP = 0.08f
        /** Ab dieser Abweichung folgt der Rahmen, bis er auf [STOP] herangekommen ist. */
        const val START = 0.022f
        const val STOP = 0.01f
        const val FOLLOW = 0.4f
        /** Im Ruhezustand gleicht er kleine Abweichungen unmerklich langsam aus. */
        const val CREEP = 0.04f
    }
}
