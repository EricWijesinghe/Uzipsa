package malkkeum.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.logging.LoggingApplicationListener;
import org.springframework.boot.support.EnvironmentPostProcessorApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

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

    /** Empty primary source for the precedence check. */
    static final class Empty { }

    @Test
    void bindAddrBeatsServerPortAndAddressFromAnyOtherSource() {
        System.setProperty("server.port", "18093");
        System.setProperty("server.address", "0.0.0.0");
        System.setProperty("spring.application.json", "{\"server.port\":18094,\"logging.level.root\":\"trace\"}");
        try {
            SpringApplication app = new SpringApplication(Empty.class);
            app.setWebApplicationType(WebApplicationType.NONE);
            app.addListeners(new Main.FirstProperties(Map.of("server.port", 18083, "server.address", "127.0.0.1", "logging.level.root", "warn")));
            try (ConfigurableApplicationContext ctx = app.run()) {
                assertEquals("18083", ctx.getEnvironment().getProperty("server.port"));
                assertEquals("127.0.0.1", ctx.getEnvironment().getProperty("server.address"));
                assertEquals("warn", ctx.getEnvironment().getProperty("logging.level.root"));
            }
        } finally {
            System.clearProperty("server.port");
            System.clearProperty("server.address");
            System.clearProperty("spring.application.json");
        }
    }

    @Test
    void firstPropertiesLandAfterThePostProcessorsAndBeforeLogging() {
        int order = new Main.FirstProperties(Map.of()).getOrder();
        assertTrue(order > EnvironmentPostProcessorApplicationListener.DEFAULT_ORDER);
        assertTrue(order < LoggingApplicationListener.DEFAULT_ORDER);
    }
}
