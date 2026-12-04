# AmneziaWG engine shell

The AWG adapter is deliberately not integrated in WS-G because loading a second independently built Go runtime into the same Android process is unsafe. The phase-0 AWG spike must either use a separate process or a single combined Go build. See the WS-G findings for the engine-runtime rationale.
