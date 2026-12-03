package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** M6.1: what counts as the Expo customer build in the developer's check (no database). */
class CustomerWebRoutesTest {
    @Test
    void shellNeedsABundleUnderAppExpo() {
        assertTrue(CustomerWebRoutes.shellOk("<script src=\"/app/_expo/static/js/web/entry-1.js\" defer></script>"));
        assertFalse(CustomerWebRoutes.shellOk("<script src=\"/_expo/static/js/web/entry-1.js\" defer></script>"), "a root base is a 404 under /app/");
        assertFalse(CustomerWebRoutes.shellOk("<script src=\"flutter_bootstrap.js\" async></script>"), "the Flutter shell");
        assertFalse(CustomerWebRoutes.shellOk(null));
    }

    @Test
    void healthNamesTheCustomerApp() {
        assertTrue(CustomerWebRoutes.healthOk("{\"app\": \"customer\", \"web\": \"expo\"}"));
        assertFalse(CustomerWebRoutes.healthOk("<!doctype html>"), "the shell answering for a missing file");
        assertFalse(CustomerWebRoutes.healthOk(null));
    }
}
