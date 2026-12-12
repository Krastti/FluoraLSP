#include "fluora_lsp_NativeAnalyzer.h"

#include "fluora/lexer/lexer.h"
#include "fluora/parser/parser.h"

#include <algorithm>
#include <cstddef>
#include <limits>
#include <new>
#include <stdexcept>
#include <string>
#include <string_view>

namespace {

struct PendingJavaException {};

void checkJavaException(JNIEnv* env) {
  if (env->ExceptionCheck()) {
    throw PendingJavaException{};
  }
}

void raiseJavaException(JNIEnv* env, const char* type, const char* message) {
  if (auto exceptionClass = env->FindClass(type)) {
    env->ThrowNew(exceptionClass, message);
  }
}

// Исключение JVM уже установлено, а сбои C++ переводим в исключения Java
void reportNativeException(JNIEnv* env) {
  try {
    throw;
  } catch (const PendingJavaException&) {
  } catch (const std::bad_alloc&) {
    raiseJavaException(env, "java/lang/OutOfMemoryError", "FluoraCore allocation failed");
  } catch (...) {
    raiseJavaException(env, "java/lang/IllegalStateException", "FluoraCore analysis failed");
  }
}

std::string readSource(JNIEnv* env, jbyteArray bytes, const char* parameter) {
  if (bytes == nullptr) {
    raiseJavaException(env, "java/lang/NullPointerException", parameter);
    throw PendingJavaException{};
  }
  const auto size = env->GetArrayLength(bytes);
  std::string source(static_cast<std::size_t>(size), '\0');
  if (size != 0) {
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(source.data()));
    checkJavaException(env);
  }
  return source;
}

jbyteArray copyBytes(JNIEnv* env, std::string_view value) {
  if (value.size() > static_cast<std::size_t>(std::numeric_limits<jsize>::max())) {
    throw std::length_error("JNI byte array size overflow");
  }
  const auto size = static_cast<jsize>(value.size());
  const auto bytes = env->NewByteArray(size);
  checkJavaException(env);
  if (size != 0) {
    env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte*>(value.data()));
    checkJavaException(env);
  }
  return bytes;
}

// Списки, строки и records создаёт Java из сырых данных одного разбора
jobject makeResult(JNIEnv* env, jclass analyzerClass, const Parser::ParsedFile* parsed,
                   const char* message, bool lexerError) {
  const auto factory = env->GetStaticMethodID(analyzerClass, "createResult",
      "([BZ[[B[Z)Lfluora/lsp/AnalysisResult;");
  checkJavaException(env);

  jbyteArray error = nullptr;
  jobjectArray paths = nullptr;
  jbooleanArray nativeImports = nullptr;
  if (message) {
    error = copyBytes(env, message);
  } else {
    const auto byteArrayClass = env->FindClass("[B");
    checkJavaException(env);
    const auto count = static_cast<jsize>(parsed->imports.size());
    paths = env->NewObjectArray(count, byteArrayClass, nullptr);
    checkJavaException(env);
    nativeImports = env->NewBooleanArray(count);
    checkJavaException(env);
    for (jsize i = 0; i < count; ++i) {
      const auto index = static_cast<std::size_t>(i);
      const auto path = copyBytes(env, parsed->imports[index]);
      env->SetObjectArrayElement(paths, i, path);
      checkJavaException(env);
      env->DeleteLocalRef(path);

      const auto isNative = static_cast<jboolean>(parsed->nativeImports[index]);
      env->SetBooleanArrayRegion(nativeImports, i, 1, &isNative);
      checkJavaException(env);
    }
  }

  const jvalue args[] = {
    {.l = error}, {.z = static_cast<jboolean>(lexerError)}, {.l = paths}, {.l = nativeImports}
  };
  const auto snapshot = env->CallStaticObjectMethodA(analyzerClass, factory, args);
  checkJavaException(env);
  return snapshot;
}

