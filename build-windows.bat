@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

rem ============================================================
rem  wxwagent Windows native packaging
rem  Output: dist\wxwagent\wxwagent.exe (no JDK required for end users)
rem ============================================================

rem --- locate JDK 21+ (must include jpackage / jlink) ---
set "JDK="
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\jpackage.exe" set "JDK=%JAVA_HOME%"
)
if not defined JDK if exist "D:\java\jdk\jdk-21.0.11\bin\jpackage.exe" (
    set "JDK=D:\java\jdk\jdk-21.0.11"
)
if not defined JDK (
    echo [ERROR] JDK 21 with jpackage/jlink not found.
    echo         Set JAVA_HOME to a JDK 14+ install.
    exit /b 1
)
echo Using JDK: %JDK%

rem --- locate JavaFX jmods for jlink ---
set "JAVAFX_VERSION=23.0.2"
set "JAVAFX_JMODS=%~dp0vendor\javafx-jmods-%JAVAFX_VERSION%"
if not exist "%JAVAFX_JMODS%\javafx.base.jmod" (
    echo [INFO] JavaFX jmods not found at %JAVAFX_JMODS%
    set "JAVAFX_ZIP=%TEMP%\openjfx-%JAVAFX_VERSION%_windows-x64_bin-jmods.zip"
    if not exist "!JAVAFX_ZIP!" (
        echo [INFO] Downloading JavaFX jmods %JAVAFX_VERSION% ...
        curl -L --retry 5 --retry-delay 10 --retry-max-time 300 -o "!JAVAFX_ZIP!" "https://download2.gluonhq.com/openjfx/%JAVAFX_VERSION%/openjfx-%JAVAFX_VERSION%_windows-x64_bin-jmods.zip"
        if errorlevel 1 (
            echo [ERROR] Failed to download JavaFX jmods. Please download manually:
            echo         https://gluonhq.com/products/javafx/
            echo         Extract jmods to %JAVAFX_JMODS%
            exit /b 1
        )
    )
    echo [INFO] Extracting JavaFX jmods to %JAVAFX_JMODS% ...
    set "JAVAFX_EXTRACT_TMP=%TEMP%\javafx-jmods-temp"
    if exist "!JAVAFX_EXTRACT_TMP!" rmdir /s /q "!JAVAFX_EXTRACT_TMP!"
    powershell -Command "Expand-Archive -Path '!JAVAFX_ZIP!' -DestinationPath '!JAVAFX_EXTRACT_TMP!' -Force"
    if errorlevel 1 (
        echo [ERROR] Failed to extract JavaFX jmods.
        exit /b 1
    )
    rem Gluon zip may contain a top-level folder; move contents up if needed
    if not exist "!JAVAFX_EXTRACT_TMP!\javafx.base.jmod" (
        for /d %%d in ("!JAVAFX_EXTRACT_TMP!\*") do (
            move "%%d\*" "!JAVAFX_EXTRACT_TMP!\" >nul 2>&1
            rmdir "%%d" 2>nul
        )
    )
    if not exist "%JAVAFX_JMODS%" mkdir "%JAVAFX_JMODS%"
    move "!JAVAFX_EXTRACT_TMP!\*" "%JAVAFX_JMODS%\" >nul 2>&1
    rmdir /s /q "!JAVAFX_EXTRACT_TMP!" 2>nul
    del "!JAVAFX_ZIP!" 2>nul
    echo [INFO] JavaFX jmods extracted: %JAVAFX_JMODS%
)
echo Using JavaFX jmods: %JAVAFX_JMODS%

set "VERSION=1.0.0"
set "JAR=wxwagent-%VERSION%.jar"
set "DIST=dist"
set "PRESERVE=%~dp0.dist-preserve"

echo.
echo [1/4] Maven build...
set "MVN="
if defined MAVEN_HOME (
    if exist "%MAVEN_HOME%\bin\mvn.cmd" set "MVN=%MAVEN_HOME%\bin\mvn.cmd"
)
if not defined MVN (
    where mvn >nul 2>nul && set "MVN=mvn"
)
if not defined MVN if exist "D:\java\maven\apache-maven-3.9.9\bin\mvn.cmd" (
    set "MVN=D:\java\maven\apache-maven-3.9.9\bin\mvn.cmd"
)
if defined MVN (
    set "JAVA_HOME=%JDK%"
    call "%MVN%" -q -DskipTests clean package
    if errorlevel 1 (
        echo [ERROR] Maven build failed.
        exit /b 1
    )
) else (
    echo   mvn not found, skipping Maven build.
    if not exist "target\%JAR%" (
        echo [ERROR] target\%JAR% not found.
        echo         Build the project first ^(IDE: Maven -> package, or install mvn^).
        exit /b 1
    )
    echo   Using existing target\%JAR%
)
if not exist "target\%JAR%" (
    echo [ERROR] target\%JAR% not found after build.
    exit /b 1
)

