import tempfile
import unittest
import sqlite3
from pathlib import Path
import cgc_adapter as graph
import code_tools
import lsp_overlay

class ReferenceLanguages(unittest.TestCase):
    def test_inventory_and_parsers(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for name in ('Analyzer.swift', 'provider.lua'):
                (root / name).write_text('')
            self.assertEqual(code_tools.inputs(root, ['Analyzer.swift','provider.lua'])[0], ['Analyzer.swift','provider.lua'])
            self.assertEqual(graph.needed_languages(['Analyzer.swift','provider.lua']), {'swift','lua'})
    def test_lsp_registration(self):
        self.assertEqual(lsp_overlay.language_of('Analyzer.swift'), 'swift')
        self.assertEqual(lsp_overlay.language_of('provider.lua'), 'lua')
    def test_missing_files_block_publication(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d); db = root / 'graph.sqlite'
            with sqlite3.connect(db) as c:
                c.execute('CREATE TABLE nodes(label TEXT, path TEXT)')
                c.execute('INSERT INTO nodes VALUES (?,?)', ('File', (root/'Analyzer.swift').as_posix()))
            self.assertEqual(graph.missing_reference_files(db, root, ['Analyzer.swift','provider.lua']), ['provider.lua'])
            with sqlite3.connect(db) as c:
                c.execute('INSERT INTO nodes VALUES (?,?)', ('File', (root/'provider.lua').as_posix()))
            self.assertEqual(graph.missing_reference_files(db, root, ['Analyzer.swift','provider.lua']), [])
