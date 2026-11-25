package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** rust: owner.rs tests, plus the owner-code part of vectors/auth.json. */
class OwnerCodesTest {
    @Test
    void codesAreGroupedAndTheHashIgnoresForm() {
        JsonNode auth = Vectors.load("auth");
        for (JsonNode v : Vectors.list(auth.get("owner_codes"))) assertEquals(Vectors.str(v, "hash"), Owner.codeHash(Vectors.str(v, "code")));
        for (JsonNode v : Vectors.list(auth.get("code_normalize"))) {
            assertEquals(Vectors.str(v, "normalized"), Owner.normalizeCode(Vectors.str(v, "input")));
            assertEquals(Vectors.str(v, "hash"), Owner.codeHash(Vectors.str(v, "input")));
        }
        String code = Owner.newCode();
        assertEquals(19, code.length(), code);
        assertTrue(code.matches("[A-Z2-7]{4}(-[A-Z2-7]{4}){3}"), code);
        assertEquals(Owner.codeHash(code.toLowerCase()), Owner.codeHash(code.replace('-', ' ')));
        assertNotEquals(Owner.newCode(), Owner.newCode());
    }

    @Test
    void resetCodeLivesOneHour() { assertEquals(60, Owner.RESET_CODE_TTL_MIN); }

    @Test
    void phoneIsMaskedToFirstThreeAndLastFour() {
        for (JsonNode v : Vectors.list(Vectors.load("auth").get("mask_phone"))) assertEquals(Vectors.str(v, "result"), Owner.maskPhone(Vectors.str(v, "input")));
        assertEquals("010-****-5678", Owner.maskPhone("01012345678"));
        assertEquals("***", Owner.maskPhone("0101"));
    }
}
