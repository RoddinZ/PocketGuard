@rem
@rem Gradle startup script for Windows generated for PocketGuard.
@rem

@if "%DEBUG%"=="" @echo off
set APP_HOME=%~dp0
set WRAPPER_JAR=%APP_HOME%gradle\wrapper\gradle-wrapper.jar

if not exist "%WRAPPER_JAR%" (
  echo gradle-wrapper.jar not found at %WRAPPER_JAR% 1>&2
  exit /b 1
)

java -classpath "%WRAPPER_JAR%" org.gradle.wrapper.GradleWrapperMain %*
