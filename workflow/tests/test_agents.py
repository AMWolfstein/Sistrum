import sys, tempfile, unittest
from pathlib import Path
import shutil
WF=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(WF))
from core.setup import install_agents, agents_current

class AgentsTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.root=Path(self.tmp.name)
        d=self.root/'workflow/templates'; d.mkdir(parents=True)
        shutil.copy2(WF/'templates/AGENTS.md',d/'AGENTS.md')
        self.path=self.root/'AGENTS.md'
        self.template=(d/'AGENTS.md').read_text()
    def tearDown(self): self.tmp.cleanup()
    def test_fresh(self):
        self.assertFalse(agents_current(self.root)); install_agents(self.root)
        self.assertEqual(self.path.read_text(),self.template); self.assertTrue(agents_current(self.root))
    def test_repeat(self):
        install_agents(self.root); install_agents(self.root)
        self.assertEqual(self.path.read_text(),self.template)
    def test_refuse_existing(self):
        self.path.write_text('Custom rule.'); self.assertFalse(agents_current(self.root))
        self.assertRaises(ValueError,install_agents,self.root)
        self.assertEqual(self.path.read_text(),'Custom rule.')
