import json, sys, unittest
from pathlib import Path
WF=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(WF))
from core import engine as e, records, mission_policy as mp
from core.evidence import digest
from test_records_v2 import RecordsV2Lifecycle

class CompactLifecycle(RecordsV2Lifecycle):
    # Inherit fixture helpers, not the existing test: it is run by its own module.
    test_migrate_then_plan_review_and_tor_delivery=None
    def setup_compact(self):
        self.base=self.git('rev-parse','HEAD').strip(); self.call('records','migrate'); self.git('add','-A','workflow/records'); self.git('commit','-qm','Compact migration')
        self.plan={'title':'Update fixture','scope':['app.py'],'acceptance':['Value is 2'],'implementer':'writer','checks':[{'name':'value','argv':[sys.executable,'-c','from app import value; assert value == 2']}],'change_kind':'behavior','change_budget':{'files':1,'lines':10,'new_files':0,'binary_files':0},'budget_rationale':'One fixture source file','steps':[{'action':'Update value','files':['app.py'],'verification':'Run check','expected':'Value equals 2'}]}
    def manual(self,i):
        with e.transaction(self.root) as s: s['tasks'][i]['graph']={'status':'UNAVAILABLE','output':'offline fixture'}
        self.call('graph','--task',i,'--manual-evidence','Inspected fixture and callers')
    def verdict(self,i,plan,ok=True,**kw):
        req=self.call('review',i); r={'reviewer':'independent','session':'separate','request':req['request'],'diff_hash':req['diff_hash'],'result':'PASS','summary':'Checked fixture','role_review':{'hunter':'Inspected fixture diff and callers','skeptic':'Checked fixture test behavior and prior findings','referee':'Verified current evidence and acceptance'},'acceptance':plan['acceptance'],'findings':[],**kw}
        return self.call('review',i,'--record',self.write('review.json',r),ok=ok)
    def commit(self,i):
        self.call('task','complete',i); return self.call('commit',i,'--description','- Record fixture application work.\n- Verify the required behavior independently.')
    def reserve(self,mid,phase,plan):
        i=self.call('task','reserve','--mission',mid,'--phase',phase,'--plan',self.write('task.json',plan),'--owner-approved')['id']; self.manual(i); return i
    def test_tor_rejects_nonblocker(self):
        self.setup_compact(); i=self.call('tor','--plan',self.write('task.json',self.plan),'--owner-approved')['id']; self.manual(i); (self.root/'app.py').write_text('value = 2\n'); self.preliminary(i); self.call('verify',i)
        f={'path':'app.py','description':'Style candidate','evidence':'Fixture','fix':'Check improvement','classification':'NON_BLOCKING'}
        self.verdict(i,self.plan,ok=False,findings=[f]); self.verdict(i,self.plan,result='NEEDS_FIXES',root_cause='fixture',approach='fix',findings=[f]); fid=next(iter(self.call('findings','list')))
        self.call('task','override',i,'--reason','try bypass','--owner-approved',ok=False); self.verdict(i,self.plan,ok=False)
        self.verdict(i,self.plan,verified_resolutions=[fid],resolution_evidence={fid:'Independent resolution checked'}); self.commit(i)
        self.assertEqual(self.call('status')['tors'][i]['status'],'COMMITTED'); self.assertEqual(self.call('findings','list')[fid]['status'],'RESOLVED'); self.assertEqual(self.call('validate','--history','--base',self.base)['counts']['DELIVERY'],1)
    def test_mission_order_cleanup_deadcode_final(self):
        self.setup_compact(); mid=self.call('mission','new','--title','Fixture')['id']; ticket={k:v for k,v in self.plan.items() if k!='implementer'}
        final={**ticket,'title':'Final integration'}; plan={'lean_planning':True,'planner':'planner','spec':'Spec','plan':'Sequence','decisions':['Keep behavior'],'tasks':[{**ticket,'id':'first','depends_on':[]},{**ticket,'id':'second','depends_on':[]}],'final':final}
        pr={'reviewer':'independent','session':'separate','result':'PASS','summary':'Review done','findings':[],'plan_hash':digest(plan),'coverage':{k:'checked' for k in ('requirements','scope','dependencies','architecture','testability','risk','budget','steps','integration','granularity','simplicity','verification_cost','policy')}}
        self.call('mission','approve',mid,'--plan',self.write('mission.json',plan),'--review',self.write('plan-review.json',pr),'--owner-approved'); self.call('records','stage'); self.git('commit','-qm','Approve plan')
        self.assertEqual(len(self.call('status')['missions'][mid]['tasks']),5)
        self.call('mission','new','--title','Not allowed',ok=False); self.call('tor','--plan',self.write('task.json',self.plan),'--owner-approved',ok=False); self.call('task','reserve','--mission',mid,'--plan',self.write('task.json',{**self.plan,'ticket':'second'}),ok=False)
        one=self.reserve(mid,'implementation',{**self.plan,'ticket':'first'}); (self.root/'app.py').write_text('value = 2\n'); self.preliminary(one); self.call('verify',one)
        f={'path':'app.py','description':'Style candidate','evidence':'Fixture','fix':'Review representation','classification':'NON_BLOCKING'}; self.verdict(one,self.plan,findings=[f]); self.commit(one)
        two=self.reserve(mid,'implementation',{**self.plan,'ticket':'second'}); (self.root/'app.py').write_text('value = 2\n# fixture\n'); self.preliminary(two); self.call('verify',two); self.verdict(two,self.plan); self.commit(two)
        self.call('mission','close',mid,ok=False); self.call('task','reserve','--mission',mid,'--phase','final','--plan',self.write('task.json',{**final,'implementer':'writer'}),ok=False)
        fid=next(iter(self.call('findings','list'))); cleanup={**self.plan,'title':'Resolve all findings','resolves':[fid]}
        self.call('task','reserve','--mission',mid,'--phase','cleanup','--plan',self.write('task.json',{**cleanup,'resolves':[]}),'--owner-approved',ok=False)
        i=self.reserve(mid,'cleanup',cleanup); self.preliminary(i); self.call('verify',i); self.verdict(i,cleanup,ok=False); self.verdict(i,cleanup,verified_resolutions=[fid],resolution_evidence={fid:'Independently proved no outstanding issue in fixture'}); self.commit(i)
        self.assertEqual(self.call('findings','list')[fid]['status'],'RESOLVED')
        dead={**self.plan,'title':'Dead-code cleanup'}; i=self.reserve(mid,'deadcode',dead); self.preliminary(i); self.call('verify',i); req=self.call('review',i)['deadcode_request']; self.verdict(i,dead,ok=False)
        result=self.call('deadcode-scan',i); self.assertEqual(result['status'],'RECORDED')
        report={'request':req,'scan_hash':result['scan_hash'],'coverage':{k:'Inspected fixture and baseline; no dead code in this category' for k in req['categories']},'tools':['Original audit and manual baseline comparison'],'removed':[],'retained':[],'preexisting':[],'unresolved':[], 'candidate_dispositions':{x['id']:{'status':'FALSE_POSITIVE','evidence':'Fixture checked independently'} for x in result['findings']},'gap_evidence':{k:'Independent fixture source and baseline inspection' for k in result['gaps']}}
        self.verdict(i,dead,deadcode_report=report); self.commit(i)
        last=self.reserve(mid,'final',{**final,'implementer':'writer'}); self.preliminary(last); self.call('verify',last); self.verdict(last,final); self.commit(last)
        idx=self.call('status'); self.assertEqual(idx['missions'][mid]['status'],'CLOSED'); self.assertEqual(idx['missions'][mid]['tasks_completed'],5); self.assertNotIn('tasks',idx['missions'][mid]); self.assertFalse(self.git('status','--porcelain'))
        self.assertEqual(self.call('validate','--history','--base',self.base)['counts']['DELIVERY'],5)
        self.assertTrue((self.root/'workflow/records/missions/M001/tasks/T003-cleanup/task.json').exists()); self.assertTrue((self.root/'workflow/records/missions/M001/tasks/T004-deadcode/audit.json.gz').exists()); self.assertFalse((self.root/'workflow/records/backlog').exists())
        self.assertEqual(self.call('mission','new','--title','Next')['id'],'M002')
