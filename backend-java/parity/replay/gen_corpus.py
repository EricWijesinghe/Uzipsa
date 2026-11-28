#!/usr/bin/env python3
"""Generates the replay corpus from the Rust server source (no Rust build needed).

    python gen_corpus.py <rust backend dir> corpus.json

Walks routes::router the way axum composes it (nest, merge, router functions, let bindings), and for every mounted
method + path reads the handler's extractors: the role extractor (Customer, Pro, Member, Staff, Admin, Owner, Auth),
Json<T> / Option<Json<T>> / Query<T> / Multipart / raw body, and whether the route is wrapped in idempotency::replayable.
For Json and Query types it reads the struct (serde flatten, default, Option, rename, rename_all, enums) and writes a
sample body with the required fields only. Placeholders like {{uuid:booking_id}} and {{date:+7}} are filled by the
harness (ReplayTest) from the seeded database. Hand-written bodies and cases live in overrides.json, which wins.
"""
import json
import os
import re
import sys

METHOD_CALL = re.compile(r"(?<![\w])(get|post|put|patch|delete)\s*\(")
ROUTER_FN = re.compile(r"fn\s+(\w+)\s*\([^)]*\)\s*->\s*Router\b[^{;]*\{")
IDENT_PATH = re.compile(r"[A-Za-z_]\w*(?:::[A-Za-z_]\w*)*")
ROLE_TYPES = {"Customer": "customer", "Pro": "pro", "Member": "member", "Staff": "staff", "Admin": "admin", "Owner": "owner",
              "Auth": "any", "AuthEpoch": "any"}


# ---------------------------------------------------------------- lexing helpers (strings, chars, comments aware)

def skip_lexeme(s, i):
    c = s[i]
    if s.startswith("//", i):
        n = s.find("\n", i)
        return len(s) if n < 0 else n
    if s.startswith("/*", i):
        return s.index("*/", i + 2) + 2
    if c == "r" and i + 1 < len(s) and s[i + 1] in "\"#" and (i == 0 or not (s[i - 1].isalnum() or s[i - 1] == "_")):
        j = i + 1
        while j < len(s) and s[j] == "#":
            j += 1
        if j < len(s) and s[j] == '"':
            end = '"' + "#" * (j - i - 1)
            return s.index(end, j + 1) + len(end)
        return i
    if c == '"':
        j = i + 1
        while j < len(s):
            if s[j] == "\\":
                j += 2
                continue
            if s[j] == '"':
                return j + 1
            j += 1
        raise ValueError("unterminated string")
    if c == "'" and i + 2 < len(s) and s[i + 2] == "'":
        return i + 3
    if c == "'" and i + 3 < len(s) and s[i + 1] == "\\" and s[i + 3] == "'":
        return i + 4
    return i


def close(s, open_i):
    depth = 0
    i = open_i
    while i < len(s):
        k = skip_lexeme(s, i)
        if k > i:
            i = k
            continue
        c = s[i]
        if c in "({[":
            depth += 1
        elif c in ")}]":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    raise ValueError("unbalanced at %d" % open_i)


def strip_comments(s):
    out = []
    i = 0
    while i < len(s):
        k = skip_lexeme(s, i)
        if k > i:
            if s[i] != "/":
                out.append(s[i:k])
            i = k
        else:
            out.append(s[i])
            i += 1
    return "".join(out)


def split(s, sep):
    out, depth, start, i = [], 0, 0, 0
    angle = 0
    while i < len(s):
        k = skip_lexeme(s, i)
        if k > i:
            i = k
            continue
        c = s[i]
        if c in "({[":
            depth += 1
        elif c in ")}]":
            depth -= 1
        elif c == "<" and sep == ",":
            angle += 1
        elif c == ">" and sep == "," and angle > 0 and s[i - 1] != "-":
            angle -= 1
        elif c == sep and depth == 0 and angle == 0:
            out.append(s[start:i])
            start = i + 1
        i += 1
    tail = s[start:]
    if tail.strip() or not out:
        out.append(tail)
    return out


