import copy, json, sys, unittest
from pathlib import Path
import test_efficiency_142 as fixture
from core import engine as e, adaptive, unified, guard, attestation, evidence as ev, incremental

class Unified150(unittest.TestCase):
    def setUp(self):
        self.f=fixture.Efficiency142(); self.f.setUp(); self.addCleanup(self.f.tearDown)
        self.root=self.f.root; self.f.write('workflow/VERSION','1.5.0\n'); self.f.git('add','workflow/VERSION'); self.f.git('commit','-qm','unified baseline')
    def test_admin_and_cross_amendment_cache(self):
        s,i,t=self.f.task(); self.f.write('docs/status.txt','bad initial\n'); v=e.verify(self.root,s,i)
        self.assertEqual([x['status'] for x in v['results']],['PASS','FAIL']); p=copy.deepcopy(self.f.plan); p['title']='New display title'; p['steps'][0]['action']='New wording'
        adaptive.amend_task(self.root,s,i,p,'display only',True); self.assertEqual(t['verification'],v); self.assertEqual(t['amendments'][-1]['action'],'administrative'); e.validate(s)
        p['acceptance']=['Updated fixture behavior']; adaptive.amend_task(self.root,s,i,p,'material contract change',True); self.assertIsNone(t['verification']); self.f.write('docs/status.txt','good now\n'); v2=e.verify(self.root,s,i)
        self.assertEqual(v2['reused_checks'],1); self.assertTrue(incremental.local_valid(self.root,t,v2)); e.validate(s)
        self.f.write('lib/value.dart','valid changed\n'); self.assertEqual(e.verify(self.root,s,i)['reused_checks'],0)
    def test_no_numeric_guard(self):
        s,i,t=self.f.task(); self.f.write('docs/status.txt','good\n'); report=guard.inspect(self.root,t,e.snapshot(self.root)); self.assertFalse(report['blocking']); self.assertFalse(any(x['code'] in {'CHANGE_ESTIMATE','DIFF_BUDGET'} for x in report['warnings']))
        self.f.write('outside.py','x=1'); self.assertRaises(ValueError,e.current,self.root,t)
    def test_narrow_exception_and_independent_review(self):
        s,i,t=self.f.task(); self.f.write('docs/status.txt','bad first\n'); v=e.verify(self.root,s,i)
        with self.assertRaises(ValueError): unified.authorize(self.root,t,'diagnostic-failure','preexisting','reason','evidence',True)
        # Unit-test mission-implementation exception policy, independently of reservation.
        t['mission']='M001'; t['type']='MISSION'
        with self.assertRaises(ValueError): unified.authorize(self.root,t,'diagnostic-failure','preexisting','reason','evidence',False)
        with self.assertRaises(ValueError): unified.authorize(self.root,t,'host-new','preexisting','reason','evidence',True)
        with self.assertRaises(ValueError): unified.authorize(self.root,t,'diagnostic-failure','flaky','reason','evidence',True)
        result=unified.authorize(self.root,t,'diagnostic-failure','preexisting','verified existing issue','baseline reproduction',True); x=result['exception']; self.assertEqual(v['results'][1]['status'],'FAIL'); self.assertTrue(unified.waived(t,v,'diagnostic-failure')); self.assertFalse(unified.waived(t,v,'host-new'))
        roles={'hunter':'checked','skeptic':'challenged','referee':'verified'}; self.assertFalse(unified.review_valid(t,{'role_review':roles},v))
        r={'role_review':roles,'check_exception_evidence':{x['id']:{'reason':'Safe to defer','finding_path':'docs/status.txt','finding_description':'Known failure'}},'findings':[{'classification':'NON_BLOCKING','path':'docs/status.txt','description':'Known failure'}]}; self.assertTrue(unified.review_valid(t,r,v)); unified.validate_exceptions(t)
        changed=copy.deepcopy(v); changed['results'][1]['sha256']='0'*64; self.assertFalse(unified.waived(t,changed,'diagnostic-failure'))
        t['phase']='final'; self.assertFalse(unified.waived(t,v,'diagnostic-failure'))
    def test_flaky_requires_observed_pass(self):
        p=self.f.plan; p['checks'][1]['argv']=[sys.executable,'-c',"from pathlib import Path; assert Path('.work/toggle').read_text()=='pass'"]
        s,i,t=self.f.task(); t['mission']='M001'; t['type']='MISSION'; self.f.write('docs/status.txt','changed\n'); self.f.write('.work/toggle','fail'); v=e.verify(self.root,s,i)
        self.f.write('.work/toggle','pass'); diag=e.verify(self.root,s,i,only=['diagnostic-failure']); self.assertEqual(diag['results'][0]['status'],'PASS'); self.assertEqual(t['verification'],v)
        x=unified.authorize(self.root,t,'diagnostic-failure','flaky','observed contradictory results','isolated fixture reproduction',True)['exception']; self.assertTrue(unified.waived(t,v,'diagnostic-failure')); unified.validate_exceptions(t); self.assertTrue(unified.local_exception_logs(self.root,t,v)); (self.root/diag['results'][0]['log']).write_text('tampered'); self.assertFalse(unified.local_exception_logs(self.root,t,v))
