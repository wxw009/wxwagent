@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

rem ============================================================
rem  wxwagent Windows native packaging
rem  Output: dist\wxwagent\wxwagent.exe (no JDK required for end users)
rem  Requires: JDK 21+ (with jlink/jpackage), Maven (optional if jar exists)
rem ============================================================

rem ============================================================
rem  Config
rem ============================================================
set "VERSION=1.0.0"
set "JAR=wxwagent-%VERSION%.jar"
set "DIST=dist"
set "PRESERVE=%~dp0.dist-preserve"

set "JAVAFX_VERSION=23.0.2"
set "JAVAFX_JMODS=%~dp0vendor\javafx-jmods-%JAVAFX_VERSION%"
set "JAVAFX_ZIP=%~dp0vendor\javafx-jmods-%JAVAFX_VERSION%.zip"
set "JAVAFX_URL=https://download2.gluonhq.com/openjfx/%JAVAFX_VERSION%/openjfx-%JAVAFX_VERSION%_windows-x64_bin-jmods.zip"

set "TWEMOJI_VERSION=v14.0.2"
set "TWEMOJI_DIR=%~dp0vendor\twemoji-svg"
set "TWEMOJI_ZIP=%~dp0vendor\twemoji-%TWEMOJI_VERSION%.zip"
set "TWEMOJI_URL=https://github.com/twitter/twemoji/archive/refs/tags/%TWEMOJI_VERSION%.zip"

set "CHROMIUM_BUILD=1148"
set "BROWSER_DIR=%~dp0vendor\playwright-browsers"
set "BROWSER_ZIP=%BROWSER_DIR%\chromium-win64.zip"
set "BROWSER_EXTRACTED=%BROWSER_DIR%\chromium-%CHROMIUM_BUILD%"
set "BROWSER_URL=https://playwright.azureedge.net/builds/chromium/%CHROMIUM_BUILD%/chromium-win64.zip"

rem ============================================================
rem  Locate JDK 21+
rem ============================================================
set "JDK="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jpackage.exe" set "JDK=%JAVA_HOME%"
if not defined JDK if exist "D:\java\jdk\jdk-21.0.11\bin\jpackage.exe" set "JDK=D:\java\jdk\jdk-21.0.11"
if not defined JDK (
    echo [ERROR] JDK 21+ with jpackage/jlink not found.
    echo         Set JAVA_HOME or install JDK to D:\java\jdk\jdk-21.0.11
    exit /b 1
)
echo [JDK] %JDK%

rem ============================================================
rem  Locate Maven (optional)
rem ============================================================
set "MVN="
if defined MAVEN_HOME if exist "%MAVEN_HOME%\bin\mvn.cmd" set "MVN=%MAVEN_HOME%\bin\mvn.cmd"
if not defined MVN where mvn >nul 2>&1 && set "MVN=mvn"
if not defined MVN if exist "D:\java\maven\apache-maven-3.9.9\bin\mvn.cmd" set "MVN=D:\java\maven\apache-maven-3.9.9\bin\mvn.cmd"
if defined MVN (echo [MVN] !MVN!) else (echo [MVN] not found - will skip Maven build)

rem ============================================================
rem  Check proxy (localhost:10808)
rem ============================================================
set "PROXY="
powershell -Command "try { $c = New-Object System.Net.Sockets.TcpClient('127.0.0.1',10808); $c.Close() } catch { exit 1 }" >nul 2>&1 && (
    set "PROXY=-Proxy http://127.0.0.1:10808"
)
if defined PROXY (echo [Proxy] 127.0.0.1:10808) else (echo [Proxy] none)

rem ============================================================
rem  Ensure vendor dependencies (auto-download if missing)
rem ============================================================

