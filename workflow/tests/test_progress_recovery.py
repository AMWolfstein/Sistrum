import copy, json, sys, unittest
from pathlib import Path
WF=Path(__file__).resolve().parents[1]; sys.path.insert(0,str(WF))
from core import review_policy as rp, engine as e, records, router, attestation

class ProgressRecovery(unittest.TestCase):
    def task(self): return {'review_policy':'progress-v1','reviews':[],'checks':[{'name':'check'}],'acceptance':['behavior']}
    def review(self,t,ids=(),evidence=None,cause='same',result='NEEDS_FIXES',**kw):
        rp.available(t); t['reviews'].append({'result':result,'root_cause':cause,'approach':'initial approach','findings_ids':list(ids),'progress_evidence':evidence or {},**kw})
        rp.check_history(t)
    def rec(self,t,strategy):
        return rp.recovery(t,{'category':'architecture','assumption':'Wrong boundary','probe':'Command reproduced failure','strategy':strategy,'alternatives':['other A','other B','other C'],'verification':'Run approved check'})
    def test_progress_beyond_three_rounds(self):
        t=self.task(); self.review(t,['F1'],cause='one')
        for n in range(2,9):
            self.review(t,[f'F{n}'],{f'F{n-1}':'Independent verification of original failure'},cause=str(n))
        self.assertIsNone(rp.limit(t)); self.assertEqual(rp.status(t)['rounds'],8); self.assertFalse(rp.blocked(t))
        self.review(t,result='PASS',cause='')
        self.assertFalse(rp.blocked(t))
    def test_stalls_require_recovery_and_block_after_two_strategies(self):
        t=self.task(); self.review(t,['F1']); self.review(t,['F1'],cause='renamed cause')
        with self.assertRaisesRegex(ValueError,'Record a materially different'): rp.available(t)
        self.rec(t,'strategy A'); self.review(t,['F1']); self.assertFalse(rp.blocked(t))
        with self.assertRaises(ValueError): rp.available(t)
        with self.assertRaises(ValueError): self.rec(t,'strategy A')
        self.rec(t,'strategy B'); self.review(t,['F1']); self.assertTrue(rp.blocked(t))
        with self.assertRaises(ValueError): rp.available(t)
        with self.assertRaises(ValueError): rp.extend(t,1,'owner',False)
        rp.extend(t,1,'owner restarts',True); self.assertFalse(rp.blocked(t))
        self.rec(t,'strategy C'); self.review(t,['F2'],{'F1':'independently fixed'},cause='different')
        self.assertEqual(rp.status(t)['stalled_recoveries'],0)
    def test_repeated_same_cause_with_progress_requires_recovery(self):
        t=self.task(); self.review(t,['F1']); self.review(t,['F2'],{'F1':'proved'})
        self.assertTrue(rp.status(t)['recovery_required']); self.rec(t,'architecture change'); self.review(t,['F3'],{'F2':'proved'}); self.assertFalse(rp.blocked(t))
    def test_finding_churn_not_progress(self):
        t=self.task(); self.review(t,['F1'],cause='one'); self.review(t,['F2'],{'F1':'proved'},cause='two')
        self.review(t,['F1'],cause='three'); self.review(t,['F2'],{'F1':'again'},cause='four')
        self.assertEqual(rp.status(t)['stalled_rounds'],2)
        bad=copy.deepcopy(t); bad['reviews'][-1]['progress_evidence']={'not-known':'fake'}
        with self.assertRaises(ValueError): rp.check_history(bad)
        bad=copy.deepcopy(t); bad['reviews'][-1]['progress_evidence']={'F2':'still reported'}
        with self.assertRaises(ValueError): rp.check_history(bad)
    def test_check_and_acceptance_only_first_fail_to_pass(self):
        t=self.task(); fail={'status':'FAIL','evidence':'Actual test failure'}; passed={'status':'PASS','evidence':'Actual passing check'}
        self.review(t,['F1'],cause='a',check_progress={'check':fail},acceptance_progress={'behavior':fail})
        self.review(t,['F1'],cause='b',check_progress={'check':passed},acceptance_progress={'behavior':passed})
        self.assertEqual(len(rp.status(t)['credited_milestones']),2)
        self.review(t,['F1'],cause='c',check_progress={'check':fail}); self.review(t,['F1'],cause='d',check_progress={'check':passed})
        self.assertEqual(rp.status(t)['stalled_rounds'],2)
    def test_owner_blocked_replay_and_invalid_history(self):
        t=self.task(); self.review(t,result='BLOCKED'); self.assertTrue(rp.blocked(t)); rp.extend(t,1,'owner',True); self.review(t,['F1'],cause='other')
        bad=copy.deepcopy(t); bad['review_extensions']=[]
        with self.assertRaises(ValueError): rp.check_history(bad)
        self.review(t,['F1'],cause='new'); self.rec(t,'new strategy'); self.review(t,['F1'],cause='again')
        bad=copy.deepcopy(t); bad['recovery_history']=[]
        with self.assertRaises(ValueError): rp.check_history(bad)
    def test_router_one_primary_skill(self):
        for role,part in [('functional','diagnosing-bugs'),('architecture','systematic-debugging'),('agent','agent-introspection'),('strategy','ds-unstick'),('resume','context-resume')]:
            packet=router.packet(WF.parent,'recovery',role=role,record=False)
            self.assertEqual(packet['reference_count'],1); self.assertIn(part,packet['selected_skills'][0]['path'])
    def test_mission_local_single_ledger_roundtrip(self):
        t=self.task(); t.update(id='TOR001',title='Fixture',status='ACTIVE',mission=None,phase='implementation',recovery=None)
        self.review(t,['F1']); self.review(t,['F1']); self.rec(t,'new approach')
        state={**e.empty(),'version':2}; state['tasks']['TOR001']=t
        files=records.render(state); self.assertEqual(records.decode(json.loads(files[records.REG]),files.__getitem__),state)
        names=[p for p in files if p.endswith('/recovery.json') or p.endswith('/recovery-history.json')]; self.assertEqual(names,['workflow/records/tors/TOR001/recovery.json'])
    def test_contract_policy_is_bound_and_legacy_unchanged(self):
        t={'title':'x','scope':['x'],'acceptance':['x'],'checks':[],'implementer':'a','id':'TOR001'}
        self.assertNotEqual(attestation.contract(t),attestation.contract({**t,'review_policy':'progress-v1'}))

if __name__=='__main__': unittest.main()
