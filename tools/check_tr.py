#!/usr/bin/env python3
"""Russian coverage of the app's tr("English", "한국어") strings.

The app's UI text is written in place as tr(en, ko) in ~130 Kotlin files. Russian lives in one dictionary,
tools/i18n/ru.json (English key -> Russian), from which this script generates
app/src/main/java/com/phoneuse/i18n/LangRu.kt. At run time tr() looks the English string up there.

Kotlin fills string templates ("$n files", "${a.b} ok") before tr() is called, so such strings cannot be
found by their text. This script turns each English argument into a *template*: literal text with holes
where Kotlin substitutes values (also "%d" of String.format). A key with holes is written with markers {0}, {1}, ... in ru.json; the
Russian value uses the same markers, in any order. LangRu.kt turns these into regular expressions that
capture the substituted values and put them into the Russian text (i18n/Russian.kt).

Usage:
  python3 tools/check_tr.py              check: print counts, exit 1 if a string has no Russian or
                                         LangRu.kt is out of date
  python3 tools/check_tr.py --stats      also print the analysis of all tr( calls
  python3 tools/check_tr.py --missing F  write the untranslated keys to F as JSON (for translating)
  python3 tools/check_tr.py --generate   regenerate LangRu.kt from ru.json (drops keys no longer used)
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app/src/main/java/com/phoneuse")
DICT = os.path.join(ROOT, "tools/i18n/ru.json")
OUT_KT = os.path.join(SRC, "i18n/LangRu.kt")

HOLE = "\x00"  # a hole in an extracted template
MIN_LITERAL = 3  # a template with fewer literal characters matches numbers only (would match too much)

# ---------------------------------------------------------------------------------------------------------
# Kotlin tokenizer: enough of the language to find calls, string literals and their templates.
# ---------------------------------------------------------------------------------------------------------

ESC = {"n": "\n", "t": "\t", "r": "\r", "b": "\b", "\\": "\\", '"': '"', "'": "'", "$": "$", "0": "\0"}


class Tok:
    __slots__ = ("kind", "val", "pos", "parts", "raw")

    def __init__(self, kind, val, pos, parts=None, raw=False):
        self.kind, self.val, self.pos, self.parts, self.raw = kind, val, pos, parts, raw

    def __repr__(self):
        return f"{self.kind}:{self.val!r}"


IDENT = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
NUM = re.compile(r"0[xX][0-9a-fA-F_]+[uUlL]*|[0-9][0-9_]*(\.[0-9_]+)?([eE][+-]?[0-9]+)?[fFdDuUlL]*")
OPS = ["?:", "?.", "!!", "->", "::", "==", "!=", "<=", ">=", "&&", "||", "+=", "-=", "..", "++", "--"]


def _template_expr(src, i):
    """src[i] is the '{' after '$'; returns (expr_source, index after the closing '}')."""
    depth, j = 0, i
    while j < len(src):
        c = src[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return src[i + 1 : j], j + 1
        elif c == '"':
            if src.startswith('"""', j):
                end = src.find('"""', j + 3)
                j = end + 3
                continue
            j += 1
            while j < len(src) and src[j] != '"':
                if src[j] == "\\":
                    j += 1
                elif src[j] == "$" and j + 1 < len(src) and src[j + 1] == "{":
                    _, j = _template_expr(src, j + 1)
                    continue
                j += 1
        elif c == "'":
            j += 1
            while j < len(src) and src[j] != "'":
                if src[j] == "\\":
                    j += 1
                j += 1
        j += 1
    raise ValueError("unterminated ${")


def _hole_or_text(expr):
    e = expr.strip()
    if e in ("'$'", '"$"'):
        return ("t", "$")
    return ("h", e)


