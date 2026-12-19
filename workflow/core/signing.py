"""Offline Ed25519 signatures; private keys are held by distinct trusted principals.
The installation commit pins public keys. Neither key is generated or read here.
"""
import base64, json, subprocess, tempfile, shutil
from pathlib import Path
from . import engine as e
from .evidence import digest
KEY='workflow/records/reviewer.pub'
OWNER_KEY='workflow/records/owner.pub'
KEYS=(KEY,OWNER_KEY)


def public_key(raw):
    e.require(shutil.which('openssl'),'OpenSSL 3 required for Ed25519 signature verification')
    result=subprocess.run(['openssl','pkey','-pubin','-outform','DER'],input=raw,capture_output=True,timeout=15)
    der=result.stdout
    e.require(result.returncode==0 and len(der)==44 and der[:12]==bytes.fromhex('302a300506032b6570032100'),'Use an Ed25519 public PEM key')
    return ('-----BEGIN PUBLIC KEY-----\n'+base64.b64encode(der).decode('ascii')+'\n-----END PUBLIC KEY-----\n')


def configure(root, reviewer=None, owner=None):
    e.require(shutil.which('openssl'),'OpenSSL 3 required for signature verification')
    values={}
    for name, filename in ((KEY,reviewer),(OWNER_KEY,owner)):
        path=e.safe(root,name)
        prior=e.git(root,'show','HEAD:'+name,check=False)
        raw=Path(filename).read_bytes() if filename else path.read_bytes() if path.is_file() else prior
        e.require(raw,'Fresh setup requires --reviewer-key and --owner-key (public keys only)')
        value=public_key(raw)
        e.require(not path.exists() or public_key(path.read_bytes())==value,'Configured key cannot be replaced: '+name)
        e.require(not prior or public_key(prior)==value,'Installed key cannot be replaced: '+name)
        values[name]=value
    e.require(values[KEY]!=values[OWNER_KEY],'Reviewer and owner must have different keys')
    for name,value in values.items(): e.safe(root,name).write_text(value,encoding='ascii')


def pinned(root,rev='HEAD',owner=False):
    name=OWNER_KEY if owner else KEY
    raw=e.git(root,'show',rev+':'+name,check=False)
    e.require(raw,'Missing trusted public key in installation commit: '+name)
    return public_key(raw)


def status(root):
    try:
        values=[public_key(e.safe(root,p).read_bytes()) for p in KEYS]
        ready=bool(shutil.which('openssl')) and values[0]!=values[1]
        for p,value in zip(KEYS,values):
            old=e.git(root,'show','HEAD:'+p,check=False)
            ready=ready and (not old or public_key(old)==value)
        return 'READY' if ready else 'INVALID'
    except (ValueError,OSError,TypeError): return 'MISSING_OR_INVALID'


def contract(t):
    return digest({'ticket_contract':e.ticket_contract(t),**{k:t.get(k) for k in ('id','type','implementer','mission','phase','ticket','resolves','created')}})


def request(t,i,snap):
    return {'task':i,'base':snap['base'],'diff_hash':snap['hash'],'contract':contract(t),'verification_hash':(t.get('verification') or {}).get('record_hash'),'graph_hash':digest(t.get('graph')),'round':len(t['reviews'])+1}


def verify(key,raw,signature,owner=False):
    e.require(shutil.which('openssl'),'OpenSSL 3 required for signature verification')
    e.require(isinstance(signature,str) and len(signature)<=128,'Invalid signature')
    sig=base64.b64decode(signature,validate=True); e.require(len(sig)==64,'Invalid Ed25519 signature length')
    principal='owner' if owner else 'reviewer'
    with tempfile.TemporaryDirectory() as folder:
        d=Path(folder); (d/'public.pem').write_text(key,encoding='ascii'); (d/'signature').write_bytes(sig); (d/'payload').write_bytes(raw)
        result=subprocess.run(['openssl','pkeyutl','-verify','-pubin','-inkey',str(d/'public.pem'),'-rawin','-in',str(d/'payload'),'-sigfile',str(d/'signature')],capture_output=True,timeout=15)
        e.require(result.returncode==0,'Invalid '+principal+' signature')


def raw_bytes(r):
    return json.dumps(r,sort_keys=True,ensure_ascii=False,separators=(',',':')).encode('utf-8')


GENERATED={'signed_review','review_artifact','deep_evidence','verification_hash','diff','at','findings_ids'}


