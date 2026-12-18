#!/usr/bin/env python3
"""TOR009 formatting-only proof.

Compares every modified tracked .kt file against the baseline commit (default HEAD,
which is 35eb1d5 before the TOR009 working-tree formatting). Run from repo root:

    python3 workflow/tasks/TOR009/evidence/token_diff.py

Allowed canonicalizations (applied identically to old and new token streams):
  1. Whitespace, newlines and comments are not tokens.
  2. Import lines are compared as an unordered set; duplicate imports removed by
     ktlint's import-ordering are reported separately (same effective imports).
  3. Statement-separator semicolons are dropped (ktlint replaces ';' with newline).
  4. Trailing commas before ')', ']', '}', '>' (also '>>'/'>>>'), ';' and '->'
     are dropped (ktlint trailing comma rules and when-entry condition commas).
  5. Outer braces immediately after '->', 'if (...)', 'for (...)',
     'while (...)', 'else' or 'do' are dropped on both sides (ktlint bracing rules
     for when-entry / if-else / multiline-loop bodies).
  6. Explicit ': Unit' immediately before '{' or '=' is dropped (no-unit-return
     and ktlint's explicit Unit on expression-body overrides).
  7. A single-return/throw block function body is canonicalized to expression-body
     form: ') [: Type] { return X }' -> ') [: Type] = X' and
     ') [: Type] { throw X }' -> ') [: Type] = throw X' (function-expression-body).
No other normalization is applied. String, char and raw-string literal token
sequences are required to be byte-identical (no normalization).
"""
import difflib
import re
import subprocess
import sys
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
BASE = sys.argv[1] if len(sys.argv) > 1 else "HEAD"

OPS = [
    "===", "!==", ">>>", "..<", "->", "::", "?.", "?:", "!!", "&&", "||",
    "==", "!=", "<=", ">=", "++", "--", "+=", "-=", "*=", "/=", "%=", "..",
    "<<", ">>", "??",
]
IDENT_START = re.compile(r"[A-Za-z_\u0080-\uffff]")
IDENT_PART = re.compile(r"[A-Za-z0-9_\u0080-\uffff]")


def skip_block_comment(src, i):
    n = len(src)
    depth = 1
    i += 2
    while i < n and depth:
        if src.startswith("/*", i):
            depth += 1
            i += 2
        elif src.startswith("*/", i):
            depth -= 1
            i += 2
        else:
            i += 1
    return i


def scan_string(src, i):
    n = len(src)
    j = i + 1
    while j < n:
        c = src[j]
        if c == "\\":
            j += 2
            continue
        if c == '"':
            return j + 1
        if c == "$" and j + 1 < n and src[j + 1] == "{":
            j = skip_template(src, j + 2)
            continue
        j += 1
    return n


def skip_template(src, j):
    n = len(src)
    depth = 1
    while j < n:
        if src.startswith("//", j):
            k = src.find("\n", j)
            j = n if k < 0 else k + 1
            continue
        if src.startswith("/*", j):
            j = skip_block_comment(src, j)
            continue
        c = src[j]
        if c == '"':
            if src.startswith('"""', j):
                k = src.find('"""', j + 3)
                j = n if k < 0 else k + 3
            else:
                j = scan_string(src, j)
            continue
        if c == "'":
            j += 1
            while j < n:
                if src[j] == "\\":
                    j += 2
                    continue
                if src[j] == "'":
                    j += 1
                    break
                j += 1
            continue
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return j + 1
        j += 1
    return n


def extract_imports(src):
    lines = src.splitlines()
    imps = []
    out = []
    for line in lines:
        if line.strip().startswith("import "):
            imps.append(line.strip())
            out.append("")
        else:
            out.append(line)
    return "\n".join(out), imps


