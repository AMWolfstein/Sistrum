import unittest, tempfile, pathlib, subprocess, shutil, sys, json, os
SOURCE=pathlib.Path(__file__).resolve().parents[1]
class Lifecycle(unittest.TestCase):
 def test_delivery_review_and_tamper(self):
  with tempfile.TemporaryDirectory() as td:
   root=pathlib.Path(td)/'repo'; root.mkdir(); w=root/'workflow'; w.mkdir()
   for p in SOURCE.glob('*.py'): shutil.copy(p,w)
   shutil.copytree(SOURCE/'hooks',w/'hooks'); shutil.copy(SOURCE/'.gitignore',w)
   shutil.copy(SOURCE/'config.default.json',w)
   def run(*args,ok=True):
    r=subprocess.run(args,cwd=root,text=True,capture_output=True); self.assertEqual(r.returncode==0,ok,r.stdout+r.stderr); return r.stdout.strip()
   def git(*args,**kw): return run('git',*args,**kw)
   def cli(*args,**kw): return run(sys.executable,'workflow/cli.py',*args,**kw)
   git('init','-b','main'); git('config','user.email','test@example.invalid'); git('config','user.name','Test'); git('add','.'); git('commit','-m','baseline'); remote=pathlib.Path(td)/'remote'; run('git','init','--bare',str(remote)); git('remote','add','origin',str(remote)); run(sys.executable,'workflow/git_guard.py','install')
   cli('start','fix','Test'); folder=w/'tasks/M001'; (folder/'design/a.md').write_text('a'); (folder/'design/b.md').write_text('b'); (folder/'PLAN.md').write_text('- [ ] T001 — Test\n'); (folder/'checks.json').write_text(json.dumps({k:{'commands':[[sys.executable,'-c','pass']],'profile':'docs'} for k in ('T001','FINAL')})); cli('plan-ready'); git('add','.'); git('commit','-m','docs(plan): plan [M001]'); cli('next'); self.assertEqual(git('rev-parse','HEAD'),git('rev-parse','origin/main')); shutil.rmtree(w/'runtime'); cli('recover')
   (root/'a.md').write_text('test'); cli('check'); cli('review','--author','a','--reviewer','b','--result','PASS','--evidence','missing',ok=False)
   report=pathlib.Path(td)/'review.md'; report.write_text('Task: M001-T001\nReviewer: b\nSnapshot: '+cli('fingerprint')+'\nFindings: '+json.dumps([dict(kind='non-blocking',path='a.md',key='dup:a',summary='dup',evidence='inspection')])+'\nVerdict: PASS\n'); cli('review','--author','a','--reviewer','b','--result','PASS','--evidence',str(report)); saved=folder/'evidence/T001-review.md'; saved.write_text('tampered'); cli('task-done','T001',ok=False); saved.write_bytes(report.read_bytes()); cli('task-done','T001'); git('add','.'); git('commit','-m','fix(app): task [M001-T001]'); cli('next'); debt=json.loads(cli('debt')); self.assertEqual(len(debt),1); self.assertEqual(debt[0]['status'],'OPEN'); cli('check'); report.write_text('Task: M001-FINAL\nReviewer: b\nSnapshot: '+cli('fingerprint')+'\nFindings: '+json.dumps([dict(kind='resolved',id=debt[0]['id'],summary='fixed',evidence='verified')])+'\nVerdict: PASS\n'); cli('review','--author','a','--reviewer','b','--result','PASS','--evidence',str(report)); cli('complete'); git('add','.'); git('commit','-m','docs(plan): final [M001-FINAL]'); cli('complete'); self.assertEqual(git('rev-parse','HEAD'),git('rev-parse','origin/main')); self.assertFalse((w/'runtime/active.json').exists()); self.assertEqual(json.loads(cli('debt')),[]); self.assertEqual(json.loads(cli('debt','--archive'))[0]['status'],'RESOLVED')
 def test_tor_single_commit(self):
  with tempfile.TemporaryDirectory() as td:
   root=pathlib.Path(td)/'repo'; root.mkdir(); w=root/'workflow'; w.mkdir()
   for p in SOURCE.glob('*.py'): shutil.copy(p,w)
   shutil.copytree(SOURCE/'hooks',w/'hooks'); shutil.copy(SOURCE/'.gitignore',w)
   shutil.copy(SOURCE/'config.default.json',w)
   def run(*args,ok=True):
    r=subprocess.run(args,cwd=root,text=True,capture_output=True); self.assertEqual(r.returncode==0,ok,r.stdout+r.stderr); return r.stdout.strip()
   def git(*args,**kw): return run('git',*args,**kw)
   def cli(*args,**kw): return run(sys.executable,'workflow/cli.py',*args,**kw)
   git('init','-b','main'); git('config','user.email','test@example.invalid'); git('config','user.name','Test'); git('add','.'); git('commit','-m','baseline'); remote=pathlib.Path(td)/'remote'; run('git','init','--bare',str(remote)); git('remote','add','origin',str(remote)); run(sys.executable,'workflow/git_guard.py','install')
   cli('start','fix','Test','--tor'); folder=w/'tasks/TOR001'; (folder/'PLAN.md').write_text('- [ ] T001 — Test\n'); (folder/'checks.json').write_text(json.dumps({k:{'commands':[[sys.executable,'-c','pass']],'profile':'docs'} for k in ('T001','FINAL')})); cli('plan-ready'); base=git('rev-parse','HEAD')
   (root/'a.md').write_text('test'); cli('check'); cli('review','--author','a','--reviewer','b','--result','PASS','--evidence','missing',ok=False)
   report=pathlib.Path(td)/'review.md'; report.write_text('Task: TOR001-T001\nReviewer: b\nSnapshot: '+cli('fingerprint')+'\nFindings: []\nVerdict: PASS\n'); cli('review','--author','a','--reviewer','b','--result','PASS','--evidence',str(report)); saved=folder/'evidence/T001-review.md'; saved.write_text('tampered'); cli('task-done','T001',ok=False); saved.write_bytes(report.read_bytes()); cli('task-done','T001'); git('add','.'); git('commit','-m','fix(app): task [TOR001]'); cli('complete'); self.assertEqual(git('rev-list','--count',base+'..HEAD'),'1'); self.assertEqual(git('rev-parse','HEAD'),git('rev-parse','origin/main'))
if __name__=='__main__': unittest.main()
