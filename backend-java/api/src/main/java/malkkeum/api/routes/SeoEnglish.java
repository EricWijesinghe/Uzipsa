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
                .append("</script>\n").append(Seo.PAGE_STYLE).append(downloadHead(b, brand));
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
        h.append(downloadHtml(b, Seo.escapeHtml(SellerRoutes.assetPath(business, "apple_180", SellerRoutes.DEFAULT_APPLE)), stores));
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

    /** The website's download block styles (website/assets/download.css), the colours site.css gives it there, and room wider than the text column. */
    static String downloadHead(String b, BrandFacts brand) {
        return "<link rel=\"stylesheet\" href=\"" + b + "/assets/download.css?v=1\">\n<style>:root{--brand:" + brand.color() + ";--brand-deep:" + brand.color()
                + ";--brand-deep:hsl(from var(--brand) h s calc(l - 8));--sun:#FFD95A}.dl{margin:32px calc((100% - min(100vw - 32px, 1080px)) / 2)}</style>\n";
    }

    /** One store badge as website/index.html draws it: [store label, logo, small line, accessible name]. */
    private static final Map<String, String[]> BADGES = Map.of(
            "App Store", new String[] {"<svg viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path fill=\"#fff\" d=\"M16.5 12.6c0-2.3 1.9-3.4 2-3.5-1.1-1.6-2.8-1.8-3.4-1.8-1.4-.1-2.8.9-3.5.9s-1.9-.9-3.1-.8C6.9 7.4 5.4 8.3 4.6 9.8c-1.7 2.9-.4 7.2 1.2 9.5.8 1.1 1.7 2.4 2.9 2.4 1.2-.1 1.6-.8 3-.8s1.8.8 3 .7c1.3 0 2.1-1.1 2.8-2.3.9-1.3 1.3-2.6 1.3-2.6s-2.4-1-2.3-4.1zM14.3 5.8c.6-.8 1.1-1.9 1-3-.9 0-2.1.6-2.7 1.4-.6.7-1.1 1.8-1 2.9 1 .1 2.1-.5 2.7-1.3z\"/></svg>",
                    "Download on the", "Download on the App Store"},
            "Google Play", new String[] {"<svg viewBox=\"0 0 466 512\" aria-hidden=\"true\"><path fill=\"#34A853\" d=\"M8 22c-5 6-8 14-8 24v420c0 10 3 18 8 24l2 2 236-236v-5L10 20z\"/><path fill=\"#FBBC04\" d=\"M324 333l-78-79v-5l78-79 2 1 93 53c27 15 27 40 0 55l-93 53z\"/><path fill=\"#EA4335\" d=\"M326 332l-80-80L8 490c9 9 23 10 40 1z\"/><path fill=\"#4285F4\" d=\"M326 172L48 14C31 5 17 6 8 15l238 237z\"/></svg>",
                    "GET IT ON", "Get it on Google Play"});
    private static final String ARROW = "<span class=\"dl-arrow\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\"><path d=\"M5 12h13m-5-6 6 6-6 6\" fill=\"none\" "
            + "stroke=\"currentColor\" stroke-width=\"2.4\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/></svg></span>";
    private static final String GIFT = "<span class=\"dl-ticket-stub\"><svg viewBox=\"0 0 24 24\"><path d=\"M20 12v8H4v-8m16-5H4v5h16zM12 20V7m0 0H7.5a2.5 2.5 0 1 1 0-5C11 2 12 7 12 7m0 0h4.5a2.5 2.5 0 1 0 0-5C13 2 12 7 12 7\" "
            + "fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/></svg></span>";

    /**
     * The website's app download block in English: a badge for each store link the console has (none: no badge row and no
     * scan code), web booking, and the app on a phone with a welcome coupon. `b` and `icon` arrive escaped.
     */
    static String downloadHtml(String b, String icon, List<String[]> stores) {
        StringBuilder h = new StringBuilder("<section id=\"download\" class=\"dl").append(stores.isEmpty() ? "" : " has-store")
                .append("\" aria-labelledby=\"dl-title\">\n<div class=\"dl-copy\">\n<span class=\"dl-eyebrow\"><span class=\"dl-spark\" aria-hidden=\"true\"></span>")
                .append("First-booking perk</span>\n<h2 id=\"dl-title\">Get the app and your first-booking coupons</h2>\n<p>Coupons are ready the moment you sign up.</p>\n");
        if (!stores.isEmpty()) {
            h.append("<div class=\"dl-stores\">\n");
            for (String[] s : stores) {
                String[] badge = BADGES.get(s[0]);
                h.append("<a class=\"store-badge\" href=\"").append(Seo.escapeHtml(s[1])).append("\" aria-label=\"").append(badge[2]).append("\">").append(badge[0])
                        .append("<span><small>").append(badge[1]).append("</small><b>").append(s[0]).append("</b></span></a>\n");
            }
            h.append("</div>\n");
        }
        h.append("<a class=\"dl-web\" href=\"").append(b).append("/app/?utm_source=seo&amp;utm_medium=organic&amp;utm_campaign=en_download\">")
                .append("<span>Book on the web, no app needed</span>").append(ARROW).append("</a>\n");
        if (!stores.isEmpty()) h.append("<div class=\"dl-qr\"><span class=\"dl-qr-code\" id=\"dl-qr\"></span><small>Scan with your phone camera to get the app</small></div>\n");
        h.append("</div>\n<div class=\"dl-visual\" aria-hidden=\"true\">\n<span class=\"dl-glass\"></span>\n<picture class=\"dl-phone\"><source type=\"image/webp\" srcset=\"")
                .append(b).append("/assets/app-home-en.webp\"><img src=\"").append(b)
                .append("/assets/app-home-en.png\" width=\"480\" height=\"1039\" alt=\"\" loading=\"lazy\" decoding=\"async\"></picture>\n<img class=\"dl-appicon\" src=\"")
                .append(icon).append("\" width=\"72\" height=\"72\" alt=\"\" loading=\"lazy\" decoding=\"async\">\n<div class=\"dl-ticket\"><span class=\"dl-ticket-main\">")
                .append("<small>WELCOME</small><b>Welcome coupon</b></span>").append(GIFT).append("</div>\n</div>\n</section>\n");
        if (!stores.isEmpty()) h.append("<script type=\"module\" src=\"").append(b).append("/assets/dl-qr.js\"></script>\n");
        return h.toString();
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
