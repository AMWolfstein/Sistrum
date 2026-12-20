"""SQLite storage engine for pinned CGC (workflow-owned).

CGC 0.6.13 talks to its embedded backend through a tiny surface: ``kuzu.Database``,
``kuzu.Connection.execute`` and a result with ``get_column_names/has_next/get_next``.
This module provides exactly that surface so CGC's analysis, writer and session layer
(identity/uid generation, value sanitizing, query translation) run unchanged, while the
graph is kept in memory during indexing and persisted to one SQLite file.

It is NOT a general Cypher engine or a Cypher-to-SQL translator. It executes the closed
subset of Cypher that CGC's writer emits (inventoried from real runs):
  UNWIND $p AS row · MATCH (v:Label {k: expr, ...})[, ...] · WHERE <boolean expr> ·
  MERGE (v:Label {...}) · MERGE (a)-[r:TYPE {...}]->(b) · SET v.k = expr[, ...] ·
  small RETURN forms; plus the DDL CGC issues (CREATE NODE/REL TABLE [GROUP], ALTER
  TABLE ADD, DROP TABLE, CALL TABLE_INFO).
Anything else raises, so an unknown CGC query can never be silently dropped.

Semantics follow KuzuDB where CGC depends on them:
  * unknown table/column/relationship pair -> "Binder exception: ..." (CGC catches it);
  * re-creating a table -> "... already exists" (CGC treats it as idempotent);
  * values are coerced to the declared column type (INT64/DOUBLE/BOOLEAN/STRING/lists);
  * NULL never equals anything; WHERE keeps only rows that evaluate to true;
  * a leading UNWIND runs the rest of the query to completion for each row, in order,
    before the next row (the semantics of CGC's per-row fallback, without KuzuDB's
    batched-MERGE mis-binding, CGC#1605).
"""
from __future__ import annotations

import atexit
import json
import os
import re
import sqlite3
import threading
from typing import Any, Iterable, Iterator, Optional

__version__ = "0.11.3"  # CGC only needs a version string; reported as the kuzu API level
ENGINE_SCHEMA = 1

_TYPES = {"STRING", "INT64", "INT32", "DOUBLE", "FLOAT", "BOOLEAN", "SERIAL"}


class EngineError(RuntimeError):
    pass


# Unsupported query shapes are recorded even when CGC catches the exception (it skips
# some optional writers on error); the workflow refuses to publish such a graph.
UNSUPPORTED: list[str] = []


def _unsupported(msg: str) -> EngineError:
    if len(UNSUPPORTED) < 50:
        UNSUPPORTED.append(msg[:400])
    return EngineError(msg)


# Every exception the engine raises is recorded (CGC catches writer errors per file and
# skips optional writers). Two kinds are expected and identical on KuzuDB, so they are
# counted but do not block publication:
#   * schema probes: re-creating an existing table/column, TABLE_INFO of a missing table;
#   * schema binder errors (unknown table, column or label pair). CGC 0.6.13 issues
#     queries for every label pair and deliberately skips the ones the typed schema
#     rejects (writer._is_binder_exception); KuzuDB rejects exactly the same ones.
# Anything else (runtime, conversion, unsupported shape, internal error) blocks it.
ERRORS: dict[str, Any] = {"count": 0, "ignored": 0, "binder": 0, "samples": [],
                          "binder_samples": []}
_IDEMPOTENT = re.compile(r"already exists")
_SCHEMA_BINDER = re.compile(r"Binder exception: (Table \w+ does not exist|Cannot find property "
                            r"\w+ for \w+|Cannot find a valid label in )")


def _record_error(query: str, exc: BaseException, wrote: bool = False) -> None:
    msg = f"{type(exc).__name__}: {exc}"
    head = " ".join(query.split())[:160]
    upper = head.upper()
    if (_IDEMPOTENT.search(msg) and upper.startswith(("CREATE NODE", "CREATE REL", "ALTER TABLE"))) \
            or (upper.startswith("CALL TABLE_INFO") and "does not exist" in msg):
        ERRORS["ignored"] += 1
        return
    # KuzuDB rejects a query at bind time before writing anything; here a binder error can
    # surface after earlier clauses or rows wrote. Only a write-free one matches KuzuDB.
    if isinstance(exc, EngineError) and _SCHEMA_BINDER.match(str(exc)) and not wrote:
        ERRORS["binder"] += 1
        if len(ERRORS["binder_samples"]) < 20:
            ERRORS["binder_samples"].append(f"{msg[:200]} | query: {head}")
        return
    ERRORS["count"] += 1
    if len(ERRORS["samples"]) < 20:
        ERRORS["samples"].append(f"{msg[:300]} | query: {head}")


def _binder(msg: str) -> EngineError:
    return EngineError(f"Binder exception: {msg}")


# --------------------------------------------------------------------------- storage model
class Table:
    def __init__(self, name: str, kind: str):
        self.name = name
        self.kind = kind          # NODE | REL
        self.columns: dict[str, str] = {}
        self.pk: Optional[str] = None
        self.pairs: list[tuple[str, str]] = []