def tokenize(src):
    toks, i, n = [], 0, len(src)
    while i < n:
        c = src[i]
        if c == "\n":
            toks.append(Tok("nl", "\n", i))
            i += 1
        elif c in " \t\r\f":
            i += 1
        elif src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j
        elif src.startswith("/*", i):
            depth, j = 1, i + 2
            while j < n and depth:
                if src.startswith("/*", j):
                    depth, j = depth + 1, j + 2
                elif src.startswith("*/", j):
                    depth, j = depth - 1, j + 2
                else:
                    j += 1
            i = j
        elif src.startswith('"""', i):
            j, parts, buf = i + 3, [], []
            while True:
                if src.startswith('"""', j) and not src.startswith('""""', j):
                    break
                if src.startswith('""""', j):  # a quote right before the closing """
                    buf.append('"')
                    j += 1
                    continue
                ch = src[j]
                if ch == "$" and j + 1 < n and src[j + 1] == "{":
                    expr, j = _template_expr(src, j + 1)
                    kind, v = _hole_or_text(expr)
                    if kind == "t":
                        buf.append(v)
                    else:
                        parts.append(("t", "".join(buf)))
                        buf = []
                        parts.append((kind, v))
                    continue
                if ch == "$" and IDENT.match(src, j + 1):
                    m = IDENT.match(src, j + 1)
                    parts.append(("t", "".join(buf)))
                    buf = []
                    parts.append(("h", m.group(0)))
                    j = m.end()
                    continue
                buf.append(ch)
                j += 1
            parts.append(("t", "".join(buf)))
            toks.append(Tok("str", None, i, [p for p in parts if p != ("t", "")], raw=True))
            i = j + 3
        elif c == '"':
            j, parts, buf = i + 1, [], []
            while src[j] != '"':
                ch = src[j]
                if ch == "\\":
                    nx = src[j + 1]
                    if nx == "u":
                        buf.append(chr(int(src[j + 2 : j + 6], 16)))
                        j += 6
                    else:
                        buf.append(ESC.get(nx, nx))
                        j += 2
                    continue
                if ch == "$" and src[j + 1] == "{":
                    expr, j = _template_expr(src, j + 1)
                    kind, v = _hole_or_text(expr)
                    if kind == "t":
                        buf.append(v)
                    else:
                        parts.append(("t", "".join(buf)))
                        buf = []
                        parts.append((kind, v))
                    continue
                if ch == "$" and IDENT.match(src, j + 1):
                    m = IDENT.match(src, j + 1)
                    parts.append(("t", "".join(buf)))
                    buf = []
                    parts.append(("h", m.group(0)))
                    j = m.end()
                    continue
                buf.append(ch)
                j += 1
            parts.append(("t", "".join(buf)))
            toks.append(Tok("str", None, i, [p for p in parts if p != ("t", "")]))
            i = j + 1
        elif c == "'":
            j = i + 1
            if src[j] == "\\":
                j += 2
                while src[j] != "'":
                    j += 1
            else:
                j += 1
            toks.append(Tok("char", src[i : j + 1], i))
            i = j + 1
        elif c == "`":
            j = src.find("`", i + 1)
            toks.append(Tok("id", src[i + 1 : j], i))
            i = j + 1
        elif IDENT.match(src, i):
            m = IDENT.match(src, i)
            toks.append(Tok("id", m.group(0), i))
            i = m.end()
        elif c.isdigit():
            m = NUM.match(src, i)
            toks.append(Tok("num", m.group(0), i))
            i = m.end()
        else:
            for op in OPS:
                if src.startswith(op, i):
                    toks.append(Tok("op", op, i))
                    i += len(op)
                    break
            else:
                toks.append(Tok("op", c, i))
                i += 1
    return toks


OPEN, CLOSE = {"(": ")", "[": "]", "{": "}"}, {")", "]", "}"}


def match_close(toks, i):
    """toks[i] opens a bracket; returns the index of its closing bracket."""
    depth = 0
    for j in range(i, len(toks)):
        v = toks[j].val
        if toks[j].kind == "op":
            if v in OPEN:
                depth += 1
            elif v in CLOSE:
                depth -= 1
                if depth == 0:
                    return j
    raise ValueError("unbalanced")


def split_args(toks):
    """Splits a token list (inside parentheses) on top-level commas."""
    args, cur, depth = [], [], 0
    for t in toks:
        if t.kind == "op" and t.val in OPEN:
            depth += 1
        elif t.kind == "op" and t.val in CLOSE:
            depth -= 1
        if depth == 0 and t.kind == "op" and t.val == ",":
            args.append(cur)
            cur = []
        else:
            cur.append(t)
    if any(t.kind != "nl" for t in cur):
        args.append(cur)
    return args


def strip_nl(ts):
    return [t for t in ts if t.kind != "nl"]


# ---------------------------------------------------------------------------------------------------------
# Evaluating the English argument: a set of templates (tuples of text and HOLE parts).
# ---------------------------------------------------------------------------------------------------------

MAX_ALTS = 64


