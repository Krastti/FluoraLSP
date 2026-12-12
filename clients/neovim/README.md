# Fluora LSP для Neovim

Нужны Neovim 0.11+, установленный `fluora-lsp` и Java 17+. Модуль использует встроенный LSP-клиент, регистрирует `.flu` как `fluora` и подключается при открытии файла. Корнем служит ближайший родительский каталог с `.git` либо каталог самого файла.

Установи сервер в `out/lsp` из корня Fluora-LSP. В примерах ниже замени пути на свои и добавь соответствующий блок в `init.lua`. Команда `:echo stdpath('config')` покажет каталог конфигурации, если он отличается от стандартного. [Документация Neovim по путям конфигурации](https://neovim.io/doc/user/starting.html#standard-path)

## Windows

Файл конфигурации по умолчанию — `%LOCALAPPDATA%\nvim\init.lua`. Укажи путь к запускателю `.cmd`.

```lua
vim.opt.runtimepath:prepend([[C:\Projects\fluora-lsp\clients\neovim]])
require('fluora_lsp').setup({
  server_path = [[C:\Projects\fluora-lsp\out\lsp\bin\fluora-lsp.cmd]],
})
```

## Linux

Файл конфигурации по умолчанию — `~/.config/nvim/init.lua`.

```lua
vim.opt.runtimepath:prepend('/home/user/projects/fluora-lsp/clients/neovim')
require('fluora_lsp').setup({
  server_path = '/home/user/projects/fluora-lsp/out/lsp/bin/fluora-lsp',
})
```

## macOS

Файл конфигурации по умолчанию — `~/.config/nvim/init.lua`.

```lua
vim.opt.runtimepath:prepend('/Users/user/projects/fluora-lsp/clients/neovim')
require('fluora_lsp').setup({
  server_path = '/Users/user/projects/fluora-lsp/out/lsp/bin/fluora-lsp',
})
```

## Запуск

Если запускатель доступен через `PATH` процесса Neovim, можно убрать `server_path` и оставить `require('fluora_lsp').setup()`. Строка с `runtimepath` добавляет сам Lua-модуль.

Перезапусти Neovim и открой файл `.flu`. Состояние подключения доступно в `:checkhealth vim.lsp`. Чтобы показать диагностику текущей строки, вызови `:lua vim.diagnostic.open_float()`.
