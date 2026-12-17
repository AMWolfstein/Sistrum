import pathlib, sys, unittest, tempfile, json
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import debt as D
class Debt(unittest.TestCase):
 def test_lifecycle(self):
  row=dict(kind='non-blocking',path='mobile/Foo.kt',key='dup:foo',summary='dup',evidence='source')
  report=lambda rows:'Findings: '+json.dumps(rows)
  records={}; rows=D.findings(report([row]),'PASS'); ident=rows[0]['id']; D.apply(records,rows,'one'); D.apply(records,rows,'two'); self.assertEqual(len(records),1)
  self.assertEqual(len(D.relevant(records,['mobile/**'])),1)
  with self.assertRaises(SystemExit): D.validate(report([]),'PASS',records,{'debt_ids':[ident]})
  with self.assertRaises(SystemExit): D.findings(report([{**row,'kind':'blocking'}]),'PASS')
  with tempfile.TemporaryDirectory() as tmp:
   p=pathlib.Path(tmp); self.assertEqual(D.views(p,records,{'T001':{'debt_ids':[ident]}})[0]['status'],'SCHEDULED')
   closed=dict(kind='resolved',id=ident,summary='fixed',evidence='test passed'); D.apply(records,D.validate(report([closed]),'PASS',records,{'debt_ids':[ident]}),'three'); self.assertEqual(D.views(p,records),[]); self.assertEqual(json.loads((p/'TECHNICAL_DEBT_ARCHIVE.json').read_text())[0]['status'],'RESOLVED')
   D.apply(records,rows,'four'); self.assertEqual(records[ident]['status'],'OPEN')
 def test_missing_findings(self):
  with self.assertRaises(SystemExit): D.findings('Verdict: PASS','PASS')
