#!/bin/zsh
# Runs the Mac's real protocol code against the phone's.
set -e
cd "${0:A:h}/.."
mkdir -p tests/build
javac -d tests/build android/src/dev/relayapp/{Frames,Crypto,Link,LoginCode,Copied,FileWire,NearbySession,NearbyWire,GuestWire,Mux,About,Trip,Lengths,Hole,Cameras}.java tests/{TestPeer,CodeTest}.java &
swiftc -swift-version 5 mac/Sources/{Frames,Link,FileWire,Mux,About,Nearby,PhoneVisit,Delivery,Card}.swift tests/main.swift -o tests/build/link-test
wait $!
java -cp tests/build dev.relayapp.CodeTest
cd tests/build
rm -rf files-*(N/)
parts=("link" "files" "difficult files" "from phones" "to phones")
for part in $parts; do (s=$SECONDS; ./link-test . "$part" > "$part.txt" 2>&1; echo "$part: $((SECONDS - s)) s" >&2) & done
wait
cat *.txt
# Every part ends with its result.
[[ $(tail -qn 1 *.txt | grep -c "ALL PASSED") == $#parts ]] && ! grep -q FAIL *.txt && echo "EVERYTHING PASSED"
