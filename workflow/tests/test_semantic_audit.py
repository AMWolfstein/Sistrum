import json
import unittest
from pathlib import Path
from unittest.mock import patch
import test_efficiency_142 as fixtures
from health import semantic_audit as s

class SemanticAuditTests(unittest.TestCase):
    def setUp(self):
        self.f=fixtures.Efficiency142(); self.f.setUp(); self.addCleanup(self.f.tearDown)
        self.root=self.f.root
        self.f.write('workflow/codegraph/audit-config.json',(Path(__file__).resolve().parents[1]/'codegraph/audit-config.json').read_text())
        self.f.write('workflow/project.json','{}')
        self.f.write('src/a.py','def first(value):\n    result = value + 1\n    return result * 2\n')
        self.f.write('src/b.py','def second(x):\n    y = x + 1\n    return y * 2\n')
        self.f.write('src/c.py','def third(x):\n    y = x + 2\n    return y * 2\n')
        self.f.write('src/app.ts','export const x = 1;\n')
    def prepare(self):
        out=s.prepare(self.root,['src']); req=json.loads((self.root/out['request']).read_text()); return out,req
    def review(self,out,req):
        return {'request_id':out['request_id'],'reviewer':'independent','roles':{k:'Fixture assessment' for k in ('hunter','skeptic','referee')},'coverage':{g:{d:{'status':'REVIEWED','reason':'Fixture inspection'} for d in info['dimensions']} for g,info in req['groups'].items()},'candidates':{x['id']:{'status':'REJECTED','reason':'Fixture separate contracts'} for x in req['candidates']},'findings':[]}
    def submit(self,data):
        self.f.write('.work/semantic-review.json',json.dumps(data)); return s.import_review(self.root,'.work/semantic-review.json')
    def test_normalized_candidates_and_language_coverage(self):
        out,req=self.prepare(); self.assertEqual(len(req['candidates']),1); self.assertEqual({x['path'] for x in req['candidates'][0]['locations']},{'src/a.py','src/b.py'}); self.assertIn('typescript:code',req['groups']); self.assertEqual(len(req['python_parsed']),3); self.assertEqual(self.submit(self.review(out,req))['status'],'REVIEW_RECORDED')
    def test_missing_coverage_and_stale_rejected(self):
        out,req=self.prepare(); data=self.review(out,req); data['coverage'].pop('typescript:code'); self.assertRaises(ValueError,self.submit,data)
        data=self.review(out,req); self.f.write('src/b.py','changed = 1\n'); self.assertRaises(ValueError,self.submit,data)
    def test_confirmation_needs_evidence_and_partial_preserved(self):
        out,req=self.prepare(); data=self.review(out,req); cid=req['candidates'][0]['id']; data['candidates'][cid]['status']='CONFIRMED'; self.assertRaises(ValueError,self.submit,data)
        data['findings']=[{'candidate_id':cid,'status':'CONFIRMED','description':'duplicate','trigger':'same input','impact':'maintenance','recommendation':'inspect extraction','skeptic_evidence':'compared callers','locations':[{'path':'src/a.py','line':999}]}]; self.assertRaises(ValueError,self.submit,data)
        data['findings'][0]['locations'][0]['line']=1; self.assertRaises(ValueError,self.submit,data); data['findings'][0]['locations'].append({'path':'src/b.py','line':1}); data['coverage']['typescript:code']['performance']['status']='UNAVAILABLE'; r=self.submit(data); self.assertEqual(r['status'],'PARTIAL_REVIEW'); self.assertEqual(r['confirmed_count'],1)
    def test_protected_scope_and_parse_gaps(self):
        self.f.write('workflow/project.json',json.dumps({'protected':['src/b.py']})); self.f.write('src/broken.py','def broken('); out,req=self.prepare(); self.assertNotIn('src/b.py',req['files']); self.assertFalse(req['candidates']); self.assertTrue(req['gaps']); self.assertEqual(self.submit(self.review(out,req))['status'],'PARTIAL_REVIEW')
    def test_optional_runtime_reports(self):
        from health import runtime_reports as r
        self.f.write('.work/mutation.json',json.dumps({'files':{'src/a.py':{'mutants':[{'status':'Killed'},{'status':'Survived'},{'status':'Pending'}]}}}))
        m=r.mutation(self.root,'.work/mutation.json'); self.assertEqual(m['counts'],{'Killed':1,'Survived':1,'Pending':1}); self.assertNotIn('score',m)
        self.f.write('.work/bench.json',json.dumps({'benchmarks':[{'name':'test_work','stats':{'min':0.1,'max':0.2,'mean':0.15,'median':0.15,'stddev':0.05,'rounds':5}}]}))
        b=r.benchmark(self.root,'.work/bench.json'); self.assertEqual(b['benchmarks'][0]['rounds'],5); self.assertEqual(b['status'],'OBSERVED_UNVERIFIED_REVISION'); self.assertEqual(r.reports(self.root,['.work/missing.json'],r.benchmark)[0]['status'],'UNAVAILABLE')
    def test_graph_changes_and_template(self):
        out,req=self.prepare(); template=json.loads((self.root/out['review_template']).read_text()); self.assertEqual(template['request_id'],out['request_id']); self.assertEqual(set(template['coverage']),set(req['groups']))
        self.f.write('.work/codegraph/map.json','{}'); self.assertRaises(ValueError,self.submit,self.review(out,req))
    def test_fresh_coverage_provenance_and_complete_scope(self):
        import sys
        from health import engine as h
        name='.work/health/coverage/run.info'
        command=[sys.executable,'-c',"from pathlib import Path; Path(%r).write_text(%r)"%(name,'SF:src/a.py\nDA:1,1\nDA:2,0\nend_of_record\n')]
        self.f.write('.work/checks.json',json.dumps({'checks':[{'name':'fixture coverage generator','argv':command,'coverage_output':name}]}))
        checks=h.run_checks(self.root,self.root/'.work/checks.json'); self.assertEqual(checks['results'][0]['coverage_output']['status'],'GENERATED')
        value,rows=h.measured_coverage(self.root,checks,{'src/a.py'},['src'],['python']); self.assertEqual(value['score'],50); self.assertEqual(rows[0]['status'],'MEASURED_FROM_APPROVED_CHECK')
        value,rows=h.measured_coverage(self.root,checks,{'src/a.py','src/b.py'},['src'],['python']); self.assertEqual(value,{}); self.assertEqual(rows[0]['missing_files'],['src/b.py'])
        self.assertRaises(ValueError,h.run_checks,self.root,self.root/'.work/checks.json')
        self.f.write(name,'changed'); value,rows=h.measured_coverage(self.root,checks,{'src/a.py'},['src'],['python']); self.assertEqual(value,{}); self.assertEqual(rows[0]['status'],'UNAVAILABLE')
