package fluora.lsp.server;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

final class DocumentStore {
  record Document(String uri, int version, SourceText source) {}

  private final Map<String, Document> documents = new LinkedHashMap<>();

  Document get(String uri) {
    return documents.get(uri);
  }

  Iterable<Document> openDocuments() {
    return documents.values();
  }

  Document getFile(Path path) {
    var exact = documents.get(path.toUri().toASCIIString());
    if (exact != null) {
      return exact;
    }
    for (var document : documents.values()) {
      if (path.equals(SymbolIndex.canonicalPath(document.uri()))) {
        return document;
      }
    }
    return null;
  }

  Document open(String uri, int version, String text) {
    if (documents.containsKey(uri)) {
      return null;
    }
    return replace(uri, version, text);
  }

  Document change(String uri, int version, String text) {
    Document previous = documents.get(uri);
    if (previous == null || version <= previous.version()) {
      return null;
    }
    return replace(uri, version, text);
  }

  boolean close(String uri) {
    return documents.remove(uri) != null;
  }

  private Document replace(String uri, int version, String text) {
    var document = new Document(uri, version, new SourceText(text));
    documents.put(uri, document);
    return document;
  }
}
