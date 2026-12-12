# Fluora LSP для VS Code

Расширение регистрирует язык Fluora для файлов `.flu` и запускает установленный `fluora-lsp` по stdio. Сервер публикует синтаксическую диагностику открытых файлов. Для запуска нужны VS Code 1.100+, установленный сервер и Java 17+.

## Подготовка

Установи сервер в `out/lsp` из корня Fluora-LSP. Если у тебя уже есть `fluora-lsp-0.1.0.vsix`, перейди к инструкции для своей ОС. Для сборки пакета из исходников нужны Node.js и npm. Выполни из корня репозитория.

```bash
cd clients/vscode
npm ci
npm run package
```

Установить VSIX на любой из трёх платформ можно через команду **Extensions: Install from VSIX…**. Для установки из терминала используй команду ниже. Пути в примерах замени своими. [Документация VS Code по установке расширений](https://code.visualstudio.com/docs/configure/extensions/extensions)

## Windows

В PowerShell установи расширение.

```powershell
code --install-extension "C:\Projects\fluora-lsp\clients\vscode\fluora-lsp-0.1.0.vsix"
```

Выполни **Preferences: Open User Settings (JSON)** и добавь настройку с путём к `.cmd`.

```json
{
  "fluora.serverPath": "C:\\Projects\\fluora-lsp\\out\\lsp\\bin\\fluora-lsp.cmd"
}
```

## Linux

Установи расширение из терминала.

```bash
code --install-extension "$HOME/projects/fluora-lsp/clients/vscode/fluora-lsp-0.1.0.vsix"
```

Выполни **Preferences: Open User Settings (JSON)** и добавь путь к запускателю.

```json
{
  "fluora.serverPath": "/home/user/projects/fluora-lsp/out/lsp/bin/fluora-lsp"
}
```

## macOS

Для установки из терминала добавь `code` в `PATH` через команду **Shell Command** в палитре VS Code и открой новый терминал. [Настройка VS Code на macOS](https://code.visualstudio.com/docs/setup/mac)

```bash
code --install-extension "$HOME/projects/fluora-lsp/clients/vscode/fluora-lsp-0.1.0.vsix"
```

Выполни **Preferences: Open User Settings (JSON)** и добавь путь к запускателю.

```json
{
  "fluora.serverPath": "/Users/user/projects/fluora-lsp/out/lsp/bin/fluora-lsp"
}
```

## Запуск

Если запускатель доступен через `PATH` процесса VS Code, настройку `fluora.serverPath` можно оставить пустой. После изменения настройки выполни **Developer: Reload Window** и открой файл `.flu` в доверенной рабочей области. Диагностика появится в панели **Problems**, а сообщения сервера доступны в **Output → Fluora LSP**.
