// A JavaScript session for OOA with Windows JScript (when Node.js is not installed); it follows jscript_prelude.js.
// Each request is one line on standard input: the request's JSON, each character written as 4 hex digits, so any
// language survives the console's code page. Each answer is the result marker and the answer's JSON in the same form.
// The loop runs at the top level, so eval runs the step's code in global scope: what one step defines stays.
var __ooaGlobal = this;
function __ooaHex(s) { var h = []; for (var i = 0; i < s.length; i++) h.push(('000' + s.charCodeAt(i).toString(16)).slice(-4)); return h.join(''); }
function __ooaUnhex(h) { var s = []; for (var i = 0; i + 3 < h.length; i += 4) s.push(String.fromCharCode(parseInt(h.substr(i, 4), 16))); return s.join(''); }
var __ooaPrinted = [], __ooaErrors = [], __ooaReq = null;
// standard input carries the requests: a step's code reads the text the step gives instead
process.stdin.read = function () { return __ooaReq && __ooaReq.stdin ? String(__ooaReq.stdin) : ''; };
console.log = function () { __ooaPrinted.push(__ooaText(arguments)); };
console.info = console.log;
console.error = function () { __ooaErrors.push(__ooaText(arguments)); };
console.warn = console.error;
function __ooaSend(o) { WScript.StdOut.WriteLine('__OOA_RESULT__' + __ooaHex(__ooaJson(o))); }
function __ooaFind(name) {
  var t = __ooaGlobal, p = name.split('.');
  for (var i = 0; i < p.length; i++) t = t == null ? undefined : t[p[i]];
  return t;
}
__ooaSend({ ok: true, result: 'JScript ' + ScriptEngineMajorVersion() + '.' + ScriptEngineMinorVersion(), output: '', error_output: '' });
while (!WScript.StdIn.AtEndOfStream) {
  var __ooaLine = WScript.StdIn.ReadLine();
  if (!__ooaLine) continue;
  var __ooaReq = eval('(' + __ooaUnhex(__ooaLine) + ')');
  if (__ooaReq.op == 'quit') { __ooaSend({ ok: true, result: null, output: '', error_output: '' }); break; }
  __ooaPrinted = []; __ooaErrors = [];
  try {
    var __ooaResult = null;
    if (__ooaReq.variables) for (var __ooaK in __ooaReq.variables) __ooaGlobal[__ooaK] = __ooaReq.variables[__ooaK];
    if (__ooaReq.argv) { process.argv = ['cscript', WScript.ScriptFullName]; for (var __ooaI = 0; __ooaI < __ooaReq.argv.length; __ooaI++) process.argv.push(String(__ooaReq.argv[__ooaI])); }
    if (__ooaReq.op == 'exec') __ooaResult = eval(__ooaReq.code);
    else if (__ooaReq.op == 'call') {
      var __ooaF = __ooaFind(__ooaReq.name);
      if (typeof __ooaF != 'function') throw new TypeError(__ooaReq.name + ' is not a function');
      __ooaResult = __ooaF.apply(null, __ooaReq.args || []);
    } else if (__ooaReq.op != 'ping') throw new Error('unknown request ' + __ooaReq.op);
    if (__ooaReq.return_variable) __ooaResult = __ooaFind(__ooaReq.return_variable);
    __ooaSend({ ok: true, result: __ooaResult === undefined ? null : __ooaResult, output: __ooaPrinted.join('\n'), error_output: __ooaErrors.join('\n') });
  } catch (e) {
    __ooaSend({ ok: false, type: e.name || 'Error', message: e.message !== undefined ? e.message : String(e), trace: '',
      output: __ooaPrinted.join('\n'), error_output: __ooaErrors.join('\n') });
  }
}
