@echo off
REM Gereken: JDK 21 + Maven.  Cikti: target\KemikGolem-1.0.0.jar
call mvn -q clean package && echo Hazir: target\KemikGolem-1.0.0.jar -^> sunucunun plugins klasorune at
pause
