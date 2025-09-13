param([ValidateSet('evidence','target')][string]$Capture='evidence')
$ErrorActionPreference='Stop'
$run=[guid]::NewGuid().ToString('N')
$env:JAVA_TOOL_OPTIONS="-Dledger.probe=true -Dledger.testId=$run"
$id=[guid]::NewGuid().ToString()
foreach($round in 1,2){
 $start=Get-Date
 $log="evidence\$run-$round.log"
 $psi=New-Object System.Diagnostics.ProcessStartInfo
 $psi.FileName=$env:ComSpec
 $psi.Arguments="/d /c run.bat > $log 2>&1"
 $psi.WorkingDirectory=$pwd.Path
 $psi.UseShellExecute=$false
 $psi.CreateNoWindow=$true
 $proc=[Diagnostics.Process]::Start($psi)
 $signal=$null
 try {
  for($i=0;$i -lt 180;$i++){
   if($proc.HasExited){Get-Content $log -Tail 20; throw 'Launcher exited'}
   $signal=Get-ChildItem .runtime -Filter "probe-$run-*" | Where-Object {$_.LastWriteTime -gt $start -and $_.Name -match '^probe-[a-f0-9]+-\d+$' -and $_.Length} | Select-Object -First 1
   if($signal){break}
   Start-Sleep -Milliseconds 500
  }
  if(!$signal){throw 'Startup timeout'}
  $url="http://127.0.0.1:$(Get-Content $signal.FullName)"
  function Send-Ledger($key,$kind,$amount,$refId=$null,$expected=200){
   $body=@{request=$key;kind=$kind;src='Atlas';dst='Birch';currency='USD';units=$amount;ref=$refId}|ConvertTo-Json
   try{
    $resp=Invoke-RestMethod "$url/api/instructions" -Method Post -ContentType application/json -Headers @{'X-Lab'='local'} -Body $body
    if($expected -ne 200){throw 'Expected rejection'}
    return $resp.seq
   }catch{if($expected -eq 200 -or [int]$_.Exception.Response.StatusCode -ne $expected){throw}}
  }
  if($round -eq 1){
   if((Send-Ledger $id TRANSFER 12500) -ne 1){throw 'first sequence'}
   $h=[guid]::NewGuid().ToString()
   Send-Ledger $h HOLD 5000
   Send-Ledger ([guid]::NewGuid().ToString()) CAPTURE 5000 $h
   Send-Ledger ([guid]::NewGuid().ToString()) HOLD 3200
   Send-Ledger $id TRANSFER 200 $null 409
   Send-Ledger ([guid]::NewGuid().ToString()) TRANSFER 0 $null 400
   Send-Ledger ([guid]::NewGuid().ToString()) TRANSFER 2.2 $null 400
   Send-Ledger ([guid]::NewGuid().ToString()) TRANSFER 100000 $null 409
  }
  if((Send-Ledger $id TRANSFER 12500) -ne 1){throw 'duplicate'}
  $d=Invoke-RestMethod "$url/api/state"
  $past=Invoke-RestMethod "$url/api/state?at=2"
  if(!$d.valid -or $d.head -ne 4 -or $d.holds.Count -ne 1 -or $d.balances[0].posted -ne 82500 -or $past.balances[0].held -ne 5000 -or $past.balances[0].posted -ne 87500){throw 'ledger mismatch'}
  Write-Output "Round $round verified journal, holds, history and idempotency"
  if($round -eq 2){
   foreach($mode in 'light','dark'){
    $edge='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
    $argsList="--headless --disable-gpu --disable-background-networking --no-first-run --user-data-dir=""$pwd\.runtime\$run-$mode"" --window-size=1400,950 --virtual-time-budget=3000 --screenshot=""$pwd\$Capture\$mode.png"" $url/#$mode"
    $browser=Start-Process -FilePath $edge -WindowStyle Hidden -ArgumentList $argsList -PassThru
    if(!$browser.WaitForExit(30000) -or !(Test-Path "$Capture/$mode.png")){throw 'Capture failed'}
   }
  }
 } finally {
  if($signal){New-Item -ItemType File ($signal.FullName+'.stop') | Out-Null}
  if(!$proc.WaitForExit(30000)){throw 'Shutdown timeout'}
  Write-Output "Launcher exit $($proc.ExitCode) in $(((Get-Date)-$start).TotalSeconds)s $log"
  if($proc.ExitCode -ne 0){throw 'Launcher failed'}
 }
}
