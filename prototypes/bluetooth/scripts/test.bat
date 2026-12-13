@echo off
setlocal
pushd "%~dp0..\..\.."
if not exist "gradlew.bat" (
    echo ERROR: gradlew.bat not found at repository root.
    popd
    exit /b 1
)
call gradlew.bat :app:testDebugUnitTest --console=plain %*
set EXIT_CODE=%ERRORLEVEL%
popd
exit /b %EXIT_CODE%
