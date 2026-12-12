import json
from pathlib import Path
import queue
import subprocess
import sys
import tempfile
import threading
from urllib.parse import urlparse
from urllib.request import url2pathname


def frame(body):
    return f"Content-Length: {len(body)}\r\n\r\n".encode("ascii") + body


def message(method, *, identifier=None, params=None):
    value = {"jsonrpc": "2.0", "method": method}
    if identifier is not None:
        value["id"] = identifier
    if params is not None or method in {"shutdown", "exit"}:
        value["params"] = params
    return frame(json.dumps(value, ensure_ascii=False).encode("utf-8"))


def read_messages(stream, messages):
    try:
        while header := stream.readline():
            assert header.startswith(b"Content-Length: "), header
            assert header.endswith(b"\r\n"), header
            size = int(header[len(b"Content-Length: "):])
            assert stream.readline() == b"\r\n"
            body = stream.read(size)
            assert len(body) == size, body
            messages.put(json.loads(body.decode("utf-8")))
        messages.put(None)
    except Exception as error:
        messages.put(error)


class Client:
    def __init__(self, process):
        self.process = process
        self.messages = queue.Queue()
        threading.Thread(
            target=read_messages, args=(process.stdout, self.messages), daemon=True
        ).start()

    def send(self, data):
        self.process.stdin.write(data)
        self.process.stdin.flush()

    def receive(self):
        try:
            response = self.messages.get(timeout=3)
        except queue.Empty as error:
            raise AssertionError("Server response timed out") from error
        if isinstance(response, Exception):
            raise response
        return response

    def expect_silence(self):
        try:
            response = self.messages.get(timeout=0.1)
        except queue.Empty:
            return
        raise AssertionError(f"Unexpected response: {response!r}")

    def expect_error(self, identifier, code):
        response = self.receive()
        assert response["jsonrpc"] == "2.0", response
        assert response["id"] == identifier, response
        assert response["error"]["code"] == code, response
        assert "result" not in response, response

    def expect_diagnostics(self, uri, version=None):
        response = self.receive()
        assert response["jsonrpc"] == "2.0", response
        assert response["method"] == "textDocument/publishDiagnostics", response
        assert "id" not in response, response
        params = response["params"]
        assert params["uri"] == uri, response
        assert params.get("version") == version, response
        return params["diagnostics"]

    def request(self, method, params):
        self.send(message("textDocument/" + method, identifier=10, params=params))
        response = self.receive()
        assert response["id"] == 10 and "result" in response, response
        return response["result"]

    def shutdown(self):
        self.send(message("shutdown", identifier=100))
        assert self.receive() == {"jsonrpc": "2.0", "id": 100, "result": None}
        self.send(message("unknown/afterShutdown", identifier=101))
        self.expect_error(101, -32600)
        self.send(message("exit"))
        assert self.receive() is None
        assert self.process.wait(timeout=3) == 0


def initialize(client, encoding=None):
    capabilities = {}
    if encoding:
        capabilities = {"general": {"positionEncodings": [encoding, "utf-16"]}}
    request = message(
        "initialize", identifier="инициализация",
        params={"processId": None, "capabilities": capabilities},
    )
    split = request.index("и".encode("utf-8")) + 1
    client.send(request[:9])
    client.send(request[9:split])
    client.expect_silence()
    client.send(request[split:] + message("initialized", params={}))
    response = client.receive()
    assert response["id"] == "инициализация", response
    assert response["result"]["capabilities"] == {
        "positionEncoding": encoding or "utf-16",
        "textDocumentSync": {"openClose": True, "change": 1},
        "completionProvider": {},
        "hoverProvider": True,
        "definitionProvider": True,
        "documentFormattingProvider": True,
        "semanticTokensProvider": {
            "legend": {
                "tokenTypes": ["keyword", "string", "number", "function", "struct"],
                "tokenModifiers": [],
            },
            "full": True,
        },
    }, response


def open_document(uri, version, text):
    return message("textDocument/didOpen", params={
        "textDocument": {"uri": uri, "languageId": "fluora", "version": version, "text": text},
    })


def change_document(uri, version, *changes):
    return message("textDocument/didChange", params={
        "textDocument": {"uri": uri, "version": version},
        "contentChanges": list(changes),
    })


def assert_parser_error(diagnostics, line, character):
    assert len(diagnostics) == 1, diagnostics
    error = diagnostics[0]
    assert (error["code"], error["source"], error["severity"]) == ("parser", "FluoraCore", 1), error
    assert error["message"], error
    assert error["range"] == {
        "start": {"line": 0, "character": 0},
        "end": {"line": line, "character": character},
    }, error


