package malkkeum.api.routes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.routes.Seo.BrandFacts;
import malkkeum.api.routes.Seo.Place;
import malkkeum.api.routes.Seo.SeoService;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The English pages for visitors and searches in English: `/en/` (home) and `/en/c/{service}`, each the hreflang
 * partner of its Korean page. Same live data as {@link Seo}; the owner's FAQ is Korean, so only generated answers here.
 * Java only (the Rust server serves the Korean pages).
 */
@RestController
public class SeoEnglish {
    private static final String STEPS_EN = "<section><h2>How booking works</h2><ol><li>Ask for a consultation in the app or on the web: the cleaning you need and a date.</li>"
            + "<li>We check your home and schedule by chat or phone.</li><li>You get the price and visit time; paying confirms the booking.</li>"
            + "<li>Our team visits, cleans, and shares before and after photos.</li></ol></section>\n";

    private final JdbcClient db;
    private final Config cfg;

    public SeoEnglish(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    /** "From ₩45,000", or the quote wording for a quote service. */
    static String priceEn(Long from) { return from == null ? "Price after a consultation" : "From " + PriceGrid.won(from); }

    /** The English brand name, with the Korean one after it when they differ: "Uzipsa (우집사)". */
    static String brandEn(Object business, BrandFacts brand) {
        String en = Brand.nameFor(business, "en");
        return en.equals(brand.name()) ? en : en + " (" + brand.name() + ")";
    }

    private static String areasEn(List<Place> places) {
        return places.isEmpty() ? "Korea" : String.join(", ", places.stream().map(Place::name).toList()) + ", Korea";
    }

    static String renderHome(String base, Object business, BrandFacts brand, List<SeoService> services, List<Place> places, List<String[]> verify,
            List<String[]> stores) {
        String en = Seo.escapeHtml(Brand.nameFor(business, "en"));
        String full = Seo.escapeHtml(brandEn(business, brand));
        String b = Seo.escapeHtml(base);
        String title = en + " - Home and apartment cleaning in Korea, move-in and move-out cleaning";
        String desc = Seo.escapeHtml(Seo.clip(Brand.nameFor(business, "en") + ": home and apartment cleaning in " + areasEn(places)
                + ". Move-in and move-out cleaning, aircon, mattress and sofa cleaning, pest control. Book a consultation first, then get your price.", 150));
        StringBuilder h = Seo.head("en", title, desc, b + "/en/", Seo.escapeHtml(brand.name()), brand.og() != null ? brand.og() : base + Seo.DEFAULT_OG, verify);
        h.append(Seo.hreflang(base, "/", "/en/"));
        Map<String, Object> local = Seo.businessLd(base, brand, places);
        local.put("name", Brand.nameFor(business, "en"));
        local.put("alternateName", brand.name());
        h.append("<script type=\"application/ld+json\">").append(Seo.scriptJson(Json.obj("@context", "https://schema.org", "@graph", List.of(local))))
                .append("</script>\n").append(Seo.PAGE_STYLE);
        h.append("</head>\n<body>\n<header><a href=\"").append(b).append("/en/\">").append(full).append("</a> · <a href=\"").append(b)
                .append("/\" hreflang=\"ko\" lang=\"ko\">한국어</a></header>\n<main>\n");
        h.append("<h1>").append(full).append(": home cleaning by consultation</h1>\n<p>").append(full)
                .append(" cleans apartments, studios and houses in ").append(Seo.escapeHtml(areasEn(places)))
                .append(": move-in and move-out cleaning, whole-home cleaning, aircon (air conditioner), mattress and sofa cleaning, and pest control and disinfection.")
                .append(" Tell us about your home, we confirm the price and visit time with you, then our team comes to clean.</p>\n<p>")
                .append("Looking for apartment cleaning in Korea, a move-in cleaning before your new lease starts, or aircon cleaning before summer?")
                .append(" Each service below shows its starting price; the final price for your home is set in the consultation.</p>\n");
        h.append("<section><h2>Services</h2><ul>\n");
        for (SeoService s : services) {
            h.append("<li><a href=\"").append(b).append("/en/c/").append(Seo.escapeHtml(s.code())).append("\">").append(Seo.escapeHtml(s.english()))
                    .append("</a> · ").append(Seo.escapeHtml(priceEn(s.from()))).append("</li>\n");
        }
        h.append("</ul></section>\n").append(STEPS_EN);
        h.append("<p><a class=\"cta\" href=\"").append(b).append("/app/?utm_source=seo&amp;utm_medium=organic&amp;utm_campaign=en_home\">Book a consultation</a></p>\n");
        h.append(Seo.storesHtml(stores, "Get the app"));
        return h.append("</main>\n").append(Seo.footer(brand)).append("</body>\n</html>\n").toString();
    }

    static String renderService(String base, Object business, BrandFacts brand, SeoService svc, List<SeoService> services, List<Place> places,
            List<String[]> verify, List<String[]> stores) {
        String full = Seo.escapeHtml(brandEn(business, brand));
        String b = Seo.escapeHtml(base);
        String name = Seo.escapeHtml(svc.english());
        String path = "/en/c/" + svc.code();
        String price = priceEn(svc.from());
        String title = name + " in Korea - price and consultation booking | " + Seo.escapeHtml(Brand.nameFor(business, "en"));
        String desc = Seo.escapeHtml(Seo.clip(svc.english() + " in " + areasEn(places) + ": " + price
                + ". Apartments and studios. We check your home first, then confirm the price and visit time.", 150));
        List<String[]> faq = new ArrayList<>(List.of(
                new String[] {"How much is " + svc.english().toLowerCase(java.util.Locale.ROOT) + "?", svc.from() == null
                        ? "The price depends on the size and state of your home; we tell you after a short consultation."
                        : "It starts at " + PriceGrid.won(svc.from()) + ". The final price depends on the size and state of your home; we confirm it in the consultation."},
                new String[] {"How do I book?", "Ask for a consultation in the " + Brand.nameFor(business, "en") + " app or on the web. We confirm the price and visit time with you."}));
        faq.addAll(SeoGuide.faq(SeoGuide.EN, svc.code()));
        String intro = SeoGuide.intro(SeoGuide.EN, svc.code());
        StringBuilder h = Seo.head("en", title, desc, b + Seo.escapeHtml(path), Seo.escapeHtml(brand.name()), brand.og() != null ? brand.og() : base + Seo.DEFAULT_OG,
                verify);
        h.append(Seo.hreflang(base, "/c/" + svc.code(), path));
        Map<String, Object> service = Json.obj("@type", "Service", "name", svc.english(), "serviceType", svc.english(), "url", base + path,
                "provider", Json.obj("@id", base + "/#business"));
        if (!places.isEmpty()) service.put("areaServed", Seo.areas(places));
        if (!svc.descEn().isEmpty()) service.put("description", svc.descEn());
        if (svc.from() != null) service.put("offers", Json.obj("@type", "AggregateOffer", "priceCurrency", "KRW", "lowPrice", svc.from()));
        List<Object> graph = List.of(Seo.businessLd(base, brand, places), service, Json.obj("@type", "FAQPage", "mainEntity", Seo.faqLd(faq)));
        h.append("<script type=\"application/ld+json\">").append(Seo.scriptJson(Json.obj("@context", "https://schema.org", "@graph", graph)))
                .append("</script>\n").append(Seo.PAGE_STYLE);
        h.append("</head>\n<body>\n<header><a href=\"").append(b).append("/en/\">").append(full).append("</a> · <a href=\"").append(b).append("/c/")
                .append(Seo.escapeHtml(svc.code())).append("\" hreflang=\"ko\" lang=\"ko\">한국어</a></header>\n<main>\n");
        h.append("<h1>").append(name).append("</h1>\n");
        if (!svc.descEn().isEmpty()) h.append("<p>").append(Seo.escapeHtml(svc.descEn())).append("</p>\n");
        h.append("<p>").append(name).append(" for apartments, studios and houses in ").append(Seo.escapeHtml(areasEn(places))).append(", by ").append(full)
                .append(".</p>\n").append(intro.isEmpty() ? "" : "<p>" + Seo.escapeHtml(intro) + "</p>\n")
                .append("<section><h2>Price</h2><p class=\"price\">").append(Seo.escapeHtml(price))
                .append("</p><p>We confirm the final price after checking the size and state of your home.</p></section>\n").append(STEPS_EN);
        h.append("<p><a class=\"cta\" href=\"").append(b).append("/app/?utm_source=seo&amp;utm_medium=organic&amp;utm_campaign=en_").append(Seo.escapeHtml(svc.code()))
                .append("\">Book a consultation</a></p>\n").append(Seo.storesHtml(stores, "Get the app"));
        h.append("<section><h2>Other services</h2><ul>\n");
        for (SeoService o : services) {
            if (o.code().equals(svc.code())) continue;
            h.append("<li><a href=\"").append(b).append("/en/c/").append(Seo.escapeHtml(o.code())).append("\">").append(Seo.escapeHtml(o.english())).append("</a></li>\n");
        }
        h.append("</ul></section>\n<section><h2>Questions</h2>\n");
        for (String[] qa : faq) h.append("<details><summary>").append(Seo.escapeHtml(qa[0])).append("</summary><p>").append(Seo.escapeHtml(qa[1])).append("</p></details>\n");
        return h.append("</section>\n</main>\n").append(Seo.footer(brand)).append("</body>\n</html>\n").toString();
    }

    private record Facts(String base, Object business, BrandFacts brand, List<SeoService> services, List<Place> places) {}

    private Facts facts() {
        String base = Brand.stripTrailingSlashes(cfg.publicBaseUrl());
        Object business = Business.value(db);
        BrandFacts brand = BrandFacts.from(base, business);
        if (brand == null) throw ApiError.notFound();
        return new Facts(base, business, brand, Seo.services(db), Seo.places(db, business));
    }

    @GetMapping({"/en", "/en/"})
    public ResponseEntity<String> home() {
        Facts f = facts();
        return Seo.typed(renderHome(f.base(), f.business(), f.brand(), f.services(), f.places(), Seo.verificationTokens(f.business()), Seo.stores(f.business())), Seo.HTML);
    }

    @GetMapping("/en/c/{service}")
    public ResponseEntity<String> service(@PathVariable String service) {
        Facts f = facts();
        SeoService svc = Seo.findService(f.services(), service);
        return Seo.typed(renderService(f.base(), f.business(), f.brand(), svc, f.services(), f.places(), Seo.verificationTokens(f.business()),
                Seo.stores(f.business())), Seo.HTML);
    }
}
