[CmdletBinding()]
param([string]$SqliteFile = 'data/service-center.db', [string]$Maven = 'mvn', [string]$Java = 'java')

# The application login receives temporary ALTER permission ONLY for copying identities.
# Requires a Windows account administering the local project database.
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$settings = @{}
foreach ($line in [IO.File]::ReadAllLines((Join-Path $projectRoot 'config/application.local.properties'))) {
    if ($line -match '^([^#=]+)=(.*)$') { $settings[$matches[1].Trim()] = $matches[2] }
}
if ($settings['sqlserver.user'] -ne 'repair_center_app' -or $settings['sqlserver.database'] -ne 'RepairServiceCenter' -or $settings['sqlserver.host'] -ne 'localhost') {
    throw 'This wrapper supports only the dedicated local RepairServiceCenter database and login.'
}
$connection = New-Object System.Data.SqlClient.SqlConnection('Data Source=localhost;Initial Catalog=RepairServiceCenter;Integrated Security=True;Encrypt=True;TrustServerCertificate=True;Connect Timeout=8')
$connection.Open()
$granted = New-Object 'System.Collections.Generic.List[string]'
try {
    foreach ($table in @('clients','technicians','devices','repair_orders','order_items','parts')) {
        $check = $connection.CreateCommand()
        $check.CommandText = "SELECT COUNT(*) FROM sys.database_permissions WHERE grantee_principal_id=DATABASE_PRINCIPAL_ID(N'repair_center_app') AND major_id=OBJECT_ID(N'dbo.$table') AND permission_name=N'ALTER'"
        try { $hasExplicitPermission = [int]$check.ExecuteScalar() -ne 0 } finally { $check.Dispose() }
        if ($hasExplicitPermission) { throw 'Unexpected existing ALTER grant/deny; it has not been changed.' }
        $grant = $connection.CreateCommand()
        $grant.CommandText = "GRANT ALTER ON OBJECT::dbo.$table TO repair_center_app"
        try { [void]$grant.ExecuteNonQuery(); $granted.Add($table) } finally { $grant.Dispose() }
    }
    & (Join-Path $PSScriptRoot 'Run-DataTool.ps1') -Tool MigrateSqliteToSqlServer -Maven $Maven -Java $Java -DataArguments @($SqliteFile)
} finally {
    # Always remove only the grants made by this invocation, even when transfer fails.
    $revokeErrors = @()
    foreach ($table in $granted) {
        $revoke = $connection.CreateCommand()
        $revoke.CommandText = "REVOKE ALTER ON OBJECT::dbo.$table FROM repair_center_app"
        try { [void]$revoke.ExecuteNonQuery() } catch { $revokeErrors += $table } finally { $revoke.Dispose() }
    }
    $connection.Dispose()
    if ($revokeErrors.Count -ne 0) { throw 'Could not revoke temporary migration permissions. Ask the database administrator to revoke ALTER from repair_center_app.' }
}
