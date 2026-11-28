package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SqlTest {
    @Test
    void placeholdersBecomeQuestionMarksOutsideLiteralsAndComments() {
        Sql.Rewritten r = Sql.rewrite("SELECT $1, '$2 it''s', \"$3\", $$ $4 $$, $tag$ $5 $tag$ -- $6\n /* $7 /* $8 */ */ $2, $1, a$1");
        assertEquals("SELECT ?, '$2 it''s', \"$3\", $$ $4 $$, $tag$ $5 $tag$ -- $6\n /* $7 /* $8 */ */ ?, ?, a$1", r.jdbc());
        assertArrayEquals(new int[] {1, 2, 1}, r.order());
    }

    @Test
    void repeatedAndMultiDigitParametersBindAgain() {
        Sql.Rewritten r = Sql.rewrite("make_interval(secs => $2 + $3) WHERE key = $1 OR k = $12 OR x = $2::text");
        assertEquals("make_interval(secs => ? + ?) WHERE key = ? OR k = ? OR x = ?::text", r.jdbc());
        assertArrayEquals(new int[] {2, 3, 1, 12, 2}, r.order());
        assertEquals("a::int, $ b", Sql.rewrite("a::int, $ b").jdbc());
    }
}
