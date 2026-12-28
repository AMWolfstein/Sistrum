"""Read-only source anchors for interop. No inferred runtime call graph."""
import collections
import re
from core import engine as e
from codegraph import native_bindings as native

# Declarations and dynamic boundaries need ABI, owner, loading and lifetime review.
PATTERNS = {
    'dart': r'\b(?:DynamicLibrary\s*\.\s*(?:open|process|executable)|lookupFunction|NativeCallable|asFunction|MethodChannel|EventChannel|BasicMessageChannel)\b',
    'kotlin': r'\b(?:external\s+fun|System\s*\.\s*loadLibrary|RegisterNatives|MethodChannel|EventChannel|BasicMessageChannel)\b',
    'java': r'\b(?:native\s+\w|System\s*\.\s*loadLibrary|RegisterNatives|MethodChannel|EventChannel|BasicMessageChannel)\b',
    'cpp': r'\b(?:JNIEXPORT|RegisterNatives|dlopen|dlsym|LoadLibrary|GetProcAddress|extern)\b',
    'rust': r'\b(?:extern|uniffi|no_mangle|JNIEnv|libloading)\b',
    'python': r'\b(?:ctypes|cffi|CDLL|PyDLL|ffi\s*\.\s*dlopen|subprocess\s*\.\s*(?:run|Popen))\b',
    'javascript': r'\b(?:ffi-napi|WebAssembly\s*\.\s*(?:instantiate|compile)|process\s*\.\s*dlopen)\b',
    'typescript': r'\b(?:ffi-napi|WebAssembly\s*\.\s*(?:instantiate|compile)|process\s*\.\s*dlopen)\b',
    'lua': r'\b(?:ffi\s*\.\s*(?:cdef|load)|package\s*\.\s*loadlib)\b',
}
CHANNEL = re.compile(r'\b(MethodChannel|EventChannel|BasicMessageChannel)\s*(?:<[^>]+>)?\s*\(')


def inventory(root,files):
    texts={}; anchors=[]; gaps=[]; channels=collections.defaultdict(list); symbols=[]
    for path,lang in files:
        if lang not in PATTERNS: continue
        try:
            p=e.safe(root,path)
            if p.stat().st_size>2_000_000: raise ValueError('Boundary text size limit')
            text=p.read_text(encoding='utf-8'); code=native.masked(text); texts[path]=text
        except (OSError,ValueError,UnicodeError) as exc:
            gaps.append({'path':path,'reason':str(exc)[:250]}); continue
        # Broad literal/macro signals, explicitly not a call graph.
        for m in re.finditer(PATTERNS[lang],code):
            anchors.append({'path':path,'line':native.line(code,m.start()),'language':lang,'marker':m.group().strip(),'status':'REVIEW_REQUIRED'})
        if lang in {'dart','java','kotlin'}:
            for m in CHANNEL.finditer(code):
                tail=text[m.end():]
                literal=re.match(r'\s*[\'\"]([^\'\"\n$]+)[\'\"]' if lang=='dart' else r'\s*[\w.]+\s*,\s*[\'\"]([^\'\"\n$]+)[\'\"]',tail)
                entry={'path':path,'line':native.line(code,m.start()),'language':lang,'kind':m.group(1),'status':'LITERAL_CANDIDATE' if literal else 'UNRESOLVED_DYNAMIC_NAME'}
                if literal: channels[(m.group(1),literal.group(1))].append(entry)
                else: anchors.append(entry)
        if lang in {'java','kotlin'}:
            # Only a single explicit simple class owner. Nested/multiple owners stay unresolved.
            owners=list(re.finditer(r'\b(?:class|object|interface|enum)\s+(\w+)',code))
            if len(owners)!=1: continue
            pattern=r'\bexternal\s+fun\s+(\w+)\s*\(' if lang=='kotlin' else r'\bnative\s+[\w.\[\]<>?, ]+?\s+(\w+)\s*\('
            for m in re.finditer(pattern,code):
                if m.start()>owners[0].end(): symbols.append({'file':path,'line':native.line(code,m.start()),'owner':owners[0].group(1),'name':m.group(1)})
    pairs=[{'kind':k[0],'name':k[1],'locations':rows,'status':'CROSS_LANGUAGE_LITERAL_CANDIDATE' if len({x['language'] for x in rows})>1 else 'UNPAIRED_LITERAL'} for k,rows in sorted(channels.items())]
    return {'anchors':anchors,'native_bindings':native.inventory(texts,symbols),'channels':pairs,'gaps':gaps,'note':'Source anchors only. Match signatures, JNI overloads, owners, ABI, registration, channel method names, payloads, loading and call reachability independently. No inference from names alone.'}
