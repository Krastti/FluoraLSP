package fluora.lsp.server;

import static fluora.lsp.server.JsonRpc.error;
import static fluora.lsp.server.JsonRpc.field;
import static fluora.lsp.server.JsonRpc.integer;
import static fluora.lsp.server.JsonRpc.notification;
import static fluora.lsp.server.JsonRpc.object;
import static fluora.lsp.server.JsonRpc.result;
import static fluora.lsp.server.JsonRpc.string;
import static fluora.lsp.server.JsonRpc.stringField;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import fluora.lsp.SourceRange;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayDeque;
import java.util.List;

final class Server {
  private static final int PARSE_ERROR = -32700;
  private static final int INVALID_REQUEST = -32600;
  private static final int METHOD_NOT_FOUND = -32601;
  private static final int INVALID_PARAMS = -32602;
  private static final int SERVER_NOT_INITIALIZED = -32002;

  private enum Phase { INITIAL, AWAITING_INITIALIZED, RUNNING, SHUTDOWN }

  private final DocumentStore documents = new DocumentStore();
  private final ArrayDeque<JsonObject> pending = new ArrayDeque<>();
  private boolean exitRequested;
  private boolean diagnosticRelatedInformation;
  private boolean completionSnippets;
  private Phase phase = Phase.INITIAL;
  private SourceText.Encoding encoding = SourceText.Encoding.UTF16;

  int run(StdioTransport transport) throws IOException {
    while (true) {
      var frame = transport.read();
      switch (frame.status()) {
        case END_OF_STREAM -> {
          return 1;
        }
        case TRUNCATED_BODY, INVALID_HEADER -> {
          System.err.println("fluora-lsp: повреждено обрамление сообщения LSP");
          if (frame.status() == StdioTransport.Status.INVALID_HEADER) {
            transport.write(JsonRpc.serialize(error(null, PARSE_ERROR, "Invalid LSP header")));
          }
          return 1;
        }
        case UNSUPPORTED_ENCODING ->
            transport.write(JsonRpc.serialize(error(null, PARSE_ERROR, "Expected UTF-8 content")));
        case MESSAGE -> {
          JsonElement message;
          try {
            message = JsonRpc.parse(frame.body());
          } catch (CharacterCodingException | JsonParseException invalid) {
            transport.write(JsonRpc.serialize(error(null, PARSE_ERROR, "Invalid JSON")));
            continue;
          }
          JsonObject response = dispatch(message);
          if (response != null) {
            transport.write(JsonRpc.serialize(response));
          }
          while (!pending.isEmpty()) {
            transport.write(JsonRpc.serialize(pending.removeFirst()));
          }
          if (exitRequested) {
            return phase == Phase.SHUTDOWN ? 0 : 1;
          }
        }
      }
    }
  }

  private JsonObject dispatch(JsonElement message) {
    JsonElement id = field(message, "id");
    if (id != null && string(id) == null && integer(id) == null) {
      return error(null, INVALID_REQUEST, "Invalid request ID");
    }
    String method = stringField(message, "method");
    if (!"2.0".equals(stringField(message, "jsonrpc")) || method == null) {
      return error(id, INVALID_REQUEST, "Invalid JSON-RPC request");
    }

    JsonElement params = field(message, "params");
    boolean emptyLifecycleParams = ("shutdown".equals(method) || "exit".equals(method))
        && params != null && params.isJsonNull();
    if (params != null && !params.isJsonObject() && !params.isJsonArray() && !emptyLifecycleParams) {
      return id == null ? null : error(id, INVALID_PARAMS, "Expected structured params");
    }
    return id == null ? notify(method, params) : request(id, method, params);
  }

  private JsonObject request(JsonElement id, String method, JsonElement params) {
    if (phase == Phase.SHUTDOWN) {
      return error(id, INVALID_REQUEST, "Server has shut down");
    }
    if ("initialize".equals(method)) {
      return phase == Phase.INITIAL
          ? initialize(id, params)
          : error(id, INVALID_REQUEST, "Server is already initialized");
    }
    if (phase == Phase.INITIAL) {
      return error(id, SERVER_NOT_INITIALIZED, "Server not initialized");
    }
    if ("shutdown".equals(method)) {
      if (params != null && !params.isJsonNull()) {
        return error(id, INVALID_PARAMS, "shutdown takes no params");
      }
      phase = Phase.SHUTDOWN;
      return result(id, JsonNull.INSTANCE);
    }
    return switch (method) {
      case "textDocument/completion", "textDocument/hover", "textDocument/definition",
          "textDocument/formatting", "textDocument/semanticTokens/full" ->
          editorRequest(id, method, params);
      default -> error(id, METHOD_NOT_FOUND, "Method not found");
    };
  }

