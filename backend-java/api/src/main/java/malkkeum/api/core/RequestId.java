package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Every request carries an {@code x-request-id}: a sane incoming value is kept, anything else is replaced by a
 * UUIDv7. Echoed on the response and returned in ApiError bodies. rust: telemetry.rs::request_id (outermost layer).
 */
public final class RequestId extends OncePerRequestFilter {
    public static final String HEADER = "x-request-id";
    private static final int MAX_INCOMING_ID = 128;
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static long lastMillis;
    private static long counter;

    /** The id of the request being handled on this thread, or null outside a request. */
    public static String current() { return CURRENT.get(); }

    static String accept(String incoming) {
        if (incoming != null && !incoming.isEmpty() && incoming.length() <= MAX_INCOMING_ID
                && incoming.chars().allMatch(c -> (c < 128 && Character.isLetterOrDigit(c)) || c == '-' || c == '_' || c == '.' || c == ':')) {
            return incoming;
        }
        return uuidV7().toString();
    }

    /** RFC 9562 UUIDv7: 48-bit ms timestamp, 12-bit counter in rand_a (monotonic within a ms, like uuid's now_v7). */
    public static synchronized UUID uuidV7() {
        long now = System.currentTimeMillis();
        if (now > lastMillis) {
            lastMillis = now;
            counter = RANDOM.nextInt(1 << 11);
        } else if (++counter > 0xFFF) {
            lastMillis++; // counter exhausted: borrow the next millisecond, keeping order
            counter = 0;
        }
        long msb = (lastMillis << 16) | 0x7000L | counter;
        long lsb = (RANDOM.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String id = accept(req.getHeader(HEADER));
        CURRENT.set(id);
        MDC.put("request_id", id);
        res.setHeader(HEADER, id);
        try {
            chain.doFilter(req, res);
        } finally {
            CURRENT.remove();
            MDC.remove("request_id");
        }
    }
}