class Ctx:
    def __init__(self, files):
        self.files = files  # path -> (src, toks)
        self.decls = {}  # name -> list of (path, tok index of '=' , end index)
        self.indirect = 0
        for path, (_, toks) in files.items():
            for i, t in enumerate(toks):
                if t.kind == "id" and t.val in ("val", "var") and i + 1 < len(toks) and toks[i + 1].kind == "id":
                    name = toks[i + 1].val
                    j = i + 2
                    # skip ": Type" and "get()" up to "="
                    k = j
                    while k < len(toks) and toks[k].kind != "nl" and not (toks[k].kind == "op" and toks[k].val in ("=", ")", ",", "{", "}")):
                        k += 1
                    if k < len(toks) and toks[k].kind == "op" and toks[k].val == "=":
                        self.decls.setdefault(name, []).append((path, k + 1, t.pos))

    def resolve(self, name, path, pos, depth):
        cands = self.decls.get(name, [])
        same = [c for c in cands if c[0] == path]
        if same:
            before = [c for c in same if c[2] < pos]
            pick = (before or same)[-1]
        elif len(cands) == 1 or len({self._first_tokens(c) for c in cands}) == 1 and cands:
            pick = cands[0]
        else:
            return None
        toks = self.files[pick[0]][1]
        expr = statement(toks, pick[1])
        return eval_expr(expr, self, pick[0], toks[pick[1]].pos if pick[1] < len(toks) else 0, depth + 1)

    def _first_tokens(self, c):
        toks = self.files[c[0]][1]
        return tuple(t.val for t in strip_nl(statement(toks, c[1]))[:8] if t.kind != "str")


CONT_AFTER = {"+", "-", "*", "/", "?:", "=", "->", ",", "(", "[", "{", "&&", "||", ".", "?.", "!!x"}
CONT_BEFORE = {".", "?.", "?:", "&&", "||", ")", "]", "}"}


def statement(toks, i):
    """Tokens of the expression starting at toks[i] up to the end of its statement."""
    out, depth, j = [], 0, i
    while j < len(toks):
        t = toks[j]
        if t.kind == "op" and t.val in OPEN:
            depth += 1
        elif t.kind == "op" and t.val in CLOSE:
            if depth == 0:
                break
            depth -= 1
        if depth == 0:
            if t.kind == "op" and t.val in (";",):
                break
            if t.kind == "op" and t.val == "," :
                break
            if t.kind == "nl":
                prev = next((x for x in reversed(out) if x.kind != "nl"), None)
                nxt = next((x for x in toks[j + 1 :] if x.kind != "nl"), None)
                cont = (prev is not None and prev.kind == "op" and prev.val in CONT_AFTER) or (
                    nxt is not None and ((nxt.kind == "op" and nxt.val in CONT_BEFORE - {")", "]", "}"}) or (nxt.kind == "id" and nxt.val == "else"))
                )
                if not cont and out:
                    break
        out.append(t)
        j += 1
    return out


def concat(a, b):
    out = set()
    for x in a:
        for y in b:
            out.add(norm(x + y))
            if len(out) > MAX_ALTS:
                return out
    return out


def norm(parts):
    """Merges adjacent text parts and adjacent holes."""
    out = []
    for p in parts:
        if p == HOLE:
            if out and out[-1] == HOLE:
                continue
            out.append(HOLE)
        elif p:
            if out and out[-1] != HOLE:
                out[-1] = out[-1] + p
            else:
                out.append(p)
    return tuple(out)


UNKNOWN = {(HOLE,)}


def split_top(ts, sep_vals):
    parts, cur, depth = [], [], 0
    for t in ts:
        if t.kind == "op" and t.val in OPEN:
            depth += 1
        elif t.kind == "op" and t.val in CLOSE:
            depth -= 1
        if depth == 0 and ((t.kind == "op" and t.val in sep_vals)):
            parts.append(cur)
            cur = []
        else:
            cur.append(t)
    parts.append(cur)
    return parts


def eval_expr(ts, ctx, path, pos, depth=0):
    raw = [t for t in ts]
    while raw and raw[0].kind == "nl":
        raw = raw[1:]
    if raw and raw[0].kind == "id" and raw[0].val == "when":  # branches are separated by newlines: keep them
        k = 1
        while raw[k].kind == "nl":
            k += 1
        if raw[k].val == "(":
            k = match_close(raw, k) + 1
        while raw[k].kind == "nl":
            k += 1
        if raw[k].val == "{":
            return eval_when(raw[k + 1 : match_close(raw, k)], ctx, path, pos, depth)
    ts = strip_nl(ts)
    if not ts or depth > 6:
        return UNKNOWN
    # if (cond) A else B
    if ts[0].kind == "id" and ts[0].val == "if" and len(ts) > 1 and ts[1].val == "(":
        c = match_close(ts, 1)
        rest = ts[c + 1 :]
        then, els = split_else(rest)
        return eval_branch(then, ctx, path, pos, depth) | (eval_branch(els, ctx, path, pos, depth) if els else UNKNOWN)
    if ts[0].kind == "id" and ts[0].val == "when":
        k = 1
        if ts[k].val == "(":
            k = match_close(ts, k) + 1
        if ts[k].val == "{":
            body = ts[k + 1 : match_close(ts, k)]
            return eval_when(body, ctx, path, pos, depth)
    elv = split_top(ts, {"?:"})
    if len(elv) > 1:
        out = set()
        for e in elv:
            out |= eval_expr(e, ctx, path, pos, depth)
        return out
    terms = split_top(ts, {"+"})
    if len(terms) > 1 and all(terms):
        acc = {()}
        for term in terms:
            acc = concat(acc, eval_term(term, ctx, path, pos, depth))
        return acc
    return eval_term(ts, ctx, path, pos, depth)


