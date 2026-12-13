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


def initialize(client, encoding=None, *, related=False, snippets=False):
    capabilities = {}
    if encoding:
        capabilities = {"general": {"positionEncodings": [encoding, "utf-16"]}}
    if related:
        capabilities["textDocument"] = {"publishDiagnostics": {"relatedInformation": True}}
    if snippets:
        capabilities.setdefault("textDocument", {})["completion"] = {"completionItem": {"snippetSupport": True}}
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
        "completionProvider": {"triggerCharacters": ["."]},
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
    assert error["range"]["end"] == {"line": line, "character": character}, error
    start = error["range"]["start"]
    assert start["line"] == line and start["character"] in {max(0, character - 1), character}, error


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
    fixed = change_document(uri, 4, {"text": "print result +"},
                            {"text": "remember result = 1\r\nprint result + 1"})
    client.send(stale + incremental + fixed)
    assert client.expect_diagnostics(uri, 4) == []

    client.send(change_document(uri, 5, {"text": "print result +"}))
    errors = client.expect_diagnostics(uri, 5)
    assert_parser_error(errors, 0, 14)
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
    diagnostic = client.expect_diagnostics(uri, 3)
    assert len(diagnostic) == 1 and diagnostic[0]["code"] == "parser", diagnostic
    assert client.request("completion", position(0, 2)) == [{"label": "function", "kind": 14}]
    assert client.request("formatting", options) == []
    assert client.request("semanticTokens/full", doc) == {"data": []}
    client.shutdown()


def context_and_semantics(client, directory, encoding):
    initialize(client, encoding, related=True)
    file = directory / "main.flu"
    file.write_text("print 0")
    uri = file.as_uri()
    doc = {"textDocument": {"uri": uri}}
    version = 0

    def snapshot(text):
        nonlocal version
        version += 1
        payload = open_document(uri, version, text) if version == 1 else change_document(uri, version, {"text": text})
        client.send(payload)
        return client.expect_diagnostics(uri, version)

    def complete(line, col):
        result = client.request("completion", {**doc, "position": {"line": line, "character": col}})
        return [item["label"] for item in result]

    def range_at(line, start, end):
        return {"start": {"line": line, "character": start}, "end": {"line": line, "character": end}}

    errors = snapshot("print 1 +")
    assert_parser_error(errors, 0, 9)
    assert not ({"break", "continue", "otherwise", "end", "using"} & set(complete(0, 9)))
    snapshot("print 1 + wh")
    assert complete(0, 12) == []
    errors = snapshot("print (1 + 2")
    assert_parser_error(errors, 0, 12)
    assert errors[0]["relatedInformation"][0]["location"] == {"uri": uri, "range": range_at(0, 6, 7)}, errors

    assert snapshot("print 1 + 2") == []
    assert client.request("semanticTokens/full", doc)["data"]
    assert "break" not in complete(0, 0)
    snapshot("repeat while 1 < 2\n  \nend")
    assert "break" in complete(1, 2) and "continue" in complete(1, 2)
    snapshot("when 1 < 2\n  \nend")
    assert "otherwise" in complete(1, 2)
    snapshot("when 1 < 2\notherwise\n  \nend")
    assert "otherwise" not in complete(2, 2)

    for partial in ("", "fi", ""):
        snapshot("function first(x) -> x end\nprint " + partial)
        assert complete(1, 6 + len(partial)).count("first") == 1
    snapshot("print fi")
    assert "first" not in complete(0, 8)
    error_text = "print 1 +\r\nprint 2 +"
    errors = snapshot(error_text)
    assert len(errors) == 2, errors
    for line, error in enumerate(errors):
        assert_parser_error([error], line, 9)
    errors = snapshot("print 1 + 2\r\nprint 2 +")
    assert_parser_error(errors, 1, 9)
    assert snapshot("print 1 + 2\r\nprint 2 + 3") == []
    snapshot("print 1 +\nfunction foo(x) -> x end\nprint fo")
    assert complete(2, 8).count("foo") == 1

    assert snapshot("remember outer = 1\nfunction f(x) -> x + outer end\n"
                    "function g(y) -> y end\nprint outer") == []
    assert "x" in complete(1, 17) and "y" not in complete(1, 17)
    assert "y" in complete(2, 17) and "x" not in complete(2, 17)
    assert "x" not in complete(3, 6)
    assert snapshot("remember x = 1\nfunction f(x) -> x end\nfunction g(x) -> x end\nprint x") == []
    assert snapshot("remember x = 1\nfunction f() ->\n global x\n remember x = x + 1\n return x\nend\nprint f()") == []
    assert snapshot("function f() ->\n remember local = 1\n return local\nend\nprint f()") == []
    snapshot("function f() ->\n remember local = 1\n print 1 +\n return local\nend\nprint lo")
    assert "local" not in complete(5, 8)
    errors = snapshot("function f(x) -> x end\nprint x")
    assert len(errors) == 1 and errors[0]["code"] == "unknown-name", errors
    assert errors[0]["range"] == range_at(1, 6, 7), errors
    errors = snapshot('print "я😀" + unknownName')
    col = {"utf-8": 17, "utf-16": 14, "utf-32": 13}[encoding]
    assert len(errors) == 1 and errors[0]["range"] == range_at(0, col, col + 11), errors
    assert snapshot('using "not-found.flu"\nprint unknownName') == []
    snapshot("print x.unknown")
    assert complete(0, 15) == []
    snapshot('print "foo" // comment')
    assert complete(0, 20) == []

    for arguments in ("", "1", "1, 2"):
        errors = snapshot("function square(x) -> x * x end\nprint square(" + arguments + ")")
        if arguments == "1":
            assert errors == [], errors
        else:
            assert len(errors) == 1 and errors[0]["code"] == "wrong-argument-count", errors
            assert errors[0]["range"] == range_at(1, 6, 12), errors
            assert errors[0]["relatedInformation"][0]["location"] == {
                "uri": uri, "range": range_at(0, 9, 15),
            }, errors
    errors = snapshot("const value = 1\nconst value = 2")
    assert len(errors) == 1 and errors[0]["code"] == "duplicate-declaration", errors
    assert file.read_text() == "print 0"

    library = directory / "math lib.flu"
    library.write_text("function square(x) -> x * x end")
    library_uri = library.as_uri()
    assert snapshot('using "math lib.flu"\nprint square(1)') == []
    client.send(open_document(library_uri, 1, "function square(x, y) -> x * y end"))
    assert client.expect_diagnostics(library_uri, 1) == []
    errors = client.expect_diagnostics(uri, version)
    assert len(errors) == 1 and errors[0]["code"] == "wrong-argument-count", errors
    assert errors[0]["relatedInformation"][0]["location"]["uri"] == library_uri, errors
    client.send(change_document(library_uri, 2, {"text": "function square(x) -> x end"}))
    assert client.expect_diagnostics(library_uri, 2) == []
    assert client.expect_diagnostics(uri, version) == []
    client.send(change_document(library_uri, 3, {"text": "function square(x, y) -> x * y end"}))
    assert client.expect_diagnostics(library_uri, 3) == []
    assert [e["code"] for e in client.expect_diagnostics(uri, version)] == ["wrong-argument-count"]
    client.send(message("textDocument/didClose", params={"textDocument": {"uri": library_uri}}))
    assert client.expect_diagnostics(library_uri) == []
    assert client.expect_diagnostics(uri, version) == []
    assert library.read_text() == "function square(x) -> x * x end"
    client.shutdown()


