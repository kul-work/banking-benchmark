$ErrorActionPreference = 'Continue'
$base = 'http://localhost:8081'
$H = 'Content-Type: application/json'
$customer = '3f1b7b0e-1d6a-4a7d-8b7c-2a1f4b9e6c11'

function Call($name, $method, $url, $body) {
    if ($null -ne $body) {
        $tmp = Join-Path $env:TEMP 'amp-req.json'
        [System.IO.File]::WriteAllText($tmp, $body)
        $out = curl.exe -s -w "`n%{http_code}" -X $method $url -H $H -d "@$tmp"
    } else {
        $out = curl.exe -s -w "`n%{http_code}" -X $method $url
    }
    $parts = @($out -split "`n")
    $script:lastCode = $parts[-1].Trim()
    $script:lastJson = ($parts[0..($parts.Count-2)] -join "`n").Trim()
    Write-Output "=== [$script:lastCode] $name"
    Write-Output $script:lastJson
}

# 1. create account (expect 201)
Call 'POST /accounts' 'POST' "$base/api/accounts" ('{{"customer_id":"{0}","currency":"EUR","initial_balance":1000.00}}' -f $customer)
$accountId = ($script:lastJson | ConvertFrom-Json).id

# 2. get account (expect 200, snake_case fields)
Call 'GET /accounts/{id}' 'GET' "$base/api/accounts/$accountId"

# 3. unknown account (expect 404 ACCOUNT_NOT_FOUND)
Call 'GET unknown account' 'GET' "$base/api/accounts/00000000-0000-0000-0000-000000000000"

# 4. unknown customer (expect 404 CUSTOMER_NOT_FOUND)
Call 'POST /accounts unknown customer' 'POST' "$base/api/accounts" '{"customer_id":"11111111-1111-1111-1111-111111111111","currency":"EUR","initial_balance":100}'

# 5. bad currency (expect 422 VALIDATION_ERROR)
Call 'POST /accounts bad currency' 'POST' "$base/api/accounts" ('{{"customer_id":"{0}","currency":"eur","initial_balance":100}}' -f $customer)

# 6. malformed body (expect 400 INVALID_REQUEST)
Call 'POST /accounts malformed body' 'POST' "$base/api/accounts" '{"customer_id":'

# 7. bad uuid in path (expect 400 INVALID_REQUEST)
Call 'GET /accounts/not-a-uuid' 'GET' "$base/api/accounts/not-a-uuid"

# 8. create hold 200 EUR (expect 201 ACTIVE)
Call 'POST /accounts/{id}/holds 200 EUR' 'POST' "$base/api/accounts/$accountId/holds" '{"payment_id":"d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b","amount":200.00,"currency":"EUR"}'
$holdId = ($script:lastJson | ConvertFrom-Json).hold_id

# 9. balances after hold (expect available 800, reserved 200)
Call 'GET account after hold' 'GET' "$base/api/accounts/$accountId"

# 10. insufficient funds (expect 422 INSUFFICIENT_FUNDS)
Call 'POST hold 5000 EUR' 'POST' "$base/api/accounts/$accountId/holds" '{"payment_id":"d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b","amount":5000.00,"currency":"EUR"}'

# 11. currency mismatch (expect 422 CURRENCY_MISMATCH)
Call 'POST hold 10 USD on EUR account' 'POST' "$base/api/accounts/$accountId/holds" '{"payment_id":"d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b","amount":10.00,"currency":"USD"}'

# 12. capture hold (expect 200 CAPTURED)
Call 'POST /holds/{id}/capture' 'POST' "$base/api/holds/$holdId/capture"

# 13. capture again (expect 422 INVALID_HOLD_STATE)
Call 'POST capture again' 'POST' "$base/api/holds/$holdId/capture"

# 14. balances after capture (expect available 800, reserved 0)
Call 'GET account after capture' 'GET' "$base/api/accounts/$accountId"

# 15. second hold 100 EUR then release (expect 201 then 200 RELEASED)
Call 'POST hold 100 EUR' 'POST' "$base/api/accounts/$accountId/holds" '{"payment_id":"d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b","amount":100.00,"currency":"EUR"}'
$hold2Id = ($script:lastJson | ConvertFrom-Json).hold_id
Call 'POST /holds/{id}/release' 'POST' "$base/api/holds/$hold2Id/release"

# 16. balances after release (expect available 900, reserved 0)
Call 'GET account after release' 'GET' "$base/api/accounts/$accountId"

# 17. unknown hold (expect 404 HOLD_NOT_FOUND)
Call 'POST capture unknown hold' 'POST' "$base/api/holds/00000000-0000-0000-0000-000000000000/capture"

# 18. /tables still works
Call 'GET /tables' 'GET' "$base/tables"

Write-Output "CLEANUP customer=$customer account=$accountId hold1=$holdId hold2=$hold2Id"
