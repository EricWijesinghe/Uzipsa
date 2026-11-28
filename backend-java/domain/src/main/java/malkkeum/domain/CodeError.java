package malkkeum.domain;

/** A rule failure Rust reports as a bare static string code (e.g. "invalid_policy"). Equal when the codes are equal. */
public final class CodeError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public CodeError(String code) { super(code, null, false, false); }

    public String code() { return getMessage(); }

    @Override
    public boolean equals(Object o) { return o instanceof CodeError e && e.code().equals(code()); }

    @Override
    public int hashCode() { return code().hashCode(); }
}
