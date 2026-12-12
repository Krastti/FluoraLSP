const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const test = require('node:test');

const source = fs.readFileSync(path.join(__dirname, '../extension.js'), 'utf8');

function fixture({ platform = 'linux', arch = 'x64', missing, fail } = {}) {
  const events = [];
  const output = { appendLine: message => events.push(['log', message]) };
  const editor = {
    window: {
      createOutputChannel: () => output,
      showErrorMessage: async message => { events.push(['error', message]); },
    },
  };
  const context = {
    subscriptions: [],
    extension: { packageJSON: { version: '0.2.0' } },
    asAbsolutePath: file => `/tmp/расширение с пробелами/${file}`,
  };
  const localModule = { exports: {} };
  const fakeRequire = name => {
    if (name === 'vscode') return editor;
    if (name === 'node:child_process') return {
      execFile: (binary, args, options, done) => {
        events.push(['exec', binary, args[0]]);
        if (args[0] === fail) done(new Error('preflight failed'));
        else done(null, { stdout: 'fluora-lsp 0.2.0 (FluoraCore test)\n' });
      },
    };
    if (name === 'node:fs') return {
      constants: fs.constants,
      promises: {
        access: async file => {
          if (missing && file.endsWith(missing)) {
            throw Object.assign(new Error('missing'), { code: 'ENOENT', path: file });
          }
        },
      },
    };
    if (name === 'vscode-languageclient/node') return {
      ErrorAction: { Continue: 1 },
      CloseAction: { DoNotRestart: 1 },
      LanguageClient: class {
        constructor(id, title, serverOptions, clientOptions) {
          events.push(['client', serverOptions]);
          context.close = clientOptions.errorHandler.closed;
        }
        async start() { events.push(['start']); }
        async dispose() { events.push(['dispose']); }
      },
    };
    return require(name);
  };
  vm.runInNewContext(source, {
    module: localModule, require: fakeRequire, process: { platform, arch, env: { PATH: '/external' } },
  });
  return { ...localModule.exports, context, events };
}

test('launches only the bundled executable and passes no transport argument', async () => {
  for (const [platform, arch, executable] of [
    ['linux', 'x64', 'fluora-lsp'],
    ['win32', 'x64', 'fluora-lsp.exe'],
    ['darwin', 'arm64', 'fluora-lsp'],
  ]) {
    const { activate, deactivate, events, context } = fixture({ platform, arch });
    await activate(context);
    const command = context.asAbsolutePath(`server/${executable}`);
    const args = events.filter(event => event[0] === 'exec').map(event => event.slice(1));
    assert.deepEqual(args, [[command, '--version'], [command, '--check-core']]);
    const options = events.find(event => event[0] === 'client')[1];
    assert.deepEqual(Object.keys(options), ['command']);
    assert.equal(options.command, command);
    assert.deepEqual(events.filter(event => event[0] === 'start'), [['start']]);
    assert.equal(context.close().action, 1);
    await deactivate();
    assert.deepEqual(events.filter(event => event[0] === 'dispose'), [['dispose']]);
  }
});

test('missing executable or JNI reports once without launching anything', async () => {
  for (const missing of ['fluora-lsp', 'libfluora_lsp_jni.so']) {
    const { activate, events, context } = fixture({ missing });
    await activate(context);
    assert.equal(events.filter(event => event[0] === 'error').length, 1);
    assert.match(events.find(event => event[0] === 'error')[1], /Отсутствует .*Переустанови VSIX/);
    assert.ok(!events.some(event => ['exec', 'client', 'start'].includes(event[0])));
  }
});

test('preflight failures or unsupported targets never start a client', async () => {
  for (const [options, message] of [
    [{ platform: 'linux', arch: 'arm64' }, /архитектура не поддерживается/],
    [{ fail: '--version' }, /сервер не запускается/],
    [{ fail: '--check-core' }, /не смог загрузить встроенную библиотеку JNI/],
  ]) {
    const { activate, events, context } = fixture(options);
    await activate(context);
    assert.match(events.find(event => event[0] === 'error')[1], message);
    assert.ok(!events.some(event => event[0] === 'client'));
  }
});