def tokenize(src):
    tokens = []
    i = 0
    n = len(src)
    while i < n:
        c = src[i]
        if c.isspace():
            i += 1
            continue
        if src.startswith("//", i):
            k = src.find("\n", i)
            i = n if k < 0 else k + 1
            continue
        if src.startswith("/*", i):
            i = skip_block_comment(src, i)
            continue
        if src.startswith('"""', i):
            j = i + 3
            while j < n:
                if src[j] == '"':
                    k = j
                    while k < n and src[k] == '"':
                        k += 1
                    if k - j >= 3:
                        tokens.append(src[i:k])
                        i = k
                        break
                    j = k
                else:
                    if src[j] == "$" and j + 1 < n and src[j + 1] == "{":
                        j = skip_template(src, j + 2)
                    else:
                        j += 1
            else:
                raise ValueError("unterminated raw string")
            continue
        if c == '"':
            j = scan_string(src, i)
            tokens.append(src[i:j])
            i = j
            continue
        if c == "'":
            j = i + 1
            while j < n:
                if src[j] == "\\":
                    j += 2
                    continue
                if src[j] == "'":
                    j += 1
                    break
                j += 1
            tokens.append(src[i:j])
            i = j
            continue
        if c == "`":
            k = src.find("`", i + 1)
            j = n if k < 0 else k + 1
            tokens.append(src[i:j])
            i = j
            continue
        if IDENT_START.match(c):
            j = i + 1
            while j < n and IDENT_PART.match(src[j]):
                j += 1
            tokens.append(src[i:j])
            i = j
            continue
        if c.isdigit():
            m = re.match(
                r"0[xX][0-9a-fA-F_]+[uUlL]*|[0-9][0-9_]*(?:\.[0-9][0-9_]*)?(?:[eE][+-]?[0-9]+)?[fFlLuU]*",
                src[i:],
            )
            if m:
                s = m.group(0)
                tokens.append(s)
                i += len(s)
                continue
        op = None
        for candidate in OPS:
            if src.startswith(candidate, i):
                op = candidate
                break
        if op:
            tokens.append(op)
            i += len(op)
            continue
        tokens.append(c)
        i += 1
    return tokens


def match_map(tokens, open_ch, close_ch):
    stack = []
    mapping = {}
    for i, tok in enumerate(tokens):
        if tok == open_ch:
            stack.append(i)
        elif tok == close_ch and stack:
            j = stack.pop()
            mapping[j] = i
            mapping[i] = j
    return mapping


def strip_trailing_commas(tokens):
    out = []
    for i, tok in enumerate(tokens):
        if tok == "," and i + 1 < len(tokens):
            nxt = tokens[i + 1]
            if nxt in (")", "]", "}", ";", "->") or set(nxt) <= set(">"):
                continue
        out.append(tok)
    return out


def strip_edge_braces(tokens):
    """Drop outer braces around when-entry, if/else and loop bodies on both sides."""
    while True:
        brace_map = match_map(tokens, "{", "}")
        paren_map = match_map(tokens, "(", ")")
        out = []
        i = 0
        changed = False
        while i < len(tokens):
            tok = tokens[i]
            if tok == "->" and i + 1 < len(tokens) and tokens[i + 1] == "{" and (i + 1) in brace_map:
                end = brace_map[i + 1]
                out.append("->")
                out.extend(tokens[i + 2 : end])
                i = end + 1
                changed = True
                continue
            if tok in ("if", "for", "while") and i + 1 < len(tokens) and tokens[i + 1] == "(" and (i + 1) in paren_map:
                close = paren_map[i + 1]
                out.extend(tokens[i : close + 1])
                if close + 1 < len(tokens) and tokens[close + 1] == "{" and (close + 1) in brace_map:
                    end = brace_map[close + 1]
                    out.extend(tokens[close + 2 : end])
                    i = end + 1
                    changed = True
                    continue
                i = close + 1
                continue
            if tok == "else" and i + 1 < len(tokens) and tokens[i + 1] == "{" and (i + 1) in brace_map:
                end = brace_map[i + 1]
                out.append("else")
                out.extend(tokens[i + 2 : end])
                i = end + 1
                changed = True
                continue
            if tok == "do" and i + 1 < len(tokens) and tokens[i + 1] == "{" and (i + 1) in brace_map:
                end = brace_map[i + 1]
                out.append("do")
                out.extend(tokens[i + 2 : end])
                i = end + 1
                changed = True
                continue
            out.append(tok)
            i += 1
        tokens = out
        if not changed:
            break
    return tokens


