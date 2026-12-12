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
}

module.exports = { run };