class Graph:
    """In-memory property graph with the indexes CGC's queries need."""

    def __init__(self) -> None:
        self.tables: dict[str, Table] = {}
        self.nodes: dict[int, tuple[str, dict]] = {}          # id -> (label, props)
        self.by_pk: dict[tuple[str, Any], int] = {}
        self.by_label: dict[str, set[int]] = {}
        self.by_name: dict[tuple[str, Any], set[int]] = {}
        self.by_path: dict[tuple[str, Any], set[int]] = {}
        self.by_name_path: dict[tuple[str, Any, Any], set[int]] = {}
        self.rels: dict[int, tuple[str, int, int, dict]] = {}  # id -> (type, src, dst, props)
        self.out: dict[tuple[int, str], list[int]] = {}
        self.next_id = 1
        self.mutations = 0  # every write; lets error handling see partial writes
        self.lock = threading.RLock()

    # -- schema ---------------------------------------------------------------
    def ddl(self, query: str) -> None:
        q = " ".join(query.split())
        m = re.fullmatch(r"CREATE NODE TABLE `?(\w+)`?\s*\((.*)\)", q)
        if m:
            name, body = m.group(1), m.group(2)
            if name in self.tables:
                raise EngineError(f"Binder exception: {name} already exists in catalog.")
            t = Table(name, "NODE")
            for part in _split_commas(body):
                pk = re.fullmatch(r"PRIMARY KEY\s*\(\s*`?(\w+)`?\s*\)", part.strip())
                if pk:
                    t.pk = pk.group(1)
                    continue
                col, typ = part.strip().split(None, 1)
                t.columns[col.strip("`")] = typ.strip()
            self.tables[name] = t
            self.by_label.setdefault(name, set())
            return
        m = re.fullmatch(r"CREATE REL TABLE (?:GROUP )?`?(\w+)`?\s*\((.*)\)", q)
        if m:
            name, body = m.group(1), m.group(2)
            if name in self.tables:
                raise EngineError(f"Binder exception: {name} already exists in catalog.")
            t = Table(name, "REL")
            for part in _split_commas(body):
                fm = re.fullmatch(r"FROM `?(\w+)`? TO `?(\w+)`?", part.strip())
                if fm:
                    t.pairs.append((fm.group(1), fm.group(2)))
                    continue
                col, typ = part.strip().split(None, 1)
                t.columns[col.strip("`")] = typ.strip()
            self.tables[name] = t
            return
        m = re.fullmatch(r"ALTER TABLE `?(\w+)`? ADD (\w+) (.+)", q)
        if m:
            name, col, typ = m.groups()
            base = self._table_for_alter(name)
            if col in base.columns:
                raise EngineError(f"Binder exception: Property {col} already exists in table {name}.")
            base.columns[col] = typ.strip()
            return
        m = re.fullmatch(r"DROP TABLE `?(\w+)`?", q)
        if m:
            name = m.group(1)
            if name not in self.tables:
                raise _binder(f"Table {name} does not exist.")
            if self.tables[name].kind == "NODE" and self.by_label.get(name):
                raise EngineError(f"Binder exception: Cannot delete node table {name} with data.")
            if self.tables[name].kind == "REL" and any(r[0] == name for r in self.rels.values()):
                raise EngineError(f"Binder exception: Cannot delete relationship table {name} "
                                  f"with data.")
            del self.tables[name]
            self.by_label.pop(name, None)
            return
        raise _unsupported(f"workflow sqlite engine: unsupported DDL: {q[:160]}")

    def _table_for_alter(self, name: str) -> Table:
        if name in self.tables:
            return self.tables[name]
        # Rel-group member tables are addressed as GROUP_From_To.
        for t in self.tables.values():
            if t.kind == "REL" and any(name == f"{t.name}_{a}_{b}" for a, b in t.pairs):
                return t
        raise _binder(f"Table {name} does not exist.")

    def table(self, name: str, kind: Optional[str] = None) -> Table:
        t = self.tables.get(name)
        if t is None or (kind and t.kind != kind):
            raise _binder(f"Table {name} does not exist.")
        return t

    # -- values -----------------------------------------------------------------
    @staticmethod
    def coerce(value: Any, typ: str) -> Any:
        if value is None:
            return None
        typ = typ.upper()
        if typ.endswith("[]"):
            inner = typ[:-2]
            if not isinstance(value, (list, tuple)):
                raise EngineError(f"Conversion exception: expected list for {typ}")
            return [Graph.coerce(v, inner) for v in value]
        if typ in ("INT64", "INT32", "SERIAL"):
            if isinstance(value, bool):
                return int(value)
            if isinstance(value, int):
                return value
            if isinstance(value, float) and value.is_integer():
                return int(value)
            if isinstance(value, str) and re.fullmatch(r"-?\d+", value.strip()):
                return int(value)
            raise EngineError(f"Conversion exception: cannot cast {value!r} to {typ}")
        if typ in ("DOUBLE", "FLOAT"):
            if isinstance(value, (int, float)) and not isinstance(value, bool):
                return float(value)
            raise EngineError(f"Conversion exception: cannot cast {value!r} to {typ}")
        if typ == "BOOLEAN":
            if isinstance(value, bool):
                return value
            raise EngineError(f"Conversion exception: cannot cast {value!r} to {typ}")
        if typ == "STRING":
            if isinstance(value, str):
                return value
            if isinstance(value, bool):
                return "True" if value else "False"
            if isinstance(value, (int, float)):
                return str(value)
            raise EngineError(f"Conversion exception: cannot cast {type(value).__name__} to STRING")
        return value

    # -- nodes ------------------------------------------------------------------
    def create_node(self, label: str, props: dict) -> int:
        t = self.table(label, "NODE")
        clean = {}
        for k, v in props.items():
            if k not in t.columns:
                raise _binder(f"Cannot find property {k} for {label}.")
            value = self.coerce(v, t.columns[k])
            if value is not None:  # NULL is stored as absent, as set_node does
                clean[k] = value
        pk = clean.get(t.pk)
        if pk is None:
            raise EngineError(f"Runtime exception: Found NULL, which violates the non-null "
                              f"constraint of the primary key column {t.pk}.")
        if (label, pk) in self.by_pk:
            raise EngineError(f"Runtime exception: Found duplicated primary key value {pk}, "
                              f"which violates the uniqueness constraint of the primary key column.")
        nid = self.next_id
        self.next_id += 1
        self.mutations += 1
        self.nodes[nid] = (label, clean)
        self.by_pk[(label, pk)] = nid
        self.by_label[label].add(nid)
        if "name" in clean:
            self.by_name.setdefault((label, clean["name"]), set()).add(nid)
        if "path" in clean:
            self.by_path.setdefault((label, clean["path"]), set()).add(nid)
        if "name" in clean and "path" in clean:
            self.by_name_path.setdefault((label, clean["name"], clean["path"]), set()).add(nid)
        return nid

    def set_node(self, nid: int, key: str, value: Any) -> None:
        label, props = self.nodes[nid]
        t = self.tables[label]
        if key not in t.columns:
            raise _binder(f"Cannot find property {key} for {label}.")
        if key == t.pk:
            raise EngineError("Binder exception: Cannot set property of the primary key.")
        value = self.coerce(value, t.columns[key])
        self.mutations += 1
        if key in ("name", "path"):
            old_np = (label, props.get("name"), props.get("path"))
            if old_np[1] is not None and old_np[2] is not None:
                self.by_name_path.get(old_np, set()).discard(nid)
        for attr, index in (("name", self.by_name), ("path", self.by_path)):
            if key == attr:
                old = props.get(attr)
                if old is not None:
                    index.get((label, old), set()).discard(nid)
                if value is not None:
                    index.setdefault((label, value), set()).add(nid)
        if value is None:
            props.pop(key, None)
        else:
            props[key] = value
        if key in ("name", "path") and props.get("name") is not None and props.get("path") is not None:
            self.by_name_path.setdefault((label, props["name"], props["path"]), set()).add(nid)

    def candidates(self, label: str, props: dict) -> Iterator[int]:
        t = self.table(label, "NODE")
        for k in props:
            if k not in t.columns:
                raise _binder(f"Cannot find property {k} for {label}.")
        if t.pk in props:
            pk = props[t.pk]
            nid = self.by_pk.get((label, self.coerce(pk, t.columns[t.pk]) if pk is not None else None))
            ids: Any = [nid] if nid is not None else []
        elif "name" in props and "path" in props:
            ids = sorted(self.by_name_path.get((label, props["name"], props["path"]), ()))
        elif "name" in props:
            ids = sorted(self.by_name.get((label, props["name"]), ()))
        elif "path" in props:
            ids = sorted(self.by_path.get((label, props["path"]), ()))
        else:
            ids = sorted(self.by_label.get(label, ()))
        for nid in ids:
            node_props = self.nodes[nid][1]
            if all(v is not None and _eq(node_props.get(k), _coerce_soft(v, t.columns[k]))
                   for k, v in props.items()):
                yield nid

    # -- relationships ------------------------------------------------------------
    def rel_table(self, rtype: str, src_label: str, dst_label: str) -> Table:
        t = self.tables.get(rtype)
        if t is None or t.kind != "REL":
            raise _binder(f"Table {rtype} does not exist.")
        if (src_label, dst_label) not in t.pairs:
            raise _binder(f"Cannot find a valid label in {rtype} that connects "
                          f"{src_label} and {dst_label}.")
        return t

    def merge_rel(self, rtype: str, src: int, dst: int, props: dict) -> int:
        t = self.rel_table(rtype, self.nodes[src][0], self.nodes[dst][0])
        want = {}
        for k, v in props.items():
            if k not in t.columns:
                raise _binder(f"Cannot find property {k} for {rtype}.")
            want[k] = self.coerce(v, t.columns[k])
        for rid in self.out.get((src, rtype), ()):
            _, _, d, p = self.rels[rid]
            if d == dst and all(v is not None and _eq(p.get(k), v) for k, v in want.items()):
                return rid
        rid = self.next_id
        self.next_id += 1
        self.mutations += 1
        self.rels[rid] = (rtype, src, dst, {k: v for k, v in want.items() if v is not None})
        self.out.setdefault((src, rtype), []).append(rid)
        return rid

    # -- deletion (used by the incremental updater only; CGC's full index never deletes) -----------
    def delete_rels(self, rids: Iterable[int]) -> int:
        """Remove relationships by id; returns how many existed."""
        gone = 0
        for rid in set(rids):
            rel = self.rels.pop(rid, None)
            if rel is None:
                continue
            gone += 1
            bucket = self.out.get((rel[1], rel[0]))
            if bucket is not None:
                try:
                    bucket.remove(rid)
                except ValueError:
                    pass
                if not bucket:
                    del self.out[(rel[1], rel[0])]
        self.mutations += gone
        return gone

    def delete_nodes(self, nids: Iterable[int]) -> int:
        """DETACH DELETE: remove nodes, every relationship touching them, and their index entries."""
        doomed = {n for n in nids if n in self.nodes}
        if not doomed:
            return 0
        self.delete_rels([rid for rid, (_t, src, dst, _p) in self.rels.items() if src in doomed or dst in doomed])
        for nid in doomed:
            label, props = self.nodes.pop(nid)
            table = self.tables[label]
            self.by_pk.pop((label, props.get(table.pk)), None)
            self.by_label.get(label, set()).discard(nid)
            for index, key in ((self.by_name, (label, props.get("name"))), (self.by_path, (label, props.get("path"))),
                               (self.by_name_path, (label, props.get("name"), props.get("path")))):
                if None not in key[1:]:
                    index.get(key, set()).discard(nid)
        self.mutations += len(doomed)
        return len(doomed)

    def set_rel(self, rid: int, key: str, value: Any) -> None:
        rtype, src, dst, props = self.rels[rid]
        t = self.tables[rtype]
        if key not in t.columns:
            raise _binder(f"Cannot find property {key} for {rtype}.")
        value = self.coerce(value, t.columns[key])
        self.mutations += 1
        if value is None:
            props.pop(key, None)
        else:
            props[key] = value