def split_else(ts):
    depth = 0
    for i, t in enumerate(ts):
        if t.kind == "op" and t.val in OPEN:
            depth += 1
        elif t.kind == "op" and t.val in CLOSE:
            depth -= 1
        if depth == 0 and t.kind == "id" and t.val == "else":
            return ts[:i], ts[i + 1 :]
    return ts, None


def eval_branch(ts, ctx, path, pos, depth):
    ts = strip_nl(ts)
    if ts and ts[0].val == "{" and match_close(ts, 0) == len(ts) - 1:
        return UNKNOWN  # a block: its value is its last expression; rare in tr( arguments
    return eval_expr(ts, ctx, path, pos, depth)


def eval_when(body, ctx, path, pos, depth):
    # branches are "conditions -> expression" separated by newlines at depth 0
    out, depth0, cur, lines = set(), 0, [], []
    for t in body:
        if t.kind == "op" and t.val in OPEN:
            depth0 += 1
        elif t.kind == "op" and t.val in CLOSE:
            depth0 -= 1
        if depth0 == 0 and t.kind == "nl":
            lines.append(cur)
            cur = []
        else:
            cur.append(t)
    lines.append(cur)
    # join continuation lines: a line without "->" belongs to the previous branch
    branches = []
    for ln in lines:
        if not ln:
            continue
        if any(t.kind == "op" and t.val == "->" for t in ln) or not branches:
            branches.append(ln)
        else:
            branches[-1] = branches[-1] + ln
    for br in branches:
        for i, t in enumerate(br):
            if t.kind == "op" and t.val == "->":
                out |= eval_branch(br[i + 1 :], ctx, path, pos, depth)
                break
    return out or UNKNOWN


CONST = re.compile(r"^(?:[A-Za-z_][A-Za-z0-9_]*\.)*[A-Z][A-Z0-9_]+$")
TRANSPARENT_CALLS = {"trimIndent", "trimMargin", "trim", "toString"}


def eval_term(ts, ctx, path, pos, depth):
    ts = strip_nl(ts)
    if not ts:
        return UNKNOWN
    # ( expr )
    if ts[0].val == "(" and ts[0].kind == "op" and match_close(ts, 0) == len(ts) - 1:
        return eval_expr(ts[1:-1], ctx, path, pos, depth)
    if ts[0].kind == "str":
        base = {()}
        for p in ts[0].parts:
            if p[0] == "t":
                base = concat(base, {(p[1],)})
            elif CONST.match(p[1]):  # "${Foo.SOME_TEXT} ...": a constant is known text
                v = ctx.resolve(p[1].split(".")[-1], path, pos, depth)
                base = concat(base, v if v and all(HOLE not in x for x in v) else {(HOLE,)})
            else:  # "${if (n == 1) "" else "s"}": a choice between plain texts becomes alternatives
                try:
                    v = eval_expr(tokenize(p[1]), ctx, path, pos, depth + 1)
                except (ValueError, IndexError):
                    v = None
                ok = v and len(v) <= 8 and all(HOLE not in x for x in v)
                base = concat(base, v if ok else {(HOLE,)})
        rest = ts[1:]
        return apply_suffix(base, rest, ts[0].raw)
    if ts[0].kind == "id":
        # qualified name: A.B.C, possibly followed by .getValue(...), [...], .trimIndent()
        k, name = 0, None
        while k < len(ts) and ts[k].kind == "id":
            name = ts[k].val
            if k + 1 < len(ts) and ts[k + 1].val == "." and k + 2 < len(ts) and ts[k + 2].kind == "id" and not (
                k + 3 < len(ts) and ts[k + 3].val == "("
            ):
                k += 2
                continue
            break
        rest = ts[k + 1 :]
        if name and name[0].isupper() and not rest and not ctx.decls.get(name):
            return UNKNOWN
        if rest and rest[0].val == "(" and k == 0 and name in ("mapOf", "listOf", "setOf", "arrayOf", "linkedMapOf", "hashMapOf"):
            c = match_close(rest, 0)
            out = set()
            for a in split_args(rest[1:c]):
                for j, x in enumerate(a):  # K to V: the value
                    if x.kind == "id" and x.val == "to":
                        a = a[j + 1 :]
                        break
                out |= eval_expr(a, ctx, path, pos, depth)
            return apply_suffix(out, rest[c + 1 :], False) if out else UNKNOWN
        if rest and rest[0].val == "(":  # a function call
            return UNKNOWN
        val = ctx.resolve(name, path, pos, depth)
        if val is None:
            ctx.indirect += 1
            return UNKNOWN
        # map lookups: NAME.getValue(x) / NAME[x] / NAME.get(x)
        if rest and (rest[0].val == "[" or (rest[0].val == "." and len(rest) > 1 and rest[1].val in ("getValue", "get", "getOrDefault"))):
            return val
        return apply_suffix(val, rest, False)
    return UNKNOWN


