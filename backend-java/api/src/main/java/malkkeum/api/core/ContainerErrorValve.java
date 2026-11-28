package malkkeum.api.core;

import jakarta.servlet.ServletException;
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
 * <p>
 * It also stops Tomcat draining the unread rest of a refused request's body (a 401 before the body, 408, 413, 429):
 * the drain runs on the request thread at the client's pace, so a trickled body would hold the thread long after the
 * answer. The connection closes cleanly after the answer instead (hyper does not drain either).
 */
public final class ContainerErrorValve extends ErrorReportValve {
    private static final Logger LOG = LoggerFactory.getLogger(ContainerErrorValve.class);
    /** Request attribute: this error answer has an empty body on purpose (an Idempotency-Key answer that is not stored). */
    public static final String KEEP_EMPTY_BODY = ContainerErrorValve.class.getName() + ".keepEmpty";

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        try {
            super.invoke(request, response);
        } finally {
            if (response.getStatus() >= 400 && !bodyRead(request)) {
                // The connection closes after this answer: say so while headers can still be sent, as hyper does, so a
                // client never sends its next request on it.
                if (!response.isCommitted()) response.setHeader("Connection", "close");
                request.getCoyoteRequest().action(ActionCode.DISABLE_SWALLOW_INPUT, null);
            }
        }
    }

    /**
     * True when the request body is read to its end. A short body that has already arrived (a 405 to POST /health with
     * {@code {}}) is read here without waiting, so the connection stays usable as on Rust: closing it after such an answer
     * made a pooled client's next request on it fail with no bytes. Only a body still on its way is left unread.
     */
    private static boolean bodyRead(Request request) {
        AtomicBoolean read = new AtomicBoolean(true);
        request.getCoyoteRequest().action(ActionCode.REQUEST_BODY_FULLY_READ, read);
        if (read.get()) return true;
        long remaining = request.getContentLengthLong() - request.getCoyoteRequest().getBytesRead();
        if (remaining <= 0) return false; // chunked or unknown length: not drained
        try {
            var in = request.getInputStream();
            if (in.available() < remaining) return false;
            in.skipNBytes(remaining);
        } catch (IOException | IllegalStateException e) {
            return false; // the app took the reader, or the client went away
        }
        request.getCoyoteRequest().action(ActionCode.REQUEST_BODY_FULLY_READ, read);
        return read.get();
    }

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
            if (!bodyRead(request)) response.setHeader("Connection", "close"); // before finishResponse sends the headers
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
