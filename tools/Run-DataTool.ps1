[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)]
    [ValidateSet('ImportPartsDataset', 'MigrateSqliteToSqlServer', 'ClassifyParts')][string]$Tool,
    [string]$Maven = 'mvn',
    [string]$Java = 'java',
    [Parameter(ValueFromRemainingArguments=$true)][string[]]$DataArguments
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    & $Maven -q -ntp "-Dmaven.repo.local=$projectRoot/.m2/repository" -DskipTests compile dependency:build-classpath '-Dmdep.outputFile=target/runtime-classpath.txt' '-DincludeScope=runtime'
    if ($LASTEXITCODE -ne 0) { throw 'Data tool compilation failed.' }
    $classpath = (Join-Path $projectRoot 'target/classes') + [IO.Path]::PathSeparator + ([IO.File]::ReadAllText((Join-Path $projectRoot 'target/runtime-classpath.txt'))).Trim()
    & $Java --enable-native-access=ALL-UNNAMED '-Dstdout.encoding=UTF-8' -cp $classpath "kz.servicecenter.tools.$Tool" @DataArguments
    if ($LASTEXITCODE -ne 0) { throw 'Data tool failed. Review its message above.' }
} finally { Pop-Location }
