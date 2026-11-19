@echo off
rem Bypass PowerShell script policy for this local dev launcher.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run.ps1" %*
