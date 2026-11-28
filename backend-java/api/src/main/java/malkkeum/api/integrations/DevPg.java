package malkkeum.api.integrations;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustTime;

/**
 * The dev-mode payment gateway: answers only {@code dev:} ids and checkout ids, so a local demo pays with no keys.
 * Answers use the same {@link PaymentInfo} shape as the Toss adapter. rust: providers/dev_pg.rs.
 */
public final class DevPg {
    /** Methods the dev payment window offers. Must match `devPaymentMethods` in dev_payment_sheet.dart. */
    public static final List<String> DEV_METHODS = List.of("card", "kakaopay", "naverpay", "tosspay", "transfer", "virtual_account");

    private DevPg() {}

    /** A provider payment as checkout policy reads it. {@code method} is the provider method object (a JSON map). */
    public record PaymentInfo(String status, long total, long cancelled, String currency, Object method) {}

    /** The method code a {@code dev:<method>} payment id carries, when it is one the dev window offers. */
    public static Optional<String> devMethod(String id) {
        if (!id.startsWith("dev:")) return Optional.empty();
        String c = id.substring(4);
        return DEV_METHODS.contains(c) ? Optional.of(c) : Optional.empty();
    }

    /**
     * {@code dev:<method>} settles as that method ({@code dev:va} / {@code dev:virtual_account} issue a virtual account),
     * {@code dev:paid} settles at the expected total, and a checkout id pays as a card payment.
     */
    public static Optional<PaymentInfo> devPayment(String id, long total) {
        String status;
        Map<String, Object> method;
        if (id.equals("dev:paid")) {
            status = "PAID";
            method = Json.obj("type", "PaymentMethodEasyPay");
        } else if (id.equals("dev:card")) {
            status = "PAID";
            method = Json.obj("type", "PaymentMethodCard");
        } else if (devMethod(id).isPresent() && !id.equals("dev:virtual_account")) {
            status = "PAID";
            method = Json.obj("type", "PaymentMethodEasyPay", "easyPayProvider", id.substring(4));
        } else if (id.equals("dev:va") || id.equals("dev:virtual_account")) {
            status = "VIRTUAL_ACCOUNT_ISSUED";
            method = Json.obj("type", "PaymentMethodVirtualAccount", "bank", "KOOKMIN", "accountNumber", "123-456-789012");
        } else if (id.equals("dev:failed")) {
            status = "FAILED";
            method = Map.of();
        } else if (id.equals("dev:cancelled")) {
            status = "CANCELLED";
            method = Map.of();
        } else if (RustTime.parseUuid(id).isPresent()) {
            status = "PAID";
            method = Json.obj("type", "PaymentMethodCard");
        } else {
            return Optional.empty();
        }
        return Optional.of(new PaymentInfo(status, total, 0, "KRW", method));
    }
}
