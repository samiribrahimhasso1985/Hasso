@echo off
REM SSBN development server for Windows. Synthetic data only.
REM Requires Python 3.11 or later from python.org ("Add python.exe to PATH").
chcp 65001 >nul
setlocal enabledelayedexpansion
cd /d "%~dp0"

if not exist .venv (
  echo Creating Python environment...
  py -3 -m venv .venv 2>nul || python -m venv .venv
  if errorlevel 1 ( echo Python was not found. Install it from https://www.python.org/downloads/ & pause & exit /b 1 )
)
call .venv\Scripts\activate.bat
echo Installing requirements...
python -m pip install -q --disable-pip-version-check -r requirements.txt
if errorlevel 1 ( echo Installing requirements failed. & pause & exit /b 1 )

if not exist ssbn_dev.db (
  echo Generating synthetic data (no real patients^)...
  python -m ssbn.synthetic --patients 500 --seed 1
)

echo.
echo ================================================================
echo  SSBN server is starting. Synthetic data only.
echo  On this computer use:   http://127.0.0.1:8000
echo  On a phone on the same Wi-Fi use one of:
for /f "tokens=2 delims=:" %%a in ('ipconfig ^| findstr /c:"IPv4"') do (
  set ip=%%a
  echo     http://!ip: =!:8000
)
echo  If Windows Firewall asks, allow Python on private networks.
echo  Close this window to stop the server.
echo ================================================================
echo.
python -m uvicorn ssbn.main:app --host 0.0.0.0 --port 8000
pause