def typing_features(client, directory, encoding):
    initialize(client, encoding, snippets=True)
    file = directory / "edit.flu"
    uri = file.as_uri()
    version = 0

    def snapshot(text):
        nonlocal version
        version += 1
        client.send(open_document(uri, version, text) if version == 1
                    else change_document(uri, version, {"text": text}))
        return client.expect_diagnostics(uri, version)

    def complete(line, col):
        return client.request("completion", {"textDocument": {"uri": uri},
            "position": {"line": line, "character": col}})

    for partial, keyword, inserted, valid in (
        ("fu", "function", "function ${1:name}(${2:x}) ->\n\treturn ${3:0}\nend$0",
         "function name(x) ->\n  return 0\nend"),
        ("wh", "when", "when ${1:1 < 2}\n\t$0\nend", "when 1 < 2\n  print 0\nend"),
        ("re", "repeat", "repeat while ${1:1 < 2}\n\t$0\nend", "repeat while 1 < 2\n  break\nend"),
        ("fo", "for", "for ${1:i} in range(${2:10})\n\t$0\nend", "for i in range(10)\n  print i\nend"),
    ):
        snapshot(partial)
        items = complete(0, 2)
        assert {"label": keyword, "kind": 14} in items, items
        snippets = [item for item in items if item.get("insertTextFormat") == 2]
        assert len(snippets) == 1 and snippets[0]["filterText"] == keyword, items
        assert snippets[0]["textEdit"] == {"newText": inserted, "range": {
            "start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 2}}}, items
        assert snapshot(valid) == [], valid

    for text, col in [('print "fu"', 9), ('// fu', 5), ('print fu', 8), ('function f() -> 0 end', 8)]:
        snapshot(text)
        assert not any(item.get("insertTextFormat") == 2 for item in complete(0, col)), text

    shape = "struct Point\n  x\n  y = 0\nend\n"
    prefix = shape + "remember p = Point(2)\n"
    snapshot(prefix + "print p.")
    fields = complete(5, 8)
    assert [(item["label"], item["kind"]) for item in fields] == [("x", 5), ("y", 5)], fields
    assert fields[0]["textEdit"] == {"newText": "x", "range": {
        "start": {"line": 5, "character": 8}, "end": {"line": 5, "character": 8}}}, fields
    snapshot(prefix + "print p.xy")
    fields = complete(5, 9)
    assert [item["label"] for item in fields] == ["x"], fields
    assert fields[0]["textEdit"]["range"]["end"] == {"line": 5, "character": 10}, fields
    snapshot(prefix + 'print "я😀" + p.')
    col = {"utf-8": 19, "utf-16": 16, "utf-32": 15}[encoding]
    assert [item["label"] for item in complete(5, col)] == ["x", "y"]
    for text in (shape + "print missing.", prefix + "print p.x.",
                 prefix + "remember p = 1\nprint p.",
                 prefix + "when 1 < 2\n  remember p = 1\nend\nprint p.",
                 prefix + "print p.zz", prefix + "// p.", prefix + 'print "p."'):
        lines = text.splitlines()
        snapshot(text)
        line = lines[-1]
        assert complete(len(lines) - 1, len(line) - int(line.endswith('"'))) == [], text

    snapshot(shape + "function f() ->\n  remember p = Point(2)\n  return p.\nend")
    assert [item["label"] for item in complete(6, 11)] == ["x", "y"]
    snapshot(prefix + "function f(p) ->\n  return p.\nend")
    assert complete(6, 11) == []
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
        run(command, lambda client, directory: context_and_semantics(client, directory, encoding))
        run(command, lambda client, directory: typing_features(client, directory, encoding))
    run(command, invalid_header, framing_error=True)
    run(command, truncated_body, framing_error=True)
    run(command, exit_without_shutdown)
