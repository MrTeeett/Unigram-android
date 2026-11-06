# Android fork metadata

This directory records the exact Telegram Android upstream baseline, fork-owned
features, shared-contract snapshots and every intentional edit to an
upstream-owned file.

The current `org.unigram` Java namespace is permanent. The application is named
Unigram, published under Unigram LLC, with `org.unigram.messenger` as its base
`applicationId` and the existing beta/web variant suffixes. Upstream Telegram
library namespaces remain separate. Signing and push-service registration
require the application's own credentials.

The capability foundation itself changes no upstream-owned source file. The
optional-telemetry feature now adds the first bounded integration points; each
one is registered in `.fork/hooks.yml` with a conflict budget and acceptance
test. The fork-owned `UnigramNetworkGateway` composes those telemetry decisions with
the imported shared `NetworkPurpose` policy without adding a connection hook or
endpoint. Existing telemetry hooks expose no live route, so the adapter passes
an explicit missing route and denies instead of assuming a direct connection.
The policy lives under the permanent `org.unigram` namespace.

Run the non-compiling foundation checks from the repository root:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s .fork/tests -v
```

The provenance check is fail-closed and expects `nx-shared` next to this
checkout at the commit recorded in `.fork/contracts.lock.json`.