def lifecycle(client, directory):
    client.send(message("unknown/beforeInitialize", identifier=1))
    client.expect_error(1, -32002)
    client.send(message("initialize", identifier=2, params={"capabilities": {}}))
    client.expect_error(2, -32602)
    initialize(client)
    client.send(frame(b"{") + message("unknown/notification") + message("unknown/request", identifier="запрос"))
    client.expect_error(None, -32700)
    client.expect_error("запрос", -32601)
    client.send(message("initialize", identifier=3))
    client.expect_error(3, -32600)
    for bad_id in (2**31, 1.0, False):
        client.send(message("unknown/request", identifier=bad_id))
        client.expect_error(None, -32600)
    client.send(message("unknown/request", identifier=4, params="invalid"))
    client.expect_error(4, -32602)

    path = directory / "sample.flu"
    original = b"print 9\n"
    path.write_bytes(original)
    uri = path.as_uri()
    client.send(open_document(uri, 1, "remember result = 1\r\nprint result\r\n"))
    assert client.expect_diagnostics(uri, 1) == []

    broken = 'remember result = 1\r\nprint "я😀" +'
    client.send(change_document(uri, 3, {"text": broken}))
    assert_parser_error(client.expect_diagnostics(uri, 3), 1, 13)

    stale = change_document(uri, 2, {"text": "print 1"})
    incremental = change_document(uri, 4, {
        "range": {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 0}},
        "text": "print 123",
    })
    fixed = change_document(uri, 4, {"text": "print result +"}, {"text": "print result + 1"})
    client.send(stale + incremental + fixed)
    assert client.expect_diagnostics(uri, 4) == []

    client.send(change_document(uri, 5, {"text": "print result +"}))
    assert_parser_error(client.expect_diagnostics(uri, 5), 0, 14)
    close = message("textDocument/didClose", params={"textDocument": {"uri": uri}})
    client.send(close + change_document(uri, 6, {"text": "print 1"}) + open_document(uri, 1, "я😀"))
    assert client.expect_diagnostics(uri) == []
    diagnostics = client.expect_diagnostics(uri, 1)
    assert len(diagnostics) == 1 and diagnostics[0]["code"] == "lexer", diagnostics
    client.send(close)
    assert client.expect_diagnostics(uri) == []
    assert path.read_bytes() == original
    client.shutdown()


def utf8_and_native(client, directory):
    initialize(client, "utf-8")
    uri = (directory / "native.flu").as_uri()
    valid = 'using "missing.flu"\nusing native "missing-plugin"\nprint functionNeverDeclared()'
    client.send(open_document(uri, 1, valid))
    assert client.expect_diagnostics(uri, 1) == []
    client.send(change_document(uri, 2, {"text": 'print "я😀" +'}))
    assert_parser_error(client.expect_diagnostics(uri, 2), 0, 16)
    client.shutdown()


def utf32_and_invalid_frames(client, directory):
    initialize(client, "utf-32")
    uri = (directory / "utf32.flu").as_uri()
    client.send(b"Content-Type: application/vscode-jsonrpc; charset=utf-16\r\n" + frame(b"{}")
                + frame(b'{"text":"\xff"}') + frame(b'{"text":"\\ud800"}') + frame(b"{} {}"))
    for _ in range(4):
        client.expect_error(None, -32700)
    client.send(b'cOnTeNt-TyPe: application/vscode-jsonrpc; charset="UTF8"\r\n'
                + open_document(uri, 1, 'print 1\r\nprint "я😀" +'))
    assert_parser_error(client.expect_diagnostics(uri, 1), 1, 12)
    client.shutdown()


