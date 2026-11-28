package malkkeum.domain.training;

import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Text;

/**
 * Partner onboarding training: a module is complete when every checklist item is ticked and its quiz is passed. A
 * partner receives jobs only after every required module is complete. rust: training.rs
 */
public final class Training {
    /** Minimum quiz score (percent) to pass a module. */
    public static final long PASS_PERCENT = 80;

    private Training() {}

    /** {@code correct}: zero-based index of the correct option. Both u8. */
    public record QuizQuestion(int correct, int optionCount) {
        public QuizQuestion {
            Text.u8("correct", correct);
            Text.u8("option_count", optionCount);
        }
    }

    /** {@code correct} and {@code total} are u32. */
    public record QuizResult(long correct, long total, boolean passed) {}

    /**
     * Grades one attempt. {@code answers.get(i)} (u8) is the chosen option for {@code questions.get(i)}. An empty quiz
     * passes trivially; malformed answers are rejected, not counted as wrong.
     */
    public static QuizResult gradeQuiz(List<QuizQuestion> questions, List<Integer> answers) {
        if (answers.size() != questions.size()) throw DomainError.outOfRange("quiz_answers");
        long correct = 0;
        for (int i = 0; i < questions.size(); i++) {
            QuizQuestion q = questions.get(i);
            int a = answers.get(i);
            if (q.optionCount() == 0 || a < 0 || a >= q.optionCount()) throw DomainError.outOfRange("quiz_answer");
            if (a == q.correct()) correct++;
        }
        long total = questions.size();
        return new QuizResult(correct, total, correct * 100 >= total * PASS_PERCENT);
    }

    /** A module is complete when all checklist items are ticked and the quiz is passed. */
    public static boolean moduleComplete(long checklistTotal, long checklistTicked, boolean quizPassed) {
        return checklistTicked >= checklistTotal && quizPassed;
    }

    /** Job offers require every required module to be complete. */
    public static void checkCanReceiveJobs(List<Boolean> requiredModulesComplete) {
        if (!requiredModulesComplete.stream().allMatch(Boolean::booleanValue)) throw DomainError.trainingIncomplete();
    }
}
