"""Final V2 additions: actual optional parser, source anchors and isolated measurements."""
import copy
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import test_efficiency_142 as fixtures
from core import evidence as ev, engine as e, preflight, unified, incremental
from health import boundaries, measure, semantic_audit, self_audit, syntax
from health.syntax_worker import bodies


class FullV200(unittest.TestCase):
    def setUp(self):
        self.f=fixtures.Efficiency142(); self.f.setUp(); self.addCleanup(self.f.tearDown)
        self.root=self.f.root

    def test_typescript_real_parser_clones_and_parse_gap(self):
        tsc=shutil.which('tsc'); node=shutil.which('node')
        if not tsc or not node or not (Path(tsc).resolve().parent.parent/'lib/typescript.js').is_file(): self.skipTest('Installed TypeScript compiler unavailable')
        sources={'a.ts':'export function a(value:number) { const result=value+1; return result*2; }',
                 'b.ts':'export function b(x:number) { const y=x+1; return y*2; }',
                 'c.ts':'export function c(x:number) { const y=x+2; return y*2; }',
                 'd.ts':'export function d(x:number) { const y=x-1; return y*2; }',
                 'bad.ts':'export function broken( {'}
        for name,text in sources.items(): self.f.write('src/'+name,text)
        files=[('src/'+p,'typescript') for p in sources]
        rows,gaps,parsed=semantic_audit.syntax_candidates(self.root,files)
        self.assertEqual(len(rows),1); self.assertEqual({x['path'] for x in rows[0]['locations']},{'src/a.ts','src/b.ts'})
        self.assertEqual(len(parsed),4); self.assertEqual(gaps[0]['path'],'src/bad.ts'); self.assertEqual(gaps[0]['status'],'PARSE_GAP')

    def test_optional_grammar_unavailable_is_not_a_pass(self):
        self.f.write('src/a.rs','fn f() { }')
        with patch('codegraph.cgc_adapter.python_path',return_value=self.root/'missing-interpreter'):
            rows,gaps=syntax.inspect(self.root,[('src/a.rs','rust')])
        self.assertEqual(rows,[]); self.assertEqual(gaps[0]['status'],'UNAVAILABLE')

    def test_cross_language_jni_channels_and_unresolved(self):
        self.f.write('src/Native.kt','package com.example\nclass Native {\n external fun open(): Int\n fun bind() { MethodChannel(messenger, "audio") }\n}\n')
        self.f.write('src/native.cpp','JNIEXPORT int Java_com_example_Native_open() { return 1; }\nvoid f() { RegisterNatives(x); }\n')
        self.f.write('src/native.dart','final c = MethodChannel("audio");\nfinal d = MethodChannel(dynamicName);\n')
        row=boundaries.inventory(self.root,[('src/Native.kt','kotlin'),('src/native.cpp','cpp'),('src/native.dart','dart')])
        bindings={x['status'] for x in row['native_bindings']}; self.assertIn('binding-candidate',bindings); self.assertIn('unresolved-registration',bindings)
        self.assertEqual(row['channels'][0]['status'],'CROSS_LANGUAGE_LITERAL_CANDIDATE'); self.assertEqual({x['language'] for x in row['channels'][0]['locations']},{'kotlin','dart'})
        self.assertTrue(any(x['status']=='UNRESOLVED_DYNAMIC_NAME' for x in row['anchors']))

    def test_real_benchmark_command_in_copy(self):
        self.f.write('src/calc.py','def calc(x): return x+1\n')
        # Actual timeit measurements, exported using the supported benchmark JSON schema.
        script='''import json,statistics,timeit,sys
from pathlib import Path
sys.path.insert(0,'src')
from calc import calc
n=1000
samples=[x/n for x in timeit.repeat(lambda:calc(1),number=n,repeat=5)]
stats={'min':min(samples),'max':max(samples),'mean':statistics.mean(samples),'median':statistics.median(samples),'stddev':statistics.stdev(samples),'rounds':len(samples)}
Path('.measurement/bench.json').write_text(json.dumps({'benchmarks':[{'name':'calc','stats':stats}]}))
'''
        self.f.write('bench.py',script)
        plan={'kind':'benchmark','checks':[{'name':'benchmark','argv':[sys.executable,'bench.py'],'report':'.measurement/bench.json'}]}
        before=ev.manifest(self.root); self.assertRaises(ValueError,measure.run,self.root,plan,False)
        result=measure.run(self.root,plan,True); self.assertEqual(result['status'],'MEASUREMENTS_RECORDED'); self.assertEqual(before,ev.manifest(self.root))
        row=result['results'][0]; self.assertEqual(row['report']['benchmarks'][0]['rounds'],5); self.assertGreater(row['report']['benchmarks'][0]['seconds']['mean'],0); self.assertEqual(ev.file_hash(self.root/row['log']),row['sha256']); self.assertNotIn('score',row['report'])

    def test_real_controlled_mutation_and_missing_report(self):
        self.f.write('calc.py','def calc(x): return x+1\n')
        self.f.write('test_calc.py','import unittest\nfrom calc import calc\nclass Check(unittest.TestCase):\n def test_calc(self): self.assertEqual(calc(3),4)\n')
        # A real controlled mutant is exercised by unittest. This is not a Stryker invocation.
        script='''import json,subprocess,sys
from pathlib import Path
p=Path('calc.py'); original=p.read_text()
base=subprocess.run([sys.executable,'-m','unittest','test_calc']).returncode
assert base==0
try:
 p.write_text(original.replace('x+1','x-1'))
 mutant=subprocess.run([sys.executable,'-m','unittest','test_calc']).returncode
finally:
 p.write_text(original)
Path('.measurement/mutation.json').write_text(json.dumps({'files':{'calc.py':{'mutants':[{'status':'Killed' if mutant else 'Survived'}]}}}))
'''
        self.f.write('mutate.py',script)
        plan={'kind':'mutation','checks':[{'name':'controlled mutant','argv':[sys.executable,'mutate.py'],'report':'.measurement/mutation.json'}]}
        result=measure.run(self.root,plan,True); self.assertEqual(result['status'],'MEASUREMENTS_RECORDED'); self.assertEqual(result['results'][0]['report']['counts'],{'Killed':1}); self.assertEqual((self.root/'calc.py').read_text(),'def calc(x): return x+1\n')
        plan['checks'][0]['argv']=[sys.executable,'-c','print("no report")']; result=measure.run(self.root,plan,True); self.assertEqual(result['status'],'INCOMPLETE'); self.assertEqual(result['results'][0]['report']['status'],'UNAVAILABLE')

    def test_measurement_does_not_hide_failed_runner_or_modified_copy(self):
        self.f.write('calc.py','def calc(x): return x+1\n')
        plan={'kind':'mutation','checks':[{'name':'bad','argv':[sys.executable,'-c',"from pathlib import Path; Path('calc.py').write_text('changed'); raise SystemExit(2)"],'report':'.measurement/missing.json'}]}
        result=measure.run(self.root,plan,True); self.assertEqual(result['status'],'INCOMPLETE'); self.assertEqual(result['results'][0]['returncode'],2); self.assertEqual(result['changed_copy_inputs'],['calc.py']); self.assertTrue(result['source_unchanged'])

    def test_readiness_template_and_delta(self):
        req={'acceptance':['a','b'],'findings':['F-1','F-2']}
        template=preflight.template(req); self.assertEqual(template['request'],req); self.assertEqual(set(template['acceptance_evidence']),{'0','1'}); self.assertEqual(set(template['finding_evidence']),{'F-1','F-2'})
        self.assertEqual(unified.changed_paths({'a':None,'b':'x'},{'a':None,'b':'y','c':None}),['b','c'])
        self.assertFalse(ev.record_valid({'record_hash':'bad'})); row={'a':1}; row['record_hash']=ev.digest(row); self.assertTrue(ev.record_valid(row)); row['a']=2; self.assertFalse(ev.record_valid(row))

    def test_self_audit_isolated_and_reports_candidates(self):
        self.f.write('workflow/work.py','import math\n\ndef f(): return 1\n'); self.f.write('workflow/core/example.py','def a(x):\n return x+1\n'); self.f.write('workflow/state.py','')
        self.f.write('workflow/CGC_SHA256.json',json.dumps(e.manifest(self.root)))
        result=self_audit.run(self.root); self.assertEqual(result['status'],'REVIEW_REQUIRED'); self.assertIn('workflow/work.py',result['files']); self.assertTrue(any(x['code']=='import_reference_not_seen' for x in result['findings'])); self.assertFalse(any(p.startswith('lib/') for p in result['files'])); self.assertTrue((self.root/result['report']).is_file())

    def test_python_cache_other_interpreter_fails_closed(self):
        c={'name':'alternate','argv':['python-alt','-m','unittest'],'cache_inputs':{'paths':['lib'],'external_env':[],'reason':'fixture','owner_approved':True}}
        fake=self.root/'python-alt'; fake.write_text('#!/bin/sh\nexit 0\n'); fake.chmod(0o755)
        with patch('core.incremental.shutil.which',return_value=str(fake)):
            self.assertIsNone(incremental.fingerprint(self.root,c,ev.manifest(self.root)))

    def test_real_cached_multilingual_syntax_when_provisioned(self):
        from codegraph import cgc_adapter as cgc
        # The installed workflow root owns the pinned parser cache, not the fixture repo.
        installed=Path(__file__).resolve().parents[2]
        grammars=cgc.cached_languages(installed) if cgc.python_path(installed).is_file() else set()
        examples={
            'cpp':('a.cpp','int calc(int x) { int y=x+1; return y*2; }'),
            'rust':('a.rs','fn calc(x: i32) -> i32 { let y = x + 1; y * 2 }'),
            'kotlin':('a.kt','fun calc(x: Int): Int { val y=x+1; return y*2 }'),
            'dart':('a.dart','int calc(int x) { final y=x+1; return y*2; }'),
        }
        available=sorted(set(examples)&grammars)
        if not available: self.skipTest('Pinned CGC grammars not locally provisioned')
        files=[]
        for lang in available:
            filename,source=examples[lang]; self.f.write('src/'+filename,source); self.f.write('src/b'+Path(filename).suffix,source.replace('calc','other')); files.extend([('src/'+filename,lang),('src/b'+Path(filename).suffix,lang)])
        with patch('codegraph.cgc_adapter.python_path',return_value=cgc.python_path(installed)), patch('codegraph.cgc_adapter.parser_cache',return_value=cgc.parser_cache(installed)):
            candidates,gaps,parsed=semantic_audit.syntax_candidates(self.root,files)
        self.assertEqual(gaps,[]); self.assertEqual(len(parsed),len(files))
        self.assertEqual({r['locations'][0]['language'] for r in candidates},set(available))
