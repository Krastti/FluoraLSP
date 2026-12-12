package fluora.lsp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Вход JNI для синтаксического анализа одного снимка исходника. */
public final class NativeAnalyzer {
  static {
    System.loadLibrary("fluora_lsp_jni");
  }

  private NativeAnalyzer() {}

  /** Возвращает данные разбора UTF-8. Режимы Main и Library задаются false и true. */
  public static native AnalysisResult analyze(byte[] sourceUtf8, boolean library);

  /** Проверяет, занимает ли один токен-идентификатор весь переданный UTF-8. */
  public static native boolean isValidIdentifier(byte[] nameUtf8);

  /** Проверяет сохранность структуры, литералов, комментариев и порядка импортов. */
  public static native boolean preservesStructure(
      byte[] originalUtf8, byte[] formattedUtf8, boolean library);

  // JNI передаёт обычный UTF-8. Java декодирует строки и владеет данными снимка
  private static AnalysisResult createResult(
      byte[] errorUtf8, boolean lexerError, byte[][] pathsUtf8, boolean[] nativeImports) {
    if (errorUtf8 != null) {
      var stage = lexerError ? Diagnostic.Stage.LEXER : Diagnostic.Stage.PARSER;
      var diagnostic = new Diagnostic(lexerError ? "lexer" : "parser", stage,
          new String(errorUtf8, StandardCharsets.UTF_8), null);
      return new AnalysisResult(ParseStatus.FAILED, List.of(diagnostic), List.of(),
          List.of(), List.of(), List.of(), List.of(), List.of());
    }

    var imports = new ArrayList<ImportDirective>(pathsUtf8.length);
    for (int i = 0; i < pathsUtf8.length; ++i) {
      var kind = nativeImports[i] ? ImportDirective.Kind.USING_NATIVE : ImportDirective.Kind.USING;
      imports.add(new ImportDirective(kind, new String(pathsUtf8[i], StandardCharsets.UTF_8), null));
    }
    return new AnalysisResult(ParseStatus.COMPLETE, List.of(), List.of(),
        List.of(), List.of(), List.of(), List.of(), imports);
  }
}
