package malkkeum.api;

import com.zaxxer.hikari.HikariDataSource;
import malkkeum.api.core.BodyLimit;
import malkkeum.api.core.CharsetSpacing;
import malkkeum.api.core.Config;
import malkkeum.api.core.ContainerErrorValve;
import malkkeum.api.core.Cors;
import malkkeum.api.core.Db;
import malkkeum.api.core.ErrorEnvelope;
import malkkeum.api.core.LiteralSemicolons;
import malkkeum.api.core.MethodGuard;
import malkkeum.api.core.RawPathMapping;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RouteTable;
import malkkeum.api.core.SignJson;
import malkkeum.api.routes.ConfigEnforce;
import malkkeum.api.security.Idempotency;
import malkkeum.api.security.RateLimitFilter;
import org.apache.catalina.core.StandardHost;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.boot.tomcat.TomcatContextCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Spring wiring. Config and the migrations are loaded by {@link Main} before Spring starts and handed in as beans.
 * Filter order mirrors the layer stack in rust: routes/mod.rs::router, outermost first.
 */
@SpringBootApplication
public class App {
    private static final int ORDER_LITERAL_SEMICOLONS = 0;
    private static final int ORDER_CHARSET_SPACING = 0;
    private static final int ORDER_REQUEST_ID = 1;
    private static final int ORDER_ERROR_ENVELOPE = 2;
    private static final int ORDER_METRICS = 4;
    private static final int ORDER_COUNT_5XX = 5;
    private static final int ORDER_EDGE = 6;
    private static final int ORDER_RATE_LIMIT = 7;
    private static final int ORDER_SIGN_JSON = 8;
    private static final int ORDER_CORS = 9;
    private static final int ORDER_BODY_LIMIT = 11;
    private static final int ORDER_CONFIG_ENFORCE = 12;
    private static final int ORDER_METHOD_GUARD = 13;
    private static final int ORDER_IDEMPOTENCY = 14;
    /** Every character Tomcat can be told to allow; httparse accepts all visible ASCII in the request target. */
    private static final String RELAXED_CHARS = "\"<>[\\]^`{|}";

    @Bean(destroyMethod = "close")
    HikariDataSource dataSource(Config cfg) {
        return Db.pool(Db.target(cfg.databaseUrl(), cfg.db()), cfg.db());
    }

    /** Login, OTP, step-up and owner lockout counters (Postgres, shared by every replica). */
    @Bean
    malkkeum.api.security.Lockout lockout(JdbcClient db) { return new malkkeum.api.security.Lockout(db); }

    @Bean
    FilterRegistrationBean<LiteralSemicolons> literalSemicolonsFilter() { return filter(new LiteralSemicolons(), ORDER_LITERAL_SEMICOLONS); }

    /** Content types keep axum's `; charset=` spelling (CharsetSpacing: the valve exposes Tomcat's response to the filter). */
    @Bean
    FilterRegistrationBean<CharsetSpacing> charsetSpacingFilter() { return filter(new CharsetSpacing(), ORDER_CHARSET_SPACING); }

    @Bean
    TomcatContextCustomizer exposeCoyoteResponse() { return context -> context.getPipeline().addValve(new CharsetSpacing.Expose()); }

    /** The JSR-356 container /v1/ws upgrades into (realtime.WsRoutes); embedded Tomcat does not scan for it. */
    @Bean
    TomcatContextCustomizer websocketContainer() { return context -> context.addApplicationListener(org.apache.tomcat.websocket.server.WsContextListener.class.getName()); }

    @Bean
    FilterRegistrationBean<RequestId> requestIdFilter() { return filter(new RequestId(), ORDER_REQUEST_ID); }

    @Bean
    FilterRegistrationBean<ErrorEnvelope> errorEnvelopeFilter() { return filter(new ErrorEnvelope(), ORDER_ERROR_ENVELOPE); }

    /**
     * Requests hyper accepts reach the router instead of a Tomcat 400: TRACE (MethodGuard answers it like axum, never
     * with an echo), encoded slashes and backslashes kept as data, every printable path/query character. The head
     * size is server.max-http-request-header-size (application.properties).
     */
    @Bean
    TomcatConnectorCustomizer acceptWhatHyperAccepts() {
        return connector -> {
            connector.setAllowTrace(true);
            connector.setEncodedSolidusHandling(EncodedSolidusHandling.PASS_THROUGH.getValue());
            connector.setEncodedReverseSolidusHandling(EncodedSolidusHandling.PASS_THROUGH.getValue());
            connector.setAllowBackslash(true); // only Tomcat's own mapping sees `/`; Spring routes on the raw URI
            connector.setProperty("relaxedPathChars", RELAXED_CHARS);
            connector.setProperty("relaxedQueryChars", RELAXED_CHARS);
        };
    }