  private JsonObject editorRequest(JsonElement id, String method, JsonElement params) {
    if (phase != Phase.RUNNING) {
      return error(id, SERVER_NOT_INITIALIZED, "Server not initialized");
    }
    String uri = stringField(field(params, "textDocument"), "uri");
    if (uri == null || uri.isEmpty()) {
      return error(id, INVALID_PARAMS, "Expected document URI");
    }
    var document = documents.get(uri);
    if (document == null) {
      return error(id, INVALID_PARAMS, "Document is not open");
    }
    var source = document.source();
    if (method.equals("textDocument/semanticTokens/full")) {
      var symbols = SymbolIndex.build(documents, uri, source);
      return result(id, object("data", EditorFeatures.semanticTokens(source, symbols, encoding)));
    }
    if (method.equals("textDocument/formatting")) {
      var options = field(params, "options");
      var tabSize = integer(field(options, "tabSize"));
      var insertSpaces = field(options, "insertSpaces");
      if (tabSize == null || tabSize < 1 || tabSize > 32 || insertSpaces == null
          || !insertSpaces.isJsonPrimitive() || !insertSpaces.getAsJsonPrimitive().isBoolean()) {
        return error(id, INVALID_PARAMS, "Expected formatting options with tabSize from 1 to 32");
      }
      var formatted = DocumentFormatter.format(source, insertSpaces.getAsBoolean() ? " ".repeat(tabSize) : "\t");
      var edits = new JsonArray();
      if (formatted != null) {
        edits.add(object("range", range(source, new SourceRange(0, source.byteLength())), "newText", formatted));
      }
      return result(id, edits);
    }
    var position = field(params, "position");
    var line = integer(field(position, "line"));
    var character = integer(field(position, "character"));
    int offset = line == null || character == null ? -1
        : source.toOffset(new SourceText.Position(line, character), encoding);
    if (offset < 0) {
      return error(id, INVALID_PARAMS, "Invalid document position");
    }
    if (method.equals("textDocument/completion")) {
      var items = new JsonArray();
      var symbols = SymbolIndex.build(documents, uri, source);
      for (var item : EditorFeatures.complete(source, symbols, offset, source.lineStart(line),
          source.lineEnd(line), completionSnippets)) {
        var completion = object("label", item.label(), "kind", item.kind());
        if (item.edit() != null) {
          completion.add("textEdit", object("range", range(source, item.edit()), "newText", item.newText()));
        }
        if (item.snippet()) {
          completion.addProperty("filterText", item.filterText());
          completion.addProperty("insertTextFormat", 2);
        }
        items.add(completion);
      }
      return result(id, items);
    }
    if (method.equals("textDocument/hover")) {
      var symbols = SymbolIndex.build(documents, uri, source);
      var help = EditorFeatures.hover(source, symbols, offset);
      return result(id, help == null ? JsonNull.INSTANCE : object(
          "contents", object("kind", "plaintext", "value", help.text()), "range", range(source, help.range())));
    }
    var target = EditorFeatures.importTarget(source, documents, uri, offset);
    var start = position(new SourceText.Position(0, 0));
    return result(id, target == null ? JsonNull.INSTANCE :
        object("uri", target, "range", object("start", start, "end", start)));
  }

  private JsonObject range(SourceText source, SourceRange range) {
    var start = source.toPosition(range.startByte(), encoding);
    var end = source.toPosition(range.endByte(), encoding);
    return start == null || end == null ? null : object("start", position(start), "end", position(end));
  }

  private static JsonObject position(SourceText.Position position) {
    return object("line", position.line(), "character", position.character());
  }

  private JsonObject initialize(JsonElement id, JsonElement params) {
    JsonElement capabilities = field(params, "capabilities");
    JsonElement processId = field(params, "processId");
    if (capabilities == null || !capabilities.isJsonObject() || processId == null
        || (!processId.isJsonNull() && integer(processId) == null)) {
      return error(id, INVALID_PARAMS, "Expected capabilities and processId");
    }

    JsonElement general = field(capabilities, "general");
    if (general != null && !general.isJsonObject()) {
      return error(id, INVALID_PARAMS, "Expected general capabilities");
    }
    JsonElement offered = field(general, "positionEncodings");
    if (offered != null) {
      if (!offered.isJsonArray()) {
        return error(id, INVALID_PARAMS, "Expected a list of position encodings");
      }
      for (JsonElement entry : offered.getAsJsonArray()) {
        if (string(entry) == null) {
          return error(id, INVALID_PARAMS, "Invalid position encoding");
        }
      }
      encoding = chooseEncoding(offered.getAsJsonArray());
    }
    var diagnosticCapabilities = field(field(capabilities, "textDocument"), "publishDiagnostics");
    var related = field(diagnosticCapabilities, "relatedInformation");
    diagnosticRelatedInformation = related != null && related.isJsonPrimitive()
        && related.getAsJsonPrimitive().isBoolean() && related.getAsBoolean();
    var completionItem = field(field(field(capabilities, "textDocument"), "completion"), "completionItem");
    var snippetSupport = field(completionItem, "snippetSupport");
    completionSnippets = snippetSupport != null && snippetSupport.isJsonPrimitive()
        && snippetSupport.getAsJsonPrimitive().isBoolean() && snippetSupport.getAsBoolean();
    phase = Phase.AWAITING_INITIALIZED;
    return result(id, object(
        "capabilities", object("positionEncoding", encoding.name,
            "textDocumentSync", object("openClose", true, "change", 1),
            "completionProvider", object("triggerCharacters", List.of(".")), "hoverProvider", true, "definitionProvider", true,
            "documentFormattingProvider", true, "semanticTokensProvider",
            object("legend", object("tokenTypes", EditorFeatures.TOKEN_TYPES, "tokenModifiers", new JsonArray()),
                "full", true)),
        "serverInfo", object("name", "fluora-lsp")));
  }