def _eq(a: Any, b: Any) -> bool:
    return a is not None and b is not None and a == b


def _coerce_soft(v: Any, typ: str) -> Any:
    try:
        return Graph.coerce(v, typ)
    except EngineError:
        return v


def _split_commas(body: str) -> list[str]:
    parts, depth, cur = [], 0, []
    for ch in body:
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(cur))
            cur = []
        else:
            cur.append(ch)
    if "".join(cur).strip():
        parts.append("".join(cur))
    return [p for p in (x.strip() for x in parts) if p]


# --------------------------------------------------------------------------- query subset
_TOKEN = re.compile(r"""
    (?P<ws>\s+) |
    (?P<str>'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*") |
    (?P<num>-?\d+(?:\.\d+)?) |
    (?P<param>\$\w+) |
    (?P<ident>`[^`]+`|[A-Za-z_]\w*) |
    (?P<op><=|>=|<>|->|<-|\+=|[-=<>(){}\[\],.:*])
""", re.X)

_KEYWORDS = {"UNWIND", "AS", "MATCH", "WHERE", "MERGE", "SET", "RETURN", "LIMIT", "ORDER",
             "BY", "AND", "OR", "NOT", "IS", "NULL", "STARTS", "ENDS", "WITH", "COALESCE",
             "COUNT", "TRUE", "FALSE", "CALL"}


