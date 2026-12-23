#!/bin/zsh
# Makes the certificate Relay is signed with, once. macOS recognises updates by it, so permissions stay.
# Keep signing.keychain-db and signing.password: with a new certificate, macOS asks for the permissions again.
set -e
cd "${0:A:h}"
[ -f signing.keychain-db ] && exit 0
umask 077
T=$(mktemp -d); trap 'rm -rf $T' EXIT
/usr/bin/openssl rand -hex 24 | tr -d '\n' > signing.password
PW=$(cat signing.password)
cat > $T/c.cnf <<'C'
[req]
distinguished_name = dn
x509_extensions = ext
prompt = no
[dn]
CN = Relay Signing
[ext]
basicConstraints = critical,CA:false
keyUsage = critical,digitalSignature
extendedKeyUsage = critical,codeSigning
C
/usr/bin/openssl req -x509 -newkey rsa:2048 -nodes -days 7300 -config $T/c.cnf -keyout $T/k.pem -out $T/c.pem 2>/dev/null
/usr/bin/openssl pkcs12 -export -inkey $T/k.pem -in $T/c.pem -out $T/i.p12 -passout file:signing.password
K="$PWD/signing.keychain-db"
security create-keychain -p "$PW" "$K"
security import $T/i.p12 -k "$K" -P "$PW" -T /usr/bin/codesign >/dev/null
security set-key-partition-list -S apple-tool:,apple: -s -k "$PW" "$K" >/dev/null 2>&1
echo "Created the signing certificate"
