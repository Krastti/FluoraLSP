# Fluora LSP: готовая сборка

Распакуй папку целиком. Компилятор, CMake и исходники Fluora не нужны. Нужна Java 17+ той же архитектуры, что и архив. Сервер ищет её в JAVA_HOME, а затем в PATH.

- Linux и macOS: запусти `./bin/fluora-lsp --version`.
- Windows: запусти `.\bin\fluora-lsp.cmd --version` в PowerShell.

В VS Code установи VSIX из релиза и укажи абсолютный путь к запускателю в настройке `fluora.serverPath`. Для Neovim 0.11+ используй Lua-модуль из `editors/neovim`. В другом редакторе укажи запускатель без аргументов и транспорт stdio.

Открой файл `.flu` с `print 1 +`, затем допиши `2`. Ошибка должна исчезнуть без сохранения.
