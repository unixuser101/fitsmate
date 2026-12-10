package app.fitsmate.core

import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResultGradeTest {
    /** A 400x300 picture: a grey sky with a little grain, and a soft nebula of colour [neb] in the middle. */
    private fun picture(sky: FloatArray, neb: FloatArray, peak: Float): List<FloatArray> {
        val w = 400; val h = 300; val rnd = Random(1)
        return List(3) { c -> FloatArray(w * h) { i ->
            val x = i % w - w / 2; val y = i / w - h / 2
            val blob = peak * exp(-(x * x + y * y) / (2.0 * 60 * 60)).toFloat()
            (sky[c] + blob * neb[c] + (rnd.nextFloat() - 0.5f) * 0.004f).coerceIn(0f, 1f)
        } }
    }

    @Test
    fun aNeutralSkyAndAColouredNebulaIsGood() {
        val g = ResultGrade.grade(picture(floatArrayOf(0.05f, 0.05f, 0.05f), floatArrayOf(0.9f, 0.45f, 0.4f), 0.7f), 400, 300)
        assertEquals(ResultGrade.Level.GOOD, g.level, g.summary())
    }

    @Test
    fun aRedSkyAndAllRedNebulaIsPoor() {
        val g = ResultGrade.grade(picture(floatArrayOf(0.07f, 0.02f, 0.02f), floatArrayOf(1f, 0.08f, 0.05f), 0.7f), 400, 300)
        assertEquals(ResultGrade.Level.POOR, g.level, g.summary())
        assertTrue(g.issues.any { it.key == "cast" }, g.summary())
        assertTrue(g.issues.any { it.key == "colour" }, g.summary())
    }

    @Test
    fun aWhiteCoreIsFlagged() {
        val g = ResultGrade.grade(picture(floatArrayOf(0.05f, 0.05f, 0.05f), floatArrayOf(1f, 0.95f, 0.9f), 1.6f), 400, 300)
        assertTrue(g.issues.any { it.key == "core" }, g.summary())
    }

    @Test
    fun aWashedOutSkyIsFlagged() {
        val g = ResultGrade.grade(picture(floatArrayOf(0.33f, 0.33f, 0.33f), floatArrayOf(0.5f, 0.3f, 0.3f), 0.5f), 400, 300)
        assertTrue(g.issues.any { it.key == "sky" && it.level == ResultGrade.Level.POOR }, g.summary())
    }
}
