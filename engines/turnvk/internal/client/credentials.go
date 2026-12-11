package client

import "context"

// Credential is the ephemeral TURN credential used for one allocation
// attempt. The engine deliberately treats it as opaque authentication
// material and never logs it.
type Credential struct {
	Username string
	Password string
}

// CredentialProvider supplies TURN credentials for initial allocation and
// rotation. Implementations may re-read or re-harvest credentials outside
// the engine; harvest logic itself intentionally does not live here.
type CredentialProvider interface {
	Credentials(ctx context.Context) (Credential, error)
}
