@echo off
chcp 65001 >nul
cd /d %~dp0
where pythonw >nul 2>nul
if %errorlevel%==0 (
  start "" pythonw aiquota.pyw
) else (
  echo 没找到 Python，请先安装 Python 3.10 或更新版本：https://www.python.org/downloads/
  echo 安装时记得勾选 Add python.exe to PATH
  pause
)