    /** What the container itself rejects is answered with the JSON envelope, not Tomcat's HTML error page. */
    @Bean
    TomcatContextCustomizer containerErrorsAsEnvelope() {
        return context -> ((StandardHost) context.getParent()).setErrorReportValveClass(ContainerErrorValve.class.getName());
    }

    @Bean
    FilterRegistrationBean<BodyLimit> bodyLimitFilter(ObjectProvider<RouteTable> routes) {
        return filter(new BodyLimit(BodyLimit.MAX_BYTES, routes::getObject), ORDER_BODY_LIMIT);
    }

    /** Literal path segments match raw, as in matchit (RawPathMapping). */
    @Bean
    WebMvcRegistrations rawPathRouting() {
        return new WebMvcRegistrations() {
            @Override public RequestMappingHandlerMapping getRequestMappingHandlerMapping() { return new RawPathMapping(); }
        };
    }

    @Bean
    RouteTable routeTable(@Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping) { return new RouteTable(mapping); }

    @Bean
    FilterRegistrationBean<Cors> corsFilter(Config cfg, ObjectProvider<RouteTable> routes) {
        return filter(new Cors(cfg.allowedOrigins(), routes::getObject), ORDER_CORS);
    }

    @Bean
    FilterRegistrationBean<ConfigEnforce> configEnforceFilter(JdbcClient db, Config cfg) {
        return filter(new ConfigEnforce(db, cfg), ORDER_CONFIG_ENFORCE);
    }

    /** /metrics request counts and latency by route template (rust: metrics::track, inside the error envelope). */
    @Bean
    FilterRegistrationBean<malkkeum.api.ops.Metrics.Track> metricsTrackFilter(ObjectProvider<RouteTable> routes) {
        return filter(new malkkeum.api.ops.Metrics.Track(routes::getObject), ORDER_METRICS);
    }

    /** The status page's hourly 5xx count (rust: ops::count_5xx, inside the error envelope). */
    @Bean
    FilterRegistrationBean<malkkeum.api.ops.Count5xx> count5xxFilter(JdbcClient db) { return filter(new malkkeum.api.ops.Count5xx(db), ORDER_COUNT_5XX); }

    /** WORK_HOST and EDGE_SPLIT (security.Edge); both unset on an install that has not split its hosts. */
    @Bean
    malkkeum.api.security.Edge edge() { return malkkeum.api.security.Edge.from(System::getenv); }

    /** Before the rate limit, so a path closed on the public site costs no bucket. */
    @Bean
    FilterRegistrationBean<malkkeum.api.security.EdgeFilter> edgeFilter(malkkeum.api.security.Edge edge, Config cfg) {
        return filter(new malkkeum.api.security.EdgeFilter(edge, malkkeum.api.security.Auth.jwtKeys(cfg)), ORDER_EDGE);
    }

    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilter(Config cfg, JdbcClient db) { return filter(new RateLimitFilter(cfg, db), ORDER_RATE_LIMIT); }

    @Bean
    FilterRegistrationBean<SignJson> signJsonFilter(Config cfg) { return filter(new SignJson(cfg), ORDER_SIGN_JSON); }

    /** Route layer of the replayable POSTs: after every global layer, before the handler reads the body. */
    @Bean
    FilterRegistrationBean<Idempotency> idempotencyFilter(JdbcClient db, Config cfg,
            @Qualifier("requestMappingHandlerMapping") ObjectProvider<RequestMappingHandlerMapping> mapping) {
        return filter(new Idempotency(db, cfg, Idempotency.annotated(mapping::getObject)), ORDER_IDEMPOTENCY);
    }

    @Bean
    FilterRegistrationBean<MethodGuard> methodGuardFilter(ObjectProvider<RouteTable> routes) {
        return filter(new MethodGuard(routes::getObject), ORDER_METHOD_GUARD);
    }

    private static <T extends jakarta.servlet.Filter> FilterRegistrationBean<T> filter(T f, int order) {
        FilterRegistrationBean<T> r = new FilterRegistrationBean<>(f);
        r.setOrder(Integer.MIN_VALUE + order);
        r.addUrlPatterns("/*");
        return r;
    }
}
