# Linqavo 1.2.1 subnet preview

This experimental Android build uses application ID `io.relay.fork.subnets` and a separate signing key, to keep the installed 1.2.0 build intact. Stop sharing in the original app before opening the preview; the two sharing servers use the same ports. Pair the existing tablet client with the preview's new trust identity.

In the sharing phone's Settings > Connection, toggle **Private subnet routing** while not sharing. It defaults off. Changes apply to the next sharing session; stopping sharing closes prior forwarded flows.

When enabled, approved peers may access RFC1918 IPv4 networks and the 100.64.0.0/10 CGNAT range (including Tailscale) reachable from the sharing phone's Android default routing policy. This can allow peers to access private services reachable by the phone; enable only for trusted devices. The Linqavo peer tunnel (10.13.37.0/24), loopback, link-local, non-unicast, IPv6 and other special ranges remain blocked. Self-address detection is best effort on Android, which can restrict interface enumeration.

The existing Android client already uses a full IPv4 tunnel. No change to the tablet's APK or IPv6 behavior is required. Private network access still depends on the phone's actual routes and any VPN ACLs. This is an opt-in destination policy, not a kernel subnet router or a route advertisement. TCP and UDP are forwarded, not general ICMP.

Physical device validation is required before promote/merge. Preview package and version/signing changes are branch-only.
