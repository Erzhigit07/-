[CmdletBinding()]
param([switch]$IncludeTestDatabase)

# Run as the Windows account that administers the local SQL Server instance.
# Only the two explicitly named project databases and dedicated logins are used.
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$utf8 = New-Object System.Text.UTF8Encoding($false)

function Open-AdminConnection([string]$Database) {
    $builder = New-Object System.Data.SqlClient.SqlConnectionStringBuilder
    $builder['Data Source'] = 'localhost'
    $builder['Initial Catalog'] = $Database
    $builder['Integrated Security'] = $true
    $builder['Encrypt'] = $true
    $builder['TrustServerCertificate'] = $true
    $builder['Connect Timeout'] = 8
    $connection = New-Object System.Data.SqlClient.SqlConnection($builder.ConnectionString)
    $connection.Open()
    return $connection
}

function Execute-Sql($Connection, [string]$Sql, $Transaction = $null) {
    $command = $Connection.CreateCommand()
    $command.CommandTimeout = 30
    $command.CommandText = $Sql
    if ($Transaction) { $command.Transaction = $Transaction }
    try { [void]$command.ExecuteNonQuery() } finally { $command.Dispose() }
}

function Scalar-Sql($Connection, [string]$Sql, $Transaction = $null) {
    $command = $Connection.CreateCommand()
    $command.CommandText = $Sql
    if ($Transaction) { $command.Transaction = $Transaction }
    try { return $command.ExecuteScalar() } finally { $command.Dispose() }
}

