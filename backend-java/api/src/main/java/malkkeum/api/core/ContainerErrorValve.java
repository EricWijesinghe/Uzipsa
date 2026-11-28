package malkkeum.api.core;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;
import org.apache.coyote.ActionCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tomcat's host error page, replaced: requests the container rejects before any filter runs (undecodable
 * percent-encoding, a malformed request line, oversized headers) get the framework envelope and an
 * {@code x-request-id}, as every Rust response does, instead of an HTML page. Responses the app wrote pass untouched.
 */
public final class ContainerErrorValve extends ErrorReportValve {
    private static final Logger LOG = LoggerFactory.getLogger(ContainerErrorValve.class);
    /** Request attribute: this error answer has an empty body on purpose (an Idempotency-Key answer that is not stored). */
    public static final String KEEP_EMPTY_BODY = ContainerErrorValve.class.getName() + ".keepEmpty";

    @Override
    protected void report(Request request, Response response, Throwable throwable) {
        int status = response.getStatus();
        if (status < 400 || response.getContentWritten() > 0 || Boolean.TRUE.equals(request.getAttribute(KEEP_EMPTY_BODY))) return;
        AtomicBoolean ioAllowed = new AtomicBoolean(false);
        response.getCoyoteResponse().action(ActionCode.IS_IO_ALLOWED, ioAllowed);
        if (!ioAllowed.get()) return;
        String body = new String(SerdeJson.bytes(Map.of("error", Map.of("code", ErrorEnvelope.frameworkCode(status)))),
                StandardCharsets.UTF_8);
        try {
            if (response.getHeader(RequestId.HEADER) == null) {
                response.setHeader(RequestId.HEADER, RequestId.accept(request.getHeader(RequestId.HEADER)));
            }
            response.setContentType("application/json");
            response.setContentLength(body.length());
            Writer w = response.getReporter();
            if (w == null) return;
            w.write(body);
            response.finishResponse();
        } catch (IOException | IllegalStateException e) {
            LOG.debug("container error response not sent", e); // client gone or response already started
        }
    }
}