def strip_tests(text):
    while True:
        i = text.find("#[cfg(test)]")
        if i < 0:
            return text
        b = text.find("{", i)
        sc = text.find(";", i)
        if b < 0 or (0 <= sc < b):
            text = text[:i] + text[sc + 1:]
        else:
            text = text[:i] + text[close(text, b) + 1:]


# ---------------------------------------------------------------- crate model

class Crate:
    def __init__(self, src_dirs):
        self.files = {}  # module -> text
        for crate_name, src in src_dirs:
            for root, _, names in os.walk(src):
                for n in names:
                    if n.endswith(".rs"):
                        p = os.path.join(root, n)
                        rel = os.path.relpath(p, src).replace("\\", "/")[:-3]
                        rel = re.sub(r"(^|/)mod$", "", rel)
                        rel = re.sub(r"^(lib|main)$", "", rel)
                        mod = crate_name if not rel else crate_name + "::" + rel.replace("/", "::")
                        with open(p, encoding="utf-8") as f:
                            self.files[mod] = strip_tests(f.read())
        self.router_fns = {}
        for mod, text in self.files.items():
            for m in ROUTER_FN.finditer(text):
                o = m.end() - 1
                self.router_fns[(mod, m.group(1))] = text[o + 1:close(text, o)]

    def resolve(self, frm, ref):
        if ref.startswith("crate"):
            mod = "crate" + ref[5:]
        elif ref.startswith("super"):
            mod = frm.rsplit("::", 1)[0] + ref[5:]
        elif ref.startswith("self"):
            mod = frm + ref[4:]
        elif ref == "domain" or ref.startswith("domain::"):
            mod = ref
        else:
            for cand in (frm + "::" + ref, "crate::" + ref, frm.rsplit("::", 1)[0] + "::" + ref):
                if cand in self.files:
                    return cand
            use = self.use_target(frm, ref.split("::")[0])
            if use:
                return self.resolve(frm, use + ref[len(ref.split("::")[0]):])
            raise ValueError("cannot resolve %s from %s" % (ref, frm))
        if mod not in self.files:
            raise ValueError("cannot resolve %s from %s" % (ref, frm))
        return mod

    def use_target(self, mod, name):
        """Full path a `use` in mod gives to name (single imports and simple braces)."""
        text = self.files.get(mod, "")
        for m in re.finditer(r"\buse\s+([^;]+);", text):
            body = re.sub(r"\s+", "", m.group(1))
            for path in expand_use(body):
                last = path.split("::")[-1]
                if " as " in path:
                    continue
                if last == name:
                    return path
        return None


def expand_use(body):
    i = body.find("{")
    if i < 0:
        return [body]
    head = body[:i]
    inner = body[i + 1:close(body, i)]
    out = []
    for part in split(inner, ","):
        out.extend(head + p for p in expand_use(part.strip()) if p)
    return out


# ---------------------------------------------------------------- routes

class Routes:
    def __init__(self, crate):
        self.c = crate
        self.out = []  # (method, path, module, handler_expr, replayable)

    def scan_fn(self, mod, name, prefix, depth=0):
        body = self.c.router_fns.get((mod, name))
        if body is None:
            raise ValueError("no router fn %s::%s" % (mod, name))
        stmts = split(body, ";")
        lets = {}
        for st in stmts[:-1]:
            m = re.match(r"(?s)\s*let\s+(?:mut\s+)?(\w+)\s*(?::[^=]+)?=\s*(.*)$", st)
            if m:
                lets[m.group(1)] = m.group(2)
        self.scan(stmts[-1], prefix, mod, lets, depth)

    def scan(self, expr, prefix, mod, lets, depth):
        s = strip_comments(expr).strip()
        i = 0
        while i < len(s):
            if s[i].isspace():
                i += 1
                continue
            if s[i] == ".":
                m = IDENT_PATH.match(s, i + 1)
                o = m.end()
                while s[o].isspace():
                    o += 1
                e = close(s, o)
                args = split(s[o + 1:e], ",")
                name = m.group()
                if name == "route":
                    self.route(lit(args[0]), args[1], prefix, mod)
                elif name == "nest":
                    self.scan(args[1], prefix + lit(args[0]), mod, lets, depth + 1)
                elif name == "merge":
                    self.scan(args[0], prefix, mod, lets, depth + 1)
                elif name not in ("layer", "route_layer", "with_state", "fallback", "method_not_allowed_fallback"):
                    raise ValueError("unknown router method %s in %s" % (name, mod))
                i = e + 1
                continue
            m = IDENT_PATH.match(s, i)
            if not m:
                raise ValueError("cannot read %r in %s" % (s[i:i + 40], mod))
            path = m.group()
            a = m.end()
            while a < len(s) and s[a].isspace():
                a += 1
            if a < len(s) and s[a] == "(":
                e = close(s, a)
                if path not in ("Router::new", "axum::Router::new"):
                    target = mod if "::" not in path else self.c.resolve(mod, path.rsplit("::", 1)[0])
                    self.scan_fn(target, path.rsplit("::", 1)[-1], prefix, depth + 1)
                i = e + 1
            elif path in lets:
                self.scan(lets[path], prefix, mod, lets, depth + 1)
                i = m.end()
            else:
                raise ValueError("unknown router value %s in %s" % (path, mod))

    def route(self, path, methods, prefix, mod):
        s = strip_comments(methods)
        replayable = "replayable(" in s
        for m in METHOD_CALL.finditer(s):
            o = m.end() - 1
            handler = s[o + 1:close(s, o)].strip()
            self.out.append((m.group(1).upper(), prefix + path, mod, handler, replayable))


