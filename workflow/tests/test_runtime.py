import json, shutil, subprocess, sys, tempfile, unittest
from pathlib import Path
from unittest.mock import patch
WF=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(WF))
from core import runtime, engine as e

class RuntimeTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name).resolve()
        shutil.copytree(WF,self.root/'workflow',ignore=shutil.ignore_patterns('__pycache__','*.pyc','records'))
        self.git('init','-q'); self.git('config','user.email','test@example.invalid'); self.git('config','user.name','Test')
        (self.root/'.git/info/exclude').write_text('/.work/\n')
        for name,data in {'lib/auth.py':'# shortcut: small cache, upgrade when large\nx=1\n','lib/main.dart':'void main() {}\n','workflow/hidden.py':'# shortcut: excluded\n','AGENTS.md':'# shortcut: excluded\n'}.items():
            q=self.root/name;q.parent.mkdir(parents=True,exist_ok=True);q.write_text(data)
        self.git('add','.'); self.git('commit','-qm','fixture')
    def tearDown(self): self.tmp.cleanup()
    def git(self,*args): return subprocess.run(['git','-C',str(self.root),*args],capture_output=True,check=True)
    def test_catalog(self):
        catalog=runtime.catalog(self.root)
        self.assertEqual(len(catalog),70)
        self.assertTrue({'superpowers-local/systematic-debugging/SKILL.md','recovery-local/agent-introspection/SKILL.md','recovery-local/context-resume/SKILL.md'} <= {x['file'].removeprefix('skills/') for x in catalog})
        self.assertEqual(runtime.status(self.root)['review_analysis'],'READY')
    def test_debt_and_protection(self):
        r=runtime.debt(self.root,[]); self.assertEqual([x['path'] for x in r['findings']],['lib/auth.py'])
        for p in ['workflow','./workflow','../outside','.git','.work','AGENTS.md']:
            with self.assertRaises(ValueError): runtime.debt(self.root,[p])
    def test_triage(self):
        if runtime.status(self.root)['triage']!='READY': self.skipTest('Node 22 unavailable')
        r=runtime.triage(self.root,[]); self.assertIn('lib/auth.py',r['scanOrder']); self.assertNotIn('workflow/hidden.py',r['scanOrder']); self.assertIn('lib/main.dart',r['scanOrder']); self.assertNotIn('lib/main.dart',r['unsupported_application_files'])
    def test_triage_missing_node(self):
        with patch.object(runtime,'status',return_value={'triage':'UNAVAILABLE'}):
            with self.assertRaises(ValueError): runtime.triage(self.root,[])
    def test_pr_analysis(self):
        # Registry updates are not part of the reviewed application diff.
        with e.transaction(self.root) as s:
            i=e.new_task(self.root,s,{'title':'test','scope':['lib/'],'acceptance':['changed'],'implementer':'writer','checks':[{'name':'test','argv':['python','--version']}]})
        (self.root/'lib/auth.py').write_text('x=2\n'); (self.root/'lib/new.py').write_text('y=3\n')
        r=runtime.review_analysis(self.root,i); self.assertIn('lib/auth.py',r['output']); self.assertIn('lib/new.py',r['output']); self.assertNotIn('workflow/hidden.py',r['output'])
        self.assertEqual(r['diff_hash'],e.current(self.root,e.load(self.root)['tasks'][i])['hash'])

    def test_bug_evidence(self):
        if runtime.status(self.root)['bug_evidence']!='READY': self.skipTest('Node 22 unavailable')
        with e.transaction(self.root) as s:
            i=e.new_task(self.root,s,{'title':'test','scope':['lib/'],'acceptance':['changed'],'implementer':'writer','checks':[{'name':'test','argv':['python','--version']}]})
        (self.root/'lib/auth.py').write_text('x=2\n')
        h=[{'bugId':'B1','severity':'High','category':'logic','file':'lib/auth.py','lines':'1','claim':'Example claim','evidence':'x=2','runtimeTrigger':'example','crossReferences':['lib/auth.py:1'],'confidenceScore':80}]
        s=[{'bugId':'B1','response':'ACCEPT','analysisSummary':'Example'}]
        r=[{'bugId':'B1','verdict':'REAL_BUG','trueSeverity':'High','confidenceScore':80,'confidenceLabel':'high','verificationMode':'EVIDENCE_BASED','analysisSummary':'Example'}]
        for name,data in [('hunter',h),('skeptic',s),('referee',r)]: (self.root/'.work'/f'{name}.json').write_text(json.dumps(data))
        args=['.work/hunter.json','.work/skeptic.json','.work/referee.json']
        report=runtime.bug_evidence(self.root,i,*args); self.assertEqual(report['confirmed_ids'],['B1'])
        (self.root/'.work/referee.json').write_text('[]')
        with self.assertRaises(ValueError): runtime.bug_evidence(self.root,i,*args)
        (self.root/'.work/hunter.json').write_text('{}')
        with self.assertRaises(ValueError): runtime.bug_evidence(self.root,i,*args)