  private static SourceText.Encoding chooseEncoding(JsonArray offered) {
    for (JsonElement entry : offered) {
      for (var candidate : SourceText.Encoding.values()) {
        if (candidate.name.equals(entry.getAsString())) {
          return candidate;
        }
      }
    }
    return SourceText.Encoding.UTF16;
  }

  private JsonObject notify(String method, JsonElement params) {
    if ("exit".equals(method) && (params == null || params.isJsonNull())) {
      exitRequested = true;
      return null;
    }
    if ("initialized".equals(method) && phase == Phase.AWAITING_INITIALIZED
        && params != null && params.isJsonObject()) {
      phase = Phase.RUNNING;
      return null;
    }
    return phase == Phase.RUNNING ? synchronize(method, params) : null;
  }

  private JsonObject synchronize(String method, JsonElement params) {
    JsonElement item = field(params, "textDocument");
    String uri = stringField(item, "uri");
    if (uri == null || uri.isEmpty()) {
      return null;
    }
    if ("textDocument/didClose".equals(method)) {
      if (!documents.close(uri)) {
        return null;
      }
      affectedDiagnostics(uri);
      return notification("textDocument/publishDiagnostics", object("uri", uri, "diagnostics", new JsonArray()));
    }

    Integer version = integer(field(item, "version"));
    if (version == null) {
      return null;
    }
    var document = switch (method) {
      case "textDocument/didOpen" -> {
        String text = stringField(item, "text");
        yield text != null && stringField(item, "languageId") != null
            ? documents.open(uri, version, text) : null;
      }
      case "textDocument/didChange" -> {
        String text = fullChange(field(params, "contentChanges"));
        yield text != null ? documents.change(uri, version, text) : null;
      }
      default -> null;
    };
    if (document == null) {
      return null;
    }
    affectedDiagnostics(uri);
    return diagnostics(document, SymbolIndex.build(documents, uri, document.source()));
  }

  // Полные замены применяются по порядку, поэтому снимок содержит текст последней замены
  private static String fullChange(JsonElement changes) {
    if (changes == null || !changes.isJsonArray()) {
      return null;
    }
    String text = null;
    for (JsonElement change : changes.getAsJsonArray()) {
      text = stringField(change, "text");
      if (text == null || field(change, "range") != null || field(change, "rangeLength") != null) {
        return null;
      }
    }
    return text;
  }

  // Буфер библиотеки может изменить диагностику другого открытого файла до сохранения
  private void affectedDiagnostics(String changedUri) {
    for (var document : documents.openDocuments()) {
      if (!document.uri().equals(changedUri)) {
        var index = SymbolIndex.build(documents, document.uri(), document.source());
        if (index.dependsOn(changedUri)) {
          pending.add(diagnostics(document, index));
        }
      }
    }
  }

  private JsonObject diagnostics(DocumentStore.Document document, SymbolIndex symbols) {
    var source = document.source();
    var entries = new JsonArray();
    // Последовательный цикл анализирует и публикует одну версию до чтения следующего сообщения
    for (var diagnostic : source.analyze().diagnostics()) {
      var location = diagnostic.range() == null ? null : range(source, diagnostic.range());
      if (location == null) {
        location = range(source, new SourceRange(0, 0));
      }
      var item = object("range", location, "severity", 1, "source", "FluoraCore",
          "code", diagnostic.code(), "message", diagnostic.message());
      if (diagnostic.relatedRange() != null) {
        addRelated(item, new SymbolIndex.Related(document.uri(), source, diagnostic.relatedRange(),
            "Связанный токен"));
      }
      entries.add(item);
    }
    for (var problem : symbols.problems()) {
      var location = range(source, problem.range());
      if (location != null) {
        var item = object("range", location, "severity", 1, "source", "Fluora LSP",
            "code", problem.code(), "message", problem.message());
        addRelated(item, problem.related());
        entries.add(item);
      }
    }
    return notification("textDocument/publishDiagnostics",
        object("uri", document.uri(), "version", document.version(), "diagnostics", entries));
  }

  private void addRelated(JsonObject diagnostic, SymbolIndex.Related related) {
    if (!diagnosticRelatedInformation || related == null) {
      return;
    }
    var location = range(related.source(), related.range());
    if (location == null) {
      return;
    }
    var entries = new JsonArray();
    entries.add(object("location", object("uri", related.uri(), "range", location), "message", related.message()));
    diagnostic.add("relatedInformation", entries);
  }
}