def apply_suffix(vals, rest, raw):
    i = 0
    while i + 1 < len(rest) and rest[i].val == "." and rest[i + 1].kind == "id":
        fn = rest[i + 1].val
        if fn == "format":
            vals = {format_t(v) for v in vals}
            i += 2
            if i < len(rest) and rest[i].val == "(":
                i = match_close(rest, i) + 1
            continue
        if fn not in TRANSPARENT_CALLS:
            return UNKNOWN
        if fn == "trimIndent":
            vals = {trim_indent_t(v) for v in vals}
        elif fn == "trim":
            vals = {strip_t(v) for v in vals}
        i += 2
        if i < len(rest) and rest[i].val == "(":
            i = match_close(rest, i) + 1
    if i < len(rest):
        return UNKNOWN
    return vals


FMT = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]")


def format_t(parts):
    """String.format: each %-specifier becomes a hole, %% a percent sign."""
    out = []
    for p in parts:
        if p == HOLE:
            out.append(HOLE)
            continue
        last = 0
        for m in FMT.finditer(p):
            out.append(p[last : m.start()])
            out.append("%" if m.group(0) == "%%" else ("\n" if m.group(0) == "%n" else HOLE))
            last = m.end()
        out.append(p[last:])
    return norm(out)


def trim_indent_t(parts):
    s = "".join(p if p != HOLE else HOLE for p in parts)
    lines = s.split("\n")
    if lines and not lines[0].strip():
        lines = lines[1:]
    if lines and not lines[-1].strip():
        lines = lines[:-1]
    ind = min((len(l) - len(l.lstrip()) for l in lines if l.strip()), default=0)
    s = "\n".join(l[ind:] for l in lines)
    return tuple(x for x in re.split("(\x00)", s) if x)


def strip_t(parts):
    s = "".join(parts).strip()
    return tuple(x for x in re.split("(\x00)", s) if x)


# ---------------------------------------------------------------------------------------------------------
# Finding the strings
# ---------------------------------------------------------------------------------------------------------

HANGUL = re.compile(r"[가-힣ㄱ-ㆎ]")


def load_files():
    files = {}
    for dirpath, _, names in os.walk(SRC):
        for nm in sorted(names):
            if nm.endswith(".kt"):
                p = os.path.join(dirpath, nm)
                with open(p, encoding="utf-8") as f:
                    src = f.read()
                files[os.path.relpath(p, ROOT)] = (src, tokenize(src))
    return files


def find_calls(files):
    """Yields (path, line, english-argument tokens) for every tr( call."""
    for path, (src, toks) in sorted(files.items()):
        if path.endswith("i18n/Lang.kt") or path.endswith("i18n/LangRu.kt"):
            continue
        for i, t in enumerate(toks):
            if t.kind != "id" or t.val != "tr" or i + 1 >= len(toks) or toks[i + 1].val != "(":
                continue
            prev = toks[i - 1] if i else None
            if prev is not None and prev.kind == "id" and prev.val == "fun":
                continue
            if prev is not None and prev.val in (".", "?.") and not (i >= 2 and toks[i - 2].val == "i18n"):
                continue
            c = match_close(toks, i + 1)
            args = split_args(toks[i + 2 : c])
            if len(args) != 2:
                continue
            yield path, src.count("\n", 0, t.pos) + 1, t.pos, args[0]


