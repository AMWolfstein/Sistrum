import copy, os, unittest
from unittest.mock import patch
import test_efficiency_142 as fixture
from core import engine as e, evidence as ev, incremental as inc, preflight, project, adaptive

class Workflow200(unittest.TestCase):
    def setUp(self):
        self.f=fixture.Efficiency142(); self.f.setUp(); self.addCleanup(self.f.tearDown)
        self.root=self.f.root; self.f.write('workflow/VERSION','2.0.0\n'); self.f.git('add','workflow/VERSION'); self.f.git('commit','-qm','v2 baseline')
    def ready(self,s,t):
        req=preflight.request(self.root,s,t)
        r={'request':req,'reviewer':'independent','session':'review-session','result':'READY_FOR_VERIFICATION','role_review':{'hunter':'read candidate','skeptic':'checked triggers','referee':'checked evidence readiness'},'acceptance_evidence':{str(i):'inspected fixture; runtime pending' for i,_ in enumerate(req['acceptance'])},'finding_evidence':{i:'checked resolution fixture' for i in req['findings']},'blocking_findings':[]}
        preflight.record(self.root,s,t,r); return r
    def test_preflight_before_full_and_diagnostic_separate(self):
        s,i,t=self.f.task(); self.f.write('docs/status.txt','good\n')
        self.assertTrue(t['evidence_first']); self.assertRaises(ValueError,e.verify,self.root,s,i)
        self.assertTrue(e.verify(self.root,s,i,only=['diagnostic-failure'])['diagnostic_only']); self.assertIsNone(t['verification'])
        r=self.ready(s,t); v=e.verify(self.root,s,i); self.assertEqual(v['preflight'],r); self.assertTrue(e.verification_ok(t,v['diff'])); self.assertFalse(e.approval(t,v['diff']))
        tampered=copy.deepcopy(v); tampered.pop('preflight'); tampered['record_hash']=ev.digest({k:x for k,x in tampered.items() if k!='record_hash'}); self.assertFalse(ev.verification_record_valid(t,tampered,v['diff']))
        self.f.write('docs/status.txt','good again\n'); self.assertRaises(ValueError,e.verify,self.root,s,i)
        req=preflight.request(self.root,s,t); self.assertEqual(preflight.previous(self.root,t,req)['changed_paths'],['docs/status.txt'])
        self.ready(s,t); v2=e.verify(self.root,s,i); self.assertEqual(v2['reused_checks'],1); e.validate(s)
    def test_preflight_missing_or_wrong_reviewer(self):
        s,i,t=self.f.task(); self.f.write('docs/status.txt','good\n'); r=self.ready(s,t)
        bad=copy.deepcopy(r); bad['acceptance_evidence']={}; self.assertRaises(ValueError,preflight.record,self.root,s,t,bad)
        bad=copy.deepcopy(r); bad['reviewer']='writer'; self.assertRaises(ValueError,preflight.record,self.root,s,t,bad)
        p=copy.deepcopy(self.f.plan); p['title']='Changed display'; adaptive.amend_task(self.root,s,i,p,'rename',True)
        self.assertEqual(preflight.require_current(self.root,s,t),r)
        p['acceptance']=['different requirement']; adaptive.amend_task(self.root,s,i,p,'new requirement',True)
        self.assertRaises(ValueError,preflight.require_current,self.root,s,t)
    def test_artifact_bytes_and_cache_policy(self):
        self.f.write('.gitignore','.work/\n.dart_tool/\nbuild/\n'); self.f.write('android/app/src/fixture.txt','native'); self.f.write('build/app.apk','actual artifact')
        c={'name':'build','argv':['flutter','build','apk','--no-pub','--debug'],'cache_inputs':{'paths':['android','lib','pubspec.yaml','pubspec.lock'],'external_env':['JAVA_HOME','ANDROID_HOME'],'reason':'Fixture inputs','owner_approved':True,'artifacts':['build/app.apk']}}
        inc.validate_policy(c); self.assertEqual(inc.kind(c),'flutter-apk'); a=inc.artifact_hash(self.root,c); self.assertTrue(a)
        v={'results':[{'name':'build','argv':c['argv'],'required':True,'status':'PASS','returncode':0,'input_fingerprint':'key','artifact_hash':a,'execution':'EXECUTED','seconds':1,'log':'.work/evidence/build.log','sha256':''}],'incremental_version':inc.VERSION}
        self.f.write('.work/evidence/build.log','success'); v['results'][0]['sha256']=ev.file_hash(self.root/'.work/evidence/build.log'); v['record_hash']=ev.digest(v); t={'id':'TOR001','engineering_policy':'unified-v1','verification_history':[v]}
        self.assertEqual(inc.cached_row(self.root,t,c,'key')['execution'],'REUSED')
        self.f.write('build/app.apk','different'); self.assertIsNone(inc.cached_row(self.root,t,c,'key')); (self.root/'build/app.apk').unlink(); self.assertIsNone(inc.cached_row(self.root,t,c,'key'))
        bad=copy.deepcopy(c); bad['argv']=['adb','shell','am','instrument']; self.assertRaises(ValueError,inc.validate_policy,bad)
    def test_project_independent_audit_discovery(self):
        import json
        from pathlib import Path
        self.f.write('src/app.ts','export const x = 1;'); self.f.write('native/Cargo.toml','[package]\nname="fixture"\n'); self.f.write('native/src/main.rs','fn main() {}')
        base=json.loads((Path(__file__).resolve().parents[1]/'codegraph/audit-config.json').read_text())
        info=project.discover(self.root); self.assertIn('typescript',info['languages']); cfg=project.audit_config(self.root,base)
        self.assertEqual(cfg['tools']['rust']['cwd'],'native'); self.assertNotIn('+1.99.1',cfg['tools']['rust']['run']); self.assertNotIn('kotlin',cfg['tools']); self.assertIn('typescript',cfg['languages']); self.assertNotIn('typescript',cfg['tools'])
        self.assertTrue(e.supports('2.0.0','evidence-first')); self.assertFalse(e.supports('1.5.0','evidence-first')); self.assertTrue(e.supports('1.5.0','unified'))
