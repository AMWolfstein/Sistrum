import base64, copy, hashlib, json, pathlib, shutil, subprocess, sys, tempfile, unittest
from pathlib import Path
WF=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(WF))
from core import engine as e,records,review_policy,planning_v2,gitgate,migrate_records
from core.evidence import digest

class RecordsV2Unit(unittest.TestCase):
    def test_split_roundtrip_dedup_and_tamper(self):
        repeated={'paths':['lib/'+str(x)+'.dart' for x in range(100)]}
        payload=b'{"reviewer":"example"}\n'
        s={**e.empty(),'version':2}; s['tasks']['TOR001']={'id':'TOR001','title':'Legacy','status':'CANCELLED','mission':None,'reviews':[{'review_payload':base64.b64encode(payload).decode(),'summary':'recorded'}],'verification':{'diff':repeated},'delivery':repeated}
        files=records.render(s); idx=json.loads(files[records.REG]); self.assertEqual(records.decode(idx,files.__getitem__),s)
        self.assertEqual(sum(p.endswith('.review') for p in files),1)
        self.assertEqual(sum('/objects/' in p and p.endswith('.json') for p in files),1)
        p=records.task_dir('TOR001',s['tasks']['TOR001'])+'/task.json'; files[p]+=b' '
        with self.assertRaisesRegex(ValueError,'hash mismatch'): records.decode(idx,files.__getitem__)
    def test_migration_rejects_history_change_and_downgrade(self):
        s=e.empty(); next={**s,'version':2}; gitgate.history_integrity(s,next)
        with self.assertRaises(ValueError): gitgate.history_integrity(s,{**next,'next_mission':2})
        with self.assertRaises(ValueError): gitgate.history_integrity(next,s)
    def test_review_limits_and_recovery(self):
        t={'reviews':[]}; r={'result':'NEEDS_FIXES','root_cause':'same','approach':'original'}
        for n in range(2): review_policy.available(t); t['reviews'].append(r.copy())
        rec={'assumption':'bad','probe':'checked','strategy':'different','verification':'verify'}
        review_policy.recovery(t,rec)
        with self.assertRaises(ValueError): review_policy.recovery(t,rec)
        review_policy.available(t); t['reviews'].append(r.copy()); review_policy.check_history(t)
        with self.assertRaises(ValueError): review_policy.available(t)
        with self.assertRaises(ValueError): review_policy.extend(t,1,'test',False)
        review_policy.extend(t,1,'Owner approved extra round',True); review_policy.available(t)
        review_policy.recovery(t,{**rec,'strategy':'third strategy'}); t['reviews'].append({'result':'PASS'}); review_policy.check_history(t)
    def test_chunk_coverage_is_complete_and_hash_bound(self):
        expected=[{'id':'C001','hash':'x','paths':['a']},{'id':'C002','hash':'y','paths':['b']}]
        good={'chunk_reviews':[{**c,'result':'PASS','evidence':'checked'} for c in expected],'integration_review':'Cross-chunk calls verified'}
        review_policy.check_coverage(expected,good)
        for bad in ({**good,'chunk_reviews':good['chunk_reviews'][:1]}, {**good,'chunk_reviews':[{**good['chunk_reviews'][0],'hash':'stale'},good['chunk_reviews'][1]]}, {**good,'integration_review':''}):
            with self.assertRaises(ValueError): review_policy.check_coverage(expected,bad)
    def test_collect_recover_exact_embedded_bytes_and_mark_missing(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp).resolve(); raw=b'{"reviewer":"fixture"}\n'; p='.work/evidence/TOR001/reviews/abc.json'; h=hashlib.sha256(raw).hexdigest(); s=e.empty(); s['tasks']['TOR001']={'reviews':[{'review_payload':base64.b64encode(raw).decode(),'review_artifact':{'path':p,'sha256':h}}],'verification':{'results':[{'log':'.work/evidence/TOR001/verify/00.log','sha256':'a'*64}]}}
            report=migrate_records.collect(root,s,root/'.work/record-migration/preview',publish=False)
            self.assertEqual({x['status'] for x in report['evidence']},{'VERIFIED','MISSING'}); row=next(x for x in report['evidence'] if x['status']=='VERIFIED'); self.assertEqual(row['source'],'RECOVERED_FROM_REGISTRY'); self.assertEqual((root/'.work/record-migration/preview'/row['archive']).read_bytes(),raw)
            self.assertFalse((root/'workflow/records/evidence-archive').exists())