def editor_features(client, directory, encoding):
    initialize(client, encoding)
    path = directory / "main.flu"
    path.write_text("print 0")
    uri = path.as_uri()
    library = directory / "math lib.flu"
    library.write_text("function square(x) -> x * x end")
    doc = {"textDocument": {"uri": uri}}

    def position(line, character):
        return {**doc, "position": {"line": line, "character": character}}

    options = {**doc, "options": {"tabSize": 2, "insertSpaces": True}}
    text = ('using "math lib.flu"\r\n'
            'using native "dummy"\r\n'
            ' function local(x,y)->\r\n'
            'when x>=- 1\r\n'
            ' print "я😀" + 2\r\n'
            'otherwise\r\n'
            'print x+y // keep + as written\r\n'
            'end\r\n'
            'return x+y\r\n'
            'end\r\n'
            'print local(1,2)')
    client.send(open_document(uri, 1, text))
    assert client.expect_diagnostics(uri, 1) == []
    definition = client.request("definition", position(0, 9))
    assert definition is not None, definition
    target = urlparse(definition["uri"])
    assert target.scheme == "file" and not target.netloc, definition
    assert Path(url2pathname(target.path)).samefile(library), definition
    assert definition["range"] == {
        bound: {"line": 0, "character": 0} for bound in ("start", "end")
    }, definition
    assert client.request("definition", position(1, 15)) is None
    assert {"label": "local", "kind": 3} in client.request("completion", position(10, 8))
    assert client.request("completion", position(4, 8)) == []
    assert client.request("completion", position(6, 18)) == []
    assert client.request("hover", position(2, 11))["contents"]["value"] == "function local(x,y)"
    assert "выводит" in client.request("hover", position(4, 2))["contents"]["value"]

    data = client.request("semanticTokens/full", doc)["data"]
    decoded = []
    line = col = 0
    for i in range(0, len(data), 5):
        delta_line, delta_col, length, kind, modifiers = data[i:i+5]
        line += delta_line
        col = delta_col if delta_line else col + delta_col
        decoded.append((line, col, length, kind, modifiers))
    string_length = {"utf-8": 8, "utf-16": 5, "utf-32": 4}[encoding]
    assert (2, 10, 5, 3, 0) in decoded, decoded
    assert (4, 7, string_length, 1, 0) in decoded, decoded
    assert (4, 10 + string_length, 1, 2, 0) in decoded, decoded

    formatted = ('using "math lib.flu"\r\n'
                 'using native "dummy"\r\n'
                 'function local(x, y) ->\r\n'
                 '  when x >= -1\r\n'
                 '    print "я😀" + 2\r\n'
                 '  otherwise\r\n'
                 '    print x+y // keep + as written\r\n'
                 '  end\r\n'
                 '  return x + y\r\n'
                 'end\r\n'
                 'print local(1, 2)')
    edits = client.request("formatting", options)
    assert len(edits) == 1 and edits[0]["newText"] == formatted, edits
    assert edits[0]["range"]["end"] == {"line": 10, "character": 16}, edits
    assert path.read_text() == "print 0"
    client.send(change_document(uri, 2, {"text": formatted}))
    assert client.expect_diagnostics(uri, 2) == []
    assert client.request("formatting", options) == []

    client.send(change_document(uri, 3, {"text": "fu"}))
    assert_parser_error(client.expect_diagnostics(uri, 3), 0, 2)
    assert client.request("completion", position(0, 2)) == [{"label": "function", "kind": 14}]
    assert client.request("formatting", options) == []
    assert client.request("semanticTokens/full", doc) == {"data": []}
    client.shutdown()


def invalid_header(client, _directory):
    client.send(b"Content-Length: 2\r\nContent-Length: 2\r\n\r\n{}")
    client.expect_error(None, -32700)
    assert client.receive() is None
    assert client.process.wait(timeout=3) == 1


def truncated_body(client, _directory):
    client.send(b"Content-Length: 9\r\n\r\n{}")
    client.process.stdin.close()
    assert client.receive() is None
    assert client.process.wait(timeout=3) == 1


def exit_without_shutdown(client, _directory):
    client.send(message("exit"))
    assert client.receive() is None
    assert client.process.wait(timeout=3) == 1


def run(command, scenario, *, framing_error=False):
    with tempfile.TemporaryDirectory() as name:
        directory = Path(name)
        with subprocess.Popen(
            command, cwd=directory, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        ) as process:
            try:
                scenario(Client(process), directory)
                stderr = process.stderr.read()
                if framing_error:
                    assert stderr.startswith(b"fluora-lsp:"), stderr
                else:
                    assert stderr == b"", stderr
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait(timeout=3)


if __name__ == "__main__":
    executable = str(Path(sys.argv[1]).resolve())
    command = [executable, *sys.argv[2:]]
    run(command, lifecycle)
    run(command, utf8_and_native)
    run(command, utf32_and_invalid_frames)
    for encoding in ("utf-8", "utf-16", "utf-32"):
        run(command, lambda client, directory: editor_features(client, directory, encoding))
    run(command, invalid_header, framing_error=True)
    run(command, truncated_body, framing_error=True)
    run(command, exit_without_shutdown)
