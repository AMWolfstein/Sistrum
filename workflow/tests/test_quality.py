import unittest, pathlib, sys, tempfile, subprocess, json
from unittest.mock import patch
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import quality as Q
class Quality(unittest.TestCase):
 def test_delta(self):
  a={'status':'OK','issues':{'old':{'id':'old'},'same':{'id':'same'}}}; b={'status':'OK','issues':{'new':{'id':'new'},'same':{'id':'same'}}}
  r=Q.compare(a,b); self.assertEqual(r['new'],[{'id':'new'}]); self.assertEqual(r['no_longer_reported'],[{'id':'old'}]); self.assertEqual(r['persistent_count'],1)
  self.assertEqual(Q.compare(a,{'status':'FAILED'})['status'],'INCOMPLETE')
 def test_scan_state_schemas(self):
  for key in ('issues','work_items'):
   with tempfile.TemporaryDirectory() as td:
    work=pathlib.Path(td)/'source'; work.mkdir()
    def run(cmd,**kw):
     (work.parent/'state.json').write_text(json.dumps({key:{'a':{'status':'open'},'b':{'status':'fixed'}}})); return subprocess.CompletedProcess(cmd,0,'','')
    with patch.object(Q.subprocess,'run',side_effect=run): r=Q.scan('python',work,'kotlin')
    self.assertEqual((r['status'],list(r['issues'])),('OK',['a']))
 def test_scope(self):
  with tempfile.TemporaryDirectory() as td:
   root=pathlib.Path(td); runtime=root/'runtime'; py=runtime/'desloppify-venv'/('Scripts/python.exe' if __import__('os').name=='nt' else 'bin/python'); py.parent.mkdir(parents=True); py.touch()
   def git(*args): return subprocess.check_output(['git',*args],cwd=root)
   git('init'); git('config','user.email','test@example.invalid'); git('config','user.name','Test')
   for name in ('mobile/a/A.kt','mobile/a/B.kt','mobile/b/C.kt'):
    p=root/name; p.parent.mkdir(parents=True,exist_ok=True); p.write_text('old')
   git('add','mobile'); git('commit','-m','base'); (root/'mobile/a/A.kt').write_text('new')
   def scan(py,work,lang):
    self.assertEqual(sorted(p.name for p in work.rglob('*.kt')),['A.kt','B.kt']); value=(work/'mobile/a/A.kt').read_text(); return {'status':'OK','issues':{value:{'id':value}}}
   with patch.object(Q,'scan',side_effect=scan): r=Q.verify(root,runtime,git,'HEAD',{'roots':['mobile'],'exclude':['mobile/iosApp']})
   self.assertEqual(r['results']['kotlin']['new'],[{'id':'new'}]); self.assertEqual(r['scope'],'affected_directories')
if __name__=='__main__': unittest.main()
