const vscode = require('vscode');
const { LanguageClient, TransportKind } = require('vscode-languageclient/node');

let client;

async function activate() {
  const windows = process.platform === 'win32';
  const configuredPath = vscode.workspace.getConfiguration('fluora').get('serverPath');
  const launcher = configuredPath || (windows ? 'fluora-lsp.cmd' : 'fluora-lsp');
  const server = windows && /\.(cmd|bat)$/i.test(launcher)
    ? { command: process.env.ComSpec || 'cmd.exe', args: ['/d', '/c', launcher] }
    : { command: launcher };

  client = new LanguageClient('fluora-lsp', 'Fluora LSP', {
    ...server,
    transport: TransportKind.stdio,
  }, {
    documentSelector: [{ scheme: 'file', language: 'fluora' }],
  });
  await client.start();
}

async function deactivate() {
  if (client) {
    await client.dispose();
    client = undefined;
  }
}

module.exports = { activate, deactivate };
