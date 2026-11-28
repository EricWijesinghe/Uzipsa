package malkkeum.api.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The method + path pairs the Rust server mounts, read from its source: starting at {@code routes::router}, every
 * {@code .route(path, get(..).post(..))}, {@code .nest(prefix, expr)}, {@code .merge(expr)}, router-returning function
 * call and {@code let} binding is followed the way axum composes them. Layers, state and fallbacks add no routes and
 * are skipped. Fails loudly on anything it cannot resolve, so a new composition form never shrinks the table silently.
 */
final class RustRoutes {
    private static final Pattern ROUTER_FN = Pattern.compile("fn\\s+(\\w+)\\s*\\([^)]*\\)\\s*->\\s*Router\\b[^{;]*\\{");
    private static final Pattern METHOD_CALL = Pattern.compile("(?<![\\w])(get|post|put|patch|delete)\\s*\\(");
    private static final Pattern LET = Pattern.compile("(?s)^let\\s+(?:mut\\s+)?(\\w+)\\s*(?::[^=]+)?=\\s*(.*)$");
    private static final Pattern IDENT_PATH = Pattern.compile("[A-Za-z_][\\w]*(?:::[A-Za-z_][\\w]*)*");

    /** module path (crate::routes::auth) -> function name -> body text (inside the braces). */
    private final Map<String, Map<String, String>> fns = new HashMap<>();
    private final Set<String> routes = new TreeSet<>();

