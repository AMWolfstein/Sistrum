import concurrent.futures
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
import registry as r


class RegistryTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
        r.initialize(self.root)

    def mission(self):return r.new_mission(self.root,'Feature','specs/001-feature')

    def test_global_tor_counter_is_shared_and_task_counter_is_per_mission(self):
        mission=self.mission()
        self.assertEqual(r.reserve(self.root,'standalone')['id'],'TOR-001')
        self.assertEqual(r.reserve(self.root,'extra',mission,tor=True)['id'],'M001-TOR-002')
        self.assertEqual(r.reserve(self.root,'standalone two')['id'],'TOR-003')
        self.assertEqual(r.reserve(self.root,'feature task',mission)['id'],'M001-T001')
        self.assertEqual(r.validate(self.root)['reserved'],4)

    def test_concurrent_reservations_never_share_a_number(self):
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as executor:
            ids=list(executor.map(lambda n:r.reserve(self.root,f'task {n}')['id'],range(18)))
        self.assertEqual(len(set(ids)),18);self.assertEqual(r.load(self.root)['next_tor'],19)
        r.validate(self.root)

    def test_completion_updates_only_matching_record_and_names_only_history(self):
        identifier=r.reserve(self.root,'Small change')['id']
        self.assertNotIn(identifier,(self.root/r.HISTORY).read_text())
        r.complete(self.root,identifier,'independent-reviewer',2,'targeted checks PASS')
        self.assertEqual((self.root/r.HISTORY).read_text(),'# Task history\n\n- TOR-001 — Small change\n')
        self.assertIn('- Status: COMPLETE',(self.root/'.specify/quick-tasks/TOR-001.md').read_text())
        with self.assertRaises(ValueError):r.complete(self.root,identifier,'reviewer',1,'PASS')
        r.validate(self.root)

    def test_final_task_waits_for_other_tasks_and_extras_are_inserted_before_it(self):
        mission=self.mission();task=r.reserve(self.root,'work',mission)['id'];final=r.reserve(self.root,'Review',mission,final=True)['id']
        extra=r.reserve(self.root,'extra',mission,tor=True)['id']
        text=(self.root/'specs/001-feature/tasks.md').read_text();self.assertLess(text.index(extra),text.index(final))
        with self.assertRaises(ValueError):r.complete(self.root,final,'reviewer',1,'PASS')
        for identifier in [task,extra,final]:r.complete(self.root,identifier,'reviewer',1,'PASS')
        with self.assertRaises(ValueError):r.reserve(self.root,'late extra',mission,tor=True)
        r.validate(self.root)

    def test_manual_duplicate_ids_counter_reset_and_history_drift_fail(self):
        mission=self.mission();r.reserve(self.root,'one');r.reserve(self.root,'two',mission,tor=True)
        state=r.load(self.root);state['tasks']['M001-TOR-001']=state['tasks'].pop('M001-TOR-002')
        with self.assertRaises(ValueError):r.check_data(state)
        state=r.load(self.root);state['next_tor']=1
        with self.assertRaises(ValueError):r.check_data(state)
        (self.root/r.HISTORY).write_text('hand edited')
        with self.assertRaises(ValueError):r.validate(self.root)

    def test_duplicate_json_keys_and_unregistered_records_are_rejected(self):
        file=self.root/r.REGISTRY;original=file.read_text();file.write_text('{"version":2,"version":2}')
        with self.assertRaises(ValueError):r.load(self.root)
        file.write_text(original)
        target=self.root/'.specify/quick-tasks/TOR-777.md';target.parent.mkdir(parents=True);target.write_text('# TOR-777 — manual\n')
        with self.assertRaises(ValueError):r.validate(self.root)

    def test_paths_and_multiline_titles_cannot_escape_or_inject_history(self):
        for name in ['', 'one\n- injected']:
            with self.assertRaises(ValueError):r.reserve(self.root,name)
        with self.assertRaises(ValueError):r.new_mission(self.root,'escape','../outside')
        with tempfile.TemporaryDirectory() as other:
            (self.root/'.specify/quick-tasks').symlink_to(other,target_is_directory=True)
            with self.assertRaises(ValueError):r.reserve(self.root,'escaped')

    def test_existing_registry_cannot_be_reset(self):
        with self.assertRaises(ValueError):r.initialize(self.root)

    def test_legacy_migration_preserves_completed_records_and_reserves_global_numbers(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);file=root/'specs/001-feature/tasks.md';file.parent.mkdir(parents=True)
            file.write_text('# Tasks: Feature\n\n- [x] T001 Work\n- [x] T002 [FINAL] Review\n')
            quick=root/'.specify/quick-tasks/TOR001.md';quick.parent.mkdir(parents=True)
            quick.write_text('# TOR001 — Quick\n\n- Status: COMPLETE\n')
            result=r.initialize(root,migrate=True);self.assertEqual(result['completed'],3)
            self.assertIn('M001-T001',file.read_text());self.assertIn('TOR-001 — Quick',(root/r.HISTORY).read_text())
            mission=r.new_mission(root,'Next','specs/002-next')
            self.assertEqual(r.reserve(root,'Extra',mission,tor=True)['id'],'M002-TOR-002')

    def test_base_validation_detects_reassignment_or_removed_reservations(self):
        subprocess.run(['git','init','-q',str(self.root)],check=True)
        subprocess.run(['git','config','user.email','test@example.invalid'],cwd=self.root,check=True)
        subprocess.run(['git','config','user.name','Test'],cwd=self.root,check=True)
        (self.root/'.gitignore').write_text('.work/\n')
        identifier=r.reserve(self.root,'Reserved')['id']
        subprocess.run(['git','add','.'],cwd=self.root,check=True)
        subprocess.run(['git','commit','-qm','baseline'],cwd=self.root,check=True)
        base=subprocess.check_output(['git','rev-parse','HEAD'],cwd=self.root,text=True).strip()
        r.validate(self.root,base)
        state=r.load(self.root);state['tasks'][identifier]['nonce']='different-clone';r.save(self.root,state)
        with self.assertRaises(ValueError):r.validate(self.root,base)

    def test_cli_uses_real_allocator_and_validation_exit_status(self):
        script=Path(__file__).with_name('work.py')
        done=subprocess.run([__import__('sys').executable,str(script),'--root',str(self.root),'task','reserve','--title','CLI task'],capture_output=True,text=True)
        self.assertEqual(done.returncode,0);self.assertEqual(json.loads(done.stdout)['id'],'TOR-001')
        (self.root/r.HISTORY).write_text('wrong')
        done=subprocess.run([__import__('sys').executable,str(script),'--root',str(self.root),'validate'],capture_output=True,text=True)
        self.assertEqual(done.returncode,2)

    def test_separate_cli_processes_reserve_distinct_tor_ids(self):
        script=Path(__file__).with_name('work.py');python=__import__('sys').executable
        processes=[subprocess.Popen([python,str(script),'--root',str(self.root),'task','reserve','--title',f'Process {n}'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True) for n in range(6)]
        identifiers=[]
        for process in processes:
            out,err=process.communicate(timeout=15);self.assertEqual(process.returncode,0,err);identifiers.append(json.loads(out)['id'])
        self.assertEqual(len(set(identifiers)),6);r.validate(self.root)

    def test_ambiguous_standalone_status_and_final_marker_are_rejected(self):
        identifier=r.reserve(self.root,'quick')['id'];record=self.root/f'.specify/quick-tasks/{identifier}.md'
        record.write_text(record.read_text()+'\n- Status: COMPLETE\n')
        with self.assertRaises(ValueError):r.validate(self.root)
        with self.assertRaises(ValueError):r.reserve(self.root,'[FINAL] marker',self.mission())

    def test_migration_with_reused_global_tor_number_does_not_write_partial_state(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);file=root/'specs/001-feature/tasks.md';file.parent.mkdir(parents=True)
            text='# Feature\n\n- [x] TOR001 Extra\n';file.write_text(text)
            record=root/'.specify/quick-tasks/TOR001.md';record.parent.mkdir(parents=True)
            record.write_text('# TOR001 — Standalone\n\n- Status: COMPLETE\n')
            with self.assertRaises(ValueError):r.initialize(root,True)
            self.assertFalse((root/r.REGISTRY).exists());self.assertEqual(file.read_text(),text)

    def test_validate_against_base_rejects_allocations_in_previously_skipped_range(self):
        subprocess.run(['git','init','-q',str(self.root)],check=True)
        for key,value in [('user.email','test@example.invalid'),('user.name','Test')]:subprocess.run(['git','config',key,value],cwd=self.root,check=True)
        (self.root/'.gitignore').write_text('.work/\n')
        state=r.load(self.root);state['next_tor']=8;r.save(self.root,state)
        subprocess.run(['git','add','.'],cwd=self.root,check=True);subprocess.run(['git','commit','-qm','base'],cwd=self.root,check=True)
        base=subprocess.check_output(['git','rev-parse','HEAD'],cwd=self.root,text=True).strip()
        allocated=r.reserve(self.root,'late')['id'];self.assertEqual(allocated,'TOR-008')
        state=r.load(self.root);entry=state['tasks'].pop(allocated);entry['record']='.specify/quick-tasks/TOR-003.md';state['tasks']['TOR-003']=entry;r.save(self.root,state)
        old=self.root/'.specify/quick-tasks/TOR-008.md';new=self.root/entry['record'];new.write_text(old.read_text().replace('TOR-008','TOR-003'));old.unlink()
        r.validate(self.root)
        with self.assertRaises(ValueError):r.validate(self.root,base)

    def test_malformed_task_checkboxes_are_not_ignored_in_any_scope(self):
        mission=self.mission();r.reserve(self.root,'valid',mission)
        record=self.root/'specs/001-feature/tasks.md';original=record.read_text()
        record.write_text(original+'\n- [ ] M001-TABC Manual invalid ID\n')
        with self.assertRaises(ValueError):r.validate(self.root)
        record.write_text(original)
        unregistered=self.root/'specs/002-other/tasks.md';unregistered.parent.mkdir(parents=True)
        unregistered.write_text('# Other\n\n- [ ] M002-TABC Invalid\n')
        with self.assertRaises(ValueError):r.validate(self.root)
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);file=root/'specs/001-invalid/tasks.md';file.parent.mkdir(parents=True)
            text='- [ ] M001-TABC Invalid\n';file.write_text(text)
            with self.assertRaises(ValueError):r.initialize(root,True)
            self.assertFalse((root/r.REGISTRY).exists());self.assertEqual(file.read_text(),text)

    def test_unicode_task_titles_and_review_evidence_roundtrip_in_utf8_records(self):
        name='تعديل زر التشغيل 🎵';identifier=r.reserve(self.root,name)['id']
        r.complete(self.root,identifier,'مراجع مستقل',1,'فحوصات PASS')
        self.assertIn(name,(self.root/r.HISTORY).read_text(encoding='utf-8'))
        self.assertEqual(r.load(self.root)['tasks'][identifier]['title'],name)
        r.validate(self.root)


