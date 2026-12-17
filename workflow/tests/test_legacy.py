import json
import pathlib
import sys
import tempfile
import unittest
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import legacy

class LegacyTests(unittest.TestCase):
    def test_read_only_and_unresolved(self):
        with tempfile.TemporaryDirectory() as tmp:
            w=pathlib.Path(tmp); f=w/'tasks/M003'; (f/'evidence').mkdir(parents=True)
            (f/'PLAN.md').write_text('# Old\n- [x] T001 — Done\n- [ ] T002 — Pending\n',encoding='utf-8')
            def evidence(t):
                (f/'evidence'/f'{t}.json').write_text(json.dumps({'task':t,'review':{'result':'PASS'},'checks':{'test':0}}))
            evidence('T001')
            before={p:p.read_bytes() for p in f.rglob('*') if p.is_file()}
            r=legacy.scan(w)['M003']; self.assertEqual(r['status'],'LEGACY_UNRESOLVED'); self.assertEqual(r['pending_tasks'],['T002'])
            self.assertEqual(before,{p:p.read_bytes() for p in f.rglob('*') if p.is_file()})
            (f/'PLAN.md').write_text('# Old\n- [x] T001 — Done\n- [x] T002 — Done\n',encoding='utf-8'); evidence('T002'); evidence('FINAL')
            self.assertEqual(legacy.scan(w)['M003']['status'],'COMPLETED')
            (f/'STATE.json').write_text('{}'); self.assertEqual(legacy.scan(w),{})
