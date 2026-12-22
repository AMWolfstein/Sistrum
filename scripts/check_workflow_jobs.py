#!/usr/bin/env python3
"""Check release workflow dependencies and exact pinned content.

read_needs() accepts a deliberately narrow line-oriented subset used by
.github/workflows/release.yml. Indentation increases by exactly two spaces per
nesting level; lines end with LF or CRLF and the rest of the file is printable
ASCII and spaces only, so tabs, other control characters and non-ASCII text are
rejected everywhere, including comments and block scalars; mapping keys are
unique and may not be null, true or false in any case; scalar keys cannot have
children; step entries must be mappings; block-list sequences are allowed only
for needs (job ids), steps (mappings) and tags (strings). Full-line comments
outside block scalars are skipped before any indentation check. Block scalar
content starts at key indentation plus two and may be indented further; a
full-line comment with fewer leading spaces than that ends the block. Blank
lines before the first content line may not have more spaces than that content
indentation.

Scalar values are limited to a complete single- or double-quoted string (single
quotes may double, double quotes cannot use backslash escapes), an exact block
scalar indicator (|, |-, |+, >, >-, >+), or a plain value with an optional
trailing comment starting at a space and #. The plain core may not contain ': '
or ' #' or start with a YAML indicator character (except -, ? or : followed
immediately by a non-space character, as in --latest). Inline lists are
accepted only as needs values. Needs values are only bare job identifiers:
scalar, inline comma list, or block list; quoted or block needs values are
rejected.

The identifier "needs" (case-insensitive) is reserved text throughout the
workflow. It is matched as a whole identifier: letters, digits, _ and - extend
a name (so needs-build is another identifier), and a name after a dot is not
matched. The only exemption is the lowercase key of a parsed "needs:" mapping
entry inside a job when it is the first text on its line (not after "- ");
block scalar content is never a mapping entry. A line belongs to the latest job
header at or above it, except full-line comments indented less than four
spaces, which belong to no job. Outside a job every occurrence is an error.
Inside a job every occurrence is treated as a reference, including in comments,
quoted text and block scalar content, and must be exactly
needs.<job>.<name>(.<name>)* followed by end of line, a space, or one of
,)}]=!<>&|'"#;:. The <job> must exist and be listed in that job's needs. An
additional selector [ or * or . after the reference is rejected, also after
spaces; any other text may follow a space. Anything outside this subset is
rejected.

check_workflow() hashes the complete raw file against RELEASE_WORKFLOW_SHA256
with no normalization. Any deliberate edit of .github/workflows/release.yml
requires updating the pin below.
"""

import argparse
import hashlib
import re
import sys
from pathlib import Path
from typing import Dict, Optional, Sequence, Tuple, Union

RELEASE_WORKFLOW_SHA256 = (
    "574c5dcb5855b7bb034c77ecdbc275ae665b1d2aa02eec5e20b3ddd1c53846aa"
)
JOB_ID = re.compile(r"^[A-Za-z_][A-Za-z0-9_-]*$")
MAP_LINE = re.compile(r"^( *)([A-Za-z_][A-Za-z0-9_-]*):(.*)$")
KEY_PREFIX = re.compile(r"^([A-Za-z_][A-Za-z0-9_-]*):(?= |$)(.*)$")
BLOCK_HEADER = re.compile(
    r"^([ ]*)(?:- )?([A-Za-z_][A-Za-z0-9_-]*): ([|>][-+]?)$"
)
NEEDS_TOKEN = re.compile(r"(?i)(?<![A-Za-z0-9_.-])needs(?![A-Za-z0-9_-])")
UNSUPPORTED = re.compile(r"[^\n\r\x20-\x7e]|\r(?!\n)")
NEEDS_REF = re.compile(r"(?i)needs(?:\.[A-Za-z_][A-Za-z0-9_-]*){2,}")
DELIMITERS = frozenset(" ,)}]=!<>&|'\"#;:")
INDICATORS = frozenset(",[]{}#&*!|>'\"%@`")
PIN_MESSAGE = (
    "release.yml SHA-256 {actual} does not match the pinned {expected}; "
    "any deliberate edit of .github/workflows/release.yml requires "
    "updating the pin (RELEASE_WORKFLOW_SHA256) in scripts/check_workflow_jobs.py"
)


class WorkflowError(Exception):
    pass


class _Node:
    __slots__ = ("kind", "line", "value", "style", "entries", "items")

    def __init__(self, kind, line, value="", style="", entries=None, items=None):
        self.kind, self.line, self.value, self.style = kind, line, value, style
        self.entries, self.items = entries, items


