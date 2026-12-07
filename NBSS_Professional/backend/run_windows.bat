@echo off
cd /d %~dp0
if not exist .venv (
  py -m venv .venv
)
call .venv\Scripts\activate
python -m pip install --upgrade pip >nul
pip install -r requirements.txt
echo.
echo ================================================================
echo  NBSS Studio Engine
echo  The API token for the tablet is printed below and saved in
echo  data\config.json  (field "api_token"). Keep it private.
echo ================================================================
echo.
uvicorn app.main:app --host 0.0.0.0 --port 8765
pause
