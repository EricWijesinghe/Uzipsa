package malkkeum.api.routes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.uploads.Uploads;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The business profile the setup wizard saves: validation (unknown keys dropped), the rebrand fields, the brand image
 * slots and their PNG sizes. rust: routes/setup.rs::{clean_business, clean_text, clean_app_versions, keep_absent,
 * is_app_version, is_hex_color, is_logo_url} and routes/setup/brand.rs::{clean_extra, clean_assets, png_size, check_assets}.
 */
final class BusinessProfile {
    static final int MAX_FIELD_CHARS = 200;
    static final List<String> BUSINESS_TEXT = List.of("name", "support_phone", "support_email", "support_hours");
    /** https links: store pages, the Kakao channel and Naver Talk Talk (website chat buttons). */
    static final List<String> STORE_LINKS = List.of("app_store_url", "play_store_url", "partner_app_store_url", "partner_play_store_url",
            "kakao_channel_url", "naver_talk_url");
    static final List<String> VERIFY_KEYS = List.of("google_site_verification", "naver_site_verification");
    /**
     * Fields only the developer changes: the forced-update floor locks every installed app, the store links are where
     * that update button sends people, and the verification tokens hand the domain to a search-console account.
     */
    static final List<List<String>> DEVELOPER_FIELDS = List.of(List.of("app_versions", "customer", "min_app_version"),
            List.of("app_versions", "partner", "min_app_version"), List.of("app_store_url"), List.of("play_store_url"),
            List.of("partner_app_store_url"), List.of("partner_play_store_url"), List.of("google_site_verification"),
            List.of("naver_site_verification"));

    /** True when the saved profile would change a {@link #DEVELOPER_FIELDS} value (set, changed or cleared). */
    static boolean changesDeveloperField(Object stored, Object value) {
        return DEVELOPER_FIELDS.stream().anyMatch(f -> !java.util.Objects.equals(Json.at(stored, f.toArray(String[]::new)), Json.at(value, f.toArray(String[]::new))));
    }
    /** 전자상거래법 시행규칙 제7조: the mall operator also names its hosting provider. */
    static final List<String> COMPANY_TEXT = List.of("legal_name", "ceo", "registration_no", "mail_order_no", "address", "privacy_officer",
            "privacy_email", "hosting_provider");
    static final List<String> APP_VERSION_KEYS = List.of("min_app_version", "latest_app_version");
    /** Optional text fields and their caps (characters). */
    static final String[][] EXTRA_TEXT = {{"name_en", "60"}, {"short_name", "12"}, {"tagline", "60"}, {"tagline_en", "60"}};
    /** Image slots: key, width, height. */
    static final Object[][] SLOT_SIZES = {
        {"favicon_32", 32, 32}, {"apple_180", 180, 180}, {"icon_192", 192, 192}, {"icon_512", 512, 512}, {"maskable_512", 512, 512},
        {"og_1200", 1200, 630}, {"store_1024", 1024, 1024},
    };
    /** Rebrand fields an older console does not send; only an absent key keeps the stored value. */
    static final List<String> KEPT_WHEN_ABSENT = List.of("brand_assets", "fill_color", "name_en", "short_name", "tagline", "tagline_en");
    /** PNG signature (8) + IHDR length (4) + "IHDR" (4) + width (4) + height (4). */
    static final int PNG_HEAD = 24;
    private static final byte[] PNG_SIG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private BusinessProfile() {}

    /** A trimmed text field: absent or null is none, an empty string is none, a non-string is invalid_input. */
    static String cleanText(Object v, String key) {
        Object x = v instanceof Map<?, ?> m ? m.get(key) : null;
        if (x == null) return null;
        if (!(x instanceof String s)) throw ApiError.badRequest("invalid_input");
        String t = RustStr.trim(s);
        if (t.codePointCount(0, t.length()) > MAX_FIELD_CHARS) throw ApiError.badRequest("field_too_long");
        return t.isEmpty() ? null : t;
    }

