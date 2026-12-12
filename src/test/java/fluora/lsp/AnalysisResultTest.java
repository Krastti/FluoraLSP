package fluora.lsp;

import java.util.ArrayList;
import java.util.List;

public final class AnalysisResultTest {
  public static void main(String[] args) {
    copiesFactsFromMutableLists();
    preservesMissingRangesAndIncompleteCalls();
    rejectsReversedByteRanges();
  }

  private static void copiesFactsFromMutableLists() {
    var tokens = new ArrayList<>(List.of(new Token("Identifier", new SourceRange(0, 6))));
    var parameters = new ArrayList<>(List.of(
        new Declaration.Parameter("value", new SourceRange(7, 12))));
    var declarations = new ArrayList<>(List.of(
        new Declaration("square", Declaration.Kind.FUNCTION, 0,
            new SourceRange(0, 13), new SourceRange(0, 6), parameters, null)));
    var arguments = new ArrayList<>(List.of(new SourceRange(7, 8)));
    var calls = new ArrayList<>(List.of(new CallSite(new SourceRange(0, 6), 6, arguments, 8)));
    var result = new AnalysisResult(ParseStatus.COMPLETE, List.of(), tokens,
        List.of(new Scope(0, null, new SourceRange(0, 13))), declarations, List.of(),
        calls, List.of());

    tokens.clear();
    parameters.clear();
    declarations.clear();
    arguments.clear();
    calls.clear();
    check(result.tokens().size() == 1, "token list lost a token");
    check(result.declarations().get(0).parameters().size() == 1, "parameter list lost a parameter");
    check(result.calls().get(0).argumentRanges().size() == 1, "argument list lost a range");
    try {
      result.tokens().clear();
      throw new AssertionError("token list is mutable");
    } catch (UnsupportedOperationException expected) {
      // JNI передаёт снимок для чтения
    }
  }

  private static void preservesMissingRangesAndIncompleteCalls() {
    var diagnostic = new Diagnostic("parse", Diagnostic.Stage.PARSER, "Незавершённый вызов", null);
    var call = new CallSite(new SourceRange(0, 6), 6, List.of(new SourceRange(7, 7)), null);
    var directive = new ImportDirective(ImportDirective.Kind.USING_NATIVE, "example", null);
    var result = new AnalysisResult(ParseStatus.PARTIAL, List.of(diagnostic), List.of(), List.of(),
        List.of(), List.of(), List.of(call), List.of(directive));

    check(result.status() == ParseStatus.PARTIAL, "partial status was lost");
    check(result.diagnostics().get(0).range() == null, "diagnostic range should be absent");
    check(result.calls().get(0).closeParenByte() == null, "closing parenthesis should be absent");
    check(result.imports().get(0).literalRange() == null, "import range should be absent");
  }

  private static void rejectsReversedByteRanges() {
    try {
      new SourceRange(15, 12);
      throw new AssertionError("reversed byte range accepted");
    } catch (IllegalArgumentException expected) {
      // Некорректный диапазон считается сбоем контракта JNI
    }
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