def lit(a):
    a = a.strip()
    assert a.startswith('"') and a.endswith('"'), a
    return a[1:-1]


# ---------------------------------------------------------------- handlers and types

def find_fn(crate, mod, name):
    text = crate.files[mod]
    m = re.search(r"(?:pub(?:\([^)]*\))?\s+)?async\s+fn\s+" + re.escape(name) + r"\s*(<[^>]*>)?\s*\(", text)
    if not m:
        return None
    o = m.end() - 1
    e = close(text, o)
    b = text.find("{", e)
    return text[o + 1:e], text[b:close(text, b) + 1]


def handler_info(crate, mod, handler):
    handler = re.sub(r"\s+", "", handler)
    if "::" in handler:
        hmod = crate.resolve(mod, handler.rsplit("::", 1)[0])
        name = handler.rsplit("::", 1)[1]
    else:
        hmod, name = mod, handler
        if not find_fn(crate, hmod, name):
            use = crate.use_target(mod, name)
            if use:
                hmod = crate.resolve(mod, use.rsplit("::", 1)[0])
    found = find_fn(crate, hmod, name)
    if not found:
        raise ValueError("handler %s not found in %s" % (name, hmod))
    params, body = found
    info = {"handler": hmod.replace("crate::", "") + "::" + name, "role": None, "body": None, "query": None, "body_kind": None,
            "body_optional": False, "stepup": "require_recent_stepup" in body or "require_stepup" in body}
    for p in split(params, ","):
        p = re.sub(r"\s+", " ", p.strip())
        if not p or ":" not in p:
            continue
        ty = p.split(":", 1)[1].strip()
        head = re.match(r"[\w:]+", ty).group().split("::")[-1]
        if head in ROLE_TYPES and info["role"] is None:
            info["role"] = ROLE_TYPES[head]
        elif head == "Option" and re.match(r"Option<\s*(Auth|AuthEpoch)\s*>", ty):
            info["role"] = info["role"] or "optional"
        elif head == "Json":
            info["body_kind"], info["body"] = "json", inner(ty)
        elif head == "Option" and "Json<" in ty:
            info["body_kind"], info["body"], info["body_optional"] = "json", inner(inner(ty)), True
        elif head == "Query":
            info["query"] = inner(ty)
        elif head == "Multipart":
            info["body_kind"] = "multipart"
        elif head in ("Bytes", "String") and not p.startswith("Path"):
            info["body_kind"] = "raw"
    if info["role"] is None:
        for k, v in (("Owner(", "owner"), ("Admin(", "admin"), ("Staff(", "staff")):
            if k in params:
                info["role"] = v
    if "require_owner(" in body:
        info["role"] = "owner"
    return info, hmod


def inner(ty):
    i = ty.index("<")
    return ty[i + 1:ty.rindex(">")].strip()