rem --- JavaFX jmods ---
if not exist "%JAVAFX_ZIP%" (
    echo.
    echo ==== JavaFX jmods %JAVAFX_VERSION% ====
    echo Downloading %JAVAFX_URL% ...
    powershell -Command "Invoke-WebRequest -Uri '%JAVAFX_URL%' -OutFile '%JAVAFX_ZIP%' -UseBasicParsing !PROXY!" || (
        echo [ERROR] Failed to download JavaFX jmods.
        echo         Download manually from https://gluonhq.com/products/javafx/
        echo         Place the zip at %JAVAFX_ZIP%
        exit /b 1
    )
    echo Downloaded: %JAVAFX_ZIP%
)
if not exist "%JAVAFX_JMODS%\javafx.base.jmod" (
    echo Extracting %JAVAFX_ZIP% ...
    set "TMPDIR=%TEMP%\javafx-jmods-extract"
    if exist "!TMPDIR!" rmdir /s /q "!TMPDIR!"
    powershell -Command "Expand-Archive -Path '%JAVAFX_ZIP%' -DestinationPath '!TMPDIR!' -Force"
    for /d %%d in ("!TMPDIR!\*") do (
        if not exist "%JAVAFX_JMODS%" mkdir "%JAVAFX_JMODS%"
        move "%%d\*" "%JAVAFX_JMODS%\" >nul 2>&1
    )
    rmdir /s /q "!TMPDIR!" 2>nul
    echo Extracted: %JAVAFX_JMODS%
)
echo [JavaFX] %JAVAFX_JMODS%

rem --- Playwright Chromium ---
if not exist "%BROWSER_ZIP%" (
    echo.
    echo ==== Playwright Chromium ====
    echo Downloading ...
    if not exist "%BROWSER_DIR%" mkdir "%BROWSER_DIR%"
    powershell -Command "Invoke-WebRequest -Uri '%BROWSER_URL%' -OutFile '%BROWSER_ZIP%' -UseBasicParsing !PROXY!" || (
        echo [WARN] Failed to download Chromium. Will use system browser as fallback.
        del "%BROWSER_ZIP%" 2>nul
    )
    if exist "%BROWSER_ZIP%" echo Downloaded: %BROWSER_ZIP%
)
if exist "%BROWSER_ZIP%" if not exist "%BROWSER_EXTRACTED%\chrome-win\chrome.exe" (
    echo Extracting %BROWSER_ZIP% ...
    if exist "%BROWSER_EXTRACTED%" rmdir /s /q "%BROWSER_EXTRACTED%"
    powershell -Command "Expand-Archive -Path '%BROWSER_ZIP%' -DestinationPath '%BROWSER_EXTRACTED%' -Force"
    echo Extracted: %BROWSER_EXTRACTED%
)
if exist "%BROWSER_EXTRACTED%\chrome-win\chrome.exe" (echo [Chromium] %BROWSER_EXTRACTED%) else (echo [Chromium] not available - system browser fallback)

rem --- twemoji-svg ---
if not exist "%TWEMOJI_ZIP%" (
    echo.
    echo ==== twemoji-svg %TWEMOJI_VERSION% ====
    echo Downloading ...
    powershell -Command "Invoke-WebRequest -Uri '%TWEMOJI_URL%' -OutFile '%TWEMOJI_ZIP%' -UseBasicParsing !PROXY!" || (
        echo [WARN] Failed to download twemoji-svg. Emoji rendering will be limited.
        goto :twemoji_done
    )
    echo Downloaded: %TWEMOJI_ZIP%
)
if not exist "%TWEMOJI_DIR%\1f600.svg" (
    echo Extracting SVG files from %TWEMOJI_ZIP% ...
    set "TMPDIR=%TEMP%\twemoji-extract"
    if exist "!TMPDIR!" rmdir /s /q "!TMPDIR!"
    powershell -Command "Expand-Archive -Path '%TWEMOJI_ZIP%' -DestinationPath '!TMPDIR!' -Force"
    for /d %%d in ("!TMPDIR!\*") do (
        if exist "%%d\assets\svg" (
            if not exist "%TWEMOJI_DIR%" mkdir "%TWEMOJI_DIR%"
            move "%%d\assets\svg\*" "%TWEMOJI_DIR%\" >nul 2>&1
        )
    )
    rmdir /s /q "!TMPDIR!" 2>nul
    echo Extracted: %TWEMOJI_DIR%
)
:twemoji_done
if exist "%TWEMOJI_DIR%\1f600.svg" (echo [twemoji] %TWEMOJI_DIR%) else (echo [twemoji] not available)

