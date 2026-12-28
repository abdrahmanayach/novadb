param([string]$Destination = "$PSScriptRoot")
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    $jdk = "$HOME\.jdks\openjdk-25.0.2"
    if (!(Test-Path "$jdk\bin\jpackage.exe")) { $jdk = $env:JAVA_HOME }
    if (Test-Path "$Destination\NovaDB Studio") {
        throw 'Destination already contains NovaDB Studio. Choose a new -Destination for a side-by-side build.'
    }
    $inputDir = New-Item -ItemType Directory -Path "target\bundle-$([guid]::NewGuid())"
    $modules = New-Item -ItemType Directory -Path "$inputDir\fx"
    Copy-Item studio/target/novadb-studio-*.jar $inputDir
    Copy-Item studio/target/dependency/*.jar $inputDir -Exclude 'javafx-*'
    Copy-Item studio/target/dependency/javafx-*-win.jar $modules
    $staging = New-Item -ItemType Directory -Path "$env:TEMP\novadb-$([guid]::NewGuid())"
    & "$jdk\bin\jpackage.exe" --type app-image --name 'NovaDB Studio' --app-version 0.3.0 `
        --input $inputDir --dest $staging --icon studio/icon.ico --vendor NovaDB `
        --main-jar novadb-studio-0.1.0-SNAPSHOT.jar --main-class dev.novadb.studio.Launcher `
        --add-modules java.desktop,java.logging,java.xml,jdk.unsupported,jdk.charsets `
        --java-options '--module-path=$APPDIR\fx' --java-options '--add-modules=javafx.controls' `
        --java-options '--enable-native-access=javafx.graphics' `
        --java-options '-Dnovadb.home=$APPDIR\..\..' --java-options '-Djavafx.cachedir=$APPDIR\..\runtime-cache'
    if ($LASTEXITCODE) { throw 'Studio packaging failed.' }
    if (!(Test-Path $Destination)) { New-Item -ItemType Directory -Path $Destination | Out-Null }
    Copy-Item -LiteralPath "$staging\NovaDB Studio" -Destination $Destination -Recurse
} finally {
    Pop-Location
}