_ESCAPES = {"n": "\n", "t": "\t", "r": "\r", "b": "\b", "f": "\f", "0": "\0",
            "'": "'", '"': '"', "\\": "\\"}


def _unescape(body: str) -> str:
    """Body of a single- or double-quoted Cypher string literal, backslash escapes resolved."""
    out, i = [], 0
    while i < len(body):
        ch = body[i]
        if ch == "\\" and i + 1 < len(body):
            nxt = body[i + 1]
            if nxt == "u" and re.fullmatch(r"[0-9a-fA-F]{4}", body[i + 2:i + 6]):
                out.append(chr(int(body[i + 2:i + 6], 16)))
                i += 6
                continue
            if nxt not in _ESCAPES:
                raise _unsupported(f"workflow sqlite engine: unknown string escape \\{nxt}")
            out.append(_ESCAPES[nxt])
            i += 2
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def _tokens(q: str) -> list[tuple[str, str, str]]:
    out, pos = [], 0
    while pos < len(q):
        m = _TOKEN.match(q, pos)
        if not m:
            raise _unsupported(f"workflow sqlite engine: cannot tokenize near {q[pos:pos + 40]!r}")
        pos = m.end()
        kind = m.lastgroup
        if kind == "ws":
            continue
        text = m.group()
        orig = text
        if kind == "ident":
            if text.startswith("`"):
                text = orig = text[1:-1]
            elif text.upper() in _KEYWORDS:
                kind, text = "kw", text.upper()
        out.append((kind, text, orig))
    return out