    /** {@code 1.2.3}: the store version an app reports. */
    static boolean isAppVersion(String s) {
        String[] parts = s.split("\\.", -1);
        return parts.length == 3 && Arrays.stream(parts).allMatch(p -> !p.isEmpty() && p.length() <= 4 && p.chars().allMatch(c -> c >= '0' && c <= '9'));
    }

    static Map<String, Object> cleanAppVersions(Object input) {
        if (!(input instanceof Map<?, ?> apps)) throw ApiError.badRequest("invalid_input");
        Map<String, Object> out = new TreeMap<>();
        for (String app : List.of("customer", "partner")) {
            Map<String, Object> entry = new TreeMap<>();
            for (String k : APP_VERSION_KEYS) {
                String v = cleanText(apps.get(app), k);
                if (v != null) {
                    if (!isAppVersion(v)) throw ApiError.badRequest("invalid_version");
                    entry.put(k, v);
                }
            }
            if (!entry.isEmpty()) out.put(app, entry);
        }
        return out;
    }

    static boolean isHexColor(String s) {
        return s.length() == 7 && s.startsWith("#") && s.substring(1).chars().allMatch(c -> c < 128 && Character.digit(c, 16) >= 0);
    }

    /** Only our own uploads or https images: the logo is shown in every app and on the website. */
    static boolean isLogoUrl(String base, String s) {
        return Util.ownUpload(base, Domains.formerBases, s) != null || (s.startsWith("https://") && s.codePoints().noneMatch(RustStr::isWhitespace));
    }

    private static boolean httpsLink(String u) { return u.startsWith("https://") && u.codePoints().noneMatch(RustStr::isWhitespace); }

    /** Validated business profile; unknown keys are dropped. */
    static Map<String, Object> cleanBusiness(String base, Object input) {
        Map<String, Object> out = new TreeMap<>();
        for (String k : BUSINESS_TEXT) {
            String t = cleanText(input, k);
            if (t != null) out.put(k, t);
        }
        // fill_color (buttons, selected chips) may be light: the apps pick a readable label for it, so no contrast check.
        for (String k : List.of("primary_color", "fill_color")) {
            String c = cleanText(input, k);
            if (c != null) {
                if (!isHexColor(c)) throw ApiError.badRequest("invalid_color");
                out.put(k, c.toUpperCase(java.util.Locale.ROOT));
            }
        }
        String logo = cleanText(input, "logo_url");
        if (logo != null) {
            if (!isLogoUrl(base, logo)) throw ApiError.badRequest("invalid_logo");
            String own = Util.ownUpload(base, Domains.formerBases, logo);
            out.put("logo_url", own != null ? own : logo);
        }
        for (String k : STORE_LINKS) {
            String u = cleanText(input, k);
            if (u != null) {
                if (!httpsLink(u)) throw ApiError.badRequest("invalid_link");
                out.put(k, u);
            }
        }
        for (String k : VERIFY_KEYS) {
            String t = cleanText(input, k);
            if (t != null) {
                if (!Seo.isVerificationToken(t)) throw ApiError.badRequest("invalid_token");
                out.put(k, t);
            }
        }
        Object companyIn = Json.at(input, "company");
        if (companyIn == null) companyIn = new TreeMap<>();
        Map<String, Object> company = new TreeMap<>();
        for (String k : COMPANY_TEXT) {
            String t = cleanText(companyIn, k);
            if (t != null) company.put(k, t);
        }
        out.put("company", company);
        if (input instanceof Map<?, ?> m && m.containsKey("app_versions")) out.put("app_versions", cleanAppVersions(m.get("app_versions")));
        cleanExtra(base, input, out);
        if (!out.containsKey("name")) throw ApiError.badRequest("missing_field");
        return out;
    }

    /** The v2 fields of the profile, validated into {@code out}. */
    static void cleanExtra(String base, Object input, Map<String, Object> out) {
        for (String[] e : EXTRA_TEXT) {
            String t = cleanText(input, e[0]);
            if (t != null) {
                if (t.codePointCount(0, t.length()) > Integer.parseInt(e[1])) throw ApiError.badRequest("field_too_long");
                out.put(e[0], t);
            }
        }
        Object assets = Json.at(input, "brand_assets");
        if (assets != null) out.put("brand_assets", cleanAssets(base, assets));
    }

