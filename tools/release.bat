@echo off
setlocal
python -I -X utf8 -u "%~dp0release.py" %*
exit /b %ERRORLEVEL%
