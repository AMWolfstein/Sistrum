import json, os, shutil, subprocess, sys, tempfile, unittest
from pathlib import Path

WF=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(WF))
from core import engine as e
from health.engine import score

class WorkflowTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name).resolve()
        shutil.copytree(WF,self.root/'workflow',ignore=shutil.ignore_patterns('__pycache__','*.pyc','reviewer.pub','owner.pub'))
        self.git('init','-q'); self.git('config','user.email','test@example.invalid'); self.git('config','user.name','Test')
        (self.root/'app.py').write_text('value = 1\n'); self.git('add','app.py'); self.git('commit','-qm','Initial application')
        self.keys=tempfile.TemporaryDirectory(); self.reviewer_key=Path(self.keys.name)/'reviewer.pem'; self.owner_key=Path(self.keys.name)/'owner.pem'
        for key in (self.reviewer_key,self.owner_key):
            subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(key)],check=True,capture_output=True)
            subprocess.run(['openssl','pkey','-in',str(key),'-pubout','-out',str(key)+'.pub'],check=True,capture_output=True)
        self.call('setup','--offline','--reviewer-key',str(self.reviewer_key)+'.pub','--owner-key',str(self.owner_key)+'.pub'); self.git('add','workflow','AGENTS.md','.github/workflows/workflow-integrity.yml'); self.git('commit','-qm','Install workflow')
        self.plan={'title':'Change value','scope':['app.py'],'acceptance':['Value changed to 2'],'implementer':'writer','checks':[{'name':'behavior','argv':[sys.executable,'-c','from app import value; assert value == 2']}]}
        self.write('task.json',self.plan)
    def tearDown(self): self.tmp.cleanup(); self.keys.cleanup()
    def git(self,*a,ok=True):
        r=subprocess.run(['git','-C',str(self.root),*a],capture_output=True,text=True)
        if ok: self.assertEqual(r.returncode,0,r.stderr)
        return r
    def call(self,*a,ok=True):
        r=subprocess.run([sys.executable,str(self.root/'workflow/work.py'),*a],cwd=self.root,capture_output=True,text=True)
        if ok: self.assertEqual(r.returncode,0,r.stdout+r.stderr)
        else: self.assertNotEqual(r.returncode,0,r.stdout+r.stderr)
        return json.loads(r.stdout) if r.stdout.strip() else json.loads(r.stderr)
    def write(self,name,data): (self.root/'.work'/name).write_text(json.dumps(data))
    def reserve(self,*a):
        result=self.call('tor','--plan','.work/task.json',*a); i=result['id']
        # Simulate CGC unavailable result so the gate/fallback can be tested offline.
        with e.transaction(self.root) as state: state['tasks'][i]['graph']={'status':'UNAVAILABLE','output':'offline fixture'}
        self.call('graph','--task',i,'--manual-evidence','Read app.py and all callers; no additional callers in fixture')
        return i
    def edit(self,value=2): (self.root/'app.py').write_text(f'value = {value}\n')
    def sign(self,path,key=None,out=None):
        src=self.root/path; dst=self.root/(out or (path+'.sig')); subprocess.run(['openssl','pkeyutl','-sign','-rawin','-inkey',str(key or self.reviewer_key),'-in',str(src),'-out',str(dst)],check=True,capture_output=True); return str(dst.relative_to(self.root))
    def review(self,i,findings=None,**kwargs):
        packet=self.call('review',i); data={'reviewer':'reviewer','session':'reviewer-context-1','request':packet['request'],'diff_hash':packet['diff_hash'],'result':'PASS','summary':'Behavior independently checked in fixture','acceptance':self.plan['acceptance'],'findings':findings or [],**kwargs}
        if data.get('deep_report'):
            import hashlib
            data['deep_report_sha256']=hashlib.sha256((self.root/data['deep_report']).read_bytes()).hexdigest()
        self.write('review.json',data); self.sign('.work/review.json'); return data

    def finish(self,i,**kwargs):
        self.call('verify',i); self.review(i,**kwargs); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',i); return self.call('commit',i)
    def test_fresh_and_integrity(self):
        s=self.call('status'); self.assertEqual(s['tasks'],{}); self.assertEqual(s['missions'],{}); self.assertEqual(s['next_tor'],1); self.assertEqual(s['next_mission'],1); self.assertEqual(self.call('validate')['status'],'PASS'); self.call('setup','--offline'); self.assertEqual(self.call('status'),s)
    def test_agents_install(self):
        target=self.root/'AGENTS.md'; template=self.root/'workflow/templates/AGENTS.md'
        self.assertEqual(target.read_bytes(),template.read_bytes())
        self.assertEqual(self.call('doctor')['agents_md'],'CURRENT')
        self.call('setup','--offline'); self.assertEqual(target.read_bytes(),template.read_bytes())
        target.write_text('Different instructions')
        self.assertEqual(self.call('doctor',ok=False)['agents_md'],'MISSING_OR_OUTDATED')
        self.call('setup','--offline',ok=False)
        self.assertEqual(target.read_text(),'Different instructions')
        target.unlink(); self.call('setup','--offline')
        self.assertEqual(target.read_bytes(),template.read_bytes())
    def test_commit_lifecycle_and_nonblocking(self):
        i=self.reserve(); self.assertEqual(i,'TOR001'); self.edit(); f={'path':'app.py','description':'Potential improvement','evidence':'Observed value representation','fix':'Improve representation','classification':'NON_BLOCKING'}
        self.finish(i,findings=[f]); s=self.call('status'); self.assertEqual(s['tasks'][i]['status'],'COMMITTED'); self.assertEqual(len(s['findings']),1); self.assertFalse(self.git('status','--porcelain').stdout); self.call('validate'); self.assertIn('Workflow-Diff:',self.git('log','-1','--format=%B').stdout)
    def test_failed_verification_and_stale_review(self):
        i=self.reserve(); self.edit(3); self.call('verify',i,ok=False); self.review(i); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False); self.edit(); self.call('verify',i); self.review(i); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.edit(4); self.call('task','complete',i,ok=False)
    def test_self_review_and_blocking(self):
        i=self.reserve(); self.edit(); self.call('verify',i); self.review(i,reviewer='writer'); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        f={'path':'app.py','description':'Blocking example','evidence':'Fixture evidence','fix':'Fix example','classification':'BLOCKING'}; self.review(i,[f]); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        self.review(i,[f],result='NEEDS_FIXES',root_cause='test cause',approach='first'); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.review(i); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False); ids=list(self.call('findings','list')); self.finish(i,fixed_findings=ids); self.assertEqual(self.call('findings','list')[ids[0]]['status'],'RESOLVED')
    def test_protection(self):
        i=self.reserve(); self.edit(); (self.root/'workflow/README.md').write_text('modified'); self.call('verify',i,ok=False); self.call('health','--path','workflow/core',ok=False)
    def test_direct_commit_rejected(self):
        self.edit(); self.git('add','app.py'); self.assertNotEqual(self.git('commit','-m','Bypass',ok=False).returncode,0)
    def test_single_active_cancel(self):
        i=self.reserve(); self.call('tor','--plan','.work/task.json',ok=False); self.call('task','cancel',i,'--reason','Owner cancelled'); self.assertEqual(self.reserve(),'TOR002')
    def test_missing_override_confirmation(self):
        i=self.reserve(); self.edit(); self.call('task','override',i,'--reason','No terminal',ok=False); self.assertIsNone(self.call('status')['tasks'][i]['override'])
    def test_scope_and_cgc_integrity(self):
        self.plan['scope']=['workflow/']; self.write('task.json',self.plan); self.call('tor','--plan','.work/task.json',ok=False); p=self.root/'workflow/codegraph/README.md'; p.write_bytes(p.read_bytes()+b'changed'); self.call('validate',ok=False)
    def test_mission_dependencies_and_cleanup(self):
        mid=self.call('mission','new','--title','Example')['id']; self.assertEqual(mid,'M001'); self.write('mission.json',{'spec':'spec','plan':'plan','tasks':[{'id':'one','depends_on':[],**{k:self.plan[k] for k in ('title','scope','acceptance','checks')}},{'id':'two','depends_on':['one'],**{k:self.plan[k] for k in ('title','scope','acceptance','checks')}}],'decisions':[],'final':{k:self.plan[k] for k in ('title','scope','acceptance','checks')}}); self.call('mission','approve',mid,'--plan','.work/mission.json'); self.plan['ticket']='two'; self.write('task.json',self.plan); self.call('task','reserve','--mission',mid,'--plan','.work/task.json',ok=False); self.plan['ticket']='one'; self.write('task.json',self.plan); i=self.call('task','reserve','--mission',mid,'--plan','.work/task.json')['id']; self.assertEqual(i,'M001-T001'); self.call('mission','close',mid,ok=False)
    def test_health_no_fabricated_score(self):
        r=self.call('health','--backlog-only'); self.assertIsNone(r['score']['composite']); self.assertEqual(r['score']['coverage_weight'],0); self.assertIsNone(score({'static_graph':{'score':100,'evidence':['example']}},False)['composite'])

    def test_verification_cache_and_tampered_evidence(self):
        i=self.reserve(); self.edit(); first=self.call('verify',i); second=self.call('verify',i,'--reuse')
        self.assertEqual(second.get('cache'),'REUSED_IDENTICAL_INPUTS'); self.assertEqual(first['record_hash'],second['record_hash'])
        self.review(i); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',i)
        (self.root/first['results'][0]['log']).write_text('tampered')
        self.call('commit',i,ok=False)
        third=self.call('verify',i,'--reuse'); self.assertNotEqual(third['record_hash'],first['record_hash']); self.assertNotIn('cache',third)
        self.call('task','complete',i,ok=False)
        self.review(i); r=self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',i)
        (self.root/r['review_artifact']['path']).write_text('{}')
        self.call('commit',i,ok=False)
        self.review(i); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',i); self.call('commit',i)

    def test_baseline_failure_conservative_comparison(self):
        self.plan['checks'].append({'name':'preexisting','argv':[sys.executable,'-c','import sys; print("old diagnostic"); sys.exit(1)'],'allow_baseline_failure':True})
        self.write('task.json',self.plan); i=self.reserve(); baseline=self.call('baseline',i); self.assertEqual([x['status'] for x in baseline['results']],['FAIL','FAIL'])
        self.edit(); v=self.call('verify',i); self.assertEqual([x['status'] for x in v['results']],['PASS','BASELINE_FAILURE'])
        self.review(i); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',i)
        (self.root/baseline['results'][1]['log']).write_text('changed baseline evidence')
        self.call('commit',i,ok=False); v=self.call('verify',i,ok=False); self.assertEqual(v['results'][1]['status'],'FAIL')

    def test_sensitive_requires_validated_artifacts_and_nonblocking_mapping(self):
        from core import runtime
        if runtime.status(self.root)['bug_evidence']!='READY': self.skipTest('Node.js >=22 not available')
        self.plan['sensitive']=True; self.write('task.json',self.plan); i=self.reserve(); self.edit(); self.call('verify',i)
        self.review(i,deep_review={'hunter':'prose','skeptic':'prose','referee':'prose'}); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        hunter=[{'bugId':'B1','severity':'Low','category':'logic','file':'app.py','lines':'1','claim':'Fixture non-blocking concern','evidence':'value=2','runtimeTrigger':'Fixture','crossReferences':['app.py:1'],'confidenceScore':80}]
        skeptic=[{'bugId':'B1','response':'ACCEPT','analysisSummary':'Fixture'}]
        referee=[{'bugId':'B1','verdict':'REAL_BUG','trueSeverity':'Low','confidenceScore':80,'confidenceLabel':'high','verificationMode':'EVIDENCE_BASED','analysisSummary':'Fixture'}]
        for n,x in [('hunter',hunter),('skeptic',skeptic),('referee',referee)]: self.write(n+'.json',x)
        report=self.call('bug-evidence',i,'--hunter','.work/hunter.json','--skeptic','.work/skeptic.json','--referee','.work/referee.json'); self.assertEqual(report['confirmed_paths'],{'B1':'app.py'})
        path=f'.work/runtime/{i}-bug-evidence.json'; self.review(i,deep_report=path,deep_dispositions={'B1':'unmapped prose'}); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        f={'path':'app.py','description':'Fixture non-blocking concern','evidence':'Confirmed by fixture','fix':'Improve later','classification':'NON_BLOCKING'}
        self.review(i,[f],deep_report=path,deep_dispositions={'B1':f['description']}); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',i)
        self.write('referee.json',[]); self.call('commit',i,ok=False)
        self.write('referee.json',referee); self.call('commit',i); self.assertEqual(self.call('validate')['status'],'PASS')

    def test_full_mission_exact_contract_cleanup_final_and_history(self):
        mid=self.call('mission','new','--title','Integration')['id']; contract={k:self.plan[k] for k in ('title','scope','acceptance','checks')}; final={**contract,'title':'Final integration','acceptance':['All behavior works together']}
        self.write('mission.json',{'spec':'spec','plan':'plan','tasks':[{'id':'slice','depends_on':[],**contract}],'decisions':[],'final':final}); self.call('mission','approve',mid,'--plan','.work/mission.json')
        self.plan['ticket']='slice'
        for patch in ({'scope':['other.py']},{'acceptance':['different']},{'checks':[{'name':'different','argv':[sys.executable,'--version']}]},{'sensitive':True},{'dependencies_approved':True}):
            self.write('task.json',{**self.plan,**patch}); self.call('task','reserve','--mission',mid,'--plan','.work/task.json',ok=False)
        self.write('task.json',self.plan); i=self.call('task','reserve','--mission',mid,'--plan','.work/task.json')['id']
        def manual(task):
            with e.transaction(self.root) as state: state['tasks'][task]['graph']={'status':'UNAVAILABLE','output':'fixture'}
            self.call('graph','--task',task,'--manual-evidence','Fixture inspection')
        manual(i); self.edit(); f={'path':'app.py','description':'Prior issue','evidence':'fixture finding','fix':'revalidate','classification':'NON_BLOCKING'}; self.finish(i,findings=[f]); fid=next(iter(self.call('findings','list')))
        self.call('findings','defer',fid,'--mission',mid,'--reason','skip in scope',ok=False)
        self.plan={**final,'implementer':'writer'}; self.write('task.json',self.plan); self.call('task','reserve','--mission',mid,'--phase','final','--plan','.work/task.json',ok=False)
        self.plan={**contract,'title':'Cleanup verification','acceptance':['Finding independently revalidated'],'implementer':'writer','resolves':[fid]}; self.write('task.json',self.plan)
        cleanup=self.call('task','reserve','--mission',mid,'--phase','cleanup','--plan','.work/task.json')['id']; manual(cleanup)
        self.call('verify',cleanup); self.review(cleanup,verified_resolutions=[fid]); self.call('review',cleanup,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        self.review(cleanup,verified_resolutions=[fid],resolution_evidence={fid:'Fixture issue no longer present; direct behavior checked'}); self.call('review',cleanup,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('task','complete',cleanup); self.call('commit',cleanup); self.assertEqual(self.call('findings','list')[fid]['status'],'RESOLVED')
        self.plan={**final,'implementer':'writer'}; self.write('task.json',{**self.plan,'acceptance':['different']}); self.call('task','reserve','--mission',mid,'--phase','final','--plan','.work/task.json',ok=False)
        self.write('task.json',self.plan); last=self.call('task','reserve','--mission',mid,'--phase','final','--plan','.work/task.json')['id']; manual(last); self.finish(last); self.call('mission','close',mid); self.git('add','workflow/records/registry.json'); self.git('commit','-qm','Close mission'); report=self.call('validate','--history'); self.assertEqual(report['counts']['DELIVERY'],3)

    def test_git_prepush_remote_and_force_protection(self):
        i=self.reserve(); self.edit(); self.finish(i); history=self.call('validate','--history'); self.assertEqual(history['counts']['DELIVERY'],1)
        # Actual Git transfer to a local bare remote, no external service required.
        remote=self.root/'.work/remote.git'; subprocess.run(['git','init','--bare','-q',str(remote)],check=True); self.git('remote','add','origin',str(remote)); self.git('push','-u','origin','HEAD:refs/heads/main')
        delivered=self.git('rev-parse','HEAD').stdout.strip(); self.assertEqual(subprocess.check_output(['git','--git-dir',str(remote),'rev-parse','refs/heads/main'],text=True).strip(),delivered)
        self.git('branch','old-delivery','HEAD~1'); self.assertNotEqual(self.git('push','--force','origin','old-delivery:refs/heads/main',ok=False).returncode,0)
        self.assertNotEqual(self.git('push','origin',':refs/heads/main',ok=False).returncode,0)
        # Bypass local hooks deliberately as a negative fixture; pre-push/CI must still reject the unapproved commit.
        self.edit(3); self.git('add','app.py'); self.git('-c','core.hooksPath=/dev/null','commit','-qm','Bypassed approval')
        self.call('validate','--history','--base',delivered,ok=False); self.assertNotEqual(self.git('push','origin','HEAD:refs/heads/main',ok=False).returncode,0)

    def test_manual_override_signed_and_history(self):
        i=self.reserve(); self.edit(3); reason='Owner fixture accepts risk'
        req=self.call('task','override',i,'--reason',reason,ok=False); self.assertEqual(req['status'],'SIGNATURE_REQUIRED'); self.assertIsNone(self.call('status')['tasks'][i]['override'])
        sig=self.sign(req['request'],self.reviewer_key); self.call('task','override',i,'--reason',reason,'--signature',sig,ok=False)
        sig=self.sign(req['request'],self.owner_key); self.call('task','override',i,'--reason',reason,'--signature',sig)
        self.assertEqual(self.call('task','complete',i)['approval'],'OVERRIDE_PASS'); self.call('commit',i); self.assertEqual(self.call('validate','--history')['counts']['DELIVERY'],1)
    def test_unsigned_wrong_key_tampered_and_replay_review(self):
        i=self.reserve(); self.edit(); self.call('verify',i); data=self.review(i)
        self.call('review',i,'--record','.work/review.json',ok=False)
        self.sign('.work/review.json',self.owner_key); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        self.sign('.work/review.json'); self.write('review.json',{**data,'summary':'Forged summary'}); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        self.write('review.json',data); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig'); self.call('review',i,'--record','.work/review.json','--signature','.work/review.json.sig',ok=False)
        self.call('task','complete',i); self.call('commit',i); self.assertEqual(self.call('validate','--history')['counts']['DELIVERY'],1)
    def test_commit_does_not_push_and_explicit_push(self):
        remote=Path(self.keys.name)/'remote.git'; subprocess.run(['git','init','--bare','-q',str(remote)],check=True); self.git('remote','add','origin',str(remote)); branch=self.git('branch','--show-current').stdout.strip(); self.git('push','-u','origin','HEAD:refs/heads/'+branch)
        before=subprocess.check_output(['git','--git-dir',str(remote),'rev-parse','refs/heads/'+branch],text=True).strip()
        i=self.reserve(); self.edit(); result=self.finish(i); self.assertEqual(result['push'],'NOT_RUN')
        self.assertEqual(subprocess.check_output(['git','--git-dir',str(remote),'rev-parse','refs/heads/'+branch],text=True).strip(),before)
        self.call('push',i); self.assertEqual(subprocess.check_output(['git','--git-dir',str(remote),'rev-parse','refs/heads/'+branch],text=True).strip(),result['commit'])
    def test_pinned_key_immutable(self):
        p=self.root/'workflow/records/reviewer.pub'; p.write_bytes((self.root/'workflow/records/owner.pub').read_bytes()); self.git('add','workflow/records/reviewer.pub'); self.assertNotEqual(self.git('commit','-qm','Replace reviewer key',ok=False).returncode,0)

    def test_removed_runtime_and_two_task_types(self):
        for args in [('integrations','status'),('integrations','jury'),('task','reserve','--plan','.work/task.json'),('commit','TOR001','--no-push')]: self.call(*args,ok=False) if args[0] not in {'integrations','task','commit'} else self.assertNotEqual(subprocess.run([sys.executable,str(self.root/'workflow/work.py'),*args],cwd=self.root,capture_output=True).returncode,0)
        i=self.reserve(); self.assertEqual(self.call('status')['tasks'][i]['type'],'TOR')

class KeyBootstrapTest(unittest.TestCase):
    """Installation committed with a registry but without public keys, keys registered afterwards."""
    PUBS=('workflow/records/reviewer.pub','workflow/records/owner.pub')
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name).resolve()
        shutil.copytree(WF,self.root/'workflow',ignore=shutil.ignore_patterns('__pycache__','*.pyc','reviewer.pub','owner.pub'))
        for n in self.PUBS: (self.root/n).unlink(missing_ok=True)
        for n in ('workflow/records/registry.json',): (self.root/n).unlink(missing_ok=True)
        self.git('init','-q'); self.git('config','user.email','t@example.invalid'); self.git('config','user.name','T')
        (self.root/'app.py').write_text('v=1\n'); self.git('add','app.py'); self.git('commit','-qm','app')
        self.k=Path(self.tmp.name+'-keys'); self.k.mkdir()
        for n in ('reviewer','owner'):
            subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(self.k/(n+'.pem'))],check=True,capture_output=True)
            subprocess.run(['openssl','pkey','-in',str(self.k/(n+'.pem')),'-pubout','-out',str(self.k/(n+'.pub'))],check=True,capture_output=True)
        # Legacy install: registry committed first, keys are not yet in HEAD.
        self.call('setup','--offline','--reviewer-key',str(self.k/'reviewer.pub'),'--owner-key',str(self.k/'owner.pub'))
        self.git('add','workflow'); self.git('reset','-q','--',*self.PUBS); self.git('-c','core.hooksPath=/dev/null','commit','-qm','Install without keys')  # fixture: legacy install predates hooks
        self.assertNotEqual(self.git('cat-file','-e','HEAD:'+self.PUBS[0],ok=False).returncode,0)
        self.git('add','AGENTS.md','.github/workflows/workflow-integrity.yml',*self.PUBS)
    def tearDown(self): self.tmp.cleanup(); shutil.rmtree(self.k,ignore_errors=True)
    def git(self,*a,ok=True):
        r=subprocess.run(['git','-C',str(self.root),*a],capture_output=True,text=True)
        if ok: self.assertEqual(r.returncode,0,r.stderr)
        return r
    def call(self,*a):
        r=subprocess.run([sys.executable,str(self.root/'workflow/work.py'),*a],cwd=self.root,capture_output=True,text=True); self.assertEqual(r.returncode,0,r.stdout+r.stderr); return r
    def test_initial_registration_hook_and_ci(self):
        self.assertEqual(self.git('commit','-qm','keys',ok=False).returncode,0)
        self.call('validate','--history')
    def test_partial_registration_rejected(self):
        self.git('reset','-q','--',self.PUBS[1]); self.assertNotEqual(self.git('commit','-qm','partial',ok=False).returncode,0)
    def test_same_key_rejected(self):
        (self.root/self.PUBS[1]).write_bytes((self.root/self.PUBS[0]).read_bytes()); self.git('add',self.PUBS[1]); self.assertNotEqual(self.git('commit','-qm','dup',ok=False).returncode,0)
    def test_invalid_key_rejected(self):
        (self.root/self.PUBS[1]).write_text('not a key\n'); self.git('add',self.PUBS[1]); self.assertNotEqual(self.git('commit','-qm','bad',ok=False).returncode,0)
    def test_rsa_key_rejected(self):
        subprocess.run(['openssl','genpkey','-algorithm','RSA','-pkeyopt','rsa_keygen_bits:2048','-out',str(self.k/'r.pem')],check=True,capture_output=True)
        subprocess.run(['openssl','pkey','-in',str(self.k/'r.pem'),'-pubout','-out',str(self.root/self.PUBS[1])],check=True,capture_output=True); self.git('add',self.PUBS[1]); self.assertNotEqual(self.git('commit','-qm','rsa',ok=False).returncode,0)
    def test_replacement_and_deletion_after_registration_rejected(self):
        self.git('commit','-qm','keys'); p=self.root/self.PUBS[0]
        p.write_bytes((self.root/self.PUBS[1]).read_bytes()); self.git('add',self.PUBS[0]); self.assertNotEqual(self.git('commit','-qm','replace',ok=False).returncode,0)
        self.git('reset','-q','--hard'); self.git('rm','-q',self.PUBS[1]); self.assertNotEqual(self.git('commit','-qm','delete',ok=False).returncode,0)

if __name__=='__main__': unittest.main()
