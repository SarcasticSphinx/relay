#!/bin/zsh
# Runs the Mac's real protocol code against the phone's.
set -e
cd "${0:A:h}/.."
mkdir -p tests/build
javac -d tests/build android/src/dev/clipbridge/{Frames,Crypto,Link,LoginCode,FileWire,NearbyWire}.java tests/{TestPeer,CodeTest}.java &
swiftc -swift-version 5 mac/Sources/{Frames,Link,FileWire,Nearby}.swift tests/main.swift -o tests/build/link-test
wait $!
java -cp tests/build dev.clipbridge.CodeTest
tests/build/link-test tests/build
