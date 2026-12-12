package fluora.lsp;

import java.util.List;
import java.util.Objects;

/** Синтаксические сведения и прошедшие строгий разбор диапазоны в UTF-8. */
public record AnalysisResult(
    ParseStatus status,
    List<Diagnostic> diagnostics,
    List<Token> tokens,
    List<Scope> scopes,
    List<Declaration> declarations,
    List<NameUse> nameUses,
    List<CallSite> calls,
    List<ImportDirective> imports,
    List<SourceRange> validRegions) {
  public AnalysisResult(ParseStatus status, List<Diagnostic> diagnostics, List<Token> tokens,
      List<Scope> scopes, List<Declaration> declarations, List<NameUse> nameUses,
      List<CallSite> calls, List<ImportDirective> imports) {
    this(status, diagnostics, tokens, scopes, declarations, nameUses, calls, imports, List.of());
  }

  public AnalysisResult {
    Objects.requireNonNull(status, "status");
    // Снимок владеет списками после завершения нативного вызова
    diagnostics = List.copyOf(diagnostics);
    tokens = List.copyOf(tokens);
    scopes = List.copyOf(scopes);
    declarations = List.copyOf(declarations);
    nameUses = List.copyOf(nameUses);
    calls = List.copyOf(calls);
    imports = List.copyOf(imports);
    validRegions = List.copyOf(validRegions);
  }
}
