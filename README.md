# Fluora-LSP

Языковой сервер для Fluora. Сервер на Java принимает запросы по stdio и вызывает FluoraCore через JNI. Редактор получает диагностику и подсказки для текущего текста, в том числе до сохранения файла. [Статус реализации](docs/implementation-status.md) · [Krastti/Fluora#53](https://github.com/Krastti/Fluora/issues/53)

## Быстрый старт

**VS Code:** установи платформенный пакет из [релизов](https://github.com/Krastti/FluoraLSP/releases) через **Extensions: Install from VSIX…** и открой локальный файл `.flu` в доверенной папке. Для Linux x86‑64 нужен пакет `linux-x64`, для Windows x86‑64 — `win32-x64`, для macOS на Apple Silicon — `darwin-arm64`. Нативный сервер уже внутри расширения. Java, отдельная установка сервера и настройка `fluora.serverPath` не нужны. [Инструкция для VS Code](clients/vscode/README.md)

**Neovim и другие клиенты:** скачай отдельный нативный архив для своей платформы и укажи абсолютный путь к серверу в настройке клиента. Оставь библиотеку JNI рядом с исполняемым файлом. [Инструкция для Neovim](clients/neovim/README.md)

## Сборка, установка и запуск из исходников

Для сборки нужны Git, CMake 3.20+, JDK 17+ и компилятор C++20. Все команды ниже выполняй из корня репозитория. При первой конфигурации CMake загружает Gson 2.14.0 и проверяет SHA-256. Если подмодуль уже извлечён и Gson есть локально, передай CMake `-DFLUORA_GSON_JAR=/path/to/gson-2.14.0.jar` для сборки без сети.

Запускатель использует Java 17+ из `JAVA_HOME` или `PATH`. Архитектура Java должна совпадать с архитектурой собранной JNI-библиотеки. Если переносишь установку, скопируй каталог `out/lsp` целиком.

### Windows

Для примера ниже нужны Visual Studio 2022 с компонентами C++ и Windows SDK и JDK 17+ для x64. Выполни в PowerShell.

```powershell
git submodule update --init --recursive
cmake -S . -B build/lsp -G "Visual Studio 17 2022" -A x64 -DBUILD_TESTING=OFF
cmake --build build/lsp --config Release --parallel 2
cmake --install build/lsp --config Release --prefix out/lsp
.\out\lsp\bin\fluora-lsp.cmd --version
```

Для запуска по stdio используй `.\out\lsp\bin\fluora-lsp.cmd` без аргументов. Библиотека JNI устанавливается в `out\lsp\bin`, JAR-файлы — в `out\lsp\share\java`.

### Linux

Установи GCC или Clang с поддержкой C++20 и инструмент сборки Make. Выполни в терминале.

```bash
git submodule update --init --recursive
cmake -S . -B build/lsp -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF
cmake --build build/lsp --config Release --parallel 2
cmake --install build/lsp --config Release --prefix out/lsp
./out/lsp/bin/fluora-lsp --version
```

Для запуска по stdio используй `./out/lsp/bin/fluora-lsp` без аргументов. Библиотека JNI устанавливается в `out/lsp/lib`, JAR-файлы — в `out/lsp/share/java`.

### macOS

Установи Xcode Command Line Tools и JDK 17+ для своей архитектуры, ARM64 на Apple Silicon или x64 на Intel. Выполни в терминале.

```bash
git submodule update --init --recursive
cmake -S . -B build/lsp -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF
cmake --build build/lsp --config Release --parallel 2
cmake --install build/lsp --config Release --prefix out/lsp
./out/lsp/bin/fluora-lsp --version
```

Для запуска по stdio используй `./out/lsp/bin/fluora-lsp` без аргументов. Библиотека JNI устанавливается в `out/lsp/lib`, JAR-файлы — в `out/lsp/share/java`.

### Дополнительные параметры сборки

Для сборки с тестами передай `-DBUILD_TESTING=ON` и установи Python 3.8+. После сборки тесты запускаются командой `ctest --test-dir build/lsp -C Release --output-on-failure`.

В CLion открой корневой `CMakeLists.txt` и собери цель `fluora-lsp`. Установи сервер командой для своей ОС. Подмодуль `external/Fluora` закреплён на `0f5744e6aa8297408eae8975196ec8680678b6db`. Для сборки с соседним checkout задай `-DFLUORA_SOURCE_DIR=/path/to/Fluora` в отдельном профиле CMake.

Сборка устанавливает JAR сервера, JAR JNI и библиотеку `fluora_lsp_jni`. Внешнее Java-приложение может использовать JNI напрямую. [Контракт и установка JNI](docs/java-cpp-jni.md#сборка-и-установка-jni)

## Подключение редактора

Инструкции для клиентов проекта приведены отдельно. [VS Code](clients/vscode/README.md) · [Neovim](clients/neovim/README.md)

Для стороннего клиента настрой файлы `.flu` с идентификатором языка `fluora`. Команда запуска — абсолютный путь к установленному `fluora-lsp` без аргументов; транспорт — stdio. Сообщения протокола идут через stdout, служебные ошибки через stderr.

Сервер принимает `initialize`, `initialized`, `shutdown`, `exit`, `textDocument/didOpen`, `textDocument/didChange` и `textDocument/didClose`. Синхронизация передаёт весь текст документа. Сервер отправляет `textDocument/publishDiagnostics` с версией открытого документа и очищает диагностику при закрытии. Позиции по умолчанию используют UTF-16. При согласовании с клиентом также доступны UTF-8 и UTF-32.

Для проверки открой файл с `print 1 +` и допиши `2`. Ошибка должна исчезнуть без сохранения файла. Анализ не исполняет программу и не загружает пользовательские библиотеки из `using native`.

| Возможность | Текущая поддержка |
|---|---|
| Автодополнение | Контекстные ключевые слова и видимые имена. Корректные фрагменты могут давать подсказки, даже если в другой строке есть ошибка |
| Диагностика | Локальные диапазоны, несколько независимых синтаксических ошибок; неизвестные имена, запрещённые дубли и число аргументов проверяются, когда связь можно установить |
| Переход к определению | Из пути обычного `using` в существующий файл |
| Документация при наведении | Справка по ключевым словам, сигнатуры в объявлениях функций и имена в объявлениях структур |
| Форматирование | Отступы блоков, пробелы вокруг бинарных операторов и после запятых. Сохраняет литералы, комментарии и переводы строк. Работает для синтаксически корректного файла |
| Семантическая подсветка | Ключевые слова, строки, числа и имена в объявлениях функций и структур |
| Поиск использований и переименование | Требуют индекса с точными привязками имён. [Что требуется от FluoraCore](docs/implementation-status.md#контракт-fluoracore) |

Адаптер восстанавливает только фрагменты, проверенные строгим парсером FluoraCore. Для полного восстановления внутри сложных блоков и точных позиций непосредственно из ядра нужен отдельный публичный API: [FluoraLSP #5](https://github.com/Krastti/FluoraLSP/issues/5).
