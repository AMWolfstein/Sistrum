import copy, gzip, json, sys, tempfile, unittest
from pathlib import Path
WF=Path(__file__).resolve().parents[1]; sys.path.insert(0,str(WF))
from core import lean_planning as lp, engine as e, records, planning_v2
from core.evidence import digest

class LeanPlanning141(unittest.TestCase):
    def setUp(self):
        self.plan=lp.normalize(json.loads((WF/'templates/mission.json').read_text()))
        self.review=json.loads((WF/'templates/plan-review.json').read_text()); self.review['plan_hash']=digest(self.plan)
    def test_profiles_expanded_once_and_policy_validated(self):
        result=lp.report(self.plan); self.assertEqual(result['unique_commands'],1); self.assertEqual(result['check_invocations'],2)
        planning_v2.mission_review(self.plan,self.review,True,adaptive=True)
        for key in ('verification_cost','policy'):
            r=copy.deepcopy(self.review); r['coverage'].pop(key)
            with self.assertRaises(ValueError): planning_v2.mission_review(self.plan,r,True,adaptive=True)
        bad=copy.deepcopy(self.plan); bad['decisions'].append('No non-blocking findings in any ticket.')
        with self.assertRaises(ValueError): lp.validate(bad)
        bad=copy.deepcopy(self.plan); bad['tasks'][0]['acceptance'].append('Zero findings')
        with self.assertRaises(ValueError): lp.validate(bad)
        good=copy.deepcopy(self.plan); good['final']['acceptance'].append('Zero findings'); lp.validate(good)
        good['tasks'][0]['steps'][0]['files']=[]; lp.validate(good)
    def test_new_tool_requires_specific_authorization(self):
        t=copy.deepcopy(self.plan['tasks'][0]); t['scope'].append('scripts/')
        self.assertTrue(lp.new_tool('scripts/check_workflow_jobs.py',t)); self.assertFalse(lp.new_tool('lib/music.dart',t))
        t['verification_tools']=[{'path':'scripts/check_workflow_jobs.py','reason':'Existing parser cannot cover required semantic check','owner_approved':False}]
        with self.assertRaises(ValueError): lp.validate_task(t,True)
        t['verification_tools'][0]['owner_approved']=True; lp.validate_task(t,True)
    def test_failed_plan_rounds_require_recovery_and_restart(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d).resolve(); p=self.plan
            def fail(n):
                r={**self.review,'result':'NEEDS_FIXES','summary':f'Failed round {n}','findings':[{'id':'scope-1','description':'Same issue','evidence':f'Review {n}'}]}; return lp.progress(root,'M002','round',p,r)
            fail(1); self.assertTrue(fail(2)['recovery_required'])
            with self.assertRaises(ValueError): lp.approval_allowed(root,'M002',p,self.review)
            lp.progress(root,'M002','recovery',record={'diagnosis':'Overengineered plan','strategy':'Reduce scope','verification':'Review again'}); self.assertTrue(fail(3)['recovery_required'])
            lp.progress(root,'M002','recovery',record={'diagnosis':'Still too complex','strategy':'Use existing tools','verification':'Review again'}); self.assertTrue(fail(4)['blocked'])
            with self.assertRaises(ValueError): lp.progress(root,'M002','restart',reason='retry',approved=False)
            lp.progress(root,'M002','restart',reason='Owner permits revised plan',approved=True); lp.approval_allowed(root,'M002',p,self.review)
    def test_compact_audit_roundtrip_and_legacy_bytes(self):
        s={**e.empty(),'version':2}; old=e.mission(s,'Historical'); m=s['missions'][old]; m['status']='CLOSED'; m['closed_at']='fixture'
        before=records.render(s); mid=e.mission(s,'New',adaptive=True,lean=True); s['missions'][mid].update(plan=self.plan,status='APPROVED',plan_review=planning_v2.mission_review(self.plan,self.review,True,adaptive=True))
        i=mid+'-T001'; t={'id':i,'title':'Fixture','mission':mid,'phase':'implementation','status':'ACTIVE','lean_records':True,'reviews':[{'result':'NEEDS_FIXES','summary':'Repeated context '+('x'*4000)} for _ in range(12)],'ticket':'slice-1'}; s['tasks'][i]=t
        fid='F-0123456789abcdef'; s['findings'][fid]={'id':fid,'tasks':[i],'classification':'BLOCKING','status':'RESOLVED'}
        files=records.render(s); idx=json.loads(files[records.REG]); self.assertEqual(records.decode(idx,files.__getitem__),s)
        self.assertTrue(all(files[p]==b for p,b in before.items() if '/missions/M001/' in p))
        self.assertEqual(sum('/tasks/T001/' in p for p in files),2); dest=records.task_dir(i,t); a=dest+'/audit.json.gz'; self.assertLess(len(files[a]),1000); self.assertEqual(json.loads(gzip.decompress(files[a])),t)
        self.assertIn('verification.json', '\n'.join(files)); self.assertIn('findings.json','\n'.join(files)); self.assertEqual(records.render(s,files.__getitem__),files)
        files[a]+=b' '; self.assertRaises(ValueError,records.decode,idx,files.__getitem__)

if __name__=='__main__': unittest.main()
