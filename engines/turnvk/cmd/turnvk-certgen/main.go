// turnvk-certgen provisions the stable terminator media identity: one
// self-signed certificate/key PEM pair plus the SHA-256 fingerprint the
// subscription metadata pins client-side. Run once per terminator host
// (or centrally and copy the pair); the printed fingerprint goes into the
// subscription renderer configuration.
package main

import (
	"flag"
	"fmt"
	"os"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
)

func main() {
	var (
		certPath = flag.String("cert-out", "turnvk-cert.pem", "certificate PEM output path")
		keyPath  = flag.String("key-out", "turnvk-key.pem", "private key PEM output path")
		force    = flag.Bool("force", false, "overwrite existing output files")
	)
	flag.Parse()
	for _, path := range []string{*certPath, *keyPath} {
		if _, err := os.Stat(path); err == nil && !*force {
			fmt.Fprintf(os.Stderr, "%s already exists (use -force to overwrite — rotating the certificate invalidates every published fingerprint)\n", path)
			os.Exit(2)
		}
	}
	cert, err := media.GeneratePersistentCertificate()
	if err != nil {
		fmt.Fprintf(os.Stderr, "generate certificate: %v\n", err)
		os.Exit(1)
	}
	if err := media.WriteCertificatePEM(cert, *certPath, *keyPath); err != nil {
		fmt.Fprintf(os.Stderr, "write pem: %v\n", err)
		os.Exit(1)
	}
	fp, err := media.FingerprintHex(cert)
	if err != nil {
		fmt.Fprintf(os.Stderr, "fingerprint: %v\n", err)
		os.Exit(1)
	}
	fmt.Printf("certificate: %s\nkey: %s\nfingerprint: %s\n", *certPath, *keyPath, fp)
}
