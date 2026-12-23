@echo off
call "D:\netkaifa\VC\Auxiliary\Build\vcvars64.bat" >nul
cd /d "%~dp0"
cl /nologo /c /O2 /EHsc /std:c++17 /utf-8 /Fo:build\obf.obj obf.cpp
if errorlevel 1 exit /b 1
cl /nologo /c /O2 /GL /EHsc /std:c++17 /utf-8 /Fo:build\lanyu_ac.obj lanyu_ac.cpp
if errorlevel 1 exit /b 1
link /nologo /DLL /LTCG /OPT:REF /OPT:ICF /DEBUG:NONE /OUT:build\wutil_x64.dll build\lanyu_ac.obj build\obf.obj psapi.lib advapi32.lib iphlpapi.lib bcrypt.lib crypt32.lib /EXPORT:lx0 /EXPORT:lx1 /EXPORT:lx2 /EXPORT:lx3 /EXPORT:lx4 /EXPORT:lx5
exit /b %errorlevel%