function Get-ProjectPassword([string]$Path, [string]$Login, [string]$UserKey, [string]$PasswordKey, [string]$Extra) {
    if (Test-Path -LiteralPath $Path) {
        $settings = @{}
        foreach ($line in [IO.File]::ReadAllLines($Path, $utf8)) {
            if ($line -match '^([^#=]+)=(.*)$') { $settings[$matches[1].Trim()] = $matches[2] }
        }
        if ($settings[$UserKey] -ne $Login -or !$settings[$PasswordKey]) {
            throw "Existing settings at $Path do not match the dedicated login. They have not been overwritten."
        }
        return $settings[$PasswordKey]
    }
    # Never rotate an existing login without its matching saved configuration.
    $admin = Open-AdminConnection 'master'
    try {
        if (Scalar-Sql $admin "SELECT COUNT(*) FROM sys.server_principals WHERE name=N'$Login'") {
            throw "Dedicated login $Login already exists but its local settings are missing. No password was changed."
        }
    } finally { $admin.Dispose() }
    $bytes = New-Object byte[] 24
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $password = 'Aa1!' + [BitConverter]::ToString($bytes).Replace('-', '')
    [void][IO.Directory]::CreateDirectory((Split-Path -Parent $Path))
    $contents = "# Local credentials; excluded from version control. Do not share this file.`n$UserKey=$Login`n$PasswordKey=$password`n$Extra"
    [IO.File]::WriteAllText($Path, $contents, $utf8)
    # Limit the credentials file to the current Windows account and SYSTEM.
    $acl = New-Object Security.AccessControl.FileSecurity
    $acl.SetAccessRuleProtection($true, $false)
    $currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User
    foreach ($sid in @($currentSid, (New-Object Security.Principal.SecurityIdentifier('S-1-5-18')))) {
        $rule = New-Object Security.AccessControl.FileSystemAccessRule($sid, 'FullControl', 'Allow')
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
    return $password
}

function Ensure-DatabaseAndLogin([string]$Database, [string]$Login, [string]$Password) {
    if ($Database -notin @('RepairServiceCenter', 'RepairServiceCenter_Test_20261015')) { throw 'Unexpected database name.' }
    if ($Login -notin @('repair_center_app', 'repair_center_test')) { throw 'Unexpected login name.' }
    $admin = Open-AdminConnection 'master'
    try {
        if ((Scalar-Sql $admin "SELECT CONVERT(int,SERVERPROPERTY('IsIntegratedSecurityOnly'))") -ne 0) {
            throw 'SQL authentication is disabled. Server authentication settings were not changed.'
        }
        Execute-Sql $admin "IF DB_ID(N'$Database') IS NULL EXEC(N'CREATE DATABASE [$Database]');"
        $escaped = $Password.Replace("'", "''")
        Execute-Sql $admin "IF NOT EXISTS (SELECT 1 FROM sys.server_principals WHERE name=N'$Login') CREATE LOGIN [$Login] WITH PASSWORD=N'$escaped', CHECK_POLICY=ON, DEFAULT_DATABASE=[$Database];"
    } finally { $admin.Dispose() }
}

function Initialize-ProjectSchema {
    $connection = Open-AdminConnection 'RepairServiceCenter'
    $transaction = $connection.BeginTransaction()
    try {
        Execute-Sql $connection "SET XACT_ABORT ON; DECLARE @r int; EXEC @r=sys.sp_getapplock @Resource=N'kz.servicecenter.schema', @LockMode='Exclusive', @LockOwner='Transaction', @LockTimeout=15000; IF @r<0 THROW 51000,N'Schema lock failed',1;" $transaction
        $versionTable = Scalar-Sql $connection "SELECT COUNT(*) FROM sys.tables WHERE object_id=OBJECT_ID(N'dbo.schema_version')" $transaction
        if ($versionTable -eq 0) {
            if ((Scalar-Sql $connection 'SELECT COUNT(*) FROM sys.objects WHERE is_ms_shipped=0' $transaction) -ne 0) {
                throw 'Refusing to initialize an existing unmarked database.'
            }
            foreach ($file in @('001-schema.sql', '002-views.sql', '003-procedures.sql', '004-user-accounts.sql', '005-part-categories.sql')) {
                $sql = [IO.File]::ReadAllText((Join-Path $projectRoot "src/main/resources/db/sqlserver/$file"), $utf8)
                foreach ($batch in [regex]::Split($sql, '(?im)^[\t ]*GO[\t ]*(?:--[^\r\n]*)?\r?$')) {
                    if ($batch.Trim()) { Execute-Sql $connection $batch $transaction }
                }
            }
            Execute-Sql $connection "INSERT INTO dbo.schema_version(singleton_id,application,version) VALUES (1,N'kz.servicecenter',3)" $transaction
        } elseif ((Scalar-Sql $connection "SELECT COUNT(*) FROM dbo.schema_version WHERE singleton_id=1 AND application=N'kz.servicecenter' AND version IN (1,2,3)" $transaction) -ne 1) {
            throw 'Unsupported project schema. No upgrade was attempted.'
        } elseif ((Scalar-Sql $connection 'SELECT version FROM dbo.schema_version WHERE singleton_id=1' $transaction) -eq 1) {
            Execute-Sql $connection ([IO.File]::ReadAllText((Join-Path $projectRoot 'src/main/resources/db/sqlserver/004-user-accounts.sql'), $utf8)) $transaction
            Execute-Sql $connection 'UPDATE dbo.schema_version SET version=2 WHERE singleton_id=1' $transaction
        }
        if ((Scalar-Sql $connection 'SELECT version FROM dbo.schema_version WHERE singleton_id=1' $transaction) -eq 2) {
            $categorySql = [IO.File]::ReadAllText((Join-Path $projectRoot 'src/main/resources/db/sqlserver/005-part-categories.sql'), $utf8)
            foreach ($batch in [regex]::Split($categorySql, '(?im)^[\t ]*GO[\t ]*(?:--[^\r\n]*)?\r?$')) {
                if ($batch.Trim()) { Execute-Sql $connection $batch $transaction }
            }
            Execute-Sql $connection 'UPDATE dbo.schema_version SET version=3 WHERE singleton_id=1' $transaction
        }
        $transaction.Commit()
    } catch {
        try { $transaction.Rollback() } catch { }
        throw
    } finally { $transaction.Dispose(); $connection.Dispose() }
}

$appSettings = Join-Path $projectRoot 'config/application.local.properties'
$appPassword = Get-ProjectPassword $appSettings 'repair_center_app' 'sqlserver.user' 'sqlserver.password' "sqlserver.database=RepairServiceCenter`nsqlserver.host=localhost`nsqlserver.port=1433`nsqlserver.encrypt=true`nsqlserver.trustServerCertificate=true`nsqlserver.integratedSecurity=false`n"
Ensure-DatabaseAndLogin 'RepairServiceCenter' 'repair_center_app' $appPassword
Initialize-ProjectSchema
$connection = Open-AdminConnection 'RepairServiceCenter'
try {
    Execute-Sql $connection ([IO.File]::ReadAllText((Join-Path $projectRoot 'src/main/resources/db/sqlserver/provision-roles.sql'), $utf8))
    Execute-Sql $connection "IF DATABASE_PRINCIPAL_ID(N'repair_center_app') IS NULL CREATE USER [repair_center_app] FOR LOGIN [repair_center_app]; ALTER ROLE repair_app ADD MEMBER [repair_center_app];"
} finally { $connection.Dispose() }
Write-Output 'RepairServiceCenter is ready. The application login has repair_app permissions; SQLite remains the default.'

if ($IncludeTestDatabase) {
    $testSettings = Join-Path $projectRoot 'data/sqlserver-test.local.properties'
    $testPassword = Get-ProjectPassword $testSettings 'repair_center_test' 'user' 'password' "url=jdbc:sqlserver://localhost:1433;databaseName=RepairServiceCenter_Test_20261015;encrypt=true;trustServerCertificate=true;loginTimeout=8`n"
    Ensure-DatabaseAndLogin 'RepairServiceCenter_Test_20261015' 'repair_center_test' $testPassword
    $connection = Open-AdminConnection 'RepairServiceCenter_Test_20261015'
    try {
        # This login owns ONLY the disposable integration-test database.
        Execute-Sql $connection "IF DATABASE_PRINCIPAL_ID(N'repair_center_test') IS NULL CREATE USER [repair_center_test] FOR LOGIN [repair_center_test]; ALTER ROLE db_owner ADD MEMBER [repair_center_test];"
    } finally { $connection.Dispose() }
    Write-Output 'RepairServiceCenter_Test_20261015 is ready with a separate test login.'
}
