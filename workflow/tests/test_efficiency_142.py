import copy, json, os, platform, subprocess, sys, tempfile, unittest
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from core import engine as e, incremental as inc, evidence as ev, guard, maintenance, records, router
from core.commit_message import build,validate
from health import quality
from health.engine import score

class Efficiency142(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name).resolve()/'app'; self.root.mkdir()
        self.sdk=Path(self.tmp.name).resolve()/'sdk'; self.sdk.mkdir(); self.git('init','-q'); self.git('config','user.name','Fixture'); self.git('config','user.email','fixture@example.invalid')
        self.write('workflow/VERSION','1.4.2\n');self.write('.gitignore','.work/\n.dart_tool/\n');self.write('lib/value.dart','valid\n');self.write('test/check_test.dart','fixture\n');self.write('docs/status.txt','bad\n');self.write('pubspec.yaml','name: fixture\n');self.write('pubspec.lock','locked\n')
        self.write('.dart_tool/package_config.json',json.dumps({'packages':[{'name':'fixture','rootUri':'../'}]}))
        tool=self.sdk/'bin/flutter';tool.parent.mkdir();tool.write_text('#!/bin/sh\ncase "$(cat lib/value.dart)" in valid*) exit 0;; *) exit 1;; esac\n');tool.chmod(0o755)
        for f in ['bin/internal/input','bin/cache/flutter_tools.snapshot','bin/cache/dart-sdk/input','bin/cache/engine.stamp','bin/cache/artifacts/engine/linux-x64/input']:
            p=self.sdk/f;p.parent.mkdir(parents=True,exist_ok=True);p.write_text('fixture')
        self.env=patch.dict(os.environ,{'PATH':str(tool.parent)+os.pathsep+os.environ['PATH']});self.env.start()
        self.git('add','.'); self.git('commit','-qm','baseline')
        self.policy={'paths':['lib','test'],'external_env':[],'reason':'Fixture only reads these sources; SDK and package config included by runner','owner_approved':True}
        self.plan={'title':'Change fixture','scope':['lib/','test/','docs/'],'acceptance':['Fixture expected behavior'],'implementer':'writer','checks':[{'name':'host-new','argv':['flutter','test','--no-pub','--dart-define=FFAUDIO_ENGINE=true'],'cache_inputs':self.policy},{'name':'diagnostic-failure','argv':[sys.executable,'-c',"from pathlib import Path; assert Path('docs/status.txt').read_text().startswith('good')"]}], 'change_kind':'behavior','change_budget':{'files':0,'lines':0,'new_files':0,'binary_files':0},'budget_rationale':'Advisory fixture','steps':[{'action':'Change fixture','files':[],'verification':'approved checks','expected':'green'}]}
    def tearDown(self): self.env.stop();self.tmp.cleanup()
    def git(self,*a): return subprocess.check_output(['git','-C',str(self.root),*a],stderr=subprocess.STDOUT).decode().strip()
    def write(self,path,data):p=self.root/path;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(data)
    def task(self):
        state={**e.empty(),'version':2}; i=e.new_task(self.root,state,copy.deepcopy(self.plan),owner_approved=True);return state,i,state['tasks'][i]
    @unittest.skipUnless(platform.system()=='Linux' and platform.machine()=='x86_64','Fake SDK fixture targets Linux x64')
    def test_reuse_success_even_when_other_check_failed(self):
        s,i,t=self.task();self.write('docs/status.txt','bad first\n');v=e.verify(self.root,s,i); self.assertEqual([x['status'] for x in v['results']],['PASS','FAIL']); self.assertTrue(v['results'][0].get('input_fingerprint'))
        self.write('docs/status.txt','good second\n');v2=e.verify(self.root,s,i);self.assertEqual(v2['reused_checks'],1);self.assertEqual(v2['results'][0]['source_record_hash'],v['record_hash']);self.assertTrue(e.verification_ok(t,e.snapshot(self.root)));self.assertTrue(inc.local_valid(self.root,t,v2));e.validate(s)
        # Independent application input change forces new execution; tampering previous origin fails local approval.
        self.write('lib/value.dart','valid changed\n');self.assertFalse(inc.local_valid(self.root,t,v2));v3=e.verify(self.root,s,i);self.assertEqual(v3['reused_checks'],0)
        self.write('docs/status.txt','good third\n');(self.root/v3['results'][0]['log']).write_text('tampered')
        # Another valid, different input is not substituted for the tampered pass.
        self.assertEqual(e.verify(self.root,s,i)['reused_checks'],0)
    def test_diagnostic_not_delivery_or_history(self):
        s,i,t=self.task();self.write('docs/status.txt','good\n');v=e.verify(self.root,s,i,only=['diagnostic-failure']);self.assertTrue(v['diagnostic_only']);self.assertIsNone(t['verification']);self.assertFalse(e.verification_ok(t,e.snapshot(self.root)));self.assertFalse(t.get('verification_history'));self.assertEqual(len(inc.diagnostics(self.root,t)),1)
        with self.assertRaises(ValueError):e.verify(self.root,s,i,only=['unknown'])
    def test_cache_policy_and_fingerprint_fail_closed(self):
        c=self.plan['checks'][0]; bad=copy.deepcopy(c);bad['cache_inputs']['owner_approved']=False
        with self.assertRaises(ValueError):inc.validate_policy(bad)
        bad=copy.deepcopy(c);bad['argv']=['bash','-c','flutter test'];self.assertIsNone(inc.fingerprint(self.root,bad,ev.manifest(self.root)))
        c=copy.deepcopy(c);c['cache_inputs']['paths'].append('missing');self.assertIsNone(inc.fingerprint(self.root,c,ev.manifest(self.root)))
    def test_advisory_and_subject(self):
        s,i,t=self.task();self.write('docs/status.txt','good\n');snap=e.snapshot(self.root);report=guard.inspect(self.root,t,snap); self.assertFalse(report['blocking']);self.assertTrue(any(x['code']=='CHANGE_ESTIMATE' for x in report['warnings']));guard.check_removal_review(report,{})
        self.assertIn('documentation',report['change_categories']);before=copy.deepcopy(t); msg=build({**t,'delivery_subject':'feat(audio): test fixture'},i,snap,'- Implement fixture changes.\n- Verify with approved checks.');self.assertEqual(t,before);validate(msg,{**t,'delivery_subject':'feat(audio): test fixture','commit_message':msg},i,snap)
        self.write('outside.py','x=1');self.assertRaises(ValueError,e.current,self.root,t)
    def test_suspend_141_resume_142(self):
        self.write('workflow/VERSION','1.4.1\n');self.git('add','workflow/VERSION');self.git('commit','-qm','v141');s,i,t=self.task();records.save(self.root,s,compact_layout=True)
        self.write('lib/value.dart','valid staged\n');self.git('add','lib/value.dart');self.write('lib/value.dart','valid unstaged\n');self.write('docs/new.txt','new untracked\n')
        suspended=maintenance.suspend(self.root,'owner maintenance',True);self.assertFalse(e.paths(self.root));self.write('workflow/VERSION','1.4.2\n');self.git('add','workflow/VERSION');self.git('commit','-qm','v142 maintenance');result=maintenance.resume(self.root,'owner resumes',True)
        self.assertEqual(result['status'],'PASS');self.assertEqual((self.root/'lib/value.dart').read_text(),'valid unstaged\n');self.assertEqual(self.git('show',':lib/value.dart'),'valid staged');self.assertEqual((self.root/'docs/new.txt').read_text(),'new untracked\n');self.assertEqual(self.git('rev-parse',suspended['checkpoint_ref']),suspended['stash']);self.assertEqual(records.load(self.root)['tasks'][i]['base'],self.git('rev-parse','HEAD'))
    def test_quality_and_reports(self):
        self.write('test/test_example.py','def test_no_assert():\n    print(1)\n\ndef test_constant():\n    assert True\n');self.write('test/native_test.cpp','TEST(Foo, Bar) { EXPECT_TRUE(true); }\n');self.write('extensions/main.lua','os.execute("bad")\n');self.write('.work/coverage.info','SF:lib/value.dart\nDA:1,1\nDA:2,0\nBRDA:1,0,0,1\nBRDA:1,0,1,-\nFNDA:1,f\nend_of_record\n');self.write('.work/results.xml','<testsuite><testcase classname="A" name="slow" time="2"/><testcase name="bad" time="1"><failure/></testcase></testsuite>');r=quality.scan(self.root,(),(),'all','full');codes={x['code'] for x in r['findings']};self.assertTrue({'assertion_not_seen','constant_assertion','weak_assertion','lua_host_escape'}<=codes);c=quality.lcov(self.root,'.work/coverage.info');self.assertEqual(c['line']['percent'],50);self.assertEqual(c['branch']['percent'],50);self.assertEqual(c['status'],'OBSERVED_UNVERIFIED_REVISION');j=quality.junit(self.root,['.work/results.xml']);self.assertEqual(j['reports'][0]['failed'],1);self.assertEqual(j['reports'][0]['slowest'][0]['name'],'slow');self.assertIsNone(score({},False)['composite'])
    def test_profiles(self):
        from core.quality_profiles import select_profiles
        p=select_profiles({'title':'FFaudio and TagLib Lua','scope':['native/ffi.cpp']},['cpp','dart','flutter']);self.assertTrue({'native_audio','metadata','lua','ffi'}<=set(p))

if __name__=='__main__': unittest.main()
