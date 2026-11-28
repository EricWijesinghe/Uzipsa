package malkkeum.domain.training;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.training.Training.QuizQuestion;
import malkkeum.domain.training.Training.QuizResult;
import org.junit.jupiter.api.Test;

class TrainingTest {
    private static QuizQuestion q(int correct) { return new QuizQuestion(correct, 4); }

    @Test
    void gradesCorrectAnswers() {
        List<QuizQuestion> qs = List.of(q(0), q(2), q(1), q(3), q(0));
        assertEquals(new QuizResult(5, 5, true), Training.gradeQuiz(qs, List.of(0, 2, 1, 3, 0)));
    }

    @Test
    void eightyPercentPassesAndBelowFails() {
        List<QuizQuestion> qs = List.of(q(0), q(0), q(0), q(0), q(0));
        assertTrue(Training.gradeQuiz(qs, List.of(0, 0, 0, 0, 1)).passed(), "4/5 = 80% passes");
        assertFalse(Training.gradeQuiz(qs, List.of(0, 0, 0, 1, 1)).passed(), "3/5 = 60% fails");
    }

    @Test
    void lengthMismatchAndOutOfRangeAnswersAreErrors() {
        List<QuizQuestion> qs = List.of(q(0), q(0));
        assertEquals(DomainError.outOfRange("quiz_answers"), err(() -> Training.gradeQuiz(qs, List.of(0))));
        assertEquals(DomainError.outOfRange("quiz_answer"), err(() -> Training.gradeQuiz(qs, List.of(0, 4))));
        err(() -> Training.gradeQuiz(List.of(new QuizQuestion(0, 0)), List.of(0)));
    }

    @Test
    void emptyQuizPasses() {
        assertTrue(Training.gradeQuiz(List.of(), List.of()).passed());
    }

    @Test
    void moduleNeedsFullChecklistAndPassingQuiz() {
        assertTrue(Training.moduleComplete(3, 3, true));
        assertFalse(Training.moduleComplete(3, 2, true));
        assertFalse(Training.moduleComplete(3, 3, false));
    }

    @Test
    void jobsBlockedUntilAllRequiredModulesComplete() {
        assertDoesNotThrow(() -> Training.checkCanReceiveJobs(List.of(true, true)));
        assertEquals(DomainError.trainingIncomplete(), err(() -> Training.checkCanReceiveJobs(List.of(true, false))));
        assertDoesNotThrow(() -> Training.checkCanReceiveJobs(List.of()), "no required modules configured");
    }
}
