"""Direct tests of the Cypher subset the workflow SQLite engine executes for CGC (no CGC needed)."""
from __future__ import annotations
import importlib.util
import os
from pathlib import Path
import unittest


def engine():
    spec = importlib.util.spec_from_file_location('cgc_sqlite_test', str(Path(__file__).with_name('cgc_sqlite.py')))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class EngineSemanticsTests(unittest.TestCase):
    """Direct tests of the Cypher subset the engine executes for CGC."""

    def setUp(self):
        self.e = engine()
        self.db = self.e.Database("")
        self.c = self.e.Connection(self.db)
        self.c.execute("CREATE NODE TABLE N(k STRING, v STRING, n INT64, d DOUBLE, "
                       "l STRING[], PRIMARY KEY(k))")
        self.c.execute("CREATE NODE TABLE M(k STRING, PRIMARY KEY(k))")
        self.c.execute("CREATE REL TABLE GROUP R(FROM N TO N, FROM N TO M, line INT64)")

    def rows(self, q, p=None):
        r = self.c.execute(q, p or {})
        out = []
        while r.has_next():
            out.append(r.get_next())
        return out

    def test_unwind_merge_is_per_row_and_dedupes(self):
        rows = [{"a": "A", "b": "P"}, {"a": "B", "b": "X"}, {"a": "C", "b": "P"},
                {"a": "A", "b": "P"}]
        self.c.execute("UNWIND $rows AS r MERGE (a:N {k: r.a}) MERGE (b:N {k: r.b}) "
                       "MERGE (a)-[:R]->(b)", {"rows": rows})
        got = self.e.execute(self.db.graph, "MATCH (n:N) RETURN count(n)", {})[1][0][0]
        self.assertEqual(got, 5)
        pairs = sorted((self.db.graph.nodes[s][1]["k"], self.db.graph.nodes[d][1]["k"])
                       for _, s, d, _ in self.db.graph.rels.values())
        self.assertEqual(pairs, [("A", "P"), ("B", "X"), ("C", "P")])

    def test_unwind_rows_run_to_completion_one_at_a_time(self):
        # A later row's write must not be visible to an earlier row (CGC's per-row
        # fallback runs one query per row).
        got = self.rows("UNWIND $r AS row MERGE (a:N {k: row.u}) SET a.v = row.nm "
                        "WITH a, row MATCH (b:N {v: row.nm}) RETURN a.k, b.k",
                        {"r": [{"u": "a", "nm": "same"}, {"u": "b", "nm": "same"}]})
        self.assertEqual(got, [["a", "a"], ["b", "a"], ["b", "b"]])

    def test_string_escapes_and_error_recording(self):
        self.c.execute("MERGE (n:N {k: 'it\\'s'}) SET n.v = \"say \\\"hi\\\"\"")
        self.assertEqual(self.rows("MATCH (n:N) RETURN n.k, n.v"), [["it's", 'say "hi"']])
        before, binder = self.e.ERRORS["count"], self.e.ERRORS["binder"]
        with self.assertRaises(RuntimeError):  # schema binder error: CGC skips, as on KuzuDB
            self.c.execute("MATCH (n:N) WHERE n.nope = 1 RETURN n")
        self.assertEqual(self.e.ERRORS["binder"], binder + 1)
        self.assertEqual(self.e.ERRORS["count"], before)
        with self.assertRaises(RuntimeError):  # data error: blocks publication
            self.c.execute("MERGE (n:N {k: 'x'}) SET n.n = 'abc'")
        self.assertEqual(self.e.ERRORS["count"], before + 1)
        # A binder error after a write in the same query is not KuzuDB-equivalent: blocks.
        with self.assertRaisesRegex(RuntimeError, "valid label"):
            self.c.execute("UNWIND $r AS row MERGE (a:M {k: row.u}) WITH a, row "
                           "MATCH (b:M {k: row.u}) MERGE (a)-[:R]->(b)", {"r": [{"u": "z"}]})
        self.assertEqual(self.e.ERRORS["count"], before + 2)
        ignored = self.e.ERRORS["ignored"]
        with self.assertRaisesRegex(RuntimeError, "already exists"):
            self.c.execute("CREATE NODE TABLE M(k STRING, PRIMARY KEY(k))")
        self.assertEqual(self.e.ERRORS["count"], before + 2)  # idempotent DDL probe
        self.assertEqual(self.e.ERRORS["ignored"], ignored + 1)

    def test_binder_errors_match_kuzu_semantics(self):
        with self.assertRaisesRegex(RuntimeError, "Binder exception"):
            self.c.execute("MATCH (n:Nope) RETURN n")
        with self.assertRaisesRegex(RuntimeError, "Binder exception"):
            self.c.execute("MERGE (n:N {k: 'a'}) SET n.missing = 1")
        self.c.execute("MERGE (a:M {k: 'm1'})")
        self.c.execute("MERGE (b:M {k: 'm2'})")
        with self.assertRaisesRegex(RuntimeError, "Binder exception"):
            self.c.execute("MATCH (a:M {k: 'm1'}), (b:M {k: 'm2'}) MERGE (a)-[:R]->(b)")
        with self.assertRaisesRegex(RuntimeError, "already exists"):
            self.c.execute("CREATE NODE TABLE N(k STRING, PRIMARY KEY(k))")

    def test_null_semantics_coalesce_and_types(self):
        self.c.execute("MERGE (n:N {k: 'a'}) SET n.n = $x, n.d = $y, n.l = $l",
                       {"x": 3, "y": 2, "l": ["a,b", 'q"t', "new\nline", "é"]})
        props = self.db.graph.nodes[self.db.graph.by_pk[("N", "a")]][1]
        self.assertEqual((props["n"], props["d"]), (3, 2.0))
        self.assertIsInstance(props["d"], float)
        self.assertEqual(props["l"], ["a,b", 'q"t', "new\nline", "é"])
        self.assertEqual(self.rows("MATCH (n:N) WHERE n.v = $v RETURN count(n)", {"v": None}),
                         [[0]])
        self.c.execute("MATCH (n:N {k: 'a'}) SET n.v = COALESCE(n.v, 'first')")
        self.c.execute("MATCH (n:N {k: 'a'}) SET n.v = COALESCE(n.v, 'second')")
        self.assertEqual(props["v"], "first")

    def test_unknown_query_shape_fails_loudly(self):
        with self.assertRaisesRegex(RuntimeError, "unsupported"):
            self.c.execute("MATCH (n:N) DETACH DELETE n")
        with self.assertRaisesRegex(RuntimeError, "unsupported"):
            self.c.execute("CREATE INDEX foo ON N(k)")

    def test_save_is_atomic_and_round_trips(self):
        import tempfile

        self.c.execute("UNWIND $r AS x MERGE (a:N {k: x.a}) MERGE (b:N {k: x.b}) "
                       "MERGE (a)-[:R {line: x.l}]->(b)",
                       {"r": [{"a": "A", "b": "B", "l": 1}, {"a": "A", "b": "B", "l": 2}]})
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "g.sqlite")
            self.e.save(self.db.graph, path)
            self.assertFalse(os.path.exists(path + ".tmp"))
            g2 = self.e.load(path)
            self.assertEqual(len(g2.nodes), len(self.db.graph.nodes))
            self.assertEqual(sorted(p["line"] for _, _, _, p in g2.rels.values()), [1, 2])
            self.assertEqual(g2.tables["R"].pairs, [("N", "N"), ("N", "M")])


if __name__ == "__main__":
    unittest.main()
