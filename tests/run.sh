#!/bin/zsh
# Runs the Mac's real protocol code against the phone's.
set -e
cd "${0:A:h}/.."
mkdir -p tests/build
javac -d tests/build android/src/dev/clipbridge/{Frames,Crypto,Link,LoginCode,FileWire,NearbySession,NearbyWire,GuestWire}.java tests/{TestPeer,CodeTest}.java &
swiftc -swift-version 5 mac/Sources/{Frames,Link,FileWire,Nearby,PhoneVisit}.swift tests/main.swift -o tests/build/link-test
wait $!
java -cp tests/build dev.clipbridge.CodeTest
cd tests/build
parts=("link" "files" "from phones" "to phones")
for part in $parts; do ./link-test . "$part" > "$part.txt" 2>&1 & done
wait
cat *.txt
# Every part ends with its result.
[[ $(tail -qn 1 *.txt | grep -c "ALL PASSED") == $#parts ]] && ! grep -q FAIL *.txt && echo "EVERYTHING PASSED"
