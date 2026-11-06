# Embedded Xray proxy

## Android DNS regression — 19 October 2026

The app proxy now retains libXray's default Android libc resolver instead of
forcing Go DNS through the first address from LinkProperties. Android owns DNS
server selection, fallback, Private DNS and the current VPN policy. The packaged
arm64 library includes the libc getaddrinfo entry point; no public DNS service,
VPN bypass or subscription-node rewrite is introduced.

On the connected Android 16 phone, repeated batch and individual HTTPS checks
left five of six nodes unavailable. The first failing node's unchanged outbound
worked with libXray 26.10.10 on the host. On the phone, temporarily replacing only
its hostname with the system-resolved IPv4 address made the same HTTPS check
pass at 445 ms. The local override was reset afterwards. The default network
was Wi-Fi without a VPN; its first advertised DNS address was IPv6 link-local.
This establishes the hostname-resolution failure, but does not by itself prove
that the first DNS server was unreachable.

The resolver change is source-reviewed; the installed Release APK still
contains the old override. After rebuilding, repeat the original six-node check
without IP overrides, connect through the previously failing hostname node,
and cover Wi-Fi/mobile transitions, IPv6-only DNS, Private DNS and VPN app
inclusions/exclusions. The existing source checks do not execute Android DNS.
Resolver behavior is documented in the primary sources:
[Go's Android resolver selection](https://go.dev/src/net/conf.go) and
[libXray's resolver override](https://github.com/XTLS/libXray/blob/main/dns/resolver.go).

## Independent auto-start — 19 October 2026

The former Subscriptions entry and page title are now Xray settings. Manual
stop and external proxy-change notifications no longer write the automatic
preference; only the Auto-start switch changes it. Stop still cancels the
active core or pending launch, then re-evaluates the existing delayed fallback.
After building, verify the master switch, native SOCKS5/MTProto selection,
recovery before the delay and persistence after restart with auto-start on and
off. This change is source-checked only; device runtime acceptance is pending.
Related implementation: [Desktop](../../../nx-desktop/.fork/docs/xray-proxy.md).

Settings → Data and Storage → Proxy Settings (also available through the Unigram
Proxies shortcut). Xray nodes extend Telegram's standard list: tap a row to
connect, use its information button or long press to edit/test/reset the node.
The standard master switch disables the active proxy and preserves Xray auto-start;
choosing a native SOCKS5/MTProto row releases Xray first. Add Proxy offers the
native protocols or Xray links/subscription. Test all Xray proxies is visible
below Xray settings when nodes exist and checks all sources; their HTTPS
latencies appear in the existing node rows. The action is disabled during a
pending operation or native multi-selection. Xray settings opens native settings
for sources, refresh, manual latency, automatic activation/delay and the shared
Mini Apps/browser switch. Nodes use Telegram's existing status/ping row; there
are no per-node switches or per-node action rows. Xray change events coalesce
into one refresh, preserve the visible stable row/offset and do not start native
proxy checks. An ordinary screen visit retains Telegram's native checks.

Add Proxy and Xray settings also offer Add from QR code. Telegram's native
scanner accepts a live camera QR or an image chosen from the gallery. Camera
permission is requested on entry; a denied or unavailable camera does not block
gallery import. Decoding is local and fills the source form for review; only
Save imports/fetches the source, and scanning never enables a proxy. Invalid
input keeps the form and decoded text. Camera frames are bounded to 1280 pixels
on the longest side, one decode per generation with a 500 ms retry; gallery
images are sampled to 2048 pixels. Leaving/pausing the scanner releases its
camera/display flag, cancels capture scheduling and discards old frame results.
Pending gallery results can be delivered on resume without camera permission.

The node information menu opens a native structured editor with endpoint,
credentials, transport, TLS/Reality and multiplexing fields. Transport-specific
controls include gRPC serviceName/authority/multiMode and XHTTP host/path/mode.
Save and Save and connect are separate actions. Existing flat and legacy nested
endpoint formats are retained; unedited keys, XHTTP download settings and
Hysteria masks survive. Advanced JSON remains a separate explicit menu action.
All saves use the same sandbox and native conversion checks as before. A failed
save keeps the fields; cancelling a pending save discards its late result.

This is an app-local proxy, without
Android VpnService, TUN, root, changes to system routes, or VPN permissions.
An existing VPN remains in control of the OS network. Xray outbound and DNS
sockets follow that default network, including the VPN's policy. It does not
bypass a VPN's app exclusions or a VPN that itself has no connectivity.

The official libXray v26.10.10/API3 core runs in-process. It exposes random
loopback SOCKS and HTTP ports with fresh credentials on each start. Telegram
accounts use the SOCKS route; Unigram sync HTTPS/model downloads use authenticated
HTTP scoped to their OkHttp clients. There is no JVM-wide authenticator or
system proxy change. Other programs are unaffected. External browsers, local
AI endpoints, and other transports that do not honor the app proxy remain
outside this route. Calls use the existing Telegram SOCKS
support; this does not promise that every call's UDP traffic is tunneled.

Manual activation persists on this device. Automatic activation is opt-in:
after a configurable 1..300 seconds (default 15) of a pending Telegram connection, with an OS network and no
connected account, start the selected node. A connected account or offline
network cancels the pending timer. Startup failure backs off for five minutes.
The proxy remains enabled after recovery. Explicit disable or selection of a
native proxy preserves automatic activation, which is controlled only by its
own switch. After a manual stop, the connection state is evaluated again:
a pending connection can restart Xray after the configured delay, while a
working connection cancels the timer. No periodic direct-connect probes, VPN service,
foreground service, alarm, wake lock or fast reconnect poll is added.

Up to eight sources can contain an HTTPS subscription URL or pasted Xray node
links/JSON. Each response and projected node list is limited to 2 MiB and 256
nodes, with an 8 MiB limit across saved sources. libXray handles
Base64 subscriptions and modern share links. Legacy VMess Base64(JSON) and
Clash/Mihomo configurations are not supported by the pinned converter.
Only projected proxy outbounds are retained; remote root listeners, routing,
environment, TUN, reverse proxy, interface/dialer settings, file certificates
and disabled TLS verification cannot enter the app configuration. Unsupported
nodes are skipped. Safe XHTTP downloadSettings and Hysteria2 Salamander/UDPHop
transport masks are retained; active TCP masks and file/interface settings are
rejected. Duplicate entries remain visible with distinct occurrence IDs. A
response with no usable nodes never replaces saved nodes. The list shows the
accepted/input counts; a skipped entry may have been rejected by the native
converter or the app sandbox. Changing a source URL validates and loads the new
HTTPS URL before replacing the old source; failure retains the old URL and nodes.

Refresh is manual or opt-in every 1..168 hours (default 12), while the Unigram
process runs; it does not wake a stopped app. Due sources are processed as one
bounded batch. HTTPS certificates are checked; redirects are rejected.
ETag/304 avoids repeated conversion. An old projection revision forces one full
reload after importer upgrades, so HTTP 304 cannot retain a previously filtered
list. Later refreshes resume ETag revalidation. Failed updates preserve previous nodes
and use 15-minute exponential backoff capped at six hours, including updates
rejected by the storage limit. Node identity ignores display names. Duplicate
entries have occurrence suffixes; reordering distinct entries retains selection.
If a selected node is removed, the first remaining node is selected and the
active core restarts. Deleting the last active node stops the core.

Each node has an edit/test action. The editor accepts one JSON outbound and
validates it through the same sandbox and native builder as imports. Edits are
local overrides keyed by the original node ID; they survive subscription refresh
while that ID remains, and can be reset. A removed/replaced original prunes its
override. Editing the selected active node restarts the core. Editor errors keep
the text, and settings refresh preserves the list's scroll position.

Availability tests are manual, for one node or all nodes. The visible delay is
an HTTPS HEAD to https://cp.cloudflare.com/ through the actual outbound,
including connection setup, not an ICMP RTT. Results are kept only in memory.
The core's pingBatch API cannot coexist with its managed active instance: after
a confirmation, the serialized worker temporarily stops that instance while
keeping the existing localhost app route, then restores its exact configuration
and ports. Requests can fail/reconnect during the pause. The native API creates
a temporary probe instance in the same process while the managed core is stopped.
Tests use groups of at most five with a three-second request
timeout; no new group starts after 60 seconds. Native build/close/restore can
take longer, so this is an admission bound, not an operation deadline. A queued
cancelled test does not pause the core; cancellation during native work discards
late results and waits for cleanup. Disable/node selection invalidates restoration
of the old instance. The current desired selection can start after cleanup.

## Mini Apps and browser

One opt-in setting covers all app WebViews using AndroidX WebKit ProxyController
(feature PROXY_OVERRIDE required). It changes only this application's WebViews,
with an authenticated HTTP loopback listener in the same core. It leaves the
system proxy and phone VPN intact. New navigation waits for the asynchronous
override callback; stop/destroy cancels deferred navigation and reload preserves
a newer queued destination. An override failure stops pending loads instead of
silently sending them directly. A missing provider callback times out after ten
seconds and blocks new loads until a late callback resolves it. Pending views
are capped at 32. No retry poll or background timer is added.

Proxy auth is supplied only for the core's proxy realm and a random per-route
.localhost hostname (Chromium resolves it locally); arbitrary origin auth does
not receive the credentials. Reopen existing Mini Apps/browser pages after
changing the setting. Ordinary HTTP(S) WebView navigation, subresources and
fetches use that route. Native metadata/download paths, the existing TON-specific
interceptor, external browsers, and WebRTC/other UDP behavior are not a guarantee
of this WebView HTTP override. The upstream browser's direct initial-request
optimization is bypassed while the WebView Xray route is selected.

The current proxy is journaled before installing the local route, and recovered
on disable/restart. A manual external proxy selection stops Xray without
replacing that selection. Subscription URLs/credentials, the recovery journal
and selected node are local `unigram_xray` preferences under the existing profile
encryption policy. They are excluded from the settings-transfer catalogs.
Logs and error messages never contain URLs, rejected node text, core error
strings or credentials. Cancellation prevents queued conversions and aborts
active HTTP. An already-running native conversion may finish before the queued
core stop; input is bounded and its result is discarded after cancellation.

## Building

`.fork/gradle/xray.gradle` makes the pinned core a mandatory dependency. The
standard-library-only fetch helper verifies the official release archive's
published SHA256, then atomically installs its sole AAR. No runtime download of
executable code occurs. An unavailable/mismatched artifact fails the build.

For offline builds, provision the official ZIP before Gradle:

```powershell
python .fork/tools/fetch_xray.py android build/unigram-xray/libXray.aar --archive PATH_TO_OFFICIAL_ZIP
```

The AAR supplies all supported Android ABIs and 16 KiB page alignment. Validate
these properties in the final APK when the real artifact is available; a
compile-only API stub is not evidence of a working native core. Native notices
and links to the unmodified corresponding sources are packaged under assets.

## Acceptance

Check import/update/304/failure/cancellation/empty/oversize responses, seven-node
XHTTP/gRPC/Hysteria2 input, duplicate rows, source URL replacement, local edits/
refresh/reset, visible HTTPS delays, pause/restore/cancel, scroll retention,
stable selection, source removal, manual override, restart recovery, port
collision, multi-account states and configurable auto-start. Check WebView
proxy auth, two simultaneous views, load-stop/reload/destroy, rapid toggles,
timeout/late callback and reopening. On a physical phone,
check messaging/media with VPN off and with an existing VPN on; confirm other
apps and the VPN session remain unchanged and listener authentication rejects
foreign clients. Measure disable-to-stopped latency during conversion, then
capture comparable foreground and background energy scenarios. Static review
does not establish measured battery consumption or VPN runtime compatibility.
