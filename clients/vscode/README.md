# Fluora LSP для VS Code

Установи один VSIX для своей платформы. Внутри уже есть языковой сервер Fluora и его нативная библиотека. Для запуска не нужны Java, отдельная установка сервера, интернет и редактирование настроек.

## Установка

Нужен VS Code 1.100+. Скачай файл со [страницы релизов](https://github.com/Krastti/FluoraLSP/releases):

| Платформа | Файл |
|---|---|
| Linux x86-64 | `fluora-lsp-linux-x64-0.2.0.vsix` |
| Windows x86-64 | `fluora-lsp-win32-x64-0.2.0.vsix` |
| macOS Apple Silicon | `fluora-lsp-darwin-arm64-0.2.0.vsix` |

В VS Code открой **Extensions: Install from VSIX…**, выбери скачанный файл и открой локальный `.flu` в доверенной рабочей области. Проверь на строке `print 1 +`: в **Проблемах** появится сообщение. Допиши `2`: оно исчезнет без сохранения. Если нет цветов, проверь настройку **Editor: Semantic Highlighting**.

При обновлении с 0.1.x старый `fluora.serverPath` больше не используется, даже если путь сохранился. Расширение не переписывает пользовательские настройки и не запускает ничего из `PATH`.

Путь к серверу, версия, платформа и ошибки запуска доступны в **Вид → Вывод → Fluora LSP**. При повреждении установки переустанови VSIX для своей платформы. На Windows может потребоваться [Microsoft Visual C++ Redistributable x64](https://learn.microsoft.com/en-us/cpp/windows/latest-supported-vc-redist). На Linux нужна совместимая системная glibc и libstdc++.

Для Neovim и других клиентов скачай отдельный нативный архив сервера. [Как собрать и проверить выпуск](https://github.com/Krastti/FluoraLSP/blob/main/docs/releasing-vscode.md).
