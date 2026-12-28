// Optional installed TypeScript compiler parser. No emit, module resolution,
// plugins, config loading, project imports, or execution of inspected source.
const fs = require('fs');
const crypto = require('crypto');
const ts = require(process.argv[2]); // explicit locally installed tsc module path
const items = JSON.parse(fs.readFileSync(0, 'utf8'));
const results = [];
for (const item of items) {
  const row = {path:item.path, grammar:item.path.split('.').pop(), provider:'installed-typescript'};
  try {
    const text = fs.readFileSync(item.absolute, 'utf8');
    const source = ts.createSourceFile(item.path,text,ts.ScriptTarget.Latest,true);
    if (source.parseDiagnostics.length) {
      results.push({...row,status:'PARSE_GAP',reason:'TypeScript parser reported syntax errors'}); continue;
    }
    // The checker is restricted to this in-memory source; no library or module imports.
    const options = {noResolve:true,noLib:true,allowJs:true};
    const host = {getSourceFile:n=>n===item.path?source:undefined,getDefaultLibFileName:()=>'',writeFile:()=>{},getCurrentDirectory:()=>'',getDirectories:()=>[],fileExists:n=>n===item.path,readFile:n=>n===item.path?text:undefined,getCanonicalFileName:n=>n,useCaseSensitiveFileNames:()=>true,getNewLine:()=> '\n'};
    const checker = ts.createProgram([item.path],options,host).getTypeChecker();
    const functions = [];
    function visit(n) {
      if (ts.isFunctionLike(n) && n.body) functions.push(n);
      ts.forEachChild(n,visit);
    }
    visit(source);
    const bodies = [];
    for (const fn of functions) {
      const bindings = new Map(); let count=0, nested=false;
      function bind(n) {
        if (n!==fn && ts.isFunctionLike(n)) { nested=true; return; }
        if ((ts.isVariableDeclaration(n)||ts.isParameter(n)) && ts.isIdentifier(n.name)) {
          const sym=checker.getSymbolAtLocation(n.name);
          if(sym && !bindings.has(sym)) bindings.set(sym,`local:${bindings.size}`);
        }
        ts.forEachChild(n,bind);
      }
      bind(fn); if(nested) continue;
      function normalize(n) {
        count++;
        if (ts.isIdentifier(n)) {
          const sym=checker.getSymbolAtLocation(n);
          return [n.kind,bindings.get(sym)??n.text];
        }
        // Literals retain raw spelling, including templates/regular expressions.
        const children=n.getChildren(source).filter(c=>c.kind!==ts.SyntaxKind.EndOfFileToken);
        return children.length?[n.kind,children.map(normalize)]:[n.kind,n.getText(source)];
      }
      const structure=normalize(fn.body); if(count<12) continue;
      const start=source.getLineAndCharacterOfPosition(fn.getStart(source)).line+1;
      const end=source.getLineAndCharacterOfPosition(Math.max(fn.getStart(source),fn.end-1)).line+1;
      bodies.push({signature:crypto.createHash('sha256').update(JSON.stringify(structure)).digest('hex'),line:start,end_line:end,symbol:fn.name?fn.name.getText(source).slice(0,200):'anonymous'});
    }
    results.push({...row,status:'PARSED',bodies});
  } catch(err) { results.push({...row,status:'UNAVAILABLE',reason:String(err).slice(0,250)}); }
}
console.log(JSON.stringify(results));
