package fluora.lsp.server;

import java.util.HashMap;
import java.util.Map;

final class DocumentStore {
  record Document(int version, SourceText source) {}

  private final Map<String, Document> documents = new HashMap<>();

  Document get(String uri) {
    return documents.get(uri);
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
    var document = new Document(version, new SourceText(text));
    documents.put(uri, document);
    return document;
  }
}
