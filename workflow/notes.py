"""Lightweight project memory: plain Markdown, never a gate.

Memory keeps only what saves future work: decisions with their reason, problems that recur and
lessons learned. It is not a log of conversations or a copy of task records.
"""
from __future__ import annotations
import re
import registry

MEMORY = '.specify/memory/project-memory.md'
KINDS = {'decision': 'Decisions', 'problem': 'Recurring problems', 'lesson': 'Lessons learned'}
MAX_ENTRIES = 120
MEMORY_HEADER = ('# Project memory\n\nShort, durable notes: decisions (with the reason), problems that recur and lessons '
                 'learned. Add with `python3 workflow/work.py memory add`. Do not paste conversations or task records.\n')


def normalize(text):
    return re.sub(r'\W+', ' ', text).strip().casefold()


def parse_memory(text):
    """{kind: [line, ...]} in file order."""
    sections = {kind: [] for kind in KINDS}
    current = None
    for line in text.splitlines():
        heading = next((kind for kind, name in KINDS.items() if line == f'## {name}'), None)
        if heading:
            current = heading
        elif current and line.startswith('- '):
            sections[current].append(line)
    return sections


def render_memory(sections):
    parts = [MEMORY_HEADER]
    for kind, name in KINDS.items():
        parts.append(f'\n## {name}\n\n' + ''.join(line + '\n' for line in sections[kind]))
    return ''.join(parts)


def memory_add(root, kind, text, task=None, today=None):
    if kind not in KINDS:
        raise ValueError(f'Memory kind must be one of {", ".join(KINDS)}')
    text = registry.title(text)
    if len(text) > 400:
        raise ValueError('Memory entries must stay short (400 characters); link to a document instead')
    if task and not (re.fullmatch(r'M\d{3,}', task) or registry.TASK_ID.fullmatch(task)):
        raise ValueError(f'Invalid mission/task ID: {task}')
    target = registry.safe(root, MEMORY)
    with registry.lock(root):
        sections = parse_memory(target.read_text(encoding='utf-8')) if target.exists() else {k: [] for k in KINDS}
        if any(normalize(text) == normalize(re.sub(r'^- \S+ (\[[^\]]+\] )?', '', line)) for lines in sections.values() for line in lines):
            return {'status': 'PASS', 'added': False, 'note': 'Already recorded'}
        if sum(map(len, sections.values())) >= MAX_ENTRIES:
            raise ValueError(f'Memory holds {MAX_ENTRIES} entries; merge or remove outdated ones first')
        stamp = today or registry.now()[:10]
        sections[kind].append(f'- {stamp} ' + (f'[{task}] ' if task else '') + text)
        registry.atomic(target, render_memory(sections))
        return {'status': 'PASS', 'added': True, 'kind': kind}


def memory_list(root, kind=None, grep=None):
    target = registry.safe(root, MEMORY)
    if not target.exists():
        return []
    sections = parse_memory(target.read_text(encoding='utf-8'))
    found = [(k, line) for k, lines in sections.items() if not kind or k == kind for line in lines]
    return [{'kind': k, 'entry': line[2:]} for k, line in found if not grep or grep.casefold() in line.casefold()]