class LockRecoveryTests(unittest.TestCase):
    """Stale-lock recovery uses process identity and ownership; it never steals a live lock."""

    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
        r.initialize(self.root);self.path=self.root/'.work'/r.LOCK_NAME

    def plant(self,**owner):
        self.path.mkdir(parents=True,exist_ok=True)
        base={'pid':2**22+12345,'started':'1','host':__import__('socket').gethostname(),'token':'planted','at':0}
        (self.path/'owner.json').write_text(json.dumps({**base,**owner}))

    def test_lock_owned_by_a_dead_process_is_recovered(self):
        self.plant()
        self.assertEqual(r.reserve(self.root,'after crash',)['id'],'TOR-001')
        self.assertFalse(self.path.exists())

    def test_lock_of_a_live_process_is_never_stolen(self):
        me=__import__('os').getpid();self.plant(pid=me,started=r.process_start(me),token='live')
        with self.assertRaises(ValueError):
            with r.lock(self.root,timeout=.3):pass
        self.assertEqual(json.loads((self.path/'owner.json').read_text())['token'],'live')

    def test_reused_pid_with_a_different_start_time_is_recognised_as_stale(self):
        me=__import__('os').getpid()
        if r.process_start(me) is None:self.skipTest('process start times unavailable on this platform')
        self.plant(pid=me,started='999999999999')
        with r.lock(self.root,timeout=2):pass

    def test_lock_from_another_host_is_left_alone(self):
        self.plant(host='some-other-machine')
        with self.assertRaises(ValueError):
            with r.lock(self.root,timeout=.3):pass
        self.assertTrue(self.path.exists())

    def test_ownerless_lock_gets_a_grace_period_then_is_recovered(self):
        self.path.mkdir(parents=True)
        with self.assertRaises(ValueError):
            with r.lock(self.root,timeout=.3):pass
        old=__import__('time').time()-60;__import__('os').utime(self.path,(old,old))
        with r.lock(self.root,timeout=2):pass

    def test_release_never_removes_a_lock_another_process_now_owns(self):
        with r.lock(self.root):
            (self.path/'owner.json').write_text(json.dumps({'pid':1,'token':'someone-else','host':'x'}))
        self.assertTrue(self.path.exists())

    def test_killed_process_holding_the_lock_does_not_block_the_next_reservation(self):
        script=('import sys,time,registry as r;from pathlib import Path\n'
                'with r.lock(Path(sys.argv[1])):\n    print("held",flush=True);time.sleep(60)\n')
        holder=subprocess.Popen([__import__('sys').executable,'-c',script,str(self.root)],cwd=Path(__file__).parent,stdout=subprocess.PIPE,text=True)
        self.addCleanup(holder.kill);self.addCleanup(holder.stdout.close)
        self.assertEqual(holder.stdout.readline().strip(),'held')
        with self.assertRaises(ValueError):
            with r.lock(self.root,timeout=.3):pass
        holder.kill();holder.wait()
        self.assertEqual(r.reserve(self.root,'after kill')['id'],'TOR-001')

    def test_concurrent_processes_racing_to_recover_one_stale_lock_each_get_distinct_ids(self):
        self.plant()
        script=Path(__file__).with_name('work.py');python=__import__('sys').executable
        processes=[subprocess.Popen([python,str(script),'--root',str(self.root),'task','reserve','--title',f'Race {n}'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True) for n in range(6)]
        ids=[]
        for process in processes:
            out,err=process.communicate(timeout=30);self.assertEqual(process.returncode,0,err);ids.append(json.loads(out)['id'])
        self.assertEqual(len(set(ids)),6);r.validate(self.root)


class InterruptedOperationTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
        r.initialize(self.root)

    def test_crash_after_the_registry_write_never_reuses_the_id_and_validation_reports_the_gap(self):
        original=r.atomic;calls=[]
        def crash(path,text):
            if path.name!='TASK_HISTORY.md' and path.name!='task-registry.json':raise KeyboardInterrupt
            original(path,text)
        r.atomic=crash
        try:
            with self.assertRaises(KeyboardInterrupt):r.reserve(self.root,'interrupted')
        finally:r.atomic=original
        self.assertFalse((self.root/'.work'/r.LOCK_NAME).exists())  # the lock is released on interruption
        with self.assertRaises(ValueError):r.validate(self.root)    # registry says reserved, record missing
        self.assertEqual(r.reserve(self.root,'next')['id'],'TOR-002')  # the interrupted ID is never reused
        self.assertEqual(r.repair(self.root)['restored'],['TOR-001'])  # resume: only the lost record is rebuilt
        r.validate(self.root);self.assertEqual(r.repair(self.root)['restored'],[])

    def test_repair_never_rewrites_completed_tasks(self):
        done=r.reserve(self.root,'done')['id'];r.complete(self.root,done,'rev',1,'PASS');before=(self.root/r.HISTORY).read_text()
        self.assertEqual(r.repair(self.root)['restored'],[]);self.assertEqual((self.root/r.HISTORY).read_text(),before)

    def test_interrupted_save_leaves_the_previous_registry_intact(self):
        r.reserve(self.root,'first');before=(self.root/r.REGISTRY).read_text()
        original=r.os.replace
        def broken(a,b):raise OSError('disk full')
        r.os.replace=broken
        try:
            with self.assertRaises(OSError):r.reserve(self.root,'second')
        finally:r.os.replace=original
        self.assertEqual((self.root/r.REGISTRY).read_text(),before)
        self.assertFalse([p for p in (self.root/'.specify').iterdir() if p.name.startswith('tmp')])
        r.validate(self.root)

    def test_interrupted_id_migration_is_repeatable(self):
        root=self.root
        for child in [root/r.REGISTRY,root/r.HISTORY]:child.unlink()
        quick=root/'.specify/quick-tasks/TOR001.md';quick.parent.mkdir(parents=True,exist_ok=True)
        quick.write_text('# TOR001 — Old\n\n- Status: COMPLETE\n')
        legacy={'version':1,'next_mission':1,'next_tor':2,'next_completion':2,'missions':{},'tasks':{'TOR001':{
            'title':'Old','mission':None,'kind':'TOR','record':'.specify/quick-tasks/TOR001.md','status':'complete','nonce':'n','final':False,
            'completion':1,'evidence':{'imported':True}}}}
        (root/r.REGISTRY).write_text(json.dumps(legacy))
        with self.assertRaises(ValueError):r.load(root)             # legacy IDs are reported, never guessed
        original=r.save
        def crash(*a):raise KeyboardInterrupt
        r.save=crash
        try:
            with self.assertRaises(KeyboardInterrupt):r.migrate_ids(root)
        finally:r.save=original
        self.assertEqual(json.loads((root/r.REGISTRY).read_text())['version'],1)  # registry untouched until the last step
        self.assertEqual(r.migrate_ids(root)['migrated'],1)
        self.assertEqual(r.migrate_ids(root)['migrated'],0)
        self.assertTrue((root/'.specify/quick-tasks/TOR-001.md').exists());self.assertFalse(quick.exists())
        self.assertIn('- TOR-001 — Old',(root/r.HISTORY).read_text())


class IdentityTests(unittest.TestCase):
    def test_canonical_forms_and_legacy_conversion(self):
        self.assertEqual(r.task_id(None,'TOR',1),'TOR-001');self.assertEqual(r.task_id('M001','T',12),'M001-T012')
        self.assertEqual(r.task_id('M002','TOR',3),'M002-TOR-003')
        for legacy,canonical in [('TOR001','TOR-001'),('M001-TOR002','M001-TOR-002'),('M001-T001','M001-T001'),('TOR-004','TOR-004')]:
            self.assertEqual(r.legacy_to_canonical(legacy),canonical)
        for bad in ['TOR1','T001','M1-T001','TOR-1','M001-T1','2026-TOR-001','tor-001']:
            with self.assertRaises(ValueError):r.parse_id(bad)

    def test_ids_are_never_dates_and_titles_with_dates_are_fine(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);r.initialize(root)
            identifier=r.reserve(root,'Release 2026-12-03 notes')['id']
            self.assertEqual(identifier,'TOR-001');self.assertNotRegex(identifier,r'20\d\d')


class RecoveryTests(unittest.TestCase):
    def test_ids_beyond_999_keep_validating(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            state = r.load(root)
            state['next_tor'] = 1000
            r.save(root, state)
            identifier = r.reserve(root, 'Large number')['id']
            self.assertEqual(identifier, 'TOR-1000')
            self.assertEqual(r.validate(root)['status'], 'PASS')

    def test_repair_closes_the_record_of_a_task_completed_before_the_record_write(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            r.complete(root, identifier, 'rev', 1, 'ok', None, 'dev')
            record = root / r.load(root)['tasks'][identifier]['record']
            record.write_text(record.read_text().replace('- Status: COMPLETE', '- Status: IN_PROGRESS'))
            self.assertEqual(r.repair(root)['restored'], [identifier])
            self.assertEqual(r.validate(root)['status'], 'PASS')

    def test_rerunning_migrate_cleans_legacy_records_left_by_an_interrupted_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            quick = root / '.specify/quick-tasks'
            (quick / 'TOR001.md').write_text((quick / f'{identifier}.md').read_text())
            self.assertEqual(r.migrate_ids(root)['status'], 'PASS')
            self.assertFalse((quick / 'TOR001.md').exists())


class InterruptedMigrationTests(unittest.TestCase):
    def test_init_migrate_is_repeatable_after_rows_were_already_converted(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            feature = root / 'specs/001-x'
            feature.mkdir(parents=True)
            (feature / 'tasks.md').write_text('# Tasks: X\n\n- [ ] T001 first\n- [x] M001-TOR-002 extra\n')  # second row already canonical
            quick = root / '.specify/quick-tasks'
            quick.mkdir(parents=True)
            (quick / 'TOR-001.md').write_text('# TOR-001 — Old\n\n- Status: COMPLETE\n')
            (quick / 'TOR001.md').write_text('# TOR001 — Old\n\n- Status: COMPLETE\n')
            self.assertEqual(r.initialize(root, migrate=True)['status'], 'PASS')
            self.assertFalse((quick / 'TOR001.md').exists())

    def test_history_is_regenerated_by_repair(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            r.reserve(root, 'Quick')
            (root / r.HISTORY).write_text('stale\n')
            self.assertIn(r.HISTORY, r.repair(root)['restored'])
            self.assertEqual(r.validate(root)['status'], 'PASS')

    def test_different_legacy_record_is_not_deleted_by_migrate(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            other = root / '.specify/quick-tasks/TOR001.md'
            other.write_text('# TOR001 — Something else entirely\n')
            try:
                r.migrate_ids(root)
            except ValueError:
                pass
            self.assertTrue(other.exists())


class ThirdReviewTests(unittest.TestCase):
    def test_v1_migration_refuses_to_overwrite_a_different_canonical_record(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            state = json.loads((root / r.REGISTRY).read_text())
            state['version'] = 1
            task = state['tasks'].pop(identifier)
            state['tasks']['TOR001'] = {**task, 'record': '.specify/quick-tasks/TOR001.md'}
            (root / r.REGISTRY).write_text(json.dumps(state))
            quick = root / '.specify/quick-tasks'
            (quick / 'TOR001.md').write_text('# TOR001 — Quick\n\n- Status: IN_PROGRESS\n')
            (quick / 'TOR-001.md').write_text('# TOR-001 — Quick\n\n- Status: IN_PROGRESS\n\nuser edit that must survive\n')
            with self.assertRaises(ValueError):
                r.migrate_ids(root)
            self.assertIn('user edit', (quick / 'TOR-001.md').read_text())
            self.assertEqual(json.loads((root / r.REGISTRY).read_text())['version'], 1)

    def test_init_migrate_after_the_registry_was_saved_finishes_the_cleanup(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            quick = root / '.specify/quick-tasks'
            quick.mkdir(parents=True)
            (quick / 'TOR001.md').write_text('# TOR001 — Old\n\nSee TOR001 and TOR001 again.\n\n- Status: COMPLETE\n')
            r.initialize(root, migrate=True)
            (quick / 'TOR001.md').write_text('# TOR001 — Old\n\nSee TOR001 and TOR001 again.\n\n- Status: COMPLETE\n')  # leftover
            self.assertEqual(r.initialize(root, migrate=True)['status'], 'PASS')
            self.assertFalse((quick / 'TOR001.md').exists())

    def test_completion_inside_git_refuses_a_round_recorded_without_a_binding(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            r.record_review(root, identifier, 'PASS', 'Reviewer', 'Author', 'ok', None)
            with self.assertRaises(ValueError):
                r.complete(root, identifier, 'x', 1, 'y', {'hash': 'abc'}, 'Author', require_recorded=True, require_implementer=True)


class FourthReviewTests(unittest.TestCase):
    def test_init_migrate_restores_a_history_lost_after_the_registry_was_saved(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            quick = root / '.specify/quick-tasks'
            quick.mkdir(parents=True)
            (quick / 'TOR001.md').write_text('# TOR001 — Old\n\n- Status: COMPLETE\n')
            r.initialize(root, migrate=True)
            (root / r.HISTORY).unlink()
            self.assertEqual(r.initialize(root, migrate=True)['status'], 'PASS')

    def test_lock_arbitration_wait_honours_the_timeout(self):
        import fcntl, time as clock
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / '.work').mkdir()
            path = root / '.work' / r.LOCK_NAME
            holder = open(path.with_name(path.name + '.reclaim.flock'), 'a+')
            fcntl.flock(holder, fcntl.LOCK_EX)
            started = clock.monotonic()
            try:
                with self.assertRaises(ValueError):
                    with r.lock(root, timeout=0.2):
                        pass
            finally:
                holder.close()
            self.assertLess(clock.monotonic() - started, 2)


class BindingSafetyTests(unittest.TestCase):
    def test_verdict_is_refused_when_the_change_differs_from_what_the_reviewer_saw(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            with self.assertRaisesRegex(ValueError, 'differs'):
                r.record_review(root, identifier, 'PASS', 'rev', 'dev', 'ok', {'hash': 'b' * 64, 'base': 'x'}, expected_hash='aaaa')
            self.assertEqual(r.record_review(root, identifier, 'PASS', 'rev', 'dev', 'ok', {'hash': 'a' * 64}, expected_hash='aaaa')['round'], 1)

    def test_recorded_pass_without_implementer_is_checked_at_completion(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            r.record_review(root, identifier, 'PASS', 'Same', None, 'ok', None)
            with self.assertRaisesRegex(ValueError, 'Self-review'):
                r.complete(root, identifier, 'Same', 1, 'ok', None, 'same', require_implementer=True)
            with self.assertRaisesRegex(ValueError, 'implementer'):
                r.complete(root, identifier, 'Same', 1, 'ok', None, None, require_implementer=True)
            self.assertEqual(r.complete(root, identifier, 'Same', 1, 'ok', None, 'dev', require_implementer=True)['status'], 'COMPLETE')


    def test_cli_completion_without_recorded_round_requires_the_implementer_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            r.initialize(root)
            identifier = r.reserve(root, 'Quick')['id']
            with self.assertRaisesRegex(ValueError, 'No review round is recorded'):
                r.complete(root, identifier, 'rev', 1, 'checks', None, 'dev', require_implementer=True, require_recorded=True)
            with self.assertRaisesRegex(ValueError, 'implementer'):
                r.complete(root, identifier, 'rev', 1, 'checks', None, None, require_implementer=True)
            with self.assertRaisesRegex(ValueError, 'Self-review'):
                r.complete(root, identifier, 'Dev', 1, 'checks', None, 'dev', require_implementer=True)
            self.assertEqual(r.complete(root, identifier, 'rev', 1, 'checks', None, 'dev', require_implementer=True)['status'], 'COMPLETE')
            self.assertEqual(r.load(root)['tasks'][identifier]['evidence']['independence'], 'checked')


    def test_hash_bound_pass_cannot_complete_when_the_change_cannot_be_verified(self):
        task = {'reviews': [{'result': 'PASS', 'self_review': False, 'diff': {'hash': 'abc', 'base': 'def'}}]}
        with self.assertRaisesRegex(ValueError, 'Cannot verify'):
            r.accepted_review(task, None)
        self.assertEqual(r.accepted_review(task, {'hash': 'abc'}), task['reviews'][-1])

    def test_concurrent_reclaimers_never_remove_a_live_lock(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with r.lock(root):
                self.assertFalse(r.reclaim_stale(root / '.work' / r.LOCK_NAME))
                self.assertTrue((root / '.work' / r.LOCK_NAME / 'owner.json').exists())


class ReviewEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
        r.initialize(self.root);self.id=r.reserve(self.root,'Change')['id']
        self.diff={'hash':'a'*64,'base':'b'*40,'files':['x']}

    def test_non_pass_rounds_require_a_root_cause(self):
        with self.assertRaisesRegex(ValueError, 'root-cause'):
            r.record_review(self.root, self.id, 'NEEDS_FIXES', 'rev', 'impl', 'fails', self.diff)
        with self.assertRaisesRegex(ValueError, 'root-cause'):
            r.record_review(self.root, self.id, 'BLOCKED', 'rev', 'impl', None, self.diff)

    def test_rounds_are_recorded_without_a_global_cap(self):
        for n in range(5):
            entry=r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','unit tests fail',self.diff,
                                  root_cause=f'cause-{n}',approach=f'approach {n}')
            self.assertEqual(entry['round'],n+1)
        task=r.load(self.root)['tasks'][self.id]
        self.assertEqual([x['result'] for x in task['reviews']],['NEEDS_FIXES']*5)
        self.assertFalse(r.review_state(task,self.diff)['recovery_required'])
        with self.assertRaisesRegex(ValueError,'PASS review is required'):
            r.complete(self.root,self.id,'rev',5,'x',self.diff)
        r.validate(self.root)

    def test_two_similar_failures_require_a_materially_different_recorded_recovery(self):
        r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','still fails',self.diff,
                        root_cause='Race in teardown',approach='retry the same await')
        state=r.review_state(r.load(self.root)['tasks'][self.id],self.diff)
        self.assertFalse(state['recovery_required'])
        r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','still fails',self.diff,
                        root_cause='teardown race',approach='add a longer timeout')
        state=r.review_state(r.load(self.root)['tasks'][self.id],self.diff)
        self.assertTrue(state['recovery_required']);self.assertEqual(state['root_cause'],'teardown-race')
        with self.assertRaisesRegex(ValueError,'recovery-assumption'):
            r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','x',self.diff,root_cause='race in teardown',approach='another retry')
        with self.assertRaisesRegex(ValueError,'repeats an earlier approach'):
            r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','x',self.diff,root_cause='race in teardown',approach='new code',
                            recovery={'assumption':'the await is enough','probe':'unit test','strategy':'retry the same await','verification':'unit test'})
        entry=r.record_review(self.root,self.id,'PASS','rev','impl','fixed',self.diff,approach='try a worker pool',
                            recovery={'assumption':'two awaits race','probe':'repeat with two workers','strategy':'serialize teardown','verification':'stress test'})
        self.assertEqual(entry['round'],3)
        self.assertFalse(r.review_state(r.load(self.root)['tasks'][self.id],self.diff)['recovery_required'])
        self.assertEqual(r.complete(self.root,self.id,'rev',3,'fixed',self.diff)['status'],'COMPLETE')
        r.validate(self.root)

    def test_long_recovery_strategy_is_compared_without_the_root_cause_slug_limit(self):
        first = 'retry the same approach ' + 'a' * 360
        second = 'add a longer timeout ' + 'b' * 360
        for approach in (first, second):
            r.record_review(self.root, self.id, 'NEEDS_FIXES', 'rev', 'impl', 'still fails', self.diff,
                            root_cause='long recovery cause', approach=approach)
        with self.assertRaisesRegex(ValueError, 'repeats an earlier approach'):
            r.record_review(self.root, self.id, 'NEEDS_FIXES', 'rev', 'impl', 'x', self.diff,
                            root_cause='long recovery cause', approach='new code',
                            recovery={'assumption': 'the await is enough', 'probe': 'unit test',
                                      'strategy': first, 'verification': 'unit test'})
        strategy = 'serialize teardown ' + 'c' * 380
        entry = r.record_review(self.root, self.id, 'NEEDS_FIXES', 'rev', 'impl', 'x', self.diff,
                                root_cause='long recovery cause', approach='worker pool',
                                recovery={'assumption': 'two awaits race', 'probe': 'repeat with two workers',
                                          'strategy': strategy, 'verification': 'stress test'})
        self.assertEqual(entry['round'], 3)
        self.assertEqual(entry['recovery']['strategy'], strategy)
        r.validate(self.root)

    def test_a_different_root_cause_does_not_trigger_recovery(self):
        r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','a',self.diff,root_cause='wrong color')
        r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl','b',self.diff,root_cause='missing label')
        self.assertFalse(r.review_state(r.load(self.root)['tasks'][self.id],self.diff)['recovery_required'])
        r.validate(self.root)

    def test_recovery_does_not_block_unrelated_tasks(self):
        for approach in ('first','second'):
            r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl',None,self.diff,root_cause='shared',approach=approach)
        self.assertTrue(r.review_state(r.load(self.root)['tasks'][self.id],self.diff)['recovery_required'])
        other=r.reserve(self.root,'Unrelated')['id']
        r.complete(self.root,other,'rev',1,'checks PASS')
        r.validate(self.root)

    def test_pass_bound_to_the_diff_completes_and_modified_changes_invalidate_it(self):
        r.record_review(self.root,self.id,'PASS','reviewer','author','targeted checks PASS',self.diff)
        with self.assertRaisesRegex(ValueError,'stale'):r.complete(self.root,self.id,'reviewer',1,'checks',{'hash':'c'*64})
        self.assertEqual(r.complete(self.root,self.id,'reviewer',1,'checks',self.diff)['status'],'COMPLETE')
        self.assertEqual(r.load(self.root)['tasks'][self.id]['evidence']['round'],1)

    def test_self_review_is_not_an_independent_pass(self):
        r.record_review(self.root,self.id,'PASS','Same Name','same name','checks',self.diff)
        with self.assertRaisesRegex(ValueError,'Self-review'):r.complete(self.root,self.id,'Same Name',1,'checks',self.diff)
        other=r.reserve(self.root,'Direct')['id']
        with self.assertRaisesRegex(ValueError,'Self-review'):r.complete(self.root,other,'me',1,'checks',None,'ME')

    def test_a_non_pass_last_round_cannot_complete_and_only_valid_results_are_accepted(self):
        r.record_review(self.root,self.id,'NEEDS_FIXES','rev','impl',None,self.diff,root_cause='one failure')
        with self.assertRaisesRegex(ValueError,'PASS review is required'):r.complete(self.root,self.id,'rev',1,'checks',self.diff)
        with self.assertRaises(ValueError):r.record_review(self.root,self.id,'APPROVED','rev')

    def test_review_records_must_have_positive_unique_rounds(self):
        state=r.load(self.root);state['tasks'][self.id]['reviews']=[{'round':1,'result':'PASS','reviewer':'x'},
                                                                   {'round':1,'result':'NEEDS_FIXES','reviewer':'y'}]
        with self.assertRaises(ValueError):r.check_data(state)
