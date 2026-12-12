package fluora.lsp.server;

import fluora.lsp.NativeAnalyzer;
import fluora.lsp.ParseStatus;
import java.io.BufferedInputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class Main {
  private Main() {}

  public static void main(String[] args) {
    System.exit(run(args));
  }

  private static int run(String[] args) {
    if (args.length == 1 && "--version".equals(args[0])) {
      System.out.println("fluora-lsp " + BuildInfo.VERSION + " (FluoraCore " + BuildInfo.CORE_REVISION + ")");
      return 0;
    }
    try {
      if (args.length == 1 && "--check-core".equals(args[0])) {
        var result = NativeAnalyzer.analyze("print 42".getBytes(StandardCharsets.UTF_8), false);
        return result.status() == ParseStatus.COMPLETE ? 0 : 1;
      }
      if (args.length != 0) {
        System.err.println("Использование: fluora-lsp [--version | --check-core]");
        return 1;
      }

      // Поток дескриптора сообщает об ошибках записи, которые System.out скрывает
      var transport = new StdioTransport(new BufferedInputStream(System.in),
          new FileOutputStream(FileDescriptor.out));
      return new Server().run(transport);
    } catch (IOException | RuntimeException | LinkageError failure) {
      System.err.println("fluora-lsp: внутренняя ошибка сервера");
      return 1;
    }
  }
}
