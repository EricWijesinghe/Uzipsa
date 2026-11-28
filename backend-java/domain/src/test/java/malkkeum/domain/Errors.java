package malkkeum.domain;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.function.Executable;

/** {@code Err(e)} assertions: the error a call throws, compared by value. */
public final class Errors {
    private Errors() {}

    public static DomainError err(Executable call) { return assertThrows(DomainError.class, call); }

    public static CodeError codeErr(Executable call) { return assertThrows(CodeError.class, call); }
}