// Строгий разбор сообщает первую ошибку без позиции. Токены и AST живут только в этом вызове
jobject analyze(JNIEnv* env, jclass analyzerClass, const std::string& source, Parser::SourceKind kind) {
  bool lexerStage = true;
  try {
    const auto tokens = Lexer::tokenize(source);
    lexerStage = false;
    const auto parsed = Parser::parseFile(tokens, kind);
    return makeResult(env, analyzerClass, &parsed, nullptr, false);
  } catch (const std::invalid_argument& error) {
    return makeResult(env, analyzerClass, nullptr, error.what(), lexerStage);
  }
}

std::string_view withoutIndent(std::string_view line) {
  line.remove_prefix(std::min(line.find_first_not_of(" \t"), line.size()));
  return line;
}

// Лексер пропускает комментарии. На строках с возможным комментарием разрешены только отступы
bool preservesCommentLines(std::string_view original, std::string_view formatted) {
  while (!original.empty() || !formatted.empty()) {
    const auto oldLine = original.substr(0, original.find('\n'));
    const auto newLine = formatted.substr(0, formatted.find('\n'));
    if ((oldLine.find("//") != std::string_view::npos ||
         newLine.find("//") != std::string_view::npos) &&
        withoutIndent(oldLine) != withoutIndent(newLine)) {
      return false;
    }
    original.remove_prefix(std::min(oldLine.size() + 1, original.size()));
    formatted.remove_prefix(std::min(newLine.size() + 1, formatted.size()));
  }
  return true;
}

bool preservesStructure(const std::string& original, const std::string& formatted,
                        Parser::SourceKind kind) {
  try {
    const auto before = Lexer::tokenize(original);
    const auto after = Lexer::tokenize(formatted);
    if (before.size() != after.size()) {
      return false;
    }
    for (std::size_t i = 0; i < before.size(); ++i) {
      if (before[i].type != after[i].type || before[i].lexeme != after[i].lexeme) {
        return false;
      }
    }

    // Одинаковая последовательность токенов даёт одно дерево строгого разбора
    Parser::parseFile(before, kind);
    return preservesCommentLines(original, formatted);
  } catch (const std::invalid_argument&) {
    return false;
  }
}

}

JNIEXPORT jobject JNICALL Java_fluora_lsp_NativeAnalyzer_analyze(
    JNIEnv* env, jclass analyzerClass, jbyteArray sourceUtf8, jboolean library) {
  try {
    const auto source = readSource(env, sourceUtf8, "sourceUtf8");
    const auto kind = library ? Parser::SourceKind::Library : Parser::SourceKind::Main;
    return analyze(env, analyzerClass, source, kind);
  } catch (...) {
    reportNativeException(env);
    return nullptr;
  }
}

JNIEXPORT jboolean JNICALL Java_fluora_lsp_NativeAnalyzer_isValidIdentifier(
    JNIEnv* env, jclass, jbyteArray nameUtf8) {
  try {
    const auto name = readSource(env, nameUtf8, "nameUtf8");
    const auto tokens = Lexer::tokenize(name);
    return tokens.size() == 2 && tokens[0].type == TokenType::Identifier &&
        tokens[0].lexeme == name && tokens[1].type == TokenType::EndOfFile;
  } catch (const std::invalid_argument&) {
    return JNI_FALSE;
  } catch (...) {
    reportNativeException(env);
    return JNI_FALSE;
  }
}

JNIEXPORT jboolean JNICALL Java_fluora_lsp_NativeAnalyzer_preservesStructure(
    JNIEnv* env, jclass, jbyteArray originalUtf8, jbyteArray formattedUtf8, jboolean library) {
  try {
    const auto original = readSource(env, originalUtf8, "originalUtf8");
    const auto formatted = readSource(env, formattedUtf8, "formattedUtf8");
    const auto kind = library ? Parser::SourceKind::Library : Parser::SourceKind::Main;
    return preservesStructure(original, formatted, kind);
  } catch (...) {
    reportNativeException(env);
    return JNI_FALSE;
  }
}
