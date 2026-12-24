# Security

## Reporting a problem
Please don’t open a public issue for a security problem. Use
[Report a vulnerability](https://github.com/SarcasticSphinx/relay/security/advisories/new) instead, which only the maintainer can read.
Say which app and version it is, and how to see the problem.

Only the latest release gets fixes.

## How Relay protects what it sends
Everything between paired devices is encrypted with keys only those two have. [PROTOCOL.md](PROTOCOL.md) describes this in full.

## Checking a download
Every release has a file `SHA256SUMS.txt`. Put it in the same folder as the downloads and run:

```bash
shasum -a 256 --ignore-missing -c SHA256SUMS.txt
```

The apps are signed with Relay’s own keys, not registered with Apple or Microsoft. That is why both systems warn when you open them the first
time.