class _Parser:
    def __init__(self, q: str):
        self.q = q
        self.toks = _tokens(q)
        self.i = 0

    def peek(self, k: int = 0) -> tuple[str, str]:
        j = self.i + k
        return self.toks[j][:2] if j < len(self.toks) else ("eof", "")

    def take(self, kind: Optional[str] = None, text: Optional[str] = None) -> tuple[str, str]:
        tok = self.peek()
        if kind == "ident" and tok[0] == "kw" and text is None:
            # keywords are valid variable/label/property names in identifier position
            orig = self.toks[self.i][2]
            self.i += 1
            return ("ident", orig)
        if (kind and tok[0] != kind) or (text and tok[1] != text):
            raise _unsupported(f"workflow sqlite engine: unsupported query (expected "
                              f"{text or kind}, got {tok[1]!r}): {self.q[:200]}")
        self.i += 1
        return tok

    def accept(self, kind: str, text: Optional[str] = None) -> bool:
        tok = self.peek()
        if tok[0] == kind and (text is None or tok[1] == text):
            self.i += 1
            return True
        return False

    # clauses -------------------------------------------------------------------
    def parse(self) -> list[tuple]:
        clauses = []
        while self.peek()[0] != "eof":
            kw = self.take("kw")[1]
            if kw == "UNWIND":
                src = self.expr()
                self.take("kw", "AS")
                clauses.append(("UNWIND", src, self.take("ident")[1]))
            elif kw == "MATCH":
                pats = [self.node_pattern()]
                while self.accept("op", ","):
                    pats.append(self.node_pattern())
                clauses.append(("MATCH", pats))
            elif kw == "WHERE":
                clauses.append(("WHERE", self.expr()))
            elif kw == "MERGE":
                first = self.node_pattern()
                if self.accept("op", "-"):
                    self.take("op", "[")
                    rvar = None
                    if self.peek()[0] in ("ident", "kw") and self.peek(1) == ("op", ":"):
                        rvar = self.take("ident")[1]
                    self.take("op", ":")
                    rtype = self.take("ident")[1]
                    props = self.prop_map() if self.peek() == ("op", "{") else []
                    self.take("op", "]")
                    self.take("op", "->")
                    second = self.node_pattern()
                    clauses.append(("MERGE_REL", first, rvar, rtype, props, second))
                else:
                    clauses.append(("MERGE_NODE", first))
            elif kw == "SET":
                items = [self.assignment()]
                while self.accept("op", ","):
                    items.append(self.assignment())
                clauses.append(("SET", items))
            elif kw == "RETURN":
                clauses.append(self.return_clause())
            elif kw == "WITH":
                items = [self.with_item()]
                while self.accept("op", ","):
                    items.append(self.with_item())
                clauses.append(("WITH", items))
            else:
                raise _unsupported(f"workflow sqlite engine: unsupported clause {kw}: {self.q[:200]}")
        return clauses

    def with_item(self) -> tuple:
        # Only variable projection (`WITH a, b` / `WITH a AS b`), as CGC emits it.
        var = self.take("ident")[1]
        alias = var
        if self.accept("kw", "AS"):
            alias = self.take("ident")[1]
        return (var, alias)

    def node_pattern(self) -> tuple:
        self.take("op", "(")
        var = self.take("ident")[1]
        label = None
        props: list = []
        if self.accept("op", ":"):
            label = self.take("ident")[1]
        if self.peek() == ("op", "{"):
            props = self.prop_map()
        self.take("op", ")")
        return (var, label, props)

    def prop_map(self) -> list:
        self.take("op", "{")
        items = []
        while not self.accept("op", "}"):
            key = self.take("ident")[1]
            self.take("op", ":")
            items.append((key, self.expr()))
            self.accept("op", ",")
        return items

    def assignment(self) -> tuple:
        var = self.take("ident")[1]
        self.take("op", ".")
        key = self.take("ident")[1]
        self.take("op", "=")
        return (var, key, self.expr())

    def return_clause(self) -> tuple:
        items = []
        if self.accept("op", "*"):
            items.append(("*", None))
        else:
            while True:
                e = self.expr()
                alias = None
                if self.accept("kw", "AS"):
                    alias = self.take("ident")[1]
                items.append((e, alias))
                if not self.accept("op", ","):
                    break
        order = None
        if self.accept("kw", "ORDER"):
            self.take("kw", "BY")
            order = self.expr()
        limit = None
        if self.accept("kw", "LIMIT"):
            limit = int(self.take("num")[1])
        return ("RETURN", items, order, limit)

    # expressions ----------------------------------------------------------------
    def expr(self) -> tuple:
        left = self.and_expr()
        while self.accept("kw", "OR"):
            left = ("or", left, self.and_expr())
        return left

    def and_expr(self) -> tuple:
        left = self.not_expr()
        while self.accept("kw", "AND"):
            left = ("and", left, self.not_expr())
        return left

    def not_expr(self) -> tuple:
        if self.accept("kw", "NOT"):
            return ("not", self.not_expr())
        return self.comparison()

    def comparison(self) -> tuple:
        left = self.atom()
        tok = self.peek()
        if tok[0] == "op" and tok[1] in ("=", "<>", "<", "<=", ">", ">="):
            self.i += 1
            return ("cmp", tok[1], left, self.atom())
        if tok == ("kw", "IS"):
            self.i += 1
            neg = self.accept("kw", "NOT")
            self.take("kw", "NULL")
            return ("isnull", neg, left)
        if tok == ("kw", "STARTS") or tok == ("kw", "ENDS"):
            self.i += 1
            self.take("kw", "WITH")
            return ("starts" if tok[1] == "STARTS" else "ends", left, self.atom())
        return left

    def atom(self) -> tuple:
        kind, text = self.peek()
        if kind == "op" and text == "(":
            self.i += 1
            e = self.expr()
            self.take("op", ")")
            return e
        if kind == "num":
            self.i += 1
            return ("lit", float(text) if "." in text else int(text))
        if kind == "str":
            self.i += 1
            return ("lit", _unescape(text[1:-1]))
        if kind == "param":
            self.i += 1
            return ("param", text[1:])
        if kind == "kw" and text in ("NULL", "TRUE", "FALSE"):
            self.i += 1
            return ("lit", {"NULL": None, "TRUE": True, "FALSE": False}[text])
        if kind == "kw" and text in ("COALESCE", "COUNT"):
            self.i += 1
            self.take("op", "(")
            args = [self.expr()]
            while self.accept("op", ","):
                args.append(self.expr())
            self.take("op", ")")
            return (text.lower(), args)
        if kind == "ident":
            self.i += 1
            if self.accept("op", "."):
                return ("prop", text, self.take("ident")[1])
            return ("var", text)
        if kind == "kw" and self.peek(1) == ("op", "."):
            name = self.toks[self.i][2]   # e.g. `call.args`: keyword spelled as a variable
            self.i += 2
            return ("prop", name, self.take("ident")[1])
        raise _unsupported(f"workflow sqlite engine: unsupported expression near {text!r}: "
                          f"{self.q[:200]}")


_PLAN_CACHE: dict[str, list] = {}


def _plan(q: str) -> list:
    plan = _PLAN_CACHE.get(q)
    if plan is None:
        plan = _Parser(q).parse()
        if len(_PLAN_CACHE) < 5000:
            _PLAN_CACHE[q] = plan
    return plan


# --------------------------------------------------------------------------- execution
class _Ref:
    __slots__ = ("kind", "id")

    def __init__(self, kind: str, id_: int):
        self.kind, self.id = kind, id_


