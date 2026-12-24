"""Conventional task titles, required descriptions, and delivery validation."""
import re
from . import engine as e

CONVENTIONAL = re.compile(r"(?:feat|fix|refactor|perf|docs|test|build|ci|chore|style|revert)(?:\([^()\r\n]+\))?!?: \S.*")
TASK = r"(?:M\d{3,}-T\d{3,}|TOR\d{3,})"

def title(t, i):
    raw=t.get('delivery_subject',t['title']).strip()
    e.require('\n' not in raw and '\r' not in raw, 'Task title must be a single line')
    raw=re.sub(r'^'+TASK+r':\s*', '', raw)
    raw=re.sub(r'\s*\('+TASK+r'\)$', '', raw)
    if 'delivery_subject' in t: e.require(CONVENTIONAL.fullmatch(raw),'Delivery subject must be a Conventional Commit subject')
    elif not CONVENTIONAL.fullmatch(raw): raw='chore: '+raw
    return raw+' ('+i+')'

def task_id(message):
    first=message.splitlines()[0] if message.splitlines() else ''
    match=re.search(r' \(('+TASK+r')\)$', first)
    return match.group(1) if match else None

def description(value):
    e.require(isinstance(value,str), 'Commit description required; use --description-file or --description')
    value=value.strip()
    lines=[s.strip() for s in value.splitlines() if s.strip()]
    e.require(len(lines)>=2 and all(len(s.lstrip('-* ').strip())>=8 for s in lines), 'Commit description must contain at least two substantive lines: actual changes and verification')
    e.require(not any(re.match(r'(?i)^(Workflow-Diff|Co-authored-by|Signed-off-by):',s) for s in lines), 'Commit trailers must not be injected through the description')
    e.require('\x00' not in value and '\r' not in value, 'Invalid commit description')
    return value

def build(t,i,snap,body,coauthor=None):
    body=description(body)
    trailers=['Workflow-Diff: '+snap['hash']]
    if coauthor:
        e.require(isinstance(coauthor,str) and re.fullmatch(r'[^<>\r\n]+ <[^<>\s@]+@[^<>\s@]+>',coauthor),'Co-author must be Name <email> and accurately attributed')
        trailers.append('Co-authored-by: '+coauthor)
    return title(t,i)+'\n\n'+body+'\n\n'+'\n'.join(trailers)

def validate(message,t,i,snap):
    e.require(message.strip()==t.get('commit_message'),'Commit message differs from the recorded delivery message')
    e.require(message.splitlines()[0]==title(t,i) and task_id(message)==i,'Task ID must be at the end of the conventional commit title')
    parts=message.strip().split('\n\n')
    e.require(len(parts)>=3,'Commit title, description and trailers required')
    trailers=parts[-1].splitlines()
    e.require(trailers[0]=='Workflow-Diff: '+snap['hash'] and len(trailers)<=2,'Missing or invalid diff binding')
    author=None
    if len(trailers)==2:
        e.require(trailers[1].startswith('Co-authored-by: '),'Invalid commit trailer')
        author=trailers[1].removeprefix('Co-authored-by: ')
    e.require(build(t,i,snap,'\n\n'.join(parts[1:-1]),author)==message.strip(),'Invalid commit message')
