@echo off
setlocal
python -I -u "%~dp0release.py"
exit /b %ERRORLEVEL%