class Types:
    def __init__(self, crate):
        self.c = crate

    def find(self, mod, name):
        name = name.split("::")[-1]
        order = [mod] + [m for m in self.c.files if m != mod]
        for m in order:
            text = self.c.files[m]
            for kind in ("struct", "enum"):
                r = re.search(r"((?:#\[[^\]]*\]\s*|///[^\n]*\n\s*)*)(?:pub(?:\([^)]*\))?\s+)?" + kind + r"\s+" + re.escape(name) + r"\b(<[^>]*>)?\s*([{(;])", text)
                if r:
                    attrs = r.group(1)
                    if r.group(3) != "{":
                        return kind, attrs, "", m
                    o = r.end() - 1
                    return kind, attrs, text[o + 1:close(text, o)], m
        return None

    def sample(self, mod, ty, field="", depth=0):
        ty = re.sub(r"\s+", "", ty)
        if depth > 6:
            return None
        if ty.startswith("Option<"):
            return self.sample(mod, inner(ty), field, depth + 1)
        if ty.startswith("Box<"):
            return self.sample(mod, inner(ty), field, depth + 1)
        if ty.startswith("Vec<") or ty.startswith("BTreeSet<") or ty.startswith("HashSet<") or ty.startswith("["):
            return []
        if ty.startswith("HashMap<") or ty.startswith("BTreeMap<") or ty in ("Value", "serde_json::Value", "Map<String,Value>"):
            return {}
        base = ty.split("::")[-1].split("<")[0]
        f = field.lower()
        if base in ("String", "str", "&str", "Cow"):
            return string_for(f)
        if base in ("i8", "i16", "i32", "i64", "u8", "u16", "u32", "u64", "usize", "isize", "Won", "Money"):
            return int_for(f)
        if base in ("f32", "f64"):
            return 1.0
        if base == "bool":
            return True
        if base == "Uuid":
            return "{{uuid:%s}}" % (field or "id")
        if base == "NaiveDate":
            return "{{date:+7}}"
        if base in ("DateTime", "OffsetDateTime"):
            return "{{datetime:+7}}"
        if base == "NaiveTime":
            return "10:00:00"
        if base == "IpAddr":
            return "127.0.0.1"
        t = self.find(mod, base)
        if not t:
            return string_for(f)
        kind, attrs, body, tmod = t
        if kind == "enum":
            return self.enum_sample(attrs, body, tmod, depth)
        return self.struct_sample(attrs, body, tmod, depth)

    def enum_sample(self, attrs, body, mod, depth):
        rename_all = re.search(r'rename_all\s*=\s*"([^"]+)"', attrs)
        tag = re.search(r'tag\s*=\s*"([^"]+)"', attrs)
        variants = [v.strip() for v in split(strip_comments(body), ",") if v.strip()]
        if not variants:
            return "x"
        v = variants[0]
        v_attrs = "".join(re.findall(r"#\[[^\]]*\]", v))
        v = re.sub(r"#\[[^\]]*\]\s*", "", v).strip()
        name = re.match(r"\w+", v).group()
        rn = re.search(r'rename\s*=\s*"([^"]+)"', v_attrs)
        wire = rn.group(1) if rn else case(name, rename_all.group(1) if rename_all else None)
        if tag and "{" in v:
            obj = self.fields_sample(v[v.index("{") + 1:v.rindex("}")], mod, depth, rename_all=None)
            obj[tag.group(1)] = wire
            return obj
        return wire

    def struct_sample(self, attrs, body, mod, depth):
        rename_all = re.search(r'rename_all\s*=\s*"([^"]+)"', attrs)
        return self.fields_sample(body, mod, depth, rename_all.group(1) if rename_all else None)

    def fields_sample(self, body, mod, depth, rename_all=None):
        out = {}
        for fld in split(strip_comments(body), ","):
            fld = fld.strip()
            if not fld:
                continue
            fattrs = " ".join(re.findall(r"#\[([^\]]*)\]", fld))
            decl = re.sub(r"#\[[^\]]*\]\s*", "", fld).strip()
            m = re.match(r"(?:pub(?:\([^)]*\))?\s+)?(\w+)\s*:\s*(.+)$", decl, re.S)
            if not m:
                continue
            name, ty = m.group(1), m.group(2).strip()
            if "skip_deserializing" in fattrs or "skip" == fattrs.strip():
                continue
            if "flatten" in fattrs:
                v = self.sample(mod, ty, name, depth + 1)
                if isinstance(v, dict):
                    out.update(v)
                continue
            optional = ty.replace(" ", "").startswith("Option<") or re.search(r"\bdefault\b", fattrs) is not None
            if optional:
                continue
            rn = re.search(r'rename\s*=\s*"([^"]+)"', fattrs)
            wire = rn.group(1) if rn else case(name, rename_all)
            out[wire] = self.sample(mod, ty, name, depth + 1)
        return out


