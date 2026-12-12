package fluora.lsp.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

final class StdioTransport {
  private static final int MAX_HEADER_BYTES = 8192;
  private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

  enum Status { MESSAGE, END_OF_STREAM, INVALID_HEADER, TRUNCATED_BODY, UNSUPPORTED_ENCODING }

  record Frame(Status status, byte[] body) {
    Frame(Status status) {
      this(status, null);
    }
  }

  private final InputStream input;
  private final OutputStream output;

  StdioTransport(InputStream input, OutputStream output) {
    this.input = input;
    this.output = output;
  }

  Frame read() throws IOException {
    int length = -1;
    boolean utf8 = true;
    int headerBytes = 0;
    var line = new ByteArrayOutputStream();
    while (true) {
      int next = input.read();
      if (next == -1) {
        return new Frame(headerBytes == 0 ? Status.END_OF_STREAM : Status.INVALID_HEADER);
      }
      if (++headerBytes > MAX_HEADER_BYTES) {
        return new Frame(Status.INVALID_HEADER);
      }
      if (next != '\n') {
        line.write(next);
        continue;
      }

      String header = line.toString(StandardCharsets.ISO_8859_1);
      if (!header.endsWith("\r")) {
        return new Frame(Status.INVALID_HEADER);
      }
      if (header.length() == 1) {
        break;
      }
      int colon = header.indexOf(':');
      if (colon <= 0) {
        return new Frame(Status.INVALID_HEADER);
      }
      String name = header.substring(0, colon);
      String value = trimHeader(header.substring(colon + 1, header.length() - 1));
      if ("Content-Length".equalsIgnoreCase(name)) {
        if (length >= 0 || value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
          return new Frame(Status.INVALID_HEADER);
        }
        try {
          length = Integer.parseInt(value);
        } catch (NumberFormatException error) {
          return new Frame(Status.INVALID_HEADER);
        }
        if (length > MAX_BODY_BYTES) {
          return new Frame(Status.INVALID_HEADER);
        }
      } else if ("Content-Type".equalsIgnoreCase(name)) {
        utf8 = utf8 && supportsEncoding(value);
      }
      line.reset();
    }

    if (length < 0) {
      return new Frame(Status.INVALID_HEADER);
    }
    byte[] body = input.readNBytes(length);
    if (body.length != length) {
      return new Frame(Status.TRUNCATED_BODY);
    }
    return new Frame(utf8 ? Status.MESSAGE : Status.UNSUPPORTED_ENCODING, body);
  }

  private static String trimHeader(String header) {
    int start = 0;
    int end = header.length();
    while (start < end && (header.charAt(start) == ' ' || header.charAt(start) == '\t')) {
      ++start;
    }
    while (end > start && (header.charAt(end - 1) == ' ' || header.charAt(end - 1) == '\t')) {
      --end;
    }
    return header.substring(start, end);
  }

  // Content-Type допускает несколько параметров, а charset может быть заключён в кавычки
  private static boolean supportsEncoding(String contentType) {
    String[] parameters = contentType.split(";");
    for (int i = 1; i < parameters.length; ++i) {
      String parameter = parameters[i];
      int equals = parameter.indexOf('=');
      if (equals < 0 || !"charset".equalsIgnoreCase(trimHeader(parameter.substring(0, equals)))) {
        continue;
      }
      String value = trimHeader(parameter.substring(equals + 1));
      if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
        value = value.substring(1, value.length() - 1);
      }
      if (!"utf-8".equalsIgnoreCase(value) && !"utf8".equalsIgnoreCase(value)) {
        return false;
      }
    }
    return true;
  }

  void write(String json) throws IOException {
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    output.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    output.write(body);
    output.flush();
  }
}