def _eval(e: tuple, env: dict, params: dict, g: Graph) -> Any:
    op = e[0]
    if op == "lit":
        return e[1]
    if op == "param":
        if e[1] not in params:
            raise EngineError(f"Binder exception: Parameter {e[1]} not found.")
        return params[e[1]]
    if op == "var":
        return env[e[1]]
    if op == "prop":
        base = env.get(e[1])
        if isinstance(base, _Ref):
            if base.kind == "node":
                label, props = g.nodes[base.id]
                if e[2] not in g.tables[label].columns:
                    raise _binder(f"Cannot find property {e[2]} for {e[1]}.")
                return props.get(e[2])
            rtype, _, _, props = g.rels[base.id]
            if e[2] not in g.tables[rtype].columns:
                raise _binder(f"Cannot find property {e[2]} for {e[1]}.")
            return props.get(e[2])
        if isinstance(base, dict):
            if e[2] not in base:
                raise _binder(f"Invalid struct field name: {e[2]}.")
            return base.get(e[2])
        if base is None and e[1] in env:
            return None
        raise _binder(f"Variable {e[1]} is not in scope.")
    if op == "coalesce":
        for a in e[1]:
            v = _eval(a, env, params, g)
            if v is not None:
                return v
        return None
    if op == "or":
        a, b = _eval(e[1], env, params, g), _eval(e[2], env, params, g)
        if a is True or b is True:
            return True
        return None if (a is None or b is None) else False
    if op == "and":
        a, b = _eval(e[1], env, params, g), _eval(e[2], env, params, g)
        if a is False or b is False:
            return False
        return None if (a is None or b is None) else True
    if op == "not":
        a = _eval(e[1], env, params, g)
        return None if a is None else (not a)
    if op == "cmp":
        a, b = _eval(e[2], env, params, g), _eval(e[3], env, params, g)
        if a is None or b is None:
            return None
        return {"=": a == b, "<>": a != b, "<": a < b, "<=": a <= b, ">": a > b,
                ">=": a >= b}[e[1]]
    if op == "isnull":
        v = _eval(e[2], env, params, g)
        return (v is not None) if e[1] else (v is None)
    if op in ("starts", "ends"):
        a, b = _eval(e[1], env, params, g), _eval(e[2], env, params, g)
        if a is None or b is None:
            return None
        return a.startswith(b) if op == "starts" else a.endswith(b)
    raise _unsupported(f"workflow sqlite engine: unsupported expression {op}")


def _equality_hint(where: Optional[tuple], var: str) -> dict:
    """`var.name = <expr not using var>` / `var.path = …` conjuncts usable as an index."""
    hints: dict = {}

    def walk(e: tuple) -> None:
        if e[0] == "and":
            walk(e[1])
            walk(e[2])
        elif e[0] == "cmp" and e[1] == "=":
            for a, b in ((e[2], e[3]), (e[3], e[2])):
                if a[0] == "prop" and a[1] == var and a[2] in ("name", "path") and not _uses(b, var):
                    hints[a[2]] = b

    if where:
        walk(where)
    return hints


def _uses(e: tuple, var: str) -> bool:
    if e[0] in ("var", "prop") and e[1] == var:
        return True
    return any(isinstance(x, tuple) and _uses(x, var) for x in e[1:]) or any(
        isinstance(x, list) and any(isinstance(y, tuple) and _uses(y, var) for y in x) for x in e[1:])


def execute(g: Graph, query: str, params: dict) -> tuple[list[str], list[list]]:
    q = query.strip()
    head = " ".join(q.split()[:3]).upper()
    if head.startswith(("CREATE NODE", "CREATE REL", "ALTER TABLE", "DROP TABLE")):
        g.ddl(q)
        return [], []
    m = re.fullmatch(r"CALL\s+TABLE_INFO\(\s*'(\w+)'\s*\)\s+RETURN\s+\*", q, re.I)
    if m:
        t = g.table(m.group(1))
        rows = []
        for i, (col, typ) in enumerate(t.columns.items()):
            rows.append([i, col, typ, "NULL", col == t.pk] if t.kind == "NODE"
                        else [i, col, typ, "NULL", "both"])
        return ["property id", "name", "type", "default expression",
                "primary key" if t.kind == "NODE" else "storage_direction"], rows
    if re.fullmatch(r"CHECKPOINT", q, re.I):
        return [], []
    plan = _plan(q)
    ret = plan[-1] if plan and plan[-1][0] == "RETURN" else None
    body = plan[:-1] if ret is not None else plan
    if ret is not None:
        items = ret[1]
        if len(items) == 1 and items[0][0] == "*":
            raise _unsupported("workflow sqlite engine: RETURN * unsupported here")
    # Leading UNWIND: every row runs the rest of the query to completion before the next
    # row starts (writes included). This is the semantics of CGC's per-row fallback, which
    # the batching speedup bypasses, and it cannot mis-bind like KuzuDB (CGC#1605).
    if body and body[0][0] == "UNWIND":
        seq = _eval(body[0][1], {}, params, g)
        if not isinstance(seq, list):
            raise EngineError("Binder exception: UNWIND expects a list.")
        groups = [(body[1:], [{body[0][2]: item}]) for item in seq]
    else:
        groups = [(body, [{}])]
    projected: list[tuple[Any, list]] = []
    total = 0
    for clauses, envs in groups:
        envs = _run(g, clauses, envs, params)
        total += len(envs)
        if ret is not None:
            projected.extend(_project(g, ret, envs, params))
    if ret is None:
        return [], []
    _, items, order, limit = ret
    if len(items) == 1 and items[0][0][0] == "count":
        return [items[0][1] or "count"], [[total]]
    columns = [alias or _name(e) for e, alias in items]
    if order is not None:
        projected.sort(key=lambda kr: _sort_key(kr[0]))
    rows = [r for _, r in projected]
    return columns, (rows[:limit] if limit is not None else rows)


def _project(g: Graph, ret: tuple, envs: list[dict], params: dict) -> list[tuple[Any, list]]:
    """RETURN rows (with their ORDER BY key), evaluated right after their row ran."""
    _, items, order, _limit = ret
    if len(items) == 1 and items[0][0][0] == "count":
        return []
    out = []
    for env in envs:
        row = [_value(_eval(e, env, params, g) if e[0] != "var" else env.get(e[1]), g)
               for e, _ in items]
        out.append((_eval(order, env, params, g) if order is not None else None, row))
    return out


