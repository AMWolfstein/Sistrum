import copy, json, subprocess, sys, tempfile, unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from core import adaptive as a, engine as e, records, guard, maintenance, deadcode
from core.evidence import digest

class AdaptiveTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name)
        self.git('init','-q'); self.git('config','user.name','Fixture'); self.git('config','user.email','fixture@example.invalid')
        (self.root/'app.py').write_text('value = 1\n'); (self.root/'.gitignore').write_text('.work/\n'); (self.root/'workflow').mkdir(); (self.root/'workflow/VERSION').write_text('1.4.0\n')
        self.git('add','.'); self.git('commit','-qm','baseline')
        self.p={'title':'Change value','scope':['app.py'],'acceptance':['value is 2'],'implementer':'writer','checks':[{'name':'value','argv':[sys.executable,'-c','from app import value; assert value==2']}],'change_kind':'behavior','change_budget':{'files':1,'lines':1,'new_files':0,'binary_files':0},'budget_rationale':'One file','steps':[{'action':'Change value','files':['app.py'],'verification':'Run check','expected':'value is 2'}]}
    def tearDown(self): self.tmp.cleanup()
    def git(self,*args): return subprocess.check_output(['git','-C',str(self.root),*args]).decode().strip()
    def state(self):
        s={**e.empty(),'version':2}; t=e.new_task(self.root,s,self.p,owner_approved=True); return s,s['tasks'][t]
    def test_budget_warns_but_scope_blocks(self):
        s,t=self.state(); (self.root/'app.py').write_text('value = 2\n'); report=guard.inspect(self.root,t,e.snapshot(self.root)); self.assertFalse(report['blocking']); self.assertTrue(any(x['code']=='DIFF_BUDGET' for x in report['warnings']))
        with self.assertRaises(ValueError): guard.check_removal_review(report,{})
        guard.check_removal_review(report,{'budget_evidence':{x['path']:'necessary' for x in report['warnings']}})
        (self.root/'other.py').write_text('x=1\n'); 
        with self.assertRaises(ValueError): e.current(self.root,t)
    def test_amendment_invalidates_evidence(self):
        s,t=self.state(); old=copy.deepcopy(t); p=copy.deepcopy(self.p); p['change_budget']['lines']=10
        with self.assertRaises(ValueError): a.amend_task(self.root,s,t['id'],p,'reason',False)
        a.amend_task(self.root,s,t['id'],p,'owner permits',True); self.assertEqual(t['amendments'][0]['before'],old); self.assertIsNone(t['verification']); self.assertEqual(t['reviews'],[]); a.check_task_transition(old,t); e.validate(s)
        t['amendments'][0]['before']['title']='forged'
        with self.assertRaises(ValueError): e.validate(s)
    def test_verification_recovery(self):
        s,t=self.state()
        def fail():
            row={'results':[{'name':'value','required':True,'status':'FAIL'}],'checks_hash':digest(t['checks'])}; row['record_hash']=digest(row); t.setdefault('verification_history',[]).append(row); t['verification']=row
        def rec(strategy): a.verification_recovery(t,{'category':'functional','assumption':'wrong value','probe':'read fixture','alternatives':['A','B','C'],'strategy':strategy,'verification':'run check'})
        fail(); fail()
        with self.assertRaises(ValueError): a.verification_available(t)
        rec('A'); fail(); rec('B'); fail(); self.assertTrue(a.verification_state(t)['blocked']); a.check_verification_history(t)
        a.verification_restart(t,'owner restarts',True); a.verification_available(t)
    def test_roundtrip_journal_and_lazy_read(self):
        s,t=self.state(); records.save(self.root,s,compact_layout=True); self.assertEqual(records.load(self.root),s); self.assertEqual(records.task_at_disk(self.root,t['id']),t)
        self.assertEqual(records.active_id(self.root),t['id']); self.assertFalse((self.root/records.JOURNAL).exists())
        original=(self.root/records.REG).read_bytes(); folder='.work/records-journal/test'; records._write(self.root,folder+'/objects/'+records.sha(original),original); altered=b'{}'; records._write(self.root,records.REG,altered)
        e.atomic(self.root/records.JOURNAL,{'folder':folder,'rows':[{'path':records.REG,'old':records.sha(original),'new':records.sha(altered)}]})
        with self.assertRaises(ValueError): records.load(self.root)
        records.recover(self.root); self.assertEqual(records.load(self.root),s)
    def test_suspend_resume_preserves_changes(self):
        s,t=self.state(); records.save(self.root,s,compact_layout=True)
        (self.root/'app.py').write_text('value = 2\n'); self.git('add','app.py'); (self.root/'app.py').write_text('value = 2\n# unstaged\n')
        x=maintenance.suspend(self.root,'owner maintenance',True); self.assertFalse(e.paths(self.root)); (self.root/'workflow/VERSION').write_text('1.4.1\n'); self.git('add','workflow/VERSION'); self.git('commit','-qm','maintenance')
        maintenance.resume(self.root,'resume approved',True); self.assertEqual((self.root/'app.py').read_text(),'value = 2\n# unstaged\n'); self.assertEqual(self.git('show',':app.py'),'value = 2'); self.assertEqual(records.load(self.root)['tasks'][t['id']]['base'],self.git('rev-parse','HEAD')); self.assertEqual(self.git('rev-parse',x['checkpoint_ref']),x['stash'])
    def test_deadcode_removal_falls_back_full(self):
        s,t=self.state(); (self.root/'app.py').write_text('value = 2\n'); request={'affected_paths':['app.py'],'baseline':self.git('rev-parse','HEAD')}; self.assertEqual(deadcode.scan_scope(self.root,t,request,e.snapshot(self.root))['mode'],'FULL')

if __name__=='__main__': unittest.main()
