  // ============================================================ JSON garantido nos modelos locais (4.12.0)
  // Um JSON Schema vira gramática GBNF: o modelo só consegue escrever texto que obedece ao esquema.

  var G_BASE = {
    ws: '| " " | "\\n" [ \\t]{0,20}',
    string: '"\\"" char* "\\"" ws',
    char: '[^"\\\\\\x7F\\x00-\\x1F] | [\\\\] (["\\\\bfnrt/] | "u" [0-9a-fA-F]{4})',
    number: '"-"? ("0" | [1-9] [0-9]{0,15}) ("." [0-9]{1,16})? ([eE] [-+]? [0-9]{1,3})? ws',
    integer: '"-"? ("0" | [1-9] [0-9]{0,15}) ws',
    boolean: '("true" | "false") ws',
    'null': '"null" ws',
    value: 'object | array | string | number | boolean | null',
    object: '"{" ws ( string ":" ws value ("," ws string ":" ws value)* )? "}" ws',
    array: '"[" ws ( value ("," ws value)* )? "]" ws'
  };
  var G_NEEDS = { string: ['char', 'ws'], number: ['ws'], integer: ['ws'], boolean: ['ws'], 'null': ['ws'], value: ['object', 'array', 'string', 'number', 'boolean', 'null'], object: ['string', 'value', 'ws'], array: ['value', 'ws'] };

  function schemaGrammar(schema) {
    if (schema === true || schema === undefined || schema === 'json') schema = { type: 'object' };
    if (!schema || typeof schema !== 'object') throw new QuilError('bad_args', 'json: true ou um JSON Schema');
    var rules = {}, refs = {}, n = 0;
    function lit(s) { return '"' + String(s).replace(/[\\"]/g, '\\$&').replace(/\n/g, '\\n').replace(/\r/g, '\\r').replace(/\t/g, '\\t') + '"'; }
    function use(name) { if (!rules[name]) { rules[name] = G_BASE[name]; (G_NEEDS[name] || []).forEach(use); } return name; }
    function rule(body) { var name = 'r' + (++n); rules[name] = body; return name; }
    function resolve(ref) {
      if (ref === '#') return schema;
      if (ref.slice(0, 2) !== '#/') throw new QuilError('unsupported', 'json: $ref só dentro do próprio esquema (' + ref + ')');
      return ref.slice(2).split('/').reduce(function (o, k) { k = decodeURIComponent(k).replace(/~1/g, '/').replace(/~0/g, '~'); if (!o || !(k in o)) throw new QuilError('bad_args', 'json: $ref sem destino: ' + ref); return o[k]; }, schema);
    }
    function times(item, sep, min, max) {
      if (max === 0) return '';
      var one = item + (min <= 1 && max === 1 ? '' : ' (' + sep + ' ' + item + '){' + Math.max(0, min - 1) + ',' + (max === undefined ? '' : max - 1) + '}');
      return min > 0 ? one : '(' + one + ')?';
    }
    function count(o, a, b) { var min = o[a] || 0, max = o[b]; if (max !== undefined && max < min) throw new QuilError('bad_args', 'json: ' + b + ' menor que ' + a); if (Math.max(min, max || 0) > 2000) throw new QuilError('unsupported', 'json: ' + b + ' até 2000'); return [min, max]; }
    function visit(x) {
      if (x === true || (x && typeof x === 'object' && !Object.keys(x).some(function (k) { return ['title', 'description', 'default', 'examples', '$defs', 'definitions', '$schema'].indexOf(k) < 0; }))) return use('value');
      if (!x || typeof x !== 'object') throw new QuilError('bad_args', 'json: esquema inválido');
      if (x.$ref) { if (!refs[x.$ref]) { var name = refs[x.$ref] = 'r' + (++n); rules[name] = visit(resolve(x.$ref)); } return refs[x.$ref]; }
      if (x.allOf) { if (x.allOf.length !== 1) throw new QuilError('unsupported', 'json: allOf com mais de um esquema'); return visit(x.allOf[0]); }
      if ('const' in x) { use('ws'); return rule(lit(JSON.stringify(x.const)) + ' ws'); }
      if (x.enum) { use('ws'); return rule('(' + x.enum.map(function (v) { return lit(JSON.stringify(v)); }).join(' | ') + ') ws'); }
      var any = x.anyOf || x.oneOf;
      if (any) return rule(any.map(visit).join(' | '));
      var t = x.type;
      if (Array.isArray(t)) return rule(t.map(function (k) { return visit(Object.assign({}, x, { type: k })); }).join(' | '));
      if (!t) t = x.properties ? 'object' : x.items || x.prefixItems ? 'array' : 'value';
      if (t === 'string') {
        if (x.pattern || x.format) throw new QuilError('unsupported', 'json: ' + (x.pattern ? 'pattern' : 'format') + ' não é aplicado; tire do esquema e confira depois');
        if (x.minLength === undefined && x.maxLength === undefined) return use('string');
        var s = count(x, 'minLength', 'maxLength'); use('char'); use('ws');
        return rule('"\\"" char{' + s[0] + ',' + (s[1] === undefined ? '' : s[1]) + '} "\\"" ws');
      }
      if (t === 'integer' || t === 'number' || t === 'boolean' || t === 'null') return use(t);
      if (t === 'array') {
        use('ws');
        if (x.prefixItems) return rule('"[" ws ' + x.prefixItems.map(visit).join(' "," ws ') + ' "]" ws');
        var c = count(x, 'minItems', 'maxItems');
        return rule('"[" ws ' + times(visit(x.items === undefined ? true : x.items), '"," ws', c[0], c[1]) + ' "]" ws');
      }
      if (t === 'object') {
        var p = x.properties, keys = Object.keys(p || {});
        if (!keys.length) {
          if (x.additionalProperties && typeof x.additionalProperties === 'object') { use('ws'); return rule('"{" ws ' + times(use('string') + ' ":" ws ' + visit(x.additionalProperties), '"," ws', 0) + ' "}" ws'); }
          return use('object');
        }
        // as chaves saem na ordem do esquema; as opcionais podem faltar
        use('ws');
        var must = x.required || [], req = keys.filter(function (k) { return must.indexOf(k) >= 0; }), opt = keys.filter(function (k) { return must.indexOf(k) < 0; });
        var pair = {}; keys.forEach(function (k) { pair[k] = rule(lit(JSON.stringify(k)) + ' ws ":" ws ' + visit(p[k])); });
        var body = req.map(function (k) { return pair[k]; }).join(' "," ws ');
        if (req.length) body += opt.map(function (k) { return ' ("," ws ' + pair[k] + ')?'; }).join('');
        else body = '(' + opt.map(function (k, i) { return pair[k] + opt.slice(i + 1).map(function (q) { return ' ("," ws ' + pair[q] + ')?'; }).join(''); }).join(' | ') + ')?';
        return rule('"{" ws ' + body + ' "}" ws');
      }
      if (t === 'value') return use('value');
      throw new QuilError('unsupported', 'json: tipo não reconhecido: ' + t);
    }
    var top = visit(schema);
    return 'root ::= ' + top + '\n' + Object.keys(rules).map(function (k) { return k + ' ::= ' + rules[k]; }).join('\n') + '\n';
  }

  /** A gramática GBNF de um JSON Schema (para ver ou ajustar; generate({json: esquema}) já usa). */
  ext.llm.grammar = schemaGrammar;