rem ============================================================
rem  Maven build
rem ============================================================
echo.
echo ==== [1/4] Maven build ====
if defined MVN (
    set "JAVA_HOME=%JDK%"
    call "%MVN%" -q -DskipTests clean package || (
        echo [ERROR] Maven build failed.
        exit /b 1
    )
) else (
    if not exist "target\%JAR%" (
        echo [ERROR] target\%JAR% not found. Install Maven or build from IDE first.
        exit /b 1
    )
    echo Using existing target\%JAR%
)

rem ============================================================
rem  Prepare output directory
rem ============================================================
echo.
echo ==== [2/4] Preparing output directory ====
rem Preserve user data (.wxwagent) across rebuilds
if exist "%DIST%\wxwagent\.wxwagent" (
    if exist "%PRESERVE%\.wxwagent" rmdir /s /q "%PRESERVE%\.wxwagent"
    if not exist "%PRESERVE%" mkdir "%PRESERVE%"
    echo Preserving user data ...
    move "%DIST%\wxwagent\.wxwagent" "%PRESERVE%\.wxwagent" >nul || (
        echo [ERROR] Failed to preserve user data. Is wxwagent.exe running?
        exit /b 1
    )
)
if exist "%DIST%" rmdir /s /q "%DIST%"
mkdir "%DIST%\staging"

copy /y "target\%JAR%" "%DIST%\staging\" >nul
if exist "%BROWSER_EXTRACTED%" (
    xcopy /e /i /y "%BROWSER_EXTRACTED%" "%DIST%\staging\vendor\playwright-browsers\chromium-%CHROMIUM_BUILD%\" >nul
)

rem ============================================================
rem  jlink - build slim JRE
rem ============================================================
echo.
echo ==== [3/4] jlink ====
"%JDK%\bin\jlink.exe" ^
    --module-path "%DIST%\staging;%JAVAFX_JMODS%" ^
    --add-modules java.base,java.desktop,java.net.http,java.sql,java.naming,java.management,java.logging,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.unsupported,jdk.zipfs,javafx.base,javafx.controls,javafx.graphics,javafx.web ^
    --no-header-files --no-man-pages --strip-debug --compress=zip-6 ^
    --output "%DIST%\runtime" || (
    echo [ERROR] jlink failed.
    exit /b 1
)

rem ============================================================
rem  jpackage - build app-image
rem ============================================================
echo.
echo ==== [4/4] jpackage ====
"%JDK%\bin\jpackage.exe" ^
    --type app-image ^
    --name wxwagent ^
    --app-version %VERSION% ^
    --vendor wxwagent ^
    --description "wxwagent" ^
    --input "%DIST%\staging" ^
    --main-jar %JAR% ^
    --main-class top.wxw.wxwagent.Main ^
    --runtime-image "%DIST%\runtime" ^
    --dest "%DIST%" ^
    --java-options "-Dfile.encoding=UTF-8" || (
    echo [ERROR] jpackage failed.
    exit /b 1
)

rem ============================================================
rem  Cleanup and finalize
rem ============================================================
rmdir /s /q "%DIST%\staging"
rmdir /s /q "%DIST%\runtime"

rem Restore preserved user data
if exist "%PRESERVE%\.wxwagent" (
    move "%PRESERVE%\.wxwagent" "%DIST%\wxwagent\.wxwagent" >nul || (
        echo [ERROR] Failed to restore user data.
        exit /b 1
    )
    echo Restored user data.
)
if exist "%PRESERVE%" rmdir /s /q "%PRESERVE%"

rem Copy twemoji-svg to exe directory
if exist "%TWEMOJI_DIR%" (
    xcopy /e /i /y "%TWEMOJI_DIR%" "%DIST%\wxwagent\vendor\twemoji-svg\" >nul
    echo Copied twemoji-svg.
)

rem ============================================================
rem  Done
rem ============================================================
echo.
echo ============================================================
echo  Build complete.
echo  Output dir : %DIST%\wxwagent\
echo  Executable : %DIST%\wxwagent\wxwagent.exe
echo  Ship the entire %DIST%\wxwagent\ folder to end users.
echo ============================================================
endlocal
pause