def class_ranges(toks):
    """(name, body start, body end) for every class/object/interface body in a file."""
    out = []
    for i, t in enumerate(toks):
        if t.kind == "id" and t.val in ("class", "object") and i + 1 < len(toks) and toks[i + 1].kind == "id":
            j = i + 2
            depth = 0
            while j < len(toks):  # skip the constructor and supertypes up to the body
                v = toks[j].val
                if toks[j].kind == "op" and v == "(":
                    j = match_close(toks, j) + 1
                    continue
                if toks[j].kind == "op" and v == "{":
                    out.append((toks[i + 1].val, j, match_close(toks, j)))
                    break
                if toks[j].kind == "id" and v in ("class", "fun", "val", "var", "object") or (toks[j].kind == "op" and v in ("}", ";")):
                    break
                j += 1
    return out


def find_pairs(files, indirect_classes):
    """English literals passed next to a Korean literal to the constructor (or enum entries) of a class whose
    tr(en, ko) takes its arguments from constructor parameters."""
    out = set()
    for path, (_, toks) in files.items():
        if path.endswith("i18n/LangRu.kt"):
            continue
        ranges = [r for r in class_ranges(toks) if r[0] in indirect_classes]
        for i, t in enumerate(toks):
            if not (t.kind == "op" and t.val == "(" and i and toks[i - 1].kind == "id"):
                continue
            callee = toks[i - 1].val
            inside = any(a < i < b for _, a, b in ranges)
            if callee not in indirect_classes and not inside:
                continue
            c = match_close(toks, i)
            args = [strip_nl(a) for a in split_args(toks[i + 1 : c])]
            for a, b in zip(args, args[1:]):
                if len(a) >= 1 and len(b) >= 1 and b[-1].kind == "str" and HANGUL.search(text_of(b[-1])):
                    aa = a[2:] if len(a) > 2 and a[1].val == "=" else a  # named argument: en = "..."
                    if len(aa) == 1 and aa[0].kind == "str" and not HANGUL.search(text_of(aa[0])):
                        out.add(norm([p[1] if p[0] == "t" else HOLE for p in aa[0].parts]))
    return out


def text_of(tok):
    return "".join(p[1] for p in tok.parts if p[0] == "t")


def to_key(tpl):
    k, n = [], 0
    for p in tpl:
        if p == HOLE:
            k.append("{%d}" % n)
            n += 1
        else:
            k.append(p.replace("{", "{{").replace("}", "}}"))
    return "".join(k)


def holes(tpl):
    return sum(1 for p in tpl if p == HOLE)


def literal_letters(tpl):
    return sum(1 for p in tpl if p != HOLE for ch in p if ch.isalpha())


def literal_chars(tpl):
    return sum(1 for p in tpl if p != HOLE for ch in p if not ch.isspace())


def needs_translation(tpl):
    """Pure holes and strings with no letters (", ", " · ") stay as they are."""
    return literal_letters(tpl) > 0


def collect():
    files = load_files()
    ctx = Ctx(files)
    stats = {"calls": 0, "files": set(), "plain": 0, "template": 0, "multiline": 0, "dynamic": 0, "branches": 0}
    keys = {}  # key -> template
    dynamic_sites = []
    indirect_classes = set()
    for path, line, pos, arg in find_calls(files):
        stats["calls"] += 1
        stats["files"].add(path)
        vals = eval_expr(arg, ctx, path, pos)
        if len(vals) > 1:
            stats["branches"] += 1
        good = [v for v in vals if v != (HOLE,)]
        if not good:
            stats["dynamic"] += 1
            dynamic_sites.append(f"{path}:{line}")
            toks = files[path][1]
            for name, a, b in class_ranges(toks):
                if toks[a].pos < pos < toks[b].pos:
                    indirect_classes.add(name)
        elif any(holes(v) for v in good):
            stats["template"] += 1
        else:
            stats["plain"] += 1
        if any("\n" in p for v in good for p in v if p != HOLE):
            stats["multiline"] += 1
        for v in good:
            if needs_translation(v):
                keys[to_key(v)] = v
    pairs = find_pairs(files, indirect_classes)
    for v in pairs:
        if v != (HOLE,) and needs_translation(v):
            keys.setdefault(to_key(v), v)
    stats["files"] = len(stats["files"])
    return keys, stats, dynamic_sites, ctx.indirect


# ---------------------------------------------------------------------------------------------------------
# Generating LangRu.kt
# ---------------------------------------------------------------------------------------------------------

MARK = re.compile(r"\{(\d+)\}")


def key_parts(key):
    """'{0} files' -> ['', 0, ' files'] (text, hole index, text, ...)."""
    out, buf, i = [], [], 0
    while i < len(key):
        if key.startswith("{{", i):
            buf.append("{")
            i += 2
        elif key.startswith("}}", i):
            buf.append("}")
            i += 2
        else:
            m = MARK.match(key, i)
            if m:
                out.append("".join(buf))
                buf = []
                out.append(int(m.group(1)))
                i = m.end()
            else:
                buf.append(key[i])
                i += 1
    out.append("".join(buf))
    return out


