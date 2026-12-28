"""Offline structural clone signals from the *existing* cached CGC grammars.
Invoked in CGC's interpreter. Never downloads grammars, imports project modules,
or executes project code. Bodies with parse errors or unknown shapes are skipped.
"""
import hashlib
import json
import sys
from pathlib import Path

GRAMMARS = {'.dart':'dart','.kt':'kotlin','.kts':'kotlin','.java':'java','.rs':'rust',
            '.c':'c','.h':'c','.cpp':'cpp','.cc':'cpp','.cxx':'cpp','.hpp':'cpp',
            '.js':'javascript','.jsx':'javascript','.ts':'typescript','.tsx':'tsx',
            '.go':'go','.swift':'swift','.cs':'csharp','.rb':'ruby','.php':'php','.lua':'lua'}
FUNCTIONS = {'function_definition','function_declaration','function_item','method_declaration',
             'method_definition','constructor_declaration','local_function_statement','function_expression',
             'function_literal','method','singleton_method','function_signature','method_signature'}
BINDINGS = {'parameter','formal_parameter','required_parameter','optional_parameter','simple_parameter',
            'parameter_declaration','variable_declarator','let_declaration','local_variable_declaration',
            'init_declarator','identifier_pattern','variable_declaration','initialized_variable_definition','initialized_identifier','formal_parameter_declaration'}
COMMENTS = {'comment','line_comment','block_comment','documentation_comment','doc_comment'}
IDENTIFIERS = {'identifier','simple_identifier'}
LITERALS = {'string_literal','raw_string_literal','string','string_content','char_literal','character_literal',
            'interpreted_string_literal','template_string','number_literal','integer_literal','float_literal'}


def walk(node):
    yield node
    for child in node.children:
        yield from walk(child)


def field(node, *names):
    for name in names:
        result = node.child_by_field_name(name)
        if result is not None:
            return result
    return None


def bodies(tree, source):
    """Match structural syntax, not semantics. Rename only syntactically identified
    parameter/local names; preserve literals, operators, members and call names.
    Unknown grammar shapes simply yield no candidate, never a clean bill of health.
    """
    def text(node): return source[node.start_byte:node.end_byte].decode('utf-8')
    for node in walk(tree.root_node):
        if node.type not in FUNCTIONS or node.has_error:
            continue
        body = field(node, 'body')
        if body is None:
            body = next((c for c in node.named_children if c.type in {'block','compound_statement','function_body','block_expression','statement_block'}), None)
        if body is None and node.type in {'function_signature','method_signature'}:
            # Dart grammar commonly exposes the signature and body as siblings.
            sibling=node.next_named_sibling
            while sibling is not None and sibling.type in COMMENTS: sibling=sibling.next_named_sibling
            if sibling is not None and sibling.type=='function_body': body=sibling
        if body is None or body.has_error:
            continue
        parts = list(walk(body))
        if len(parts) < 12 or any(c.type in FUNCTIONS for c in parts[1:]):
            continue
        names = {}
        binding_nodes=list(walk(node))
        if body.start_byte>=node.end_byte: binding_nodes.extend(parts)
        for child in binding_nodes:
            if child.type not in BINDINGS:
                continue
            name = field(child, 'name', 'pattern', 'declarator')
            if name is None: name=next((c for c in child.named_children if c.type in IDENTIFIERS),None)
            if name is not None and name.type in IDENTIFIERS:
                names.setdefault(text(name), f'local:{len(names)}')
        # Include the full tree shape and unnamed tokens (operators/punctuation).
        def normalize(n, parent=None):
            if n.type in COMMENTS or 'comment' in n.type: return None
            if n.type in LITERALS: return [n.type, text(n)]
            if not n.children:
                value = text(n)
                if n.type in IDENTIFIERS and value in names and parent is not None:
                    # A member or call name is conservatively kept even if shadowed.
                    if parent.type not in {'member_expression','field_expression','field_access','selector_expression','navigation_expression','call_expression','method_invocation','function_call_expression','scoped_identifier','qualified_identifier'}:
                        value = names[value]
                return [n.type,value]
            return [n.type,[v for c in n.children if (v:=normalize(c,n)) is not None]]
        value = normalize(body)
        signature = hashlib.sha256(json.dumps(value,ensure_ascii=True,separators=(',',':')).encode()).hexdigest()
        name = field(node,'name','declarator')
        if name is None: name=next((c for c in node.named_children if c.type in IDENTIFIERS),None)
        end=max(node.end_point,body.end_point)
        yield {'signature':signature,'line':node.start_point[0]+1,'end_line':max(node.start_point[0]+1,end[0]+(1 if end[1] else 0)), 'symbol':text(name)[:200] if name is not None else node.type}


def main():
    import tree_sitter_language_pack as pack
    cached=set(pack.downloaded_languages()); parsers={}; results=[]
    for item in json.load(sys.stdin):
        path=item['path']; grammar=GRAMMARS.get(Path(path).suffix.lower()); row={'path':path,'grammar':grammar,'provider':'cached-tree-sitter'}
        if grammar not in cached:
            results.append({**row,'status':'UNAVAILABLE','reason':'Grammar is not cached; setup/prefetch is explicit'}); continue
        try:
            if grammar not in parsers: parsers[grammar]=pack.get_parser(grammar)
            source=Path(item['absolute']).read_bytes(); tree=parsers[grammar].parse(source)
            if tree.root_node.has_error:
                results.append({**row,'status':'PARSE_GAP','reason':'Syntax tree contains error/missing nodes'}); continue
            results.append({**row,'status':'PARSED','bodies':list(bodies(tree,source))})
        except (OSError,ValueError,RuntimeError,RecursionError,UnicodeError) as exc:
            results.append({**row,'status':'UNAVAILABLE','reason':str(exc)[:250]})
    print(json.dumps(results))

if __name__=='__main__': main()