def _run(g: Graph, plan: list, envs: list[dict], params: dict) -> list[dict]:
    """Run the clauses (no RETURN) over the given bindings."""
    i = 0
    while i < len(plan):
        clause = plan[i]
        kind = clause[0]
        where = plan[i + 1][1] if i + 1 < len(plan) and plan[i + 1][0] == "WHERE" else None
        if kind == "UNWIND":
            new = []
            for env in envs:
                seq = _eval(clause[1], env, params, g)
                if not isinstance(seq, list):
                    raise EngineError("Binder exception: UNWIND expects a list.")
                for item in seq:
                    new.append({**env, clause[2]: item})
            envs = new
        elif kind == "MATCH":
            pats = clause[1]
            for var, label, _ in pats:
                if label is None:
                    raise _unsupported("workflow sqlite engine: unlabeled MATCH is unsupported")
                g.table(label, "NODE")
            new = []
            for env in envs:
                partial = [env]
                for var, label, props in pats:
                    nxt = []
                    for penv in partial:
                        want = {k: _eval(x, penv, params, g) for k, x in props}
                        if any(v is None for v in want.values()):
                            continue
                        hint = {k: _eval(x, penv, params, g)
                                for k, x in _equality_hint(where, var).items()
                                if not any(_uses(x, v2) for v2, _, _ in pats if v2 != var and v2 not in penv)}
                        for k, v in hint.items():
                            if v is not None and k not in want:
                                want[k] = v
                        for nid in g.candidates(label, want):
                            nxt.append({**penv, var: _Ref("node", nid)})
                    partial = nxt
                new.extend(partial)
            envs = new
            if where is not None:
                envs = [e for e in envs if _eval(where, e, params, g) is True]
                i += 1
        elif kind == "WHERE":
            envs = [e for e in envs if _eval(clause[1], e, params, g) is True]
        elif kind == "MERGE_NODE":
            var, label, props = clause[1]
            new = []
            for env in envs:
                want = {k: _eval(x, env, params, g) for k, x in props}
                found = list(g.candidates(label, want))
                if found:
                    new.extend({**env, var: _Ref("node", nid)} for nid in found)
                else:
                    new.append({**env, var: _Ref("node", g.create_node(label, want))})
            envs = new
        elif kind == "MERGE_REL":
            _, a, rvar, rtype, props, b = clause
            new = []
            for env in envs:
                src, dst = env.get(a[0]), env.get(b[0])
                if not isinstance(src, _Ref) or not isinstance(dst, _Ref):
                    raise _unsupported("workflow sqlite engine: MERGE endpoints must be bound")
                want = {k: _eval(x, env, params, g) for k, x in props}
                rid = g.merge_rel(rtype, src.id, dst.id, want)
                new.append({**env, rvar: _Ref("rel", rid)} if rvar else env)
            envs = new
        elif kind == "SET":
            for env in envs:
                for var, key, x in clause[1]:
                    ref = env.get(var)
                    if not isinstance(ref, _Ref):
                        raise _binder(f"Variable {var} is not in scope.")
                    value = _eval(x, env, params, g)
                    (g.set_node if ref.kind == "node" else g.set_rel)(ref.id, key, value)
        elif kind == "WITH":
            envs = [{alias: env[var] for var, alias in clause[1] if var in env} for env in envs]
            for env in envs:
                for var, alias in clause[1]:
                    if alias not in env:
                        raise _binder(f"Variable {var} is not in scope.")
        i += 1
    return envs


def _name(e: tuple) -> str:
    if e[0] == "prop":
        return f"{e[1]}.{e[2]}"
    if e[0] == "var":
        return e[1]
    if e[0] == "lit":
        return str(e[1])
    return e[0]


def _sort_key(v: Any) -> tuple:
    return (v is None, v if v is not None else "")


def _value(v: Any, g: Graph) -> Any:
    if isinstance(v, _Ref):
        if v.kind == "node":
            label, props = g.nodes[v.id]
            out = {k: props.get(k) for k in g.tables[label].columns}
            out["_label"] = label
            out["_id"] = {"table": 0, "offset": v.id}
            return out
        rtype, src, dst, props = g.rels[v.id]
        out = {k: props.get(k) for k in g.tables[rtype].columns}
        out.update({"_label": rtype, "_src": {"offset": src}, "_dst": {"offset": dst}})
        return out
    return v


# --------------------------------------------------------------------------- persistence
SQL_SCHEMA = """
CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE tables(name TEXT PRIMARY KEY, kind TEXT NOT NULL, pk TEXT, columns TEXT NOT NULL,
                    pairs TEXT NOT NULL);
CREATE TABLE nodes(id INTEGER PRIMARY KEY, label TEXT NOT NULL, key TEXT NOT NULL,
                   name TEXT, path TEXT, line_number INTEGER, props TEXT NOT NULL);
CREATE TABLE rels(id INTEGER PRIMARY KEY, type TEXT NOT NULL, src INTEGER NOT NULL,
                  dst INTEGER NOT NULL, props TEXT NOT NULL);
"""
SQL_INDEXES = """
CREATE UNIQUE INDEX nodes_pk ON nodes(label, key);
CREATE INDEX nodes_name ON nodes(label, name, path);
CREATE INDEX nodes_path ON nodes(path);
CREATE INDEX rels_src ON rels(src, type);
CREATE INDEX rels_dst ON rels(dst, type);
CREATE INDEX rels_type ON rels(type);
"""


SAVES: list[dict] = []


