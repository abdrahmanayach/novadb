$ErrorActionPreference = 'Stop'
$previousOptions = $env:MAVEN_OPTS
$previousHome = $env:JAVA_HOME
Push-Location $PSScriptRoot
try {
    $localJdk = "$HOME\.jdks\openjdk-25.0.2"
    if (Test-Path "$localJdk\bin\javac.exe") { $env:JAVA_HOME = $localJdk }
    if (!(Test-Path "$env:JAVA_HOME\release") -or
        !(Select-String -Path "$env:JAVA_HOME\release" -Pattern '^JAVA_VERSION="25[."]' -Quiet)) {
        throw 'Set JAVA_HOME to a JDK 25 installation.'
    }
    $env:MAVEN_OPTS = "$previousOptions -Djavax.net.ssl.trustStoreType=Windows-ROOT -Djavax.net.ssl.trustStore=NONE"
    mvn --batch-mode --no-transfer-progress "-Dmaven.repo.local=$PSScriptRoot\target\maven" "-Dmaven.repo.local.tail=$HOME\.m2\repository" verify
    if ($LASTEXITCODE -ne 0) { throw 'Maven verification failed.' }
} finally {
    $env:MAVEN_OPTS = $previousOptions
    Pop-Location
    $env:JAVA_HOME = $previousHome
}


