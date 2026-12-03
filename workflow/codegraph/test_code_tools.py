import os
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import code_tools as tools
import serena_adapter as serena


class NavigationTests(unittest.TestCase):
    def test_inputs_reject_escape_and_symlinks_and_exclude_builds(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root/'main.dart').write_text('void main() {}')
            (root/'linked.dart').symlink_to(root/'main.dart')
            self.assertEqual(tools.inputs(root,['main.dart','target/a.rs','README.md']),
                             (['main.dart'],['target/a.rs','README.md']))
            for path in ['../escape.rs','/tmp/escape.rs','linked.dart']:
                with self.assertRaises(ValueError): tools.inputs(root,[path])

    def test_vendor_and_windows_only_native_files_are_out_of_scope_on_linux(self):
        files = {'native/a.cc': '#include <vector>\nint a();', 'native/vendor/lib.c': 'int v;', 'native/third-party/x.c': 'int x;',
                 'windows/runner/main.cpp': 'int main(){}', 'native/io_win.cc': 'int w;',
                 'native/raw.cc': '#include <windows.h>\nint r(){return 0;}',
                 'native/shared.cc': '#ifdef _WIN32\n#include <windows.h>\n#endif\nint s();', 'lib/a.dart': 'void a(){}'}
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, text in files.items():
                (root/name).parent.mkdir(parents=True,exist_ok=True);(root/name).write_text(text)
            with mock.patch.object(tools.sys, 'platform', 'linux'):
                accepted, excluded = tools.inputs(root, sorted(files))
                self.assertEqual(accepted, ['lib/a.dart', 'native/a.cc', 'native/shared.cc'])
                self.assertEqual(sorted(excluded), ['native/io_win.cc', 'native/raw.cc', 'native/third-party/x.c',
                                                    'native/vendor/lib.c', 'windows/runner/main.cpp'])
                with mock.patch.dict(os.environ, {'WORKFLOW_INCLUDE_WINDOWS': '1'}):
                    self.assertIn('windows/runner/main.cpp', tools.inputs(root, sorted(files))[0])
            with mock.patch.object(tools.sys, 'platform', 'win32'):
                self.assertIn('native/raw.cc', tools.inputs(root, sorted(files))[0])

    def test_windows_check_never_reads_through_links_and_only_honours_conditions_around_the_include(self):
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryDirectory() as outside:
            root = Path(directory)
            (Path(outside)/'x.cc').write_text('#include <windows.h>\n')
            (root/'n').mkdir()
            (root/'n/link.cc').symlink_to(Path(outside)/'x.cc')
            (root/'n/mixed.cc').write_text('#ifdef DEBUG\nint d;\n#endif\n#include <windows.h>\nint m;\n')
            with mock.patch.object(tools.sys, 'platform', 'linux'):
                self.assertFalse(tools.windows_only(root, 'n/link.cc'))
                with self.assertRaises(ValueError):
                    tools.inputs(root, ['n/link.cc'])
                self.assertTrue(tools.windows_only(root, 'n/mixed.cc'))

    def test_a_symbolic_link_anywhere_in_an_input_path_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root/'real').mkdir()
            (root/'real/a.dart').write_text('void a(){}')
            (root/'alias').symlink_to(root/'real')
            with self.assertRaises(ValueError):
                tools.inputs(root, ['alias/a.dart'])
            (root/'real/w.cc').write_text('#include <windows.h>\n')
            with mock.patch.object(tools.sys, 'platform', 'linux'):
                self.assertFalse(tools.windows_only(root, 'alias/w.cc'))  # not read through the linked directory
                with self.assertRaises(ValueError):
                    tools.inputs(root, ['alias/w.cc'])

    def test_test_to_code_table_ranks_confirmed_links_and_flags_guesses(self):
        def node(name, file): return {'id': f'{file}#{name}', 'label': name, 'source_file': file}
        data = {'nodes': [node('t1', 'test/a_test.dart'), node('f', 'lib/a.dart'), node('g', 'lib/b.dart'), node('u', 'lib/u.dart'),
                          node('t2', 'tests/test_x.py'), node('h', 'x.py')],
                'edges': [{'source': 'test/a_test.dart#t1', 'target': 'lib/a.dart#f', 'relation': 'calls', 'confidence': 'EXTRACTED'},
                          {'source': 'test/a_test.dart#t1', 'target': 'lib/b.dart#g', 'relation': 'calls', 'confidence': 'INFERRED'},
                          {'source': 'lib/u.dart#u', 'target': 'lib/a.dart#f', 'relation': 'calls', 'confidence': 'EXTRACTED'},
                          {'source': 'tests/test_x.py#t2', 'target': 'x.py#h', 'relation': 'calls', 'confidence': 'EXTRACTED'}]}
        result = tools.test_links(data)
        self.assertEqual((result['tests'], result['links']), (2, 3))
        first = result['table'][0]['code']
        self.assertEqual([(c['file'], c['confirmed'], c['guessed']) for c in first], [('lib/a.dart', 1, 0), ('lib/b.dart', 0, 1)])
        self.assertEqual(tools.test_links(data, 'x.py')['table'][0]['test'], 'tests/test_x.py')
        self.assertTrue(tools.is_test('android/src/test/java/A.kt') and not tools.is_test('lib/latest.dart'))

    def test_workflow_files_are_not_application_inputs_unless_requested(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ['lib/a.dart','workflow/tool.py','.agents/skills/s/x.py']:
                (root/name).parent.mkdir(parents=True,exist_ok=True);(root/name).write_text('x')
            names=['lib/a.dart','workflow/tool.py','.agents/skills/s/x.py']
            self.assertEqual(tools.inputs(root,names)[0],['lib/a.dart'])
            self.assertEqual(tools.inputs(root,names,workflow=True)[0],sorted(names))

    def test_native_owners_are_only_single_enclosing_classes(self):
        texts = {'Native.kt':'package app\nobject Native {\n external fun play(): Long\n class Nested {\n external fun skip(): Long\n }\n}'}
        nodes = [{'source_file':'Native.kt','source_location':'L3','label':'play'},
                 {'source_file':'Native.kt','source_location':'L5','label':'skip'}]
        self.assertEqual(tools.jvm_symbols(nodes,texts),[{'file':'Native.kt','line':3,'name':'play','owner':'Native'}])

    def test_channels_ignore_strings_and_report_dynamic_names(self):
        texts = {'main.dart':'''final a = MethodChannel('playback');
// MethodChannel('comment')
final fake = "MethodChannel('fake')";
final dynamic = MethodChannel(channelName);
''', 'Main.kt':'val channel = MethodChannel(messenger, "playback")'}
        records = tools.channels(texts)
        self.assertEqual([r['name'] for r in records],['playback',None,'playback'])
        self.assertEqual(records[1]['status'],'unresolved-channel-name')

    def test_query_keeps_incoming_edges_native_candidates_and_channels(self):
        data = {'scope':{},'nodes':[{'id':'a','label':'play','source_file':'main.dart'},
                {'id':'b','label':'run','source_file':'other.dart'}],
                'edges':[{'source':'b','target':'a'}],
                'resources':{'links':[{'from':'main.dart','to':'data.json'}], 'coverage':{}},
                'native_bindings':[{'file':'Main.kt','candidates':[{'file':'native.cpp'}]}],
                'platform_channels':[{'file':'main.dart','name':'audio'}, {'file':'Main.kt','name':'audio'}, {'file':'x.dart','name':'else'}],
                'coverage':[{'file':'main.dart','status':'partial'}], 'limitations':[]}
        result = tools.query(data,symbol='play')
        self.assertEqual(result['totals']['relationships'],1)
        self.assertEqual(result['totals']['platform_channels'],2)
        self.assertEqual(result['coverage'][0]['status'],'partial')
        self.assertEqual(len(tools.query(data,file='native.cpp')['native_bindings']),1)
        self.assertEqual(tools.query(data,file='data.json')['totals']['resources'],1)

    def test_failed_update_preserves_previous_map(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);cache=root/'.work/codegraph';cache.mkdir(parents=True)
            (cache/'map.json').write_text('previous map')
            with mock.patch.object(tools.graph,'extract',side_effect=RuntimeError('index failed')):
                with self.assertRaises(RuntimeError): tools.update(root,[])
            self.assertEqual((cache/'map.json').read_text(),'previous map')

    def test_serena_allowlist_rejects_write_tools_and_escaping_paths(self):
        for operation, file in [('replace_symbol_body','main.dart'),('references','../main.dart'),('symbols','/tmp/main.dart')]:
            with self.assertRaises(ValueError): serena.arguments(operation,file,'main')
        self.assertEqual(serena.arguments('references','main.dart','Player/play')['name_path'],'Player/play')
        self.assertEqual(serena.arguments('definition','main.dart','Player')['name_path_pattern'],'Player')

    def test_serena_home_defaults_disable_rust_execution_without_overwriting_settings(self):
        with tempfile.TemporaryDirectory() as directory:
            home=Path(directory)/'home'
            serena.prepare_home(home)
            file=home/'serena_config.yml';settings=json.loads(file.read_text())
            self.assertEqual(settings['projects'],[])
            rust=settings['ls_specific_settings']['rust']['initializationOptions']
            self.assertFalse(rust['cargo']['buildScripts']['enable'])
            self.assertFalse(rust['procMacro']['enable'])
            file.write_text('custom settings')
            serena.prepare_home(home)
            self.assertEqual(file.read_text(),'custom settings')