def case(name, rule):
    words = re.findall(r"[A-Z][a-z0-9]*|[a-z0-9]+", name)
    if rule is None:
        return name
    low = [w.lower() for w in words]
    return {"snake_case": "_".join(low), "lowercase": "".join(low), "UPPERCASE": "".join(low).upper(),
            "SCREAMING_SNAKE_CASE": "_".join(low).upper(), "kebab-case": "-".join(low),
            "camelCase": low[0] + "".join(w.title() for w in low[1:]) if low else name,
            "PascalCase": "".join(w.title() for w in low)}.get(rule, name)


def string_for(f):
    table = [("phone", "01012345678"), ("email", "replay@example.com"), ("password", "Replay-Passw0rd-2026!"), ("url", "https://example.com/replay"),
             ("date", "{{date:+7}}"), ("time", "10:00"), ("color", "#123456"), ("locale", "ko"), ("lang", "ko"), ("currency", "KRW"),
             ("district", "11680"), ("service", "move_in"), ("code", "replay"), ("kind", "notice"), ("host", "replay.example.com"),
             ("token", "replay-token"), ("name", "Replay"), ("title", "Replay"), ("body", "replay body"), ("text", "replay text"),
             ("address", "서울 강남구 테헤란로 1"), ("reason", "replay"), ("memo", "replay"), ("note", "replay"), ("message", "replay")]
    for k, v in table:
        if k in f:
            return v
    return "replay"


def int_for(f):
    table = [("hour", 10), ("amount", 10000), ("price", 10000), ("total", 10000), ("rating", 5), ("limit", 10), ("year", 2026),
             ("month", 11), ("day", 1), ("count", 1), ("percent", 10), ("bps", 1000), ("minutes", 30), ("days", 7)]
    for k, v in table:
        if k in f:
            return v
    return 1


# ---------------------------------------------------------------- main

def main():
    backend, out_path = sys.argv[1], sys.argv[2]
    crate = Crate([("crate", os.path.join(backend, "crates/api/src")), ("domain", os.path.join(backend, "crates/domain/src"))])
    routes = Routes(crate)
    routes.scan_fn("crate::routes", "router", "")
    types = Types(crate)
    with open(os.path.join(backend, "crates/api/openapi.json"), encoding="utf-8") as f:
        spec = json.load(f)
    ops = []
    for method, path, mod, handler, replayable in sorted(routes.out, key=lambda r: (r[1], r[0])):
        info, hmod = handler_info(crate, mod, handler)
        op_id = (spec["paths"].get(path, {}).get(method.lower()) or {}).get("operationId")
        entry = {"method": method, "path": path, "operationId": op_id, "inSpec": op_id is not None or method.lower() in spec["paths"].get(path, {}),
                 "handler": info["handler"], "role": info["role"] or "none", "replayable": replayable, "stepup": info["stepup"],
                 "bodyKind": info["body_kind"], "bodyOptional": info["body_optional"]}
        if info["body"]:
            entry["bodyType"] = info["body"]
            entry["body"] = types.sample(hmod, info["body"], "")
        if info["query"]:
            entry["queryType"] = info["query"]
            q = types.sample(hmod, info["query"], "")
            entry["query"] = q if isinstance(q, dict) else {}
        ops.append(entry)
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        json.dump({"generatedFrom": "routes::router in the Rust api crate", "count": len(ops), "ops": ops}, f, ensure_ascii=False, indent=1, sort_keys=True)
        f.write("\n")
    print("%d operations" % len(ops))


if __name__ == "__main__":
    main()
