@echo off
setlocal disabledelayedexpansion

set "BASE_URL=http://127.0.0.1:18790"
if defined AI_COMPANION_URL set "BASE_URL=%AI_COMPANION_URL%"

set "SCRIPT_DIR=%~dp0"
if exist "%SCRIPT_DIR%companion.py" (
    where python >nul 2>nul
    if %ERRORLEVEL% equ 0 (
        python "%SCRIPT_DIR%companion.py" %*
        exit /b %ERRORLEVEL%
    )
    where py >nul 2>nul
    if %ERRORLEVEL% equ 0 (
        py -3 "%SCRIPT_DIR%companion.py" %*
        exit /b %ERRORLEVEL%
    )
)

:: Fallback to built-in curl.exe if python is not installed
set "CMD=%~1"
if "%CMD%"=="" goto usage

if /i "%CMD%"=="health" (
    curl.exe -s "%BASE_URL%/health"
    echo.
    exit /b 0
)
if /i "%CMD%"=="device" (
    curl.exe -s "%BASE_URL%/device"
    echo.
    exit /b 0
)
if /i "%CMD%"=="ui" (
    set "FILTER=%~2"
    set "PRUNE=true"
    if not "%~3"=="" set "PRUNE=%~3"
    setlocal enabledelayedexpansion
    curl.exe -s "!BASE_URL!/ui?filter=!FILTER!&prune=!PRUNE!"
    endlocal
    echo.
    exit /b 0
)
if /i "%CMD%"=="ui-set" (
    echo ui-set needs Python 3 ^(companion.py^). Without it, POST /batch with a ui_set step using curl.
    exit /b 1
)
if /i "%CMD%"=="batch" (
    echo batch needs Python 3 ^(companion.py^). Without it, POST /batch with curl.
    exit /b 1
)
:: Actions below are one-step POST /batch calls; the answer ends with the UI tree of the screen they left.
if /i "%CMD%"=="tap" (
    if "%~3"=="" (
        echo Usage: companion tap ^<x^> ^<y^>
        exit /b 1
    )
    curl.exe -s -X POST "%BASE_URL%/batch" -H "Content-Type: application/json" -d "{\"steps\":[{\"tap\":{\"x\":%~2,\"y\":%~3}}]}"
    echo.
    exit /b 0
)
if /i "%CMD%"=="swipe" (
    set "DUR=300"
    if not "%~6"=="" set "DUR=%~6"
    setlocal enabledelayedexpansion
    curl.exe -s -X POST "!BASE_URL!/batch" -H "Content-Type: application/json" -d "{\"steps\":[{\"swipe\":{\"x1\":%~2,\"y1\":%~3,\"x2\":%~4,\"y2\":%~5,\"duration\":!DUR!}}]}"
    endlocal
    echo.
    exit /b 0
)
if /i "%CMD%"=="scroll" (
    curl.exe -s -X POST "%BASE_URL%/batch" -H "Content-Type: application/json" -d "{\"steps\":[{\"scroll\":\"%~2\"}]}"
    echo.
    exit /b 0
)
if /i "%CMD%"=="press" (
    curl.exe -s -X POST "%BASE_URL%/batch" -H "Content-Type: application/json" -d "{\"steps\":[{\"press\":\"%~2\"}]}"
    echo.
    exit /b 0
)
if /i "%CMD%"=="type" (
    set "TXT=%~2"
    set "VID=%~3"
    set "HAS_VID=%~3"
    setlocal enabledelayedexpansion
    set "TXT=!TXT:\=\\!"
    set "TXT=!TXT:"=\"!"
    set "BODY_FILE=%TEMP%\claw_body_!RANDOM!!RANDOM!.json"
    if "!HAS_VID!"=="" (
        >"!BODY_FILE!" echo {"steps":[{"type":{"text":"!TXT!"}}]}
    ) else (
        set "VID=!VID:\=\\!"
        set "VID=!VID:"=\"!"
        >"!BODY_FILE!" echo {"steps":[{"type":{"text":"!TXT!","viewId":"!VID!"}}]}
    )
    curl.exe -s -X POST "!BASE_URL!/batch" -H "Content-Type: application/json" --data-binary "@!BODY_FILE!"
    del /f /q "!BODY_FILE!" >nul 2>nul
    endlocal
    echo.
    exit /b 0
)
if /i "%CMD%"=="launch" (
    set "TGT=%~2"
    setlocal enabledelayedexpansion
    set "TGT_ESC=!TGT:\=\\!"
    set "TGT_ESC=!TGT_ESC:"=\"!"
    set "BODY_FILE=%TEMP%\claw_body_!RANDOM!!RANDOM!.json"
    if not "!TGT:://=!"=="!TGT!" (
        >"!BODY_FILE!" echo {"action":"android.intent.action.VIEW","uri":"!TGT_ESC!"}
    ) else (
        >"!BODY_FILE!" echo {"package":"!TGT_ESC!"}
    )
    curl.exe -s -X POST "!BASE_URL!/intent" -H "Content-Type: application/json" --data-binary "@!BODY_FILE!"
    del /f /q "!BODY_FILE!" >nul 2>nul
    endlocal
    echo.
    exit /b 0
)
if /i "%CMD%"=="screenshot" goto cmd_screenshot
if /i "%CMD%"=="parse" (
    if /i "%~2"=="lines" (
        curl.exe -s -m 120 "%BASE_URL%/parse?format=lines"
    ) else (
        curl.exe -s -m 120 "%BASE_URL%/parse"
        echo.
    )
    exit /b 0
)
if /i "%CMD%"=="parse-tap" (
    if "%~3"=="" (
        echo Usage: companion parse-tap ^<parseId^> ^<id^>
        exit /b 1
    )
    curl.exe -s -X POST "%BASE_URL%/batch" -H "Content-Type: application/json" -d "{\"steps\":[{\"tap\":{\"parseId\":\"%~2\",\"id\":%~3}}]}"
    echo.
    exit /b 0
)
if /i "%CMD%"=="notifications" (
    curl.exe -s "%BASE_URL%/notifications"
    echo.
    exit /b 0
)
if /i "%CMD%"=="clipboard" (
    if "%~2"=="" (
        curl.exe -s "%BASE_URL%/clipboard"
    ) else (
        set "CLIP=%~2"
        setlocal enabledelayedexpansion
        set "CLIP=!CLIP:\=\\!"
        set "CLIP=!CLIP:"=\"!"
        set "BODY_FILE=%TEMP%\claw_body_!RANDOM!!RANDOM!.json"
        >"!BODY_FILE!" echo {"text":"!CLIP!"}
        curl.exe -s -X POST "!BASE_URL!/clipboard" -H "Content-Type: application/json" --data-binary "@!BODY_FILE!"
        del /f /q "!BODY_FILE!" >nul 2>nul
        endlocal
    )
    echo.
    exit /b 0
)
if /i "%CMD%"=="stop" (
    curl.exe -s -X POST "%BASE_URL%/stop"
    echo.
    exit /b 0
)

:cmd_screenshot
set "OUT=screenshot.jpg"
if not "%~2"=="" set "OUT=%~2"
curl.exe -fsS "%BASE_URL%/screenshot" -o "%OUT%"
if errorlevel 1 (
    if exist "%OUT%" del /f /q "%OUT%" >nul 2>nul
    echo Failed to capture screenshot>&2
    exit /b 1
)
echo Screenshot saved to %OUT%
exit /b 0

:usage
echo AI Companion CLI (Windows CMD)
echo.
echo Usage: companion ^<command^> [args...]
echo Commands: health, device, ui ^<all^|interactive^> [prune], ui-set ^<treeId^> ^<id^> ^<text^>, tap ^<x^> ^<y^>, swipe ^<x1^> ^<y1^> ^<x2^> ^<y2^>, scroll ^<dir^>, press ^<key^>, type ^<text^>, launch ^<pkg_or_uri^>, screenshot [file], parse [lines], parse-tap ^<parseId^> ^<id^>, notifications, clipboard [text], stop
exit /b 1