def _fail(lineno, message):
    raise WorkflowError(f"line {lineno}: {message}")


def _indent(raw: str) -> int:
    return len(raw) - len(raw.lstrip(" "))


def _parse_quoted(text: str, lineno: int) -> Tuple[str, str]:
    quote, chars, index = text[0], [], 1
    while index < len(text):
        ch = text[index]
        if quote == "'" and ch == "'":
            if index + 1 < len(text) and text[index + 1] == "'":
                chars.append("'")
                index += 2
                continue
            return "".join(chars), text[index + 1 :]
        if quote == '"' and ch == "\\":
            _fail(lineno, "escape sequences in double-quoted scalars are not supported")
        if quote == '"' and ch == '"':
            return "".join(chars), text[index + 1 :]
        chars.append(ch)
        index += 1
    _fail(lineno, "unterminated quoted scalar")


def _classify(lines):
    items, blocks, index = [], {}, 0
    while index < len(lines):
        lineno, raw = lines[index]
        match = BLOCK_HEADER.fullmatch(raw)
        if not match:
            items.append((lineno, raw))
            index += 1
            continue
        key_indent = match.start(2)
        base, payload, started, index = key_indent + 2, [], False, index + 1
        while index < len(lines):
            lno, content = lines[index]
            if not content.strip():
                if started:
                    payload.append("")
                elif len(content) > base:
                    _fail(lno, f"leading blank line exceeds block indent {base}")
                index += 1
                continue
            ind = _indent(content)
            if started and ind < base and content[ind:].startswith("#"):
                break
            if ind <= key_indent:
                break
            if not started:
                if ind != base:
                    _fail(lno, f"block scalar content must start at indent {base}")
                started = True
            elif ind < base:
                _fail(lno, f"block scalar content must stay at or beyond indent {base}")
            payload.append(content)
            index += 1
        if not started:
            _fail(lineno, "block scalar has no content")
        blocks[lineno] = "\n".join(payload)
        items.append((lineno, raw))
    return items, blocks


