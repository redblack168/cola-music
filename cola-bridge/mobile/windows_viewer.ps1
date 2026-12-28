# Windows PowerShell 5.1. The private launcher sets COLA_NAS, COLA_USER and
# COLA_HOSTKEY to the NAS address, account and verified public SSH host key.
# It invokes the NAS viewer directly. Only the SSH client handles NAS login.
$ErrorActionPreference = 'Stop'
$ssh = Join-Path $env:SystemRoot 'System32\OpenSSH\ssh.exe'
if (!(Test-Path -LiteralPath $ssh)) { throw 'Windows OpenSSH Client is required.' }
$pin = [IO.Path]::GetTempFileName()
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,48765)
$proc = [Diagnostics.Process]::new()
$running = $false
$client = $null
$rc = 1
try {
    $listener.ExclusiveAddressUse = $true
    $listener.Start()
    [IO.File]::WriteAllText($pin, ($env:COLA_NAS + ' ssh-ed25519 ' + $env:COLA_HOSTKEY + [char]10), [Text.Encoding]::ASCII)
    $known = [string][char]34 + 'UserKnownHostsFile=' + [char]39 + $pin.Replace('\','/') + [char]39 + [char]34
    $proc.StartInfo.FileName = $ssh
    $proc.StartInfo.UseShellExecute = $false
    $proc.StartInfo.RedirectStandardInput = $true
    $proc.StartInfo.RedirectStandardOutput = $true
    $proc.StartInfo.Arguments = '-T -F NUL -o ' + $known + ' -o GlobalKnownHostsFile=NUL -o StrictHostKeyChecking=yes -o UpdateHostKeys=no -o ForwardAgent=no -o ConnectTimeout=10 -o ServerAliveInterval=20 ' + $env:COLA_USER + '@' + $env:COLA_NAS + ' docker exec -i cola-dic-dic-1 python -IBu /app/dic_console.py'
    $running = $proc.Start()
    $fromNAS = $proc.StandardOutput.BaseStream
    $toNAS = $proc.StandardInput.BaseStream
    $hello = ''
    while ($hello.Length -lt 96) {
        $b = $fromNAS.ReadByte()
        if ($b -lt 0) { $proc.WaitForExit(); exit $proc.ExitCode }
        if ($b -eq 10) { break }
        $hello += [char]$b
    }
    if ($hello -cnotmatch '^COLA1 ([0-9]{1,8}) ([0-9a-f]{48})$') { throw 'Unexpected response from the NAS viewer.' }
    $length = [int]$Matches[1]
    $path = '/' + $Matches[2]
    if ($length -lt 256 -or $length -gt 8388608) { throw 'Unexpected viewer size.' }
    $page = [byte[]]::new($length)
    $offset = 0
    while ($offset -lt $length) {
        $n = $fromNAS.Read($page,$offset,($length-$offset))
        if (!$n) { throw 'Viewer transfer interrupted.' }
        $offset += $n
    }
    Write-Host 'Opening the private viewer. Keep this terminal open until sign-in is verified.'
    $origin = 'http://127.0.0.1:48765'
    Start-Process ($origin + $path)
    $end = [DateTime]::UtcNow.AddSeconds(85)
    $sent = $false
    while ([DateTime]::UtcNow -lt $end -and !$proc.HasExited) {
        if (!$listener.Pending()) { Start-Sleep -Milliseconds 50; continue }
        $client = $listener.AcceptTcpClient()
        $client.ReceiveTimeout = 2000
        $stream = $client.GetStream()
        $request = ''
        try {
            while ($request.Length -lt 8192) {
                $b = $stream.ReadByte()
                if ($b -lt 0) { break }
                $request += [char]$b
                if ($request.EndsWith([Environment]::NewLine + [Environment]::NewLine)) { break }
            }
        } catch { $client.Close(); continue }
        $lines = $request.Split([char]10)
        $first = $lines[0].Trim()
        $rightHost = $lines.Trim() -contains 'Host: 127.0.0.1:48765'
        if ($rightHost -and !$sent -and $first -ceq ('GET ' + $path + ' HTTP/1.1')) {
            $stream.Write($page,0,$length)
            $sent = $true
        }
        if ($rightHost -and $sent -and $first -ceq ('GET ' + $path + '/display HTTP/1.1') -and $lines.Trim() -contains ('Origin: ' + $origin)) {
            $listener.Stop()
            $client.ReceiveTimeout = 0
            $bytes = [Text.Encoding]::ASCII.GetBytes($request)
            $toNAS.Write($bytes,0,$bytes.Length)
            $toNAS.Flush()
            $a = $stream.CopyToAsync($toNAS)
            $b = $fromNAS.CopyToAsync($stream)
            [void][Threading.Tasks.Task]::WaitAny([Threading.Tasks.Task[]]@($a,$b),610000)
            $client.Close()
            $toNAS.Close()
            if ($proc.WaitForExit(7000)) { $rc = $proc.ExitCode }
            break
        }
        $client.Close()
    }
} finally {
    if ($client) { $client.Close() }
    $listener.Stop()
    if ($running -and !$proc.HasExited) { $proc.Kill() }
    $proc.Dispose()
    [IO.File]::Delete($pin)
}
exit $rc