    private RustRoutes(Path src) throws IOException {
        try (Stream<Path> files = Files.walk(src)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".rs"))::iterator) {
                String text = stripTests(Files.readString(f, StandardCharsets.UTF_8));
                Map<String, String> m = fns.computeIfAbsent(module(src, f), k -> new HashMap<>());
                Matcher x = ROUTER_FN.matcher(text);
                while (x.find()) {
                    int open = x.end() - 1;
                    m.put(x.group(1), text.substring(open + 1, close(text, open)));
                }
            }
        }
    }

    /** "GET /v1/x/{}" keys (path parameter names dropped), HEAD not listed (axum's get() answers HEAD too). */
    static Set<String> read(Path crateSrc) {
        try {
            RustRoutes r = new RustRoutes(crateSrc);
            r.scanFn("crate::routes", "router", "", 0);
            return r.routes;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String key(String method, String path) { return method + " " + path.replaceAll("\\{[^}]*}", "{}"); }

    private static String module(Path src, Path f) {
        String rel = src.relativize(f).toString().replace('\\', '/').replaceAll("\\.rs$", "");
        rel = rel.replaceAll("(^|/)mod$", "").replaceAll("^(lib|main)$", "");
        return rel.isEmpty() ? "crate" : "crate::" + rel.replace("/", "::");
    }

    /** Drops `#[cfg(test)] mod tests { ... }` so test-only routers never count. */
    private static String stripTests(String text) {
        int i;
        while ((i = text.indexOf("#[cfg(test)]")) >= 0) {
            int brace = text.indexOf('{', i);
            int semi = text.indexOf(';', i);
            if (brace < 0 || (semi >= 0 && semi < brace)) {
                text = text.substring(0, i) + text.substring(semi + 1);
            } else {
                text = text.substring(0, i) + text.substring(close(text, brace) + 1);
            }
        }
        return text;
    }

    private void scanFn(String module, String name, String prefix, int depth) {
        if (depth > 20) throw new IllegalStateException("router recursion too deep at " + module + "::" + name);
        String body = fns.getOrDefault(module, Map.of()).get(name);
        if (body == null) throw new IllegalStateException("no router fn " + module + "::" + name);
        List<String> stmts = split(body, ';');
        Map<String, String> lets = new HashMap<>();
        for (int i = 0; i < stmts.size() - 1; i++) {
            Matcher m = LET.matcher(stmts.get(i).strip());
            if (m.matches()) lets.put(m.group(1), m.group(2));
        }
        scan(stmts.get(stmts.size() - 1), prefix, module, lets, depth);
    }

    /** One router expression: a chain of calls on a base (Router::new(), a router fn call or a let name). */
    private void scan(String expr, String prefix, String module, Map<String, String> lets, int depth) {
        String s = stripComments(expr).strip();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '.') {
                Matcher id = IDENT_PATH.matcher(s).region(i + 1, s.length());
                if (!id.lookingAt()) throw new IllegalStateException("cannot read '" + s.substring(i) + "'");
                String method = id.group();
                int open = skipWs(s, id.end());
                if (open >= s.length() || s.charAt(open) != '(') throw new IllegalStateException("field access in router chain: " + s);
                int end = close(s, open);
                List<String> args = split(s.substring(open + 1, end), ',');
                switch (method) {
                    case "route" -> route(literal(args.get(0)), args.get(1), prefix);
                    case "nest" -> scan(args.get(1), prefix + literal(args.get(0)), module, lets, depth + 1);
                    case "merge" -> scan(args.get(0), prefix, module, lets, depth + 1);
                    case "layer", "route_layer", "with_state", "fallback", "method_not_allowed_fallback" -> { }
                    default -> throw new IllegalStateException("unknown router method ." + method + " in " + module);
                }
                i = end + 1;
                continue;
            }
            Matcher id = IDENT_PATH.matcher(s).region(i, s.length());
            if (!id.lookingAt()) throw new IllegalStateException("cannot read '" + s.substring(i) + "' in " + module);
            String path = id.group();
            int after = skipWs(s, id.end());
            if (after < s.length() && s.charAt(after) == '(') {
                int end = close(s, after);
                if (!s.substring(after + 1, end).isBlank()) throw new IllegalStateException("router call with arguments: " + path);
                if (!path.equals("Router::new") && !path.equals("axum::Router::new")) {
                    int cut = path.lastIndexOf("::");
                    String mod = cut < 0 ? module : resolve(module, path.substring(0, cut));
                    scanFn(mod, path.substring(cut + 2), prefix, depth + 1);
                }
                i = end + 1;
            } else if (lets.containsKey(path)) {
                scan(lets.get(path), prefix, module, lets, depth + 1);
                i = id.end();
            } else {
                throw new IllegalStateException("unknown router value '" + path + "' in " + module);
            }
        }
    }

    private void route(String path, String methods, String prefix) {
        Matcher m = METHOD_CALL.matcher(stripComments(methods));
        int n = 0;
        while (m.find()) {
            routes.add(key(m.group(1).toUpperCase(java.util.Locale.ROOT), prefix + path));
            n++;
        }
        if (n == 0) throw new IllegalStateException("no method in route " + path + ": " + methods);
    }

    /** Module named by {@code ref} as written in {@code from}: crate::, super::, self::, a child module, or a crate root module. */
    private String resolve(String from, String ref) {
        String base;
        String rest;
        if (ref.startsWith("crate")) {
            base = "crate";
            rest = ref.substring("crate".length());
        } else if (ref.startsWith("super")) {
            base = from.substring(0, from.lastIndexOf("::"));
            rest = ref.substring("super".length());
        } else if (ref.startsWith("self")) {
            base = from;
            rest = ref.substring("self".length());
        } else {
            String child = from + "::" + ref;
            if (fns.containsKey(child)) return child;
            String root = "crate::" + ref;
            if (fns.containsKey(root)) return root;
            throw new IllegalStateException("cannot resolve module " + ref + " from " + from);
        }
        String mod = base + rest;
        if (!fns.containsKey(mod)) throw new IllegalStateException("cannot resolve module " + ref + " from " + from);
        return mod;
    }

    private static String literal(String arg) {
        String a = arg.strip();
        if (a.length() < 2 || a.charAt(0) != '"' || a.charAt(a.length() - 1) != '"') throw new IllegalStateException("path is not a literal: " + a);
        return a.substring(1, a.length() - 1);
    }

    private static int skipWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    /** Index of the bracket closing the one at {@code open}; string literals, char literals and comments are skipped. */
    static int close(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            int skip = skipLexeme(s, i);
            if (skip > i) { i = skip - 1; continue; }
            if (c == '(' || c == '{' || c == '[') depth++;
            if (c == ')' || c == '}' || c == ']') {
                if (--depth == 0) return i;
            }
        }
        throw new IllegalStateException("unbalanced bracket at " + open);
    }

    /** End index of a string, char literal or comment starting at {@code i}, or {@code i} when none starts there. */
    private static int skipLexeme(String s, int i) {
        char c = s.charAt(i);
        if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
            int nl = s.indexOf('\n', i);
            return nl < 0 ? s.length() : nl;
        }
        if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') return s.indexOf("*/", i + 2) + 2;
        if (c == 'r' && i + 1 < s.length() && (s.charAt(i + 1) == '"' || s.charAt(i + 1) == '#')
                && (i == 0 || !Character.isLetterOrDigit(s.charAt(i - 1)) && s.charAt(i - 1) != '_')) {
            int j = i + 1;
            int hashes = 0;
            while (j < s.length() && s.charAt(j) == '#') { hashes++; j++; }
            if (j < s.length() && s.charAt(j) == '"') {
                String end = "\"" + "#".repeat(hashes);
                return s.indexOf(end, j + 1) + end.length();
            }
            return i;
        }
        if (c == '"') {
            for (int j = i + 1; j < s.length(); j++) {
                if (s.charAt(j) == '\\') j++;
                else if (s.charAt(j) == '"') return j + 1;
            }
            throw new IllegalStateException("unterminated string");
        }
        if (c == '\'' && i + 2 < s.length() && s.charAt(i + 2) == '\'') return i + 3;
        if (c == '\'' && i + 3 < s.length() && s.charAt(i + 1) == '\\' && s.charAt(i + 3) == '\'') return i + 4;
        return i;
    }

    private static String stripComments(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            int skip = skipLexeme(s, i);
            if (skip > i) {
                if (s.charAt(i) != '/') out.append(s, i, skip);
                i = skip - 1;
            } else {
                out.append(s.charAt(i));
            }
        }
        return out.toString();
    }

    /** Splits at {@code sep} outside brackets, strings and comments. */
    private static List<String> split(String s, char sep) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            int skip = skipLexeme(s, i);
            if (skip > i) { i = skip - 1; continue; }
            char c = s.charAt(i);
            if (c == '(' || c == '{' || c == '[') depth++;
            else if (c == ')' || c == '}' || c == ']') depth--;
            else if (c == sep && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        String tail = s.substring(start);
        if (!tail.isBlank() || out.isEmpty()) out.add(tail);
        return out;
    }
}
