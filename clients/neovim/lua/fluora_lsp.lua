local M = {}

function M.setup(options)
  options = options or {}
  local windows = vim.fn.has('win32') == 1
  local launcher = options.server_path or (windows and 'fluora-lsp.cmd' or 'fluora-lsp')
  local command = { launcher }
  if windows and (launcher:lower():match('%.cmd$') or launcher:lower():match('%.bat$')) then
    command = { vim.env.ComSpec or 'cmd.exe', '/d', '/c', launcher }
  end

  vim.filetype.add({ extension = { flu = 'fluora' } })
  vim.lsp.config('fluora_lsp', {
    cmd = command,
    filetypes = { 'fluora' },
    root_dir = function(bufnr, on_dir)
      local filename = vim.api.nvim_buf_get_name(bufnr)
      if filename ~= '' then
        on_dir(vim.fs.root(bufnr, '.git') or vim.fs.dirname(filename))
      end
    end,
  })
  vim.lsp.enable('fluora_lsp')
end

return M
