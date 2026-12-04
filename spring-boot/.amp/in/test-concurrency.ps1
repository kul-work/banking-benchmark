$ErrorActionPreference = 'Continue'
$base = 'http://localhost:8081'
$customer = '3f1b7b0e-1d6a-4a7d-8b7c-2a1f4b9e6c11'

function Call($name, $method, $url, $body) {
    if ($null -ne $body) {
        $tmp = Join-Path $env:TEMP 'amp-req.json'
        [System.IO.File]::WriteAllText($tmp, $body)
        $out = curl.exe -s -w "`n%{http_code}" -X $method $url -H 'Content-Type: application/json' -d "@$tmp"
    } else {
        $out = curl.exe -s -w "`n%{http_code}" -X $method $url
    }
    $parts = @($out -split "`n")
    $script:lastCode = $parts[-1].Trim()
    $script:lastJson = ($parts[0..($parts.Count-2)] -join "`n").Trim()
    Write-Output "=== [$script:lastCode] $name"
    Write-Output $script:lastJson
}

# account with 500 available
Call 'POST /accounts 500 EUR' 'POST' "$base/api/accounts" ('{{"customer_id":"{0}","currency":"EUR","initial_balance":500.00}}' -f $customer)
$acc2 = ($script:lastJson | ConvertFrom-Json).id

# 6 parallel holds of 100 on the same account
$holdBody = Join-Path $env:TEMP 'amp-hold.json'
[System.IO.File]::WriteAllText($holdBody, '{"payment_id":"d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b","amount":100.00,"currency":"EUR"}')
$jobs = 1..6 | ForEach-Object {
    Start-Job -ScriptBlock {
        param($url, $bodyFile)
        curl.exe -s -w "%{http_code}" -X POST $url -H 'Content-Type: application/json' -d "@$bodyFile"
    } -ArgumentList "$base/api/accounts/$acc2/holds", $holdBody
}
$codes = $jobs | Wait-Job | Receive-Job
$jobs | Remove-Job
Write-Output "=== parallel hold status codes:"
$codes | ForEach-Object { Write-Output "  $_" }

Call 'GET account after parallel holds' 'GET' "$base/api/accounts/$acc2"
Write-Output "CONCURRENCY-ACCOUNT $acc2"
