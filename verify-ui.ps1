$ErrorActionPreference = 'Stop'
$jdk = "$HOME\.jdks\openjdk-25.0.2"
if (!(Test-Path "$jdk\bin\java.exe")) { $jdk = $env:JAVA_HOME }
$work = New-Item -ItemType Directory -Force "$PSScriptRoot\target\ui-checks"
Push-Location $work
try {
    $studio = "$PSScriptRoot\studio"
    $modules = ((Get-ChildItem "$studio\target\dependency\javafx-*-win.jar").FullName -join ";")
    $cp = ".;$studio\target\novadb-studio-0.1.0-SNAPSHOT.jar;$studio\target\dependency\*"
    foreach ($suite in 'Preview','GridCheck') {
        & "$jdk\bin\javac.exe" -encoding UTF-8 -cp $cp -d . "$studio\qa\$suite.java"
        if ($LASTEXITCODE) { throw "Could not compile $suite. Run verify.ps1 first." }
        & "$jdk\bin\java.exe" --module-path $modules --add-modules javafx.controls --enable-native-access=javafx.graphics "-Djavafx.cachedir=$PWD\fx" -cp $cp $suite
        if ($LASTEXITCODE) { throw "$suite failed." }
    }
} finally {
    Pop-Location
}
