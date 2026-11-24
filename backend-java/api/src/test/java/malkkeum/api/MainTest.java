package malkkeum.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.Test;

class MainTest {
    @Test
    void fatalErrorsAreOneLineWithTheirCauses() {
        Exception e = new IllegalStateException("web server failed to start",
                new UncheckedIOException("bind failed", new IOException("Address already in use\nport 8080")));
        assertEquals("web server failed to start: bind failed: Address already in use port 8080", Main.oneLine(e));
    }

    @Test
    void repeatedCauseTextAndMissingMessagesStayReadable() {
        IOException cause = new IOException("connection refused");
        assertEquals("connection refused", Main.oneLine(new RuntimeException(cause.getMessage(), cause)));
        assertEquals("NullPointerException", Main.oneLine(new NullPointerException()));
    }
}
