const vscode = require('vscode');
const { execFile } = require('node:child_process');
const { constants, promises: fs } = require('node:fs');
const { promisify } = require('node:util');
const { LanguageClient, ErrorAction, CloseAction } = require('vscode-languageclient/node');

const run = promisify(execFile);
const targets = {
  'linux-x64': ['fluora-lsp', 'libfluora_lsp_jni.so'],
  'win32-x64': ['fluora-lsp.exe', 'fluora_lsp_jni.dll'],
  'darwin-arm64': ['fluora-lsp', 'libfluora_lsp_jni.dylib'],
};

let client;

async function activate(context) {
  const output = vscode.window.createOutputChannel('Fluora LSP');
  context.subscriptions.push(output);
  const target = `${process.platform}-${process.arch}`;
  const version = context.extension.packageJSON.version;
  output.appendLine(`Fluora LSP ${version} · ${target}`);

  let stopping = false;
  let reported = false;
  function report(message) {
    if (stopping || reported) return;
    reported = true;
    output.appendLine(message);
    void vscode.window.showErrorMessage(`Fluora LSP: ${message}`, 'Открыть журнал')
      .then(action => { if (action) output.show(); });
  }

  const files = targets[target];
  if (!files) {
    report('Эта ОС или архитектура не поддерживается. Проверь платформу на странице релиза.');
    return;
  }
  const [binary, library] = files.map(file => context.asAbsolutePath(`server/${file}`));
  output.appendLine(`Сервер: ${binary}`);
  try {
    await fs.access(binary, constants.X_OK);
    await fs.access(library, constants.R_OK);
  } catch (error) {
    const file = error.path === library ? 'библиотека JNI' : 'файл сервера';
    if (error.code === 'ENOENT') {
      report(`Отсутствует ${file}. Переустанови VSIX для ${target}.`);
    } else {
      report(`Нет доступа к компоненту «${file}» (${error.code || 'ошибка доступа'}). Проверь права или переустанови VSIX для ${target}.`);
    }
    return;
  }

  // Проверка запуска отделена от проверки JNI, чтобы показать причину до старта LSP
  const options = { timeout: 10000, maxBuffer: 64 * 1024, windowsHide: true };
  try {
    const { stdout } = await run(binary, ['--version'], options);
    if (!stdout.startsWith(`fluora-lsp ${version} `))
      throw new Error('версия встроенного сервера не совпадает с версией расширения');
    output.appendLine(stdout.trim());
  } catch (error) {
    output.appendLine(`Проверка версии: ${error.code || error.message}`);
    const help = target === 'win32-x64' ? ' Проверь Microsoft Visual C++ Redistributable x64.' : '';
    report(`Встроенный сервер не запускается. Проверь совместимость ОС и переустанови VSIX для ${target}.${help}`);
    return;
  }
  try {
    await run(binary, ['--check-core'], options);
  } catch (error) {
    output.appendLine(`Проверка JNI: ${error.code || error.message}`);
    report(`Сервер не смог загрузить встроенную библиотеку JNI. Переустанови VSIX для ${target}.`);
    return;
  }

  // В vscode-languageclient явный TransportKind.stdio добавляет ненужный флаг --stdio
  client = new LanguageClient('fluora-lsp', 'Fluora LSP', { command: binary }, {
    documentSelector: [{ scheme: 'file', language: 'fluora' }],
    outputChannel: output,
    errorHandler: {
      error: () => ({ action: ErrorAction.Continue }),
      closed: () => {
        report('Сервер неожиданно завершился. Проверь журнал и перезагрузи окно.');
        return { action: CloseAction.DoNotRestart, handled: true };
      },
    },
  });
  const launchedClient = client;
  context.subscriptions.push({ dispose: () => { stopping = true; } });
  try {
    await launchedClient.start();
  } catch (error) {
    output.appendLine(`Запуск LSP: ${error.code || error.name}`);
    report('Не удалось запустить языковой сервер. Проверь журнал и перезагрузи окно.');
  }
}

async function deactivate() {
  if (client) {
    const launchedClient = client;
    client = undefined;
    await launchedClient.dispose();
  }
}

module.exports = { activate, deactivate };
