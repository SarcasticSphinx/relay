#!/bin/zsh
# Builds build/RelayTest.exe on the Mac, and first tests its half of the protocol against the phone's real code.
# Uses only the Go packages that are on this Mac already; nothing is downloaded.
set -e
cd "${0:A:h}"
export GOPROXY=off GOTOOLCHAIN=local GOFLAGS=-mod=mod GONOSUMDB='*'
A=../android/src/dev/clipbridge; M=$(go env GOMODCACHE)
rm -rf build/peer build/try; mkdir -p build/peer build/try
javac -d build/peer $A/{Frames,Crypto,Link,LoginCode,FileWire,NearbySession,NearbyWire,GuestWire,Mux,About}.java ../tests/TestPeer.java
cp link.go link_test.go build/try/
print 'module relaytest\n\ngo 1.25.0' > build/try/go.mod
print 'package main\n\nfunc main() {}' > build/try/main.go
(cd build/try && PEER=$PWD/../peer go test -count=1 ./...)
# The packages are linked to a neutral place, because Go writes their paths into the program.
cp go.mod build/offline.mod; rm -rf build/packages; mkdir -p build/packages
for p in golang.org/x/sys@v0.23.0 github.com/go-ole/go-ole@v1.2.6 github.com/saltosystems/winrt-go@v0.0.0-20261015065339-8ef619c103a3; do
  n=${${p%@*}:t}; cp -R $M/$p build/packages/$n; chmod -R u+w build/packages/$n
  print "replace ${p%@*} => ./build/packages/$n" >> build/offline.mod
done
export CGO_ENABLED=0 GOOS=windows GOARCH=amd64
go vet -modfile=build/offline.mod -unsafeptr=false .
go build -buildvcs=false -modfile=build/offline.mod -trimpath -ldflags "-s -w" -o build/RelayTest.exe .
echo "Built windows-test/build/RelayTest.exe"