def kt(s):
    r = []
    for ch in s:
        if ch == "\\":
            r.append("\\\\")
        elif ch == '"':
            r.append('\\"')
        elif ch == "$":
            r.append("\\$")
        elif ch == "\n":
            r.append("\\n")
        elif ch == "\t":
            r.append("\\t")
        elif ch == "\r":
            r.append("\\r")
        elif ord(ch) < 0x20:
            r.append("\\u%04x" % ord(ch))
        else:
            r.append(ch)
    return '"' + "".join(r) + '"'


def validate(key, ru):
    """The Russian may leave out a hole (English plural endings such as "s") but may not invent one."""
    errs = []
    kh = {p for p in key_parts(key) if isinstance(p, int)}
    rh = {p for p in key_parts(ru) if isinstance(p, int)}
    if not rh <= kh:
        errs.append(f"unknown placeholder in Russian: {key!r} -> {ru!r}")
    if key.count("\n") and ru.count("\n") != key.count("\n"):
        errs.append(f"line breaks differ: {key[:60]!r}")
    if key.strip() and not ru.strip():
        errs.append(f"empty Russian for {key[:60]!r}")
    lead = lambda x: x[: len(x) - len(x.lstrip(" "))]
    trail = lambda x: x[len(x.rstrip(" ")) :]
    if lead(key) != lead(ru) or trail(key) != trail(ru):
        errs.append(f"leading/trailing spaces differ: {key!r} -> {ru!r}")
    return errs


CHUNK = 120


def generate(entries, weak):
    plain = sorted((k, v) for k, v in entries.items() if not any(isinstance(p, int) for p in key_parts(k)))
    tpl = sorted((k, v) for k, v in entries.items() if any(isinstance(p, int) for p in key_parts(k)))
    out = [
        "// GENERATED by tools/check_tr.py from tools/i18n/ru.json. Do not edit by hand:",
        "// change ru.json and run `python3 tools/check_tr.py --generate`.",
        "package com.phoneuse.i18n",
        "",
        "/**",
        " * Russian for the English side of tr(en, ko). Exact strings, and templates whose {N} marks a value Kotlin",
        " * put in before tr() was called ({{ and }} are literal braces). A template flagged \"n\" matches numbers only.",
        " * Split into small functions to keep each under the JVM method size limit.",
        " */",
        "internal object LangRuData {",
        "    fun exact(m: HashMap<String, String>) {",
    ]
    for i in range(0, len(plain), CHUNK):
        out.append(f"        exact{i // CHUNK}(m)")
    out.append("    }")
    out.append("")
    out.append("    /** Each item: English template, Russian template, flags. */")
    out.append("    fun templates(l: ArrayList<Array<String>>) {")
    for i in range(0, len(tpl), CHUNK):
        out.append(f"        templates{i // CHUNK}(l)")
    out.append("    }")
    for i in range(0, len(plain), CHUNK):
        out.append("")
        out.append(f"    private fun exact{i // CHUNK}(m: HashMap<String, String>) {{")
        for k, v in plain[i : i + CHUNK]:
            ru = v.replace("{{", "{").replace("}}", "}")
            out.append(f"        m[{kt(k.replace('{{', '{').replace('}}', '}'))}] = {kt(ru)}")
        out.append("    }")
    for i in range(0, len(tpl), CHUNK):
        out.append("")
        out.append(f"    private fun templates{i // CHUNK}(l: ArrayList<Array<String>>) {{")
        for k, v in tpl[i : i + CHUNK]:
            out.append(f"        l.add(arrayOf({kt(k)}, {kt(v)}, {kt('n' if k in weak else '')}))")
        out.append("    }")
    out.append("}")
    out.append("")
    return "\n".join(out)


