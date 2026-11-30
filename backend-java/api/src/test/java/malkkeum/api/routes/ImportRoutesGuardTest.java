package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import malkkeum.api.core.ApiError;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * Every import route asks for the developer (guard.developer(): owner flag + single-use step-up) before anything else:
 * an admin who is not the developer, or the developer without a fresh step-up, gets 403 and nothing is read or written.
 */
class ImportRoutesGuardTest {
    /** The guard as it answers an admin without developer + step-up: developer() refuses; no weaker check is stubbed. */
    private static final Guard NOT_DEVELOPER = new Guard(null, null, null) {
        @Override
        public Auth.Caller developer(HttpServletRequest req) { throw ApiError.stepUpRequired(); }
    };

    @Test
    void everyImportRouteRefusesAnyoneButTheSteppedUpDeveloper() throws Exception {
        ImportRoutes routes = new ImportRoutes(null, null, NOT_DEVELOPER, null);
        List<Method> handlers = Arrays.stream(ImportRoutes.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class)).toList();
        assertEquals(7, handlers.size(), "a new import route must be added to this test's count");
        for (Method m : handlers) {
            Object[] args = new Object[m.getParameterCount()];
            for (int i = 1; i < args.length; i++) args[i] = "00000000-0000-4000-8000-000000000001";
            InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> m.invoke(routes, args), m.getName());
            ApiError err = assertInstanceOf(ApiError.class, e.getCause(), m.getName());
            assertEquals(403, err.status(), m.getName());
        }
    }
}