def save(g: Graph, path: str) -> None:
    """Write the graph to a new SQLite file atomically (tmp file + rename)."""
    import time as _time

    started = _time.time()
    tmp = path + ".tmp"
    for p in (tmp, tmp + "-wal", tmp + "-shm"):
        if os.path.exists(p):
            os.remove(p)
    conn = sqlite3.connect(tmp)
    try:
        conn.execute("PRAGMA journal_mode=OFF")
        conn.execute("PRAGMA synchronous=OFF")
        conn.executescript(SQL_SCHEMA)
        with conn:
            conn.executemany("INSERT INTO meta VALUES (?, ?)", [
                ("engine_schema", str(ENGINE_SCHEMA)), ("kind", "workflow-cgc-sqlite")])
            conn.executemany("INSERT INTO tables VALUES (?, ?, ?, ?, ?)", [
                (t.name, t.kind, t.pk, json.dumps(t.columns), json.dumps(t.pairs))
                for t in g.tables.values()])
            conn.executemany(
                "INSERT INTO nodes VALUES (?, ?, ?, ?, ?, ?, ?)",
                ((nid, label, json.dumps(props.get(g.tables[label].pk)), props.get("name"),
                  props.get("path"), props.get("line_number") if isinstance(props.get("line_number"), int) else None,
                  json.dumps(props, sort_keys=True, ensure_ascii=False))
                 for nid, (label, props) in sorted(g.nodes.items())))
            conn.executemany(
                "INSERT INTO rels VALUES (?, ?, ?, ?, ?)",
                ((rid, rtype, src, dst, json.dumps(props, sort_keys=True, ensure_ascii=False))
                 for rid, (rtype, src, dst, props) in sorted(g.rels.items())))
        conn.executescript(SQL_INDEXES)
        conn.execute("PRAGMA journal_mode=DELETE")
    finally:
        conn.close()
    os.replace(tmp, path)
    SAVES.append({"path": path, "nodes": len(g.nodes), "rels": len(g.rels),
                  "seconds": round(_time.time() - started, 2)})


def load(path: str) -> Graph:
    g = Graph()
    conn = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    try:
        for name, kind, pk, cols, pairs in conn.execute("SELECT * FROM tables"):
            t = Table(name, kind)
            t.pk, t.columns, t.pairs = pk, json.loads(cols), [tuple(p) for p in json.loads(pairs)]
            g.tables[name] = t
            if kind == "NODE":
                g.by_label.setdefault(name, set())
        max_id = 0
        for nid, label, _key, _n, _p, _l, props in conn.execute("SELECT * FROM nodes ORDER BY id"):
            p = json.loads(props)
            g.nodes[nid] = (label, p)
            g.by_pk[(label, p.get(g.tables[label].pk))] = nid
            g.by_label[label].add(nid)
            if "name" in p:
                g.by_name.setdefault((label, p["name"]), set()).add(nid)
            if "path" in p:
                g.by_path.setdefault((label, p["path"]), set()).add(nid)
            if "name" in p and "path" in p:
                g.by_name_path.setdefault((label, p["name"], p["path"]), set()).add(nid)
            max_id = max(max_id, nid)
        for rid, rtype, src, dst, props in conn.execute("SELECT * FROM rels ORDER BY id"):
            g.rels[rid] = (rtype, src, dst, json.loads(props))
            g.out.setdefault((src, rtype), []).append(rid)
            max_id = max(max_id, rid)
        g.next_id = max_id + 1
    finally:
        conn.close()
    return g


# --------------------------------------------------------------------------- kuzu-shaped API
class QueryResult:
    def __init__(self, columns: list[str], rows: list[list]):
        self._columns, self._rows, self._i = columns, rows, 0

    def get_column_names(self) -> list[str]:
        return list(self._columns)

    def has_next(self) -> bool:
        return self._i < len(self._rows)

    def get_next(self) -> list:
        row = self._rows[self._i]
        self._i += 1
        return row

    def close(self) -> None:
        self._rows = []


_OPEN: dict[str, "Database"] = {}
_TEST_FAIL = os.environ.get("WORKFLOW_CGC_ENGINE_TEST_FAIL", "")


class Database:
    """One in-memory graph per database path, persisted on close / process exit."""

    def __init__(self, database_path: Optional[str] = None, buffer_pool_size: int = 0,
                 read_only: bool = False, **_: Any):
        self.path = str(database_path) if database_path else ""
        self.read_only = read_only
        self.closed = False
        self.is_closed = False
        shared = _OPEN.get(self.path)
        if shared is not None and not shared.closed:
            self.graph = shared.graph  # same process, same file: one graph
            self.read_only = True      # the first opener persists it
            return
        if self.path and os.path.exists(self.path) and os.path.getsize(self.path) > 0:
            self.graph = load(self.path)
        else:
            self.graph = Graph()
        if self.path and not read_only:
            _OPEN[self.path] = self
            atexit.register(self.close)

    def close(self) -> None:
        if self.closed:
            return
        self.closed = True
        self.is_closed = True
        if self.path and not self.read_only:
            save(self.graph, self.path)
            _OPEN.pop(self.path, None)


class Connection:
    def __init__(self, database: Database, num_threads: int = 0):
        self.db = database

    def execute(self, query: str, parameters: Optional[dict] = None) -> QueryResult:
        with self.db.graph.lock:
            before = self.db.graph.mutations
            try:
                if _TEST_FAIL and _TEST_FAIL in str(query):  # test hook: injected engine error
                    raise EngineError(f"Runtime exception: injected failure ({_TEST_FAIL})")
                cols, rows = execute(self.db.graph, str(query), parameters or {})
            except BaseException as exc:
                _record_error(str(query), exc, wrote=self.db.graph.mutations != before)
                raise
        return QueryResult(cols, rows)

    def close(self) -> None:
        pass

    def set_max_threads_for_exec(self, n: int) -> None:
        pass
