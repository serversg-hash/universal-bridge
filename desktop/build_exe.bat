@echo off
REM Universal Bridge Agent - one-click EXE builder (free, PyInstaller)
cd /d %~dp0
echo Checking Python...
python --version || (echo Python not found. Install from python.org and tick "Add python.exe to PATH", then run this again. & pause & exit /b 1)
echo Installing PyInstaller (free, one time)...
python -m pip install --upgrade pyinstaller
echo Building UniversalBridgeAgent.exe ...
python -m PyInstaller --onefile --noconsole --noupx --name UniversalBridgeAgent --icon icon.ico --version-file version_info.txt bridge_agent.py
echo.
echo Done! Your EXE is in the dist folder: dist\UniversalBridgeAgent.exe
echo Copy it anywhere and double-click to run.
pause
