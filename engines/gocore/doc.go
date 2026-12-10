// Package gocore pins the single combined Go runtime shipped in the Android
// app: libXray (xray-core), amneziawg-go and the vkturn shim are bound by one
// gomobile invocation into one libgojni.so, because two independently built
// Go runtimes must not share a process.
package gocore

import (
	_ "github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/mobile"
	_ "github.com/xtls/libxray"
	_ "golang.org/x/mobile/bind"

	_ "github.com/leonid-v-dubov/plexus-vpn-client/engines/gocore/awgmobile"
)
