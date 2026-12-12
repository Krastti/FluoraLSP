const assert = require('node:assert/strict');
const path = require('node:path');
const vscode = require('vscode');

async function until(get, description, timeout = 20000) {
  const deadline = Date.now() + timeout;
  do {
    const value = await get();
    if (value) return value;
    await new Promise(resolve => setTimeout(resolve, 200));
  } while (Date.now() < deadline);
  throw new Error(`Timed out: ${description}`);
}

async function run() {
  const uri = vscode.Uri.file(path.join(process.env.FLUORA_TEST_WORKSPACE, 'test.flu'));
  const document = await vscode.workspace.openTextDocument(uri);
  await vscode.window.showTextDocument(document);
  assert.equal(document.languageId, 'fluora');
  await until(() => vscode.languages.getDiagnostics(uri).some(item => item.source === 'FluoraCore'),
    'Fluora syntax diagnostic');
  const fix = new vscode.WorkspaceEdit();
  fix.insert(uri, new vscode.Position(0, 9), ' 2');
  assert.ok(await vscode.workspace.applyEdit(fix));
  await until(() => vscode.languages.getDiagnostics(uri).length === 0, 'diagnostic clears without saving');
  assert.ok(document.isDirty);

  const getTokens = () => vscode.commands.executeCommand('vscode.provideDocumentSemanticTokens', uri);
  const tokens = await until(async () => {
    const result = await getTokens();
    return result?.data?.length >= 15 && result;
  }, 'semantic tokens of print and two number literals');
  assert.equal(tokens.data[2], 5);
  assert.equal(tokens.data[7], 1);
  assert.equal(tokens.data[12], 1);

  const addDefinition = new vscode.WorkspaceEdit();
  addDefinition.replace(uri, new vscode.Range(new vscode.Position(0, 0),
    document.positionAt(document.getText().length)), 'function square(x) -> x * x end\nprint 1 + sq\n');
  assert.ok(await vscode.workspace.applyEdit(addDefinition));
  await until(async () => {
    const list = await vscode.commands.executeCommand('vscode.executeCompletionItemProvider',
      uri, new vscode.Position(1, 12));
    return list?.items?.some(item => (typeof item.label === 'string' ? item.label : item.label.label) === 'square');
  }, 'completion from the Fluora server');

  const editor = vscode.window.activeTextEditor;
  async function replace(text) {
    await editor.edit(builder => builder.replace(new vscode.Range(0, 0,
      document.lineCount - 1, document.lineAt(document.lineCount - 1).text.length), text));
  }

  await replace('fu');
  const template = await until(async () => {
    const list = await vscode.commands.executeCommand('vscode.executeCompletionItemProvider',
      uri, new vscode.Position(0, 2));
    return list?.items?.find(item => item.kind === vscode.CompletionItemKind.Snippet
      && (typeof item.label === 'string' ? item.label : item.label.label) === 'function … end');
  }, 'function block template');
  assert.ok(template.insertText instanceof vscode.SnippetString);
  const templateRange = template.range instanceof vscode.Range ? template.range : template.range.replacing;
  assert.ok(await editor.insertSnippet(template.insertText, templateRange));
  assert.match(document.getText(), /^function name\(x\) ->\r?\n[\t ]+return 0\r?\nend$/);
  assert.equal(document.getText(editor.selection), 'name');
  await vscode.commands.executeCommand('jumpToNextSnippetPlaceholder');
  assert.equal(document.getText(editor.selection), 'x');
  await vscode.commands.executeCommand('leaveSnippet');

  await replace('struct Point\n  x\n  y\nend\nremember p = Point(1, 2)\nprint p.');
  const fields = await until(async () => {
    const list = await vscode.commands.executeCommand('vscode.executeCompletionItemProvider',
      uri, new vscode.Position(5, 8), '.');
    return list?.items?.filter(item => item.kind === vscode.CompletionItemKind.Field).length === 2 && list;
  }, 'structure fields in the unsaved document');
  assert.deepEqual(fields.items.map(item => typeof item.label === 'string' ? item.label : item.label.label).sort(),
    ['x', 'y']);

  for (const [open, close] of [['(', ')'], ['[', ']'], ['{', '}'], ['"', '"']]) {
    await replace('print ');
    editor.selection = new vscode.Selection(0, 6, 0, 6);
    await vscode.commands.executeCommand('default:type', { text: open });
    assert.equal(document.getText(), 'print ' + open + close);
    assert.equal(editor.selection.active.character, 7);
    await vscode.commands.executeCommand('default:type', { text: close });
    assert.equal(document.getText(), 'print ' + open + close, 'skip existing closing pair');
    assert.equal(editor.selection.active.character, 8);
  }
  await replace('print word');
  editor.selection = new vscode.Selection(0, 6, 0, 10);
  await vscode.commands.executeCommand('default:type', { text: '"' });
  assert.equal(document.getText(), 'print "word"');

}

module.exports = { run };
