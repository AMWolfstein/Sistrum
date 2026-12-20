"""Local review and owner attestations. Identity is an OpenBot policy, not authentication."""
import base64, hashlib, json
from pathlib import Path
from . import engine as e
from .evidence import digest

def contract(t):
    data={'ticket_contract':e.ticket_contract(t),**{k:t.get(k) for k in ('id','type','implementer','mission','phase','ticket','resolves','created')}}
    return digest(data)


def request(t,i,snap):
    return {'task':i,'base':snap['base'],'diff_hash':snap['hash'],'contract':contract(t),'verification_hash':(t.get('verification') or {}).get('record_hash'),'graph_hash':digest(t.get('graph')),'round':len(t['reviews'])+1}


GENERATED={'review_payload','signed_review','review_artifact','deep_evidence','verification_hash','diff','at','findings_ids'}

def check_record(t,i,snap,r):
    raw=base64.b64decode(r.get('review_payload',''),validate=True)
    data=json.loads(raw)
    expected=request(t,i,snap); expected['round']=len(t['reviews'])
    e.require(isinstance(data,dict) and data.get('request')==expected,'Review request stale or mismatched')
    e.require(data=={k:v for k,v in r.items() if k not in GENERATED},'Review content differs from imported artifact')
    e.require(hashlib.sha256(raw).hexdigest()==(r.get('review_artifact') or {}).get('sha256'),'Review artifact hash mismatch')
    if t.get('sensitive') and r.get('result')=='PASS':
        e.require(data.get('deep_report_sha256')==(r.get('deep_evidence') or {}).get('report_sha256'),'Deep report hash mismatch')
    return True

def local_check(root,t,snap):
    try: return check_record(t,t['id'],snap,t['reviews'][-1])
    except (ValueError,KeyError,TypeError,OSError,IndexError): return False

def import_review(root,i,t,snap,record):
    from .evidence import preserve_review, file_hash
    p=Path(record); p=p if p.is_absolute() else root/p
    e.require(p.is_file() and p.stat().st_size<=8_000_000,'Invalid review record')
    raw=p.read_bytes(); data=json.loads(raw); e.require(isinstance(data,dict),'Review must be object')
    e.require(data.get('request')==request(t,i,snap),'Review request stale or mismatched')
    e.require(not set(data)&GENERATED,'Reserved review fields')
    if t.get('sensitive') and data.get('result')=='PASS':
        e.require(data.get('deep_report_sha256')==file_hash(e.safe(root,data.get('deep_report',''))),'Deep report hash mismatch')
    r=preserve_review(root,i,record)
    e.require(r['review_artifact']['sha256']==hashlib.sha256(raw).hexdigest(),'Review changed during import')
    r['review_payload']=base64.b64encode(raw).decode('ascii'); return r

def owner_request(t,i,snap,action,reason,report=None):
    payload={'action':action,'task':i,'base':snap['base'],'diff_hash':snap['hash'],'contract':contract(t),'reason':reason}
    if action=='guard': payload['report']=report
    else: payload['verification_hash']=(t.get('verification') or {}).get('record_hash'); payload['reviews_hash']=digest(t.get('reviews',[]))
    return payload


def owner_authorize(root,t,i,snap,action,reason,approved=False,report=None):
    e.require(approved is True,'Explicit owner instruction required; use --owner-approved only after receiving it')
    e.require(reason.strip(),'Owner authorization reason required')
    return {'reason':reason,'authorization':'owner explicit approval','payload':owner_request(t,i,snap,action,reason,report),'at':e.now()}

def owner_check(t,i,snap,record,action,report=None):
    e.require(record.get('authorization')=='owner explicit approval','Missing explicit owner approval')
    payload=owner_request(t,i,snap,action,record.get('reason',''),report)
    e.require(payload['reason'].strip() and record.get('payload')==payload,'Owner authorization stale or mismatched')
    return True

def task_id(root,t):
    e.require(isinstance(t.get('id'),str),'Missing task identity'); return t['id']
