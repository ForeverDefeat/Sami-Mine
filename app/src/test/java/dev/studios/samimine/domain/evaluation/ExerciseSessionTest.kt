package dev.studios.samimine.domain.evaluation

import dev.studios.samimine.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class ExerciseSessionTest {
    private var time = 0L
    private fun session(index: Int = 0) = ExerciseSession(WellbeingExercises.all[index]) { time }

    @Test fun visualClockFreezesResumesAndResetsAtStepBoundaries() {
        time = 0
        val session = session(1)
        session.startOrResume()
        time = 1200
        assertEquals(1200L, session.visualElapsedMillis)
        session.pause()
        time = 9000
        assertEquals(1200L, session.visualElapsedMillis)
        session.startOrResume()
        time += 800
        assertEquals(2000L, session.visualElapsedMillis)
        time += 28000
        session.tick()
        assertEquals(7000L, session.visualElapsedMillis)
        time += 1000
        session.skipStep()
        assertEquals(0L, session.visualElapsedMillis)
        assertEquals(ExerciseVisual.ARMS_TENSE, session.step.visual)
    }

    @Test fun everyGuideCompletesExactlyOnceWithinThreeActiveMinutes() {
        WellbeingExercises.all.forEach { exercise ->
            assertTrue("Cada guía debe durar como máximo 3 minutos", exercise.durationSeconds <= 180)
            time = 0
            val session = ExerciseSession(exercise) { time }
            assertEquals(ExerciseSessionStatus.PREPARED, session.status)
            session.startOrResume()
            time = (exercise.durationSeconds * 1_000L) - 1
            session.tick()
            assertEquals(ExerciseSessionStatus.ACTIVE, session.status)
            assertEquals(1, session.remainingSeconds)
            time++
            session.tick()
            assertEquals(ExerciseSessionStatus.FINISHED, session.status)
            assertEquals(0, session.totalRemainingSeconds)
            session.tick()
            session.startOrResume()
            session.skipStep()
            assertEquals(ExerciseSessionStatus.FINISHED, session.status)
            assertEquals(1f, session.progress)
        }
    }

    @Test fun pausingAccountsForPartialStepAndNeverConsumesBackgroundTime() {
        val session = session()
        time = 0
        session.startOrResume()
        time = 12_500
        session.pause()
        assertEquals(8, session.remainingSeconds)
        time = 500_000
        session.tick()
        assertEquals(8, session.remainingSeconds)
        session.startOrResume()
        time += 17_500
        session.tick()
        assertEquals(1, session.stepIndex)
        assertEquals(25, session.remainingSeconds)
    }

    @Test fun repeatedStartDoesNotResetActiveClockAndLateTickCrossesSteps() {
        val session = session()
        session.startOrResume()
        time = 10_000
        session.startOrResume()
        time = 100_000
        session.tick()
        assertEquals(2, session.stepIndex)
        assertEquals(5, session.remainingSeconds)
        assertEquals(80, session.totalRemainingSeconds)
    }

    @Test fun skipOnlyAppliesToMuscleStepsAndKeepsPauseState() {
        val session = session(1)
        time = 0
        session.skipStep()
        assertEquals(0, session.stepIndex)
        session.startOrResume()
        session.skipStep()
        assertEquals(0, session.stepIndex)
        time = 30_000
        session.tick()
        assertTrue(session.step.canSkip)
        session.pause()
        session.skipStep()
        assertEquals(3, session.stepIndex)
        assertEquals(3, session.remainingSeconds)
        assertEquals(ExerciseSessionStatus.PAUSED, session.status)
        time += 100_000
        session.tick()
        assertEquals(3, session.remainingSeconds)
    }

    @Test fun stoppedControllerCannotRestartAndNewControllerHasNoHistory() {
        val old = session()
        old.startOrResume()
        old.finish()
        old.finish()
        old.startOrResume()
        assertEquals(ExerciseSessionStatus.FINISHED, old.status)
        assertEquals(ExerciseSessionStatus.PREPARED, session().status)
        assertEquals(180, session().totalRemainingSeconds)
    }
}