class RecordsV2Lifecycle(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup); self.root=Path(self.tmp.name).resolve()
        shutil.copytree(WF,self.root/'workflow',ignore=shutil.ignore_patterns('__pycache__','*.pyc','records'))
        self.git('init','-q'); self.git('config','user.name','Test'); self.git('config','user.email','fixture@example.invalid')
        (self.root/'app.py').write_text('value = 1\n'); self.git('add','app.py'); self.git('commit','-qm','Initial fixture')
        self.call('setup','--offline'); self.git('add','workflow','AGENTS.md','.github/workflows/workflow-integrity.yml'); self.git('commit','-qm','Install workflow')
    def git(self,*args,ok=True):
        r=subprocess.run(['git','-C',str(self.root),*args],capture_output=True,text=True)
        if ok:self.assertEqual(r.returncode,0,r.stderr+r.stdout)
        else:self.assertNotEqual(r.returncode,0,r.stderr+r.stdout)
        return r.stdout
    def call(self,*args,ok=True):
        r=subprocess.run([sys.executable,str(self.root/'workflow/work.py'),*args],cwd=self.root,capture_output=True,text=True)
        if ok:self.assertEqual(r.returncode,0,r.stderr+r.stdout)
        else:self.assertNotEqual(r.returncode,0,r.stderr+r.stdout)
        return json.loads(r.stdout or r.stderr)
    def write(self,name,obj):
        p=self.root/'.work'/name; p.parent.mkdir(exist_ok=True,parents=True); p.write_text(json.dumps(obj)); return str(p)
    def preliminary(self,i):
        req=self.call('review',i,'--preflight')['request']
        record={'request':req,'reviewer':'independent','session':'separate','result':'READY_FOR_VERIFICATION','role_review':{'hunter':'Inspected fixture','skeptic':'Checked trigger and tests','referee':'Confirmed readiness, not final PASS'},'acceptance_evidence':{str(j):'Fixture behavior inspected; runtime pending' for j,_ in enumerate(req['acceptance'])},'finding_evidence':{k:'Independent fixture resolution inspected' for k in req['findings']},'blocking_findings':[]}
        return self.call('review',i,'--preflight-record',self.write('preflight.json',record))
    def test_migrate_then_plan_review_and_tor_delivery(self):
        old=e.load(self.root); base=self.git('rev-parse','HEAD').strip(); result=self.call('records','migrate'); self.assertEqual(result['status'],'PASS'); self.assertEqual(e.load(self.root),{**old,'version':2})
        self.git('add','-A','workflow/records'); self.git('commit','-qm','Migrate record format'); self.assertEqual(self.call('validate','--history','--base',base)['counts']['MIGRATION'],1)
        plan={'title':'Update fixture value','scope':['app.py'],'acceptance':['Value is 2'],'implementer':'writer','checks':[{'name':'value','argv':[sys.executable,'-c','from app import value; assert value == 2']}],'change_kind':'behavior','change_budget':{'files':1,'lines':4,'new_files':0,'binary_files':0},'budget_rationale':'One existing one-line fixture; no decomposition','steps':[{'action':'Update fixture value','files':['app.py'],'verification':'Run behavior check','expected':'Value equals 2'}]}
        fn=self.write('task.json',plan); self.call('tor','--plan',fn,ok=False)
        # Independent planning review is enforced for missions; leave a planning-only mission unused here.
        mid=self.call('mission','new','--title','Plan fixture')['id']; ticket={k:v for k,v in plan.items() if k!='implementer'}; mission={'lean_planning':True,'planner':'planner','spec':'spec','plan':'sequence','decisions':[],'tasks':[{**ticket,'id':'slice','depends_on':[]}],'final':ticket}; mf=self.write('mission.json',mission)
        self.call('mission','approve',mid,'--plan',mf,'--owner-approved',ok=False)
        pr={'reviewer':'independent','session':'distinct','result':'PASS','summary':'Reviewed fixture','findings':[],'plan_hash':digest(mission),'coverage':{k:'checked' for k in ('requirements','scope','dependencies','architecture','testability','risk','budget','steps','integration','granularity','simplicity','verification_cost','policy')}}
        self.call('mission','approve',mid,'--plan',mf,'--review',self.write('plan-review.json',pr),'--owner-approved'); self.call('records','stage'); self.git('commit','-qm','Approve fixture plan')
        self.call('tor','--plan',fn,'--owner-approved',ok=False)
        i=self.call('task','reserve','--mission',mid,'--plan',self.write('reserved.json',{**plan,'ticket':'slice'}))['id']; self.assertEqual(i,'M001-T001')
        with e.transaction(self.root) as s:s['tasks'][i]['graph']={'status':'UNAVAILABLE','output':'fixture unavailable'}
        self.call('graph','--task',i,'--manual-evidence','Inspected fixture and callers'); (self.root/'app.py').write_text('value = 2\n'); self.preliminary(i); self.call('verify',i)
        req=self.call('review',i); self.assertIsNone(req['review_limit']); self.assertEqual(req['review_progress']['policy'],'progress-v1')
        review={'reviewer':'independent','session':'different','request':req['request'],'diff_hash':req['diff_hash'],'result':'PASS','summary':'Behavior independently checked','role_review':{'hunter':'Read the fixture change and behavior test','skeptic':'Verified the asserted value against source','referee':'Confirmed actual check evidence'},'acceptance':plan['acceptance'],'findings':[]}
        self.call('review',i,'--record',self.write('review.json',review)); self.call('task','complete',i); self.call('commit',i,'--description','- Update fixture value.\n- Verify the behavior check.')
        self.assertFalse(self.git('status','--porcelain')); self.assertEqual(self.call('status')['missions'][mid]['tasks']['T001'],'COMMITTED'); self.assertEqual(self.call('history','--task',i)['approval'],'PASS'); self.assertEqual(self.call('validate','--history','--base',base)['counts']['DELIVERY'],1)
