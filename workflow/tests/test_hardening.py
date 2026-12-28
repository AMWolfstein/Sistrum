import json, shutil, subprocess, sys, tempfile, unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
WF=Path(__file__).resolve().parents[1]; sys.path.insert(0,str(WF))
from core import dependencies as d, evidence as ev, engine as e, gitgate
from health import engine as h, metrics as m

class HardeningTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name).resolve(); e.git(self.root,'init','-q'); e.git(self.root,'config','user.name','Test'); e.git(self.root,'config','user.email','test@example.invalid'); (self.root/'.git/info/exclude').write_text('/.work/\n'); self.write('app.py','value = 1\n'); e.git(self.root,'add','app.py'); e.git(self.root,'commit','-qm','fixture')
    def tearDown(self): self.tmp.cleanup()
    def write(self,name,data):
        p=self.root/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text(data,encoding='utf-8'); return p
    def test_locked_ecosystems_and_native_advisories(self):
        self.write('pubspec.yaml','name: app\n'); self.write('pubspec.lock','packages:\n  foo:\n    dependency: transitive\n    description:\n      name: foo\n      url: "https://pub.dev"\n    source: hosted\n    version: "1.2.3"\n  flutter:\n    source: sdk\n    version: "0.0.0"\nsdks:\n  dart: ">=3.0.0"\n')
        self.write('rust/Cargo.toml','[package]\nname="localapp"\nversion="0.1.0"\n'); self.write('rust/Cargo.lock','version=4\n[[package]]\nname="localapp"\nversion="0.1.0"\n[[package]]\nname="serde"\nversion="1.0.0"\nsource="registry+https://github.com/rust-lang/crates.io-index"\n')
        self.write('android/app/build.gradle','plugins {}'); self.write('android/app/gradle.lockfile','com.example:music:2.1.0=runtimeClasspath\nempty=\n'); self.write('android/jniLibs/libfoo.so','fixture'); self.write('native-dependencies.json',json.dumps({'complete':True,'libraries':[{'purl':'pkg:conan/libfoo','version':'2.0.0','paths':['android/jniLibs/libfoo.so']}]})); self.write('workflow/pubspec.lock','packages: {}\n')
        packages,gaps,files=d.collect(self.root,[]); self.assertEqual(gaps,[]); self.assertEqual(len(packages),4); self.assertNotIn('workflow/pubspec.lock',files); self.assertEqual({p['query']['package'].get('ecosystem','native') for p in packages},{'Pub','crates.io','Maven','native'})
        result=d.scan(self.root,[]); self.assertEqual(result['status'],'REPORT_ONLY'); self.assertEqual(result['advisory_check'],'DISABLED'); self.assertTrue(all('advisories' not in x for x in result['packages']))
        self.write('android/unlocked/build.gradle','plugins {}'); self.write('android/jniLibs/unknown.so','fixture'); _,gaps,_=d.collect(self.root,[]); self.assertTrue(any(x['path']=='android/unlocked/build.gradle' for x in gaps)); self.assertTrue(any(x['path']=='android/jniLibs/unknown.so' for x in gaps))
    def test_unresolved_git_pub_and_nonfixed_gradle(self):
        self.assertTrue(d.pub_packages('packages:\n  foo:\n    source: git\n    version: "1.0.0"\n')[1]); self.assertTrue(d.gradle_packages('org.foo:bar:1.+=compile\n')[1]); self.assertEqual(d.pub_packages('packages: {}\n'),([],[]))
    def test_measured_health_excludes_workflow_and_detects_gaming(self):
        body='\n'.join(f'v{i} = {i}' for i in range(12))+'\n'; self.write('lib/a.py',body); self.write('lib/b.py',body); self.write('workflow/duplicate.py',body); self.write('tests/test_app.py','def test_value():\n    assert True\n'); self.write('analysis_options.yaml','linter: {}\n')
        result=m.collect(self.root,[]); self.assertGreater(result['duplicate_lines'],0); self.assertNotIn('workflow/duplicate.py',result['sources']); self.assertTrue(all(not x['path'].startswith('workflow/') for x in result['findings']))
        old=m.guard_inventory(self.root); (self.root/'tests/test_app.py').unlink(); self.write('lib/a.py',body+'# noqa: F401\n'); self.write('analysis_options.yaml','linter: {rules: []}\n'); new=m.guard_inventory(self.root); self.assertEqual(len(m.anti_gaming(old,new)),4)
        static=h.static_result({'file_list':{'python':['lib/a.py','lib/b.py','workflow/hidden.py','tests/test_app.py']},'findings':[{'path':'lib/a.py','categories':['dead-code']}]}); self.assertEqual(static['score'],50)
        assessment={'architecture':{'score':80,'evidence':['reviewed module boundaries']},'static_graph':{'score':100,'evidence':['fake manual']}}
        automatic={'static_graph':static,'test_execution':{'score':100,'evidence':['actual check']},'simplicity':{'score':50,'evidence':['clone']},'security':{'score':100,'evidence':['advisory scan']}}
        scored=h.score(assessment,True,automatic)
        # v1.4.2 separates execution, quality, coverage and safety. The old 71-point composite is no longer meaningful with these categories missing.
        self.assertIsNone(scored['composite']); self.assertEqual(scored['coverage_weight'],60); self.assertEqual(scored['categories']['static_graph']['score'],50); self.assertNotIn('security',scored['categories'])
        self.assertIsNone(h.score({'static_graph':{'score':100,'evidence':['fake manual']}},True)['composite'])
        self.assertEqual(sum(x['weight'] for x in scored['categories'].values()),100)
        complete=h.score({**assessment,'test_quality':{'score':80,'evidence':['fixture assessment']},'reliability_safety':{'score':90,'evidence':['fixture assessment']}},True,{**automatic,'test_coverage':{'score':70,'evidence':['fixture measured coverage']}})
        self.assertEqual(complete['coverage_weight'],100); self.assertEqual(complete['composite'],74.5)
    def test_health_checks_execute_and_record(self):
        path=self.write('.work/health-checks.json',json.dumps({'checks':[{'name':'pass','argv':[sys.executable,'-c','print("ok")']},{'name':'fail','argv':[sys.executable,'-c','raise SystemExit(2)']}] })); rows=h.run_checks(self.root,path)['results']; self.assertEqual([x['status'] for x in rows],['PASS','FAIL']); self.assertTrue(all(ev.file_hash(self.root/r['log'])==r['sha256'] for r in rows))
    def test_health_candidate_promotion_and_stale_guard(self):
        candidate={'path':'app.py','line':1,'code':'HEALTH_LONG_FILE','message':'fixture candidate'}; candidate['id']=h.candidate_id(candidate); e.atomic(self.root/'.work/health/latest.json',{'candidates':[candidate],'input_hash':ev.digest(ev.manifest(self.root))}); plan={'title':'Review candidate','scope':['app.py'],'acceptance':['Fixture acceptance'],'implementer':'writer','checks':[{'name':'version','argv':[sys.executable,'--version']}]}; self.write('app.py','value=2\n')
        with self.assertRaises(ValueError): h.promote(self.root,e.empty(),candidate['id'],plan)
        self.git_restore(); s=e.empty(); r=h.promote(self.root,s,candidate['id'],plan); self.assertEqual(r['id'],'TOR001'); self.assertIn(r['finding'],s['tasks']['TOR001']['resolves'])
    def git_restore(self): e.git(self.root,'restore','app.py')
