@echo off
rem ONEOFFICEAUTOMATION: starts OneAgentStudio on this computer and opens it in the browser (http://localhost:8710).
rem When it is running already, only the browser opens. Close this window (or press Ctrl+C) to stop it.
rem It comes with the runner; options are passed on, for example: START-STUDIO.cmd --url https://ooa.example.com:8720
title OneAgentStudio
call "%~dp0bin\ooa.bat" studio --open %*
if errorlevel 1 pause