echo.
echo [1.5/4] Downloading Playwright Chromium...
set "BROWSER_ZIP=vendor\playwright-browsers\chromium-win64.zip"
set "BROWSER_URL=https://playwright.azureedge.net/builds/chromium/1148/chromium-win64.zip"

if exist "%BROWSER_ZIP%" (
    echo   Found existing %BROWSER_ZIP%
) else (
    echo   Downloading from %BROWSER_URL% ...
    if not exist "vendor\playwright-browsers" mkdir "vendor\playwright-browsers"
    powershell -Command "Invoke-WebRequest -Uri '%BROWSER_URL%' -OutFile '%BROWSER_ZIP%' -UseBasicParsing" >nul 2>&1
    if errorlevel 1 (
        echo   [WARN] Download failed. Will use system browser as fallback.
    ) else (
        echo   Downloaded %BROWSER_ZIP%
    )
)

echo.
echo [2/4] Preparing output directory...
rem --- preserve user data (.wxwagent) across rebuilds ---
if exist "%DIST%\wxwagent\.wxwagent" (
    if exist "%PRESERVE%\.wxwagent" (
        echo   Discarding leftover preserved data, using current data.
        rmdir /s /q "%PRESERVE%\.wxwagent"
    )
    if not exist "%PRESERVE%" mkdir "%PRESERVE%"
    echo   Preserving user data from %DIST%\wxwagent\.wxwagent
    move "%DIST%\wxwagent\.wxwagent" "%PRESERVE%\.wxwagent" >nul
    if errorlevel 1 (
        echo [ERROR] Failed to preserve user data. Is wxwagent.exe running?
        exit /b 1
    )
)
if exist "%DIST%" rmdir /s /q "%DIST%"
mkdir "%DIST%\staging"
copy /y "target\%JAR%" "%DIST%\staging\" >nul
if exist "vendor\playwright-browsers" (
    echo   Copying playwright-browsers to staging...
    xcopy /e /i /y "vendor\playwright-browsers" "%DIST%\staging\vendor\playwright-browsers\" >nul
)

echo.
echo [3/4] Building slim JRE with jlink...
"%JDK%\bin\jlink.exe" ^
    --module-path "%DIST%\staging;%JAVAFX_JMODS%" ^
    --add-modules java.base,java.desktop,java.net.http,java.sql,java.naming,java.management,java.logging,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.unsupported,jdk.zipfs,javafx.base,javafx.controls,javafx.graphics,javafx.web ^
    --no-header-files --no-man-pages --strip-debug --compress=zip-6 ^
    --output "%DIST%\runtime"
if errorlevel 1 (
    echo [ERROR] jlink failed.
    exit /b 1
)

echo.
echo [4/4] Building Windows app-image with jpackage...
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
    --java-options "-Dfile.encoding=UTF-8"
if errorlevel 1 (
    echo [ERROR] jpackage failed.
    exit /b 1
)

rem --- cleanup intermediate dirs ---
rmdir /s /q "%DIST%\staging"
rmdir /s /q "%DIST%\runtime"

rem --- restore preserved user data ---
if exist "%PRESERVE%\.wxwagent" (
    move "%PRESERVE%\.wxwagent" "%DIST%\wxwagent\.wxwagent" >nul
    if errorlevel 1 (
        echo [ERROR] Failed to restore user data.
        exit /b 1
    )
    echo Restored user data: %DIST%\wxwagent\.wxwagent
)
if exist "%PRESERVE%" rmdir /s /q "%PRESERVE%"

rem --- copy twemoji-svg to exe working directory for consistent path ---
if exist "vendor\twemoji-svg" (
    echo   Copying twemoji-svg to exe directory...
    xcopy /e /i /y "vendor\twemoji-svg" "%DIST%\wxwagent\vendor\twemoji-svg\" >nul
)

echo.
echo ============================================================
echo  Build complete.
echo  Output dir : %DIST%\wxwagent\
echo  Executable : %DIST%\wxwagent\wxwagent.exe
echo  Ship the entire %DIST%\wxwagent\ folder to end users.
echo ============================================================
endlocal
    pause