    static int[] slot(String key) {
        for (Object[] s : SLOT_SIZES) if (s[0].equals(key)) return new int[] {(Integer) s[1], (Integer) s[2]};
        return null;
    }

    /** Slot keys only; each value one of our own PNG uploads, stored as {@code /files/<name>}. */
    static Map<String, Object> cleanAssets(String base, Object v) {
        if (!(v instanceof Map<?, ?> obj)) throw ApiError.badRequest("invalid_brand_asset");
        Map<String, Object> out = new TreeMap<>();
        for (Map.Entry<?, ?> e : new TreeMap<>(obj).entrySet()) {
            String k = (String) e.getKey();
            if (slot(k) == null) throw ApiError.badRequest("invalid_brand_asset");
            String path = e.getValue() instanceof String u ? Util.ownUpload(base, Domains.formerBases, RustStr.trim(u)) : null;
            if (path == null || !path.endsWith(".png")) throw ApiError.badRequest("invalid_brand_asset");
            out.put(k, path);
        }
        return out;
    }

    /** Width and height from a PNG's IHDR chunk (bytes 16-24); null when the bytes are not a PNG header. */
    static int[] pngSize(byte[] head) {
        if (head.length < PNG_HEAD || !Arrays.equals(Arrays.copyOf(head, 8), PNG_SIG) || head[12] != 'I' || head[13] != 'H' || head[14] != 'D' || head[15] != 'R') {
            return null;
        }
        return new int[] {be(head, 16), be(head, 20)};
    }

    private static int be(byte[] b, int i) {
        return ((b[i] & 0xff) << 24) | ((b[i + 1] & 0xff) << 16) | ((b[i + 2] & 0xff) << 8) | (b[i + 3] & 0xff);
    }

    private static int[] fileSize(Path uploadDir, String name) {
        try (InputStream in = Files.newInputStream(uploadDir.resolve(name))) {
            byte[] head = in.readNBytes(PNG_HEAD);
            return head.length < PNG_HEAD ? null : pngSize(head);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Every slot file was uploaded here (an uploads row) and has exactly the slot's size. */
    static void checkAssets(JdbcClient db, Path uploadDir, Object profile) {
        if (!(Json.at(profile, "brand_assets") instanceof Map<?, ?> assets)) return;
        List<String> paths = new ArrayList<>();
        assets.values().forEach(v -> {
            if (v instanceof String s) paths.add(s);
        });
        if (!Uploads.ownedByStaff(db, paths)) throw ApiError.badRequest("invalid_brand_asset");
        for (Map.Entry<?, ?> e : assets.entrySet()) {
            String path = e.getValue() instanceof String s ? s : "";
            String name = path;
            while (name.startsWith("/files/")) name = name.substring("/files/".length());
            if (!Arrays.equals(fileSize(uploadDir, name), slot((String) e.getKey()))) throw ApiError.badRequest("invalid_brand_asset");
        }
    }

    /** Rebrand fields an older console does not send keep their stored values (and the company privacy email). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> keepAbsent(Object stored, Object input, Map<String, Object> out) {
        Map<String, Object> in = input instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        for (String k : KEPT_WHEN_ABSENT) {
            Object s = Json.at(stored, k);
            if (!in.containsKey(k) && s != null) out.put(k, s);
        }
        boolean companySent = Json.at(in, "company") instanceof Map<?, ?> c && c.containsKey("privacy_email");
        Object storedEmail = Json.at(stored, "company", "privacy_email");
        if (!companySent && storedEmail != null) {
            if (!(out.get("company") instanceof Map<?, ?>)) out.put("company", new TreeMap<>());
            ((Map<String, Object>) out.get("company")).put("privacy_email", storedEmail);
        }
        return out;
    }
}