def runtime_check(entries, weak):
    """Runs the same matching as Russian.kt: every template, filled with sample values, must come back as its
    own Russian (no other template may catch it first)."""
    tpls = []
    for k, v in sorted(entries.items()):
        parts = key_parts(k)
        if not any(isinstance(p, int) for p in parts):
            continue
        hole = r"(\d[\d,.]*)" if k in weak else r"([\s\S]*?)"
        rx = re.compile("".join(hole if isinstance(p, int) else re.escape(p) for p in parts))
        lits = [p for p in parts if isinstance(p, str)]
        tpls.append((sum(len(x) for x in lits), max(lits, key=len), rx, k, v))
    tpls.sort(key=lambda t: -t[0])  # Kotlin's sortedByDescending is stable too
    exact = {k for k in entries if not any(isinstance(p, int) for p in key_parts(k))}
    errs = []
    for _, _, _, k, v in tpls:
        sample = [str(7 + i) for i in range(10)]
        en = "".join(sample[p] if isinstance(p, int) else p for p in key_parts(k))
        want = "".join(sample[p] if isinstance(p, int) else p for p in key_parts(v))
        if en in exact:
            continue
        got = None
        for _, anchor, rx, k2, v2 in tpls:
            if anchor not in en:
                continue
            m = rx.fullmatch(en)
            if m:
                got = "".join(m.group(p + 1) if isinstance(p, int) else p for p in key_parts(v2))
                break
        if got != want:
            errs.append(f"template {k!r} is shadowed: {en!r} -> {got!r}, expected {want!r}")
    return errs


def resource_check():
    """Every translatable string in res/values/strings.xml has a Russian one in res/values-ru/strings.xml."""
    import xml.etree.ElementTree as ET

    res = os.path.join(ROOT, "app/src/main/res")
    names = lambda f: {e.get("name") for e in ET.parse(f).getroot() if e.tag == "string" and e.get("translatable") != "false"}
    base = names(os.path.join(res, "values/strings.xml"))
    try:
        ru = names(os.path.join(res, "values-ru/strings.xml"))
    except FileNotFoundError:
        ru = set()
    return sorted(base - ru)


def main(argv):
    keys, stats, dynamic_sites, indirect = collect()
    try:
        with open(DICT, encoding="utf-8") as f:
            ru = json.load(f)
    except FileNotFoundError:
        ru = {}

    templ_keys = [k for k, t in keys.items() if holes(t)]
    weak = {k for k in templ_keys if literal_chars(keys[k]) < MIN_LITERAL}
    missing = sorted(k for k in keys if k not in ru or not ru[k].strip())
    errors = []
    for k in sorted(keys):
        if k in ru and ru[k].strip():
            errors += validate(k, ru[k])

    print(f"tr( calls: {stats['calls']} in {stats['files']} files")
    print(f"  English side is plain text:          {stats['plain']}")
    print(f"  English side has templates ($x, ${{}}): {stats['template']}")
    print(f"  multi-line English text:             {stats['multiline']}")
    print(f"  several alternatives (if/when/map):  {stats['branches']}")
    print(f"  English side is only a value:        {stats['dynamic']}  (enum/constructor parameters: strings taken from")
    print(f"                                           their call sites; or a bare number, nothing to translate)")
    print(f"distinct English strings: {len(keys)}  (templates: {len(templ_keys)}, plain: {len(keys) - len(templ_keys)})")
    print(f"  short templates matched against numbers only: {len(weak)}")
    print(f"Russian entries: {len(ru)}; unused: {len(set(ru) - set(keys))}")
    if "--stats" in argv:
        print("English side only a value at:")
        for s in dynamic_sites:
            print("   ", s)
        print("short templates:", sorted(weak))
    if "--missing" in argv:
        f = argv[argv.index("--missing") + 1]
        with open(f, "w", encoding="utf-8") as fh:
            json.dump({k: "" for k in missing}, fh, ensure_ascii=False, indent=1)
        print(f"wrote {len(missing)} missing keys to {f}")

    entries = {k: ru[k] for k in keys if k in ru and ru[k].strip()}
    errors += runtime_check(entries, weak)
    text = generate(entries, weak)
    if "--generate" in argv:
        with open(OUT_KT, "w", encoding="utf-8") as fh:
            fh.write(text)
        used = {k: ru[k] for k in sorted(ru) if k in keys}
        os.makedirs(os.path.dirname(DICT), exist_ok=True)
        with open(DICT, "w", encoding="utf-8") as fh:
            json.dump(used, fh, ensure_ascii=False, indent=1)
            fh.write("\n")
        print(f"generated {os.path.relpath(OUT_KT, ROOT)} with {len(entries)} entries")
    try:
        with open(OUT_KT, encoding="utf-8") as fh:
            stale = fh.read() != text
    except FileNotFoundError:
        stale = True

    res_missing = resource_check()
    for e in errors:
        print("ERROR:", e)
    print(f"MISSING Russian: {len(missing)}")
    print(f"MISSING in res/values-ru/strings.xml: {len(res_missing)}" + (f" {res_missing}" if res_missing else ""))
    for k in missing[:30]:
        print("   ", repr(k)[:120])
    if stale:
        print("ERROR: LangRu.kt is out of date; run python3 tools/check_tr.py --generate")
    return 1 if (missing or errors or stale or res_missing) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
