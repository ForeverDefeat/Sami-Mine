package dev.studios.samimine.domain.evaluation

import dev.studios.samimine.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class TrialInstrumentsTest {
    @Test fun defaultFormsKeepTheirScientificIdentityAndAreNeverApproved() {
        TrialInstruments.validate(TrialInstruments.definitions)
        val kss = TrialInstruments.definitions.first { it.id == InstrumentId.KSS }
        val chalder = TrialInstruments.definitions.first { it.id == InstrumentId.CHALDER }
        assertEquals((1..9).toList(), kss.questions.single().options.map { it.ordinal })
        assertEquals(14, chalder.questions.size)
        assertEquals("es-ES", chalder.language)
        assertEquals("ORDINAL_ONLY", chalder.scoringMethod)
        assertTrue(chalder.recallPeriod.contains("15"))
        assertTrue(chalder.sourceReference.contains("CC BY-SA 4.0"))
        TrialInstruments.definitions.forEach {
            assertTrue(it.available); assertFalse(it.authorized)
            assertNull(it.approvalReference); assertNull(it.permissionReference)
            assertFalse(it.copy(trial = false).available)
            assertFalse(it.copy(authorized = true).available)
        }
    }

    @Test fun editingRejectsAmbiguousScoringAndUnboundedOrDuplicateItems() {
        val original = TrialInstruments.definitions
        val c = original.last()
        fun invalid(value: InstrumentDefinition) = assertTrue(runCatching { TrialInstruments.validate(listOf(original.first(), value)) }.isFailure)
        invalid(c.copy(questions = emptyList()))
        invalid(c.copy(questions = c.questions + c.questions.first()))
        invalid(c.copy(questions = c.questions + List(31) { c.questions.first().copy(id = "q$it") }))
        invalid(c.copy(scoringMethod = "AUTHORIZED_ORDINAL_SUM"))
        invalid(c.copy(instructions = ""))
        invalid(c.copy(questions = listOf(c.questions.first().copy(options = listOf(AnswerOption("a", "a", 1), AnswerOption("b", "b", 1))))))
    }

    @Test fun revisionChangesDoNotChangeBatteryProtocolSlotOrPreviousSnapshot() {
        val original = TrialInstruments.definitions
        val revised = original.map { it.copy(version = "trial-${it.id.name.lowercase()}-r1", instructions = "Revised instructions") }
        TrialInstruments.validate(revised)
        val brief = BatteryDefinition.brief("mine", original)
        brief.validate(revised)
        val run = GuidedBatteryRun("r", "a", Shift.DAY, 1, brief, instrumentSnapshots = original)
        assertEquals("trial-kss-r0", run.instrumentSnapshots!!.first().version)
        assertNotEquals(revised.first().instructions, run.instrumentSnapshots!!.first().instructions)
    }
}
