import json, shutil, sys, tempfile, unittest, subprocess
from pathlib import Path
from unittest.mock import patch
WF=Path(__file__).resolve().parents[1]; sys.path.insert(0,str(WF))
from core import engine as e, guard, router, dependencies, signing

class LeanTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name).resolve(); shutil.copytree(WF,self.root/'workflow',ignore=shutil.ignore_patterns('__pycache__','*.pyc','reviewer.pub','owner.pub'))
        for args in [('init','-q'),('config','user.name','Fixture'),('config','user.email','fixture@example.invalid')]: e.git(self.root,*args)
        (self.root/'.git/info/exclude').write_text('/.work/\n'); self.write('lib/a.dart','int value = 1;\n'); self.write('test/a_test.dart','void main() { test("behavior", () {}); }\n'); self.write('pubspec.yaml','name: fixture\n'); e.git(self.root,'add','.'); e.git(self.root,'commit','-qm','fixture')
        self.keys=tempfile.TemporaryDirectory(); self.owner_key=Path(self.keys.name)/'owner.pem'; reviewer_key=Path(self.keys.name)/'reviewer.pem'
        for key in (self.owner_key,reviewer_key):
            subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(key)],check=True,capture_output=True); subprocess.run(['openssl','pkey','-in',str(key),'-pubout','-out',str(key)+'.pub'],check=True,capture_output=True)
        signing.configure(self.root,str(reviewer_key)+'.pub',str(self.owner_key)+'.pub'); e.git(self.root,'add','workflow/records'); e.git(self.root,'commit','-qm','Pin fixture keys')
        self.plan={'title':'Change value','scope':['lib/','test/','pubspec.yaml','native/'],'acceptance':['testable change'],'implementer':'writer','checks':[{'name':'version','argv':[sys.executable,'--version']}]}; self.state=e.empty(); self.i=e.new_task(self.root,self.state,self.plan); self.t=self.state['tasks'][self.i]
    def tearDown(self): self.tmp.cleanup(); self.keys.cleanup()
    def write(self,p,s):
        q=self.root/p; q.parent.mkdir(parents=True,exist_ok=True); q.write_text(s)
    def authorize_guard(self,report):
        snap=e.current(self.root,self.t,guard=False); result=signing.owner_authorize(self.root,self.t,self.i,snap,'guard','fixture',report=report); p=self.root/result['request']; sig=p.with_suffix('.sig'); subprocess.run(['openssl','pkeyutl','-sign','-rawin','-inkey',str(self.owner_key),'-in',str(p),'-out',str(sig)],check=True,capture_output=True); self.t['guard_approval']={**signing.owner_authorize(self.root,self.t,self.i,snap,'guard','fixture',str(sig),report),'report':report}
    def report(self): return guard.inspect(self.root,self.t,e.current(self.root,self.t,guard=False))
    def test_router_full_skills_and_advisory_target(self):
        self.write('lib/a.dart','int value = 2;\n')
        result=router.packet(self.root,'implementation',self.t,self.i,limit=100)
        self.assertEqual(result['budget_status'],'ABOVE_TARGET'); self.assertGreater(result['instruction_bytes'],100)
        self.assertEqual(result['reference_count'],3); self.assertIn('dart',result['languages'])
        self.assertTrue(any('ponytail' in x for x in result['instructions']['full_skills']))
        for path,content in result['instructions']['full_skills'].items(): self.assertEqual(content,(self.root/path).read_bytes().decode('utf-8'))
        self.assertFalse(any('specialist/' in x for x in result['instructions']['full_skills']))
        ref=next(x for x in result['optional_full_references'] if x.endswith('/dart.md'))
        result2=router.packet(self.root,'implementation',self.t,self.i,100,reference=ref)
        self.assertEqual(result2['instructions']['full_skills'][ref],(self.root/ref).read_bytes().decode('utf-8'))
        self.assertEqual(router.telemetry(self.root,self.i)['context_packets'],2)
        self.assertEqual(router.telemetry(self.root,self.i)['full_references_delivered'],7)
        with self.assertRaises(ValueError): router.packet(self.root,'implementation',self.t,self.i,reference='workflow/state.py')
    def test_router_phase_and_role_isolation(self):
        tor=router.packet(self.root,'planning',planning_kind='tor',record=False)
        mission=router.packet(self.root,'planning',planning_kind='mission',record=False)
        self.assertEqual(tor['reference_count'],1); self.assertEqual(mission['reference_count'],4)
        self.assertEqual(mission['budget_status'],'ABOVE_TARGET')
        for role in ('hunter','skeptic','referee','recon'):
            packet=router.packet(self.root,'deep-review',self.t,self.i,role=role,record=False)
            self.assertEqual(list(packet['instructions']['full_skills']),['workflow/skills/bug-hunter/skills/'+role+'/SKILL.md'])
        for stage in router.STAGES:
            packet=router.packet(self.root,stage,self.t,self.i,record=False)
            self.assertTrue(packet['selected_skills'])
            for item in packet['selected_skills']:
                import hashlib
                self.assertEqual(item['sha256'],hashlib.sha256(packet['instructions']['full_skills'][item['path']].encode()).hexdigest())
    def test_diff_budget_untracked_and_commit_parity(self):
        self.t['change_budget']={'files':1,'lines':2,'new_files':0,'binary_files':0}; self.write('lib/a.dart','int value = 2;\n'); self.write('lib/b.dart','int b = 3;\n'); report=self.report(); self.assertEqual(report['counts']['lines'],3); self.assertEqual(report['counts']['new_files'],1); self.assertEqual(report['status'],'NEEDS_APPROVAL')
        with self.assertRaises(ValueError): e.current(self.root,self.t)
        self.authorize_guard(report); snap=e.current(self.root,self.t); e.git(self.root,'add','lib'); self.assertEqual(guard.inspect(self.root,self.t,e.current(self.root,self.t,True),'INDEX'),report)
        e.git(self.root,'commit','-qm','fixture'); from core.gitgate import commit_snapshot
        committed,_=commit_snapshot(self.root,snap['base'],'HEAD'); self.assertEqual(guard.inspect(self.root,self.t,committed,'HEAD'),report)
    def test_guard_approval_invalidated(self):
        self.write('lib/a.dart','// ignore: unused_import\nint value = 1;\n'); report=self.report(); self.assertEqual(report['blocking'][0]['code'],'SUPPRESSION_ADDED'); self.authorize_guard(report); e.current(self.root,self.t); self.write('lib/a.dart','// ignore: unused_import\nint value = 2;\n')
        with self.assertRaises(ValueError): e.current(self.root,self.t)
    def test_test_removal_and_dependency_protection(self):
        (self.root/'test/a_test.dart').unlink(); self.assertIn('TEST_REMOVED',[x['code'] for x in self.report()['blocking']]); e.git(self.root,'restore','test/a_test.dart'); self.write('pubspec.yaml','name: fixture\ndependencies: {}\n')
        with self.assertRaisesRegex(ValueError,'Dependency/vendor'): e.current(self.root,self.t,guard=False)
        self.t['dependencies_approved']=True; e.current(self.root,self.t); self.assertTrue(e.dependency_path('native/libfoo.so')); self.assertTrue(e.dependency_path('android/gradle/dependency-locks/foo.lockfile'))
    def test_dependency_inventory_no_network(self):
        with patch('urllib.request.urlopen',side_effect=AssertionError('network forbidden')):
            report=dependencies.scan(self.root,[]); self.assertEqual(report['advisory_check'],'DISABLED')
    def test_ticket_budget_contract(self):
        self.assertNotEqual(e.ticket_contract(self.plan),e.ticket_contract({**self.plan,'change_budget':{'files':1,'lines':1,'new_files':0,'binary_files':0}}))
