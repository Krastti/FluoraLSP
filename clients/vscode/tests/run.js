const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { downloadAndUnzipVSCode, resolveCliPathFromVSCodeExecutablePath } = require('@vscode/test-electron');

async function main() {
  const vsix = path.resolve(process.argv[2]);
  const executable = process.env.FLUORA_TEST_VSCODE || await downloadAndUnzipVSCode('1.100.3');
  const windows = process.platform === 'win32';
  const cli = windows ? executable : resolveCliPathFromVSCodeExecutablePath(executable);
  const cliArgs = windows ? [path.join(path.dirname(executable), 'resources', 'app', 'out', 'cli.js')] : [];
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'fluora-vscode-'));
  const profile = path.join(root, 'profile');
  const extensions = path.join(root, 'расширения с пробелами');
  const workspace = path.join(root, 'тестовый проект');
  const settings = path.join(profile, 'User', 'settings.json');
  const settingsText = JSON.stringify({
    'fluora.serverPath': path.join(root, 'missing-external-fluora-lsp'),
    'editor.semanticHighlighting.enabled': true,
    'extensions.autoUpdate': false,
    'extensions.autoCheckUpdates': false,
    'update.mode': 'none',
    'workbench.enableExperiments': false,
    'telemetry.telemetryLevel': 'off',
  });
  await fs.mkdir(path.dirname(settings), { recursive: true });
  await fs.mkdir(workspace);
  await fs.writeFile(settings, settingsText);
  await fs.writeFile(path.join(workspace, 'test.flu'), 'print 1 +\n');
  const dirs = ['--user-data-dir', profile, '--extensions-dir', extensions];
  const cleanEnv = { ...process.env, JAVA_HOME: path.join(root, 'missing-java') };
  // VS Code itself needs its platform environment. The extension cannot discover this decoy by PATH.
  const decoys = path.join(root, 'old-server');
  await fs.mkdir(decoys);
  await fs.writeFile(path.join(decoys, process.platform === 'win32' ? 'fluora-lsp.cmd' : 'fluora-lsp'),
    process.platform === 'win32' ? '@exit /b 99\r\n' : '#!/bin/sh\nexit 99\n', { mode: 0o755 });
  cleanEnv.PATH = decoys + path.delimiter + (cleanEnv.PATH || '');
  const cliEnv = windows ? { ...cleanEnv, ELECTRON_RUN_AS_NODE: '1' } : cleanEnv;
  const commandOptions = { timeout: 180000, stdio: 'inherit' };
  try {
    execFileSync(cli, [...cliArgs, ...dirs, '--install-extension', vsix], { ...commandOptions, env: cliEnv });
    if (!windows) {
      const installed = (await fs.readdir(extensions)).find(name => name.startsWith('krastti.fluora-lsp-'));
      assert.ok(installed, 'installed Fluora VSIX folder');
      await fs.access(path.join(extensions, installed, 'server', 'fluora-lsp'), require('node:fs').constants.X_OK);
    }
    // Use direct argv so the test retains spaces and Cyrillic in paths on Windows.
    execFileSync(executable, [...dirs, '--no-sandbox', '--disable-gpu-sandbox',
      '--disable-workspace-trust', '--skip-welcome', '--skip-release-notes',
      '--disable-updates', '--disable-gpu',
      `--extensionDevelopmentPath=${path.join(__dirname, 'harness')}`,
      `--extensionTestsPath=${path.join(__dirname, 'harness', 'test.js')}`,
      workspace], { ...commandOptions, env: { ...cleanEnv, FLUORA_TEST_WORKSPACE: workspace } });
    assert.equal(await fs.readFile(settings, 'utf8'), settingsText, 'user settings must not be rewritten');
    assert.equal(await fs.readFile(path.join(workspace, 'test.flu'), 'utf8'), 'print 1 +\n');
  } finally {
    await fs.rm(root, { recursive: true, force: true, maxRetries: 5, retryDelay: 250 });
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