def check_record(key,t,i,snap,r):
    signed=r.get('signed_review') or {}
    raw=base64.b64decode(signed.get('raw',''),validate=True)
    data=json.loads(raw)
    expected=request(t,i,snap); expected['round']=len(t['reviews'])
    e.require(isinstance(data,dict) and data.get('request')==expected,'Signed review request stale or mismatched')
    e.require(data=={k:v for k,v in r.items() if k not in GENERATED},'Signed review content modified')
    import hashlib
    e.require(hashlib.sha256(raw).hexdigest()==(r.get('review_artifact') or {}).get('sha256'),'Review signature and artifact differ')
    verify(key,raw,signed.get('signature'))
    if t.get('sensitive') and r.get('result')=='PASS':
        e.require(data.get('deep_report_sha256')==(r.get('deep_evidence') or {}).get('report_sha256'),'Deep review evidence not signed')
    return True


def local_check(root,t,snap):
    try:
        r=t['reviews'][-1]; i=r['request']['task']
        # Task ID is also checked by local_approval and history validation.
        return check_record(pinned(root),t,i,snap,r)
    except (ValueError,KeyError,TypeError,OSError,IndexError,subprocess.SubprocessError): return False


def read_signature(root,filename):
    p=Path(filename); p=p if p.is_absolute() else root/p
    e.require(p.is_file() and p.stat().st_size==64,'Invalid detached Ed25519 signature file')
    return base64.b64encode(p.read_bytes()).decode('ascii')


def import_review(root,i,t,snap,record,signature):
    from .evidence import preserve_review, file_hash
    p=Path(record); p=p if p.is_absolute() else root/p
    e.require(p.is_file() and p.stat().st_size<=8_000_000,'Invalid review record')
    raw=p.read_bytes(); data=json.loads(raw); e.require(isinstance(data,dict),'Review must be object')
    e.require(data.get('request')==request(t,i,snap),'Review request stale or mismatched')
    e.require(not set(data)&GENERATED,'Reserved review fields')
    sig=read_signature(root,signature); verify(pinned(root),raw,sig)
    if t.get('sensitive') and data.get('result')=='PASS':
        e.require(data.get('deep_report_sha256')==file_hash(e.safe(root,data.get('deep_report',''))),'Deep report missing or signature does not bind its contents')
    r=preserve_review(root,i,record)
    import hashlib
    e.require(r['review_artifact']['sha256']==hashlib.sha256(raw).hexdigest(),'Review changed during import')
    r['signed_review']={'raw':base64.b64encode(raw).decode('ascii'),'signature':sig}; return r


def owner_request(t,i,snap,action,reason,report=None):
    payload={'action':action,'task':i,'base':snap['base'],'diff_hash':snap['hash'],'contract':contract(t),'reason':reason}
    if action=='guard': payload['report']=report
    else: payload['verification_hash']=(t.get('verification') or {}).get('record_hash'); payload['reviews_hash']=digest(t.get('reviews',[]))
    return payload


def owner_authorize(root,t,i,snap,action,reason,signature=None,report=None):
    e.require(reason.strip(),'Owner authorization reason required')
    payload=owner_request(t,i,snap,action,reason,report)
    if not signature:
        rel=f'.work/authorization/{i}-{action}.json'; p=e.safe(root,rel); p.parent.mkdir(parents=True,exist_ok=True); p.write_bytes(raw_bytes(payload))
        return {'status':'SIGNATURE_REQUIRED','request':rel,'signature_algorithm':'Ed25519','payload':payload,'note':'Owner signs on a trusted system; do not expose the private key to an agent.'}
    sig=read_signature(root,signature); verify(pinned(root,owner=True),raw_bytes(payload),sig,owner=True)
    return {'reason':reason,'authorization':'owner Ed25519 signature','payload':payload,'signature':sig,'at':e.now()}


def owner_check(key,t,i,snap,record,action,report=None):
    e.require(record.get('authorization')=='owner Ed25519 signature','Missing owner signature')
    payload=owner_request(t,i,snap,action,record.get('reason',''),report)
    e.require(payload['reason'].strip() and record.get('payload')==payload,'Owner authorization stale or mismatched')
    verify(key,raw_bytes(payload),record.get('signature'),owner=True); return True


def task_id(root,t):
    e.require(isinstance(t.get('id'),str),'Missing task identity'); return t['id']
