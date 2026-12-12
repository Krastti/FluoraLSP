cmake_minimum_required(VERSION 3.20)
project(FluoraLSP VERSION 0.2.0 LANGUAGES CXX)

include(CTest)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

find_package(Java 17 REQUIRED COMPONENTS Development)
if(CMAKE_VERSION VERSION_LESS 3.24)
  find_package(JNI REQUIRED)
else()
  find_package(JNI REQUIRED COMPONENTS JVM)
endif()
include(UseJava)
include(cmake/FluoraCore.cmake)
include(cmake/Gson.cmake)

set(CMAKE_JAVA_COMPILE_FLAGS --release 17 -encoding UTF-8)
set(bindingSources src/main/java/fluora/lsp)
add_jar(FluoraLspJava
    SOURCES
      "${bindingSources}/AnalysisResult.java"
      "${bindingSources}/CallSite.java"
      "${bindingSources}/Declaration.java"
      "${bindingSources}/Diagnostic.java"
      "${bindingSources}/ImportDirective.java"
      "${bindingSources}/NameUse.java"
      "${bindingSources}/NativeAnalyzer.java"
      "${bindingSources}/ParseStatus.java"
      "${bindingSources}/Scope.java"
      "${bindingSources}/SourceRange.java"
      "${bindingSources}/Token.java"
    OUTPUT_NAME fluora-lsp-jni
    GENERATE_NATIVE_HEADERS FluoraLspJavaHeaders
      DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/include")

add_library(fluora_lsp_jni SHARED src/main/cpp/nativeAnalyzer.cpp)
target_include_directories(fluora_lsp_jni PRIVATE ${JNI_INCLUDE_DIRS})
target_link_libraries(fluora_lsp_jni PRIVATE FluoraLspJavaHeaders FluoraCore)

set(serverSources "${bindingSources}/server")
configure_file("${serverSources}/BuildInfo.java.in" "generated/BuildInfo.java" @ONLY)
add_jar(FluoraLspServer
    SOURCES
      "${serverSources}/DocumentFormatter.java"
      "${serverSources}/DocumentStore.java"
      "${serverSources}/EditorFeatures.java"
      "${serverSources}/JsonRpc.java"
      "${serverSources}/Main.java"
      "${serverSources}/Server.java"
      "${serverSources}/SourceText.java"
      "${serverSources}/SymbolIndex.java"
      "${serverSources}/StdioTransport.java"
      "${CMAKE_CURRENT_BINARY_DIR}/generated/BuildInfo.java"
    INCLUDE_JARS FluoraLspJava "${gsonJar}"
    OUTPUT_NAME fluora-lsp)
add_custom_target(fluora-lsp DEPENDS FluoraLspServer fluora_lsp_jni)

install_jar(FluoraLspJava DESTINATION share/java)
install_jar(FluoraLspServer DESTINATION share/java)
install(FILES "${gsonJar}" DESTINATION share/java RENAME gson.jar)
if(WIN32)
  install(PROGRAMS launch/fluora-lsp.cmd DESTINATION bin)
else()
  install(PROGRAMS launch/fluora-lsp DESTINATION bin)
endif()
install(TARGETS fluora_lsp_jni
    LIBRARY DESTINATION lib
    RUNTIME DESTINATION bin)

if(BUILD_TESTING)
  add_jar(FluoraLspJavaTests
      SOURCES
        src/test/java/fluora/lsp/AnalysisResultTest.java
        src/test/java/fluora/lsp/NativeAnalyzerTest.java
      INCLUDE_JARS FluoraLspJava)
  if(WIN32)
    set(classpathSeparator ";")
  else()
    set(classpathSeparator ":")
  endif()
  set(testClasspath "$<TARGET_PROPERTY:FluoraLspJava,JAR_FILE>${classpathSeparator}$<TARGET_PROPERTY:FluoraLspJavaTests,JAR_FILE>")
  add_test(NAME FluoraLspJavaContract
      COMMAND "${Java_JAVA_EXECUTABLE}" -cp
        "${testClasspath}"
        fluora.lsp.AnalysisResultTest)
  set_tests_properties(FluoraLspJavaContract PROPERTIES LABELS FluoraLspJava TIMEOUT 10)
  add_test(NAME FluoraLspJni
      COMMAND "${Java_JAVA_EXECUTABLE}" --enable-native-access=ALL-UNNAMED -Xcheck:jni
        "-Djava.library.path=$<TARGET_FILE_DIR:fluora_lsp_jni>"
        -cp "${testClasspath}" fluora.lsp.NativeAnalyzerTest)
  set_tests_properties(FluoraLspJni PROPERTIES
      LABELS FluoraLspJava TIMEOUT 10 FAIL_REGULAR_EXPRESSION "WARNING in native method")

  find_package(Python3 3.8 REQUIRED COMPONENTS Interpreter)
  set(serverClasspath "$<TARGET_PROPERTY:FluoraLspServer,JAR_FILE>${classpathSeparator}$<TARGET_PROPERTY:FluoraLspJava,JAR_FILE>${classpathSeparator}${gsonJar}")
  set(serverLibraryPath "-Djava.library.path=$<TARGET_FILE_DIR:fluora_lsp_jni>")
  add_test(NAME FluoraLspStdio
      COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/tests/stdio/lifecycleTest.py"
        "${Java_JAVA_EXECUTABLE}" --enable-native-access=ALL-UNNAMED "${serverLibraryPath}"
        -cp "${serverClasspath}" fluora.lsp.server.Main)
  set_tests_properties(FluoraLspStdio PROPERTIES LABELS FluoraLspStdio TIMEOUT 25)
  add_test(NAME Version COMMAND "${Java_JAVA_EXECUTABLE}" --enable-native-access=ALL-UNNAMED "${serverLibraryPath}"
        -cp "${serverClasspath}" fluora.lsp.server.Main --version)
  set_tests_properties(Version PROPERTIES PASS_REGULAR_EXPRESSION "fluora-lsp .*FluoraCore" LABELS Smoke)
endif()
