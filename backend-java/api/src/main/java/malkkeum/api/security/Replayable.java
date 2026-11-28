package malkkeum.api.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a POST handler whose calls honour {@code Idempotency-Key} (rust: idempotency::replayable on that route). */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Replayable {
    /**
     * The router nest the route sits in: "/v1", or "/v1/admin", "/v1/partner", "/v1/member" for routes in those nests.
     * axum strips nest prefixes before the replay layer runs, so Rust scopes keys by the path below the nest
     * (POST /v1/admin/host/jobs is "/host/jobs"); Java must store the same scope.
     */
    String nest();
}
