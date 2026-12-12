@echo off
setlocal
set "java_cmd=java.exe"
if exist "%~dp0..\runtime\bin\java.exe" (
  set "java_cmd=%~dp0..\runtime\bin\java.exe"
) else if defined JAVA_HOME (
  set "java_cmd=%JAVA_HOME%\bin\java.exe"
)
set "jar_dir=%~dp0..\share\java"
"%java_cmd%" --enable-native-access=ALL-UNNAMED "-Djava.library.path=%~dp0." -cp "%jar_dir%\fluora-lsp.jar;%jar_dir%\fluora-lsp-jni.jar;%jar_dir%\gson.jar" fluora.lsp.server.Main %*
exit /b %errorlevel%
