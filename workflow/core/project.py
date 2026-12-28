"""Project-local discovery. Suggestions are never automatically executed."""
import json, pathlib, shutil
from . import engine as e

EXTENSIONS={'.py':'python','.dart':'dart','.rs':'rust','.kt':'kotlin','.java':'java','.c':'cpp','.h':'cpp','.cpp':'cpp','.cc':'cpp','.cxx':'cpp','.hpp':'cpp','.sh':'shell','.bash':'shell','.lua':'lua','.js':'javascript','.jsx':'javascript','.ts':'typescript','.tsx':'typescript','.go':'go','.swift':'swift','.cs':'csharp','.rb':'ruby','.php':'php'}


def discover(root):
    from .runtime import scoped_files
    files,gaps=scoped_files(root,[]); counts={}
    for name in files:
        lang=EXTENSIONS.get(pathlib.Path(name).suffix.lower())
        if lang: counts[lang]=counts.get(lang,0)+1
    manifests=[p for p in files if pathlib.Path(p).name in {'pubspec.yaml','Cargo.toml','rust-toolchain.toml','pyproject.toml','pytest.ini','package.json','go.mod','CMakeLists.txt','build.gradle','build.gradle.kts','pom.xml','gradlew','Package.swift'}]
    return {'languages':dict(sorted(counts.items())), 'manifests':sorted(manifests), 'tools':{x:bool(shutil.which(x)) for x in ('python','pytest','flutter','dart','cargo','node','npm','go','cmake','gradle','java','ruff','clang-tidy','shellcheck')},'gaps':gaps,'note':'Inventory only; inspect actual manifests, approve task-specific commands, never infer PASS.'}


def audit_config(root,base):
    """Keep generic detectors, remove Sistrum-only analyzer assumptions by default."""
    import copy
    cfg=copy.deepcopy(base); info=discover(root); manifests=info['manifests']; tools=cfg['tools']
    cfg['protected']=['third_party/*','vendor/*','*/vendor/*','*.g.dart','*.freezed.dart','lib/l10n/app_localizations*.dart']
    rust=[str(pathlib.PurePosixPath(p).parent) for p in manifests if pathlib.PurePosixPath(p).name=='Cargo.toml']
    if rust:
        roots=[p for p in rust if not any(p!=q and (q=='.' or p.startswith(q+'/')) for q in rust)]
        if len(roots)==1:
            tools['rust']['cwd']=roots[0]; tools['rust']['run']=[x for x in tools['rust']['run'] if not x.startswith('+')]
            cfg['coverage']['rust']['cwd']=roots[0]; cfg['coverage']['rust']['lcov']=str(pathlib.PurePosixPath(roots[0])/'target/lcov.info')
        else: tools.pop('rust',None); cfg['coverage'].pop('rust',None)
    else: tools.pop('rust',None); cfg['coverage'].pop('rust',None)
    if not (root/'android/app').is_dir() or not (root/'android/gradlew').is_file():
        for lang in ('kotlin','java'): tools.pop(lang,None)
    tools['cpp']['database_globs']=['compile_commands.json','build/compile_commands.json','build/*/compile_commands.json',*tools['cpp']['database_globs']]
    if not (root/'pubspec.yaml').is_file(): tools.pop('dart',None); cfg['coverage'].pop('dart',None)
    for lang in info['languages']:
        if lang not in cfg['languages']:
            cfg['languages'][lang]={'extensions':[x for x,y in EXTENSIONS.items() if y==lang],'tests':['tests/*','test/*','*/tests/*','*/test/*']}
    cfg['notes'].append('Project discovery is conservative; unsupported languages or ambiguous analyzer roots are reported as gaps, not PASS.')
    p=e.safe(root,'workflow/project.json')
    if p.is_file():
        override=json.loads(p.read_text()); e.require(isinstance(override,dict) and set(override)<={'audit_tools','coverage','protected'},'Invalid project configuration')
        for key,target in [('audit_tools','tools'),('coverage','coverage')]:
            if key in override:
                e.require(isinstance(override[key],dict) and set(override[key])<=set(cfg['languages']),'Invalid project audit language')
                for lang,value in override[key].items():
                    if value is None: cfg[target].pop(lang,None)
                    else:
                        e.require(isinstance(value,dict),'Invalid project analyzer configuration')
                        if 'cwd' in value: e.safe(root,value['cwd'])
                        if 'lcov' in value: e.safe(root,value['lcov'])
                        cfg[target][lang]=value
        if 'protected' in override:
            e.require(isinstance(override['protected'],list) and all(isinstance(x,str) for x in override['protected']),'Invalid protected patterns'); cfg['protected']+=override['protected']
    return cfg