def strip_unit_return(tokens):
    out = []
    i = 0
    while i < len(tokens):
        if tokens[i] == ":" and i + 2 < len(tokens) and tokens[i + 1] == "Unit" and tokens[i + 2] in ("{", "="):
            i += 2
            continue
        out.append(tokens[i])
        i += 1
    return out


def normalize_function_expr_body(tokens):
    out = []
    i = 0
    while i < len(tokens):
        if tokens[i] == "{" and i > 0:
            prev = tokens[i - 1]
            is_body = prev == ")"
            if not is_body:
                j = i - 1
                depth = 0
                while j >= 0:
                    tok = tokens[j]
                    if tok == ">":
                        depth += 1
                    elif tok == "<":
                        depth = max(0, depth - 1)
                    elif depth == 0:
                        if tok == ")":
                            is_body = True
                            break
                        if tok in ("{", "}", ";", "=", "->", ",", "("):
                            break
                    j -= 1
            if is_body:
                brace_map = match_map(tokens, "{", "}")
                if i in brace_map:
                    end = brace_map[i]
                    inner = tokens[i + 1 : end]
                    nxt = tokens[end + 1] if end + 1 < len(tokens) else None
                    if inner and inner[0] in ("return", "throw") and nxt not in (")", ",", ".", "?", ":"):
                        if inner[0] == "return":
                            out.append("=")
                            out.extend(inner[1:])
                        else:
                            out.append("=")
                            out.extend(inner)
                        i = end + 1
                        continue
        out.append(tokens[i])
        i += 1
    return out


def canonicalize(src):
    body, imps = extract_imports(src)
    tokens = tokenize(body)
    literals = [tok for tok in tokens if tok.startswith('"') or tok.startswith("'")]
    tokens = strip_trailing_commas(tokens)
    tokens = [tok for tok in tokens if tok != ";"]
    tokens = strip_edge_braces(tokens)
    tokens = strip_unit_return(tokens)
    tokens = normalize_function_expr_body(tokens)
    return tokens, sorted(set(imps)), len(imps) - len(set(imps)), literals


def main():
    changed = subprocess.check_output(
        ["git", "diff", "--name-only", "--", "*.kt"], cwd=ROOT, text=True
    ).splitlines()
    token_diff_files = []
    literal_diff_files = []
    import_diff_files = []
    duplicate_imports_removed = 0
    shapes = defaultdict(list)
    for rel in changed:
        old_src = subprocess.check_output(["git", "show", f"{BASE}:{rel}"], cwd=ROOT, text=True)
        new_src = (ROOT / rel).read_text()
        old_tokens, old_imports, old_dups, old_literals = canonicalize(old_src)
        new_tokens, new_imports, new_dups, new_literals = canonicalize(new_src)
        duplicate_imports_removed += old_dups
        if old_literals != new_literals:
            literal_diff_files.append(rel)
        if old_imports != new_imports:
            import_diff_files.append(rel)
        if old_tokens != new_tokens:
            token_diff_files.append(rel)
            matcher = difflib.SequenceMatcher(a=old_tokens, b=new_tokens, autojunk=False)
            for tag, i1, i2, j1, j2 in matcher.get_opcodes():
                if tag != "equal":
                    shapes[(tag, tuple(old_tokens[i1:i2][:8]), tuple(new_tokens[j1:j2][:8]))].append(rel)
    print(f"baseline: {BASE}")
    print(f"changed_kotlin_files={len(changed)}")
    print(f"literal_token_differences={len(literal_diff_files)}")
    print(f"import_set_differences={len(import_diff_files)}")
    print(f"duplicate_imports_removed={duplicate_imports_removed}")
    print(f"token_difference_files={len(token_diff_files)}")
    for (tag, old_part, new_part), files in shapes.items():
        print(f"  remaining {tag} old={old_part} new={new_part} in {len(files)} hunks ({files[:2]})")
    if literal_diff_files:
        print("LITERAL DIFFS:", literal_diff_files)
    if import_diff_files:
        print("IMPORT DIFFS:", import_diff_files)
    if token_diff_files:
        print("TOKEN DIFF FILES:", token_diff_files)
    return 1 if (token_diff_files or literal_diff_files or import_diff_files) else 0


if __name__ == "__main__":
    sys.exit(main())
