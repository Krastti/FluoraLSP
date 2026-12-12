# Сборка и выпуск Fluora LSP для VS Code

Запусти workflow **Test native Fluora LSP** для нужной ревизии. Он также запускается при push в ветку `release/lsp-*` и при создании тега `v*`.

Версии в `CMakeLists.txt`, `clients/vscode/package.json` и `clients/vscode/package-lock.json` должны совпадать. Каждый из трёх раннеров собирает нативный бинарник и JNI-библиотеку из одной ревизии, тестирует извлечённый архив и упаковывает VSIX с нужным `vsce --target`. Скрипт проверяет версию, платформу, содержимое и разрешение на запуск. Окончательный артефакт **fluora-lsp-native-release** появляется только после успешных проверок на всех платформах.

Загружай в GitHub Release файлы только из **fluora-lsp-native-release**:

- три платформенных VSIX;
- три нативных архива для Neovim и других клиентов;
- `SHA256SUMS-native.txt` с контрольными суммами всех шести файлов.

Ручная проверка в обычном VS Code: установи VSIX, открой доверенную папку, набери `print 1 +`, исправь выражение и проверь исчезновение ошибки без сохранения. Убедись, что есть подсказки и семантическая подсветка. Для проверки обновления с 0.1.x оставь в старых настройках неверный `fluora.serverPath`: встроенный сервер должен запуститься независимо от него.

Пакет собирается во временном каталоге, не содержит JDK, JAR или бинарник интерпретатора. Сборка из корня проекта после установки GraalVM 25.0.2, Node.js 24 и нативных инструментов:

```bash
git submodule update --init --recursive
cmake -S . -B build -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=ON
cmake --build build --config Release --parallel 2
ctest --test-dir build -C Release --output-on-failure
cmake --install build --config Release --prefix staging/server
python tools/native_preview.py linux-x86_64
```

На другой платформе используй `windows-x86_64` или `macos-arm64` и настройки CMake из workflow. Результаты одной платформы находятся в `native-dist`.
