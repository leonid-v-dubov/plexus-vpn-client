# windowsService shell

Privileged Windows tunnel service process. It will own wintun, WFP leak protection, route management and engine process supervision. The UI communicates with it only through the versioned `tunnel-contract` IPC boundary; no in-process shortcut is permitted.
