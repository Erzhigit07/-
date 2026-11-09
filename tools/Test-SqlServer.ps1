[CmdletBinding()]
param([string]$Maven = 'mvn', [string]$Test = 'kz.servicecenter.sqlserver.*Test')

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$settings = @{}
foreach ($line in [IO.File]::ReadAllLines((Join-Path $projectRoot 'data/sqlserver-test.local.properties'))) {
    if ($line -match '^([^#=]+)=(.*)$') { $settings[$matches[1].Trim()] = $matches[2] }
}
if ($settings['url'] -notmatch ';databaseName=RepairServiceCenter_Test_[A-Za-z0-9_]+;') {
    throw 'An explicitly named disposable SQL Server test database is required.'
}
$savedEnvironment = @{}
$variables = @{
    SERVICECENTER_SQLSERVER_TEST_URL = $settings['url']
    SERVICECENTER_SQLSERVER_TEST_USER = $settings['user']
    SERVICECENTER_SQLSERVER_TEST_PASSWORD = $settings['password']
}
foreach ($key in $variables.Keys) {
    $savedEnvironment[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
    [Environment]::SetEnvironmentVariable($key, $variables[$key], 'Process')
}
Push-Location $projectRoot
try {
    & $Maven -B -ntp "-Dmaven.repo.local=$projectRoot/.m2/repository" "-Dtest=$Test" test
    if ($LASTEXITCODE -ne 0) { throw 'SQL Server integration tests failed. See target/surefire-reports.' }
} finally {
    Pop-Location
    foreach ($key in $variables.Keys) {
        [Environment]::SetEnvironmentVariable($key, $savedEnvironment[$key], 'Process')
    }
}