class _Parser:
    def __init__(self, lines, blocks):
        self.lines, self.blocks, self.index = lines, blocks, 0
        self.needs_keys = set()

    def _scalar(self, text, lineno, key):
        if not text or text[0] == "#":
            return "empty", "", ""
        first = text[0]
        if first in "'\"":
            value, tail = _parse_quoted(text, lineno)
            if tail:
                _fail(lineno, "text after quoted scalar")
            return "scalar", value, "quoted"
        if first in "|>":
            if not re.fullmatch(r"[|>][-+]?", text) or lineno not in self.blocks:
                _fail(lineno, "unsupported block scalar header")
            return "scalar", "", "block"
        match = re.search(r" #", text)
        core = text[: match.start()].rstrip() if match else text.rstrip()
        if not core:
            return "empty", "", ""
        if core[0] == "[":
            if key != "needs":
                _fail(lineno, "unsupported leading indicator '['")
            return "scalar", core, "inline"
        if core[0] in INDICATORS:
            _fail(lineno, f"unsupported leading indicator {core[0]!r}")
        if core[0] in "-?:" and (len(core) == 1 or core[1].isspace()):
            _fail(lineno, f"unsupported leading indicator {core[0]!r}")
        if re.search(r":(?: |$)", core):
            _fail(lineno, "plain scalar cannot contain ': ' or end with ':'")
        if " #" in core:
            _fail(lineno, "plain scalar cannot contain ' #'")
        return "scalar", core, "plain"

    def _parse_entry(self, entries, key, rest, lineno, key_indent):
        if rest and not rest.startswith(" "):
            _fail(lineno, f"mapping key '{key}' requires a ': ' separator")
        if key.lower() in ("null", "true", "false"):
            _fail(lineno, f"mapping key '{key}' is a reserved YAML word")
        if key in entries:
            _fail(lineno, f"duplicate key '{key}'")
        if key == "needs":
            self.needs_keys.add(lineno)
        kind, value, style = self._scalar(
            rest[1:].strip() if rest else "", lineno, key
        )
        if kind == "scalar":
            entries[key] = _Node("scalar", lineno, value=value, style=style)
            return
        index = self.index
        while index < len(self.lines):
            lno, raw = self.lines[index]
            if not raw.strip():
                index += 1
                continue
            if raw.lstrip().startswith("#"):
                index += 1
                continue
            ind = _indent(raw)
            if ind != key_indent + 2:
                if ind > key_indent + 2:
                    _fail(lno, "unexpected indentation")
                _fail(lineno, f"field '{key}' has no nested content")
            break
        if index >= len(self.lines):
            _fail(lineno, f"field '{key}' has no nested content")
        lno, raw = self.lines[index]
        if raw.startswith(" " * (key_indent + 2) + "- "):
            if key not in ("needs", "steps", "tags"):
                _fail(lno, f"unsupported sequence under '{key}'")
            items = self._parse_seq(
                key_indent + 2, "map" if key == "steps" else "scalar", key
            )
            if not items:
                _fail(lineno, f"field '{key}' has no nested content")
            entries[key] = _Node("seq", lineno, items=items)
        else:
            if key in ("needs", "steps", "tags"):
                _fail(lno, f"'{key}' requires a sequence")
            child = self._parse_map(key_indent + 2)
            if not child:
                _fail(lineno, f"field '{key}' has no nested content")
            entries[key] = _Node("map", lineno, entries=child)

    def _parse_map(self, indent, entries=None):
        entries = {} if entries is None else entries
        while self.index < len(self.lines):
            lineno, raw = self.lines[self.index]
            if not raw.strip():
                self.index += 1
                continue
            if raw.lstrip().startswith("#"):
                self.index += 1
                continue
            ind = _indent(raw)
            if ind < indent:
                break
            if ind > indent:
                _fail(lineno, "unexpected indentation")
            match = MAP_LINE.fullmatch(raw)
            if not match:
                _fail(lineno, f"malformed mapping line {raw.strip()!r}")
            self.index += 1
            self._parse_entry(entries, match.group(2), match.group(3), lineno, indent)
        return entries

    def _parse_seq(self, indent, item_kind, parent_key):
        items, prefix = [], " " * indent + "- "
        while self.index < len(self.lines):
            lineno, raw = self.lines[self.index]
            if not raw.strip():
                self.index += 1
                continue
            if raw.lstrip().startswith("#"):
                self.index += 1
                continue
            ind = _indent(raw)
            if ind < indent:
                break
            if ind > indent:
                _fail(lineno, "unexpected indentation")
            if not raw.startswith(prefix):
                _fail(lineno, "malformed sequence item")
            content = raw[indent + 2 :]
            if content.startswith(" "):
                _fail(lineno, "malformed sequence item")
            match = KEY_PREFIX.fullmatch(content)
            if match:
                if item_kind != "map":
                    _fail(lineno, "sequence item must be a scalar")
                self.index += 1
                entries = {}
                self._parse_entry(
                    entries, match.group(1), match.group(2), lineno, indent + 2
                )
                entries = self._parse_map(indent + 2, entries)
                items.append(_Node("map", lineno, entries=entries))
            else:
                if item_kind != "scalar":
                    _fail(lineno, "step entries must be mappings")
                kind, value, style = self._scalar(
                    content.strip(), lineno, parent_key
                )
                if kind != "scalar":
                    _fail(lineno, "malformed sequence scalar")
                self.index += 1
                items.append(
                    _Node("scalar", lineno, value=value, style=style)
                )
        return items


def _read_needs(name, entries):
    node = entries.get("needs")
    if node is None:
        return ()
    lineno = node.line
    if node.kind == "seq":
        values = []
        for item in node.items:
            if item.kind != "scalar" or item.style != "plain" or not JOB_ID.fullmatch(item.value):
                _fail(item.line, f"needs values must be bare identifiers in '{name}'")
            values.append(item.value)
    elif node.kind == "scalar":
        if node.style == "plain":
            if not JOB_ID.fullmatch(node.value):
                _fail(lineno, f"malformed needs scalar {node.value!r}")
            values = [node.value]
        elif node.style == "inline":
            value = node.value
            if not value.endswith("]"):
                _fail(lineno, "unclosed or multi-line needs list")
            inner = value[1:-1].strip()
            if not inner:
                _fail(lineno, "needs list is empty")
            if any(char in inner for char in "[]{}"):
                _fail(lineno, "nested flow collections unsupported for needs")
            values = [part.strip() for part in inner.split(",")]
            for item in values:
                if not JOB_ID.fullmatch(item):
                    _fail(lineno, f"malformed needs item {item!r}")
        else:
            _fail(lineno, f"needs values must be bare identifiers in '{name}'")
    else:
        _fail(lineno, f"unsupported needs value in '{name}'")
    if not values:
        _fail(lineno, "needs list is empty")
    if len(set(values)) != len(values):
        raise WorkflowError(f"job '{name}' lists a need more than once")
    return tuple(values)


