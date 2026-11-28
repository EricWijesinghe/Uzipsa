package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossWebhook;
import malkkeum.api.jobs.PayoutSync;
import malkkeum.api.security.RateLimit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Toss {@code payout.changed} / {@code seller.changed}, signed with the payout 보안 키 ({@link TossWebhook}). A verified
 * event only kicks the payout sync, which re-reads every open payout from Toss; repeats coalesce. Without a key, dev mode
 * accepts unsigned smoke events and production answers 503. rust: routes/webhooks.rs::toss.
 */
@RestController
public class PayoutWebhookRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(PayoutWebhookRoutes.class);

    private final Config cfg;
    private final Providers providers;
    private final PayoutSync payoutSync;

    public PayoutWebhookRoutes(Config cfg, Providers providers, PayoutSync payoutSync) {
        this.cfg = cfg;
        this.providers = providers;
        this.payoutSync = payoutSync;
    }

    @PostMapping("/v1/webhooks/toss")
    public ResponseEntity<byte[]> toss(HttpServletRequest req) {
        byte[] body = Body.bytes(req, Body.JSON_BODY_LIMIT);
        String key = providers.integ().payout().flatMap(Integrations.PayoutSettings::securityKey).orElse(null);
        if (key != null) {
            boolean verified = TossWebhook.verify(key, header(req, TossWebhook.TRANSMISSION_TIME_HEADER), header(req, TossWebhook.SIGNATURE_HEADER), body);
            if (!verified) {
                LOG.warn("toss webhook rejected: bad signature");
                providers.observe("toss_webhook", "bad_signature");
                throw ApiError.unauthorized();
            }
            providers.observe("toss_webhook", null);
        } else if (cfg.devMode()) {
            LOG.warn("unsigned toss webhook accepted: DEV_MODE without a payout security key");
        } else {
            throw ApiError.unavailable("provider_not_configured");
        }
        payoutSync.kick();
        return ResponseEntity.ok().build();
    }

    /** The header as text, or "" when absent or not visible ASCII (HeaderValue::to_str). */
    private static String header(HttpServletRequest req, String name) { return RateLimit.headerText(req.getHeader(name)).orElse(""); }
}