def _check_reference(text, lineno, job, jobs, needs, is_key):
    leading = _indent(text)
    for match in NEEDS_TOKEN.finditer(text):
        if is_key and match.start() == leading:
            continue
        ref = NEEDS_REF.match(text, match.start())
        if not ref:
            _fail(
                lineno,
                f"job '{job}': unsupported needs reference; expected needs.<job>.<name>",
            )
        end = ref.end()
        if end < len(text) and text[end] not in DELIMITERS:
            if text[end] in "[*":
                _fail(lineno, f"job '{job}': unsupported needs selector")
            _fail(
                lineno,
                f"job '{job}': unsupported needs reference; expected needs.<job>.<name>",
            )
        following = end
        while following < len(text) and text[following] == " ":
            following += 1
        if following < len(text):
            char = text[following]
            if char in ".[*":
                _fail(lineno, f"job '{job}': unsupported needs selector")
        referenced = ref.group(0).split(".")[1]
        if referenced not in jobs:
            raise WorkflowError(
                f"line {lineno}: job '{job}' references unknown job "
                f"'{referenced}' in needs reference"
            )
        if referenced not in needs:
            raise WorkflowError(
                f"line {lineno}: job '{job}' references needs.{referenced} "
                "but does not list it in needs"
            )


def _check_cycles(jobs):
    state = {}

    def visit(name, path):
        state[name] = 1
        for need in jobs[name]:
            if state.get(need) == 1:
                raise WorkflowError(
                    "dependency cycle: "
                    + " -> ".join(path[path.index(need) :] + [need])
                )
            if state.get(need, 0) == 0:
                visit(need, path + [need])
        state[name] = 2

    for name in jobs:
        if state.get(name, 0) == 0:
            visit(name, [name])


def read_needs(text: str) -> Dict[str, Tuple[str, ...]]:
    """Read and validate jobs and needs from supported workflow text."""
    found = UNSUPPORTED.search(text)
    if found:
        _fail(
            text.count("\n", 0, found.start()) + 1,
            "unsupported control character, tab or non-ASCII character",
        )
    lines = list(enumerate(text.splitlines(), 1))
    structural, blocks = _classify(lines)
    parser = _Parser(structural, blocks)
    root = parser._parse_map(0)
    if "jobs" not in root:
        raise WorkflowError("expected a top-level jobs mapping")
    if list(root)[-1] != "jobs":
        _fail(root[list(root)[-1]].line, "unexpected top-level content after jobs")
    jobs_node = root["jobs"]
    if jobs_node.kind != "map" or not jobs_node.entries:
        raise WorkflowError("jobs mapping has no jobs")
    jobs = {}
    for name, node in jobs_node.entries.items():
        if node.kind != "map":
            _fail(node.line, f"job '{name}' must be a mapping")
        if "steps" in node.entries and node.entries["steps"].kind != "seq":
            _fail(node.entries["steps"].line, f"job '{name}' steps must be a sequence")
        jobs[name] = _read_needs(name, node.entries)
    for name, needs in jobs.items():
        for need in needs:
            if need not in jobs:
                raise WorkflowError(f"job '{name}' needs unknown job '{need}'")
    headers = {node.line: name for name, node in jobs_node.entries.items()}
    current = None
    for lineno, raw in lines:
        current = headers.get(lineno, current)
        indent = _indent(raw)
        if current is None or (raw[indent:].startswith("#") and indent < 4):
            if NEEDS_TOKEN.search(raw):
                _fail(lineno, "needs reference outside any job")
            continue
        _check_reference(
            raw, lineno, current, jobs, jobs[current], lineno in parser.needs_keys
        )
    _check_cycles(jobs)
    return jobs


def check_workflow(data: Union[bytes, str]) -> Dict[str, Tuple[str, ...]]:
    """Verify the exact pinned bytes, then validate jobs and needs."""
    raw = data.encode("utf-8") if isinstance(data, str) else bytes(data)
    actual = hashlib.sha256(raw).hexdigest()
    if actual != RELEASE_WORKFLOW_SHA256:
        raise WorkflowError(
            PIN_MESSAGE.format(actual=actual, expected=RELEASE_WORKFLOW_SHA256)
        )
    return read_needs(raw.decode("utf-8"))


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workflow", type=Path, help="GitHub Actions workflow file")
    args = parser.parse_args(argv)
    try:
        needs = check_workflow(args.workflow.read_bytes())
    except (OSError, WorkflowError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(f"Workflow jobs OK: {', '.join(needs)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
