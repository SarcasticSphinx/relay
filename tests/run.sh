#!/bin/zsh
# Runs the Mac's real protocol code against the phone's.
set -e
cd "${0:A:h}/.."
mkdir -p tests/build
javac -d tests/build android/src/dev/relayapp/{Frames,Crypto,Link,LoginCode,Copied,FileWire,NearbySession,NearbyWire,GuestWire,Mux,About,Trip,Lengths,Hole,Cameras,Drop,Roman,English,Marks,Ends,Slips,Names,Details,Learned,Words,Loudness,KeylessNear,Proper}.java tests/{TestPeer,CodeTest,KeylessTest,RulesTest}.java &
swiftc -swift-version 5 mac/Sources/{Frames,Link,FileWire,Mux,About,Nearby,PhoneVisit,Delivery,Card}.swift tests/main.swift -o tests/build/link-test
J=$!
mkdir -p tests/build/{rules,typing}
cp tests/rules.swift tests/build/rules/main.swift
cp tests/typing.swift tests/build/typing/main.swift
swiftc -swift-version 5 mac/Sources/Keyless{Text,Lists}.swift tests/build/rules/main.swift -o tests/build/rules-test &
P=$!
swiftc -swift-version 5 mac/Sources/{Typist,HoldKey,KeylessNear}.swift tests/build/typing/main.swift -o tests/build/typing-test
wait $J
wait $P
java -cp tests/build dev.relayapp.CodeTest
java -cp tests/build dev.relayapp.KeylessTest android/keyless/lists
java -cp tests/build dev.relayapp.RulesTest android/keyless/lists tests/rules.txt > tests/build/rules.phone
tests/build/rules-test android/keyless/lists tests/rules.txt tests/build/rules.phone
tests/build/typing-test
cd tests/build
rm -rf files-*(N/)
parts=("link" "files" "difficult files" "from phones" "to phones")
for part in $parts; do (s=$SECONDS; ./link-test . "$part" > "$part.txt" 2>&1; echo "$part: $((SECONDS - s)) s" >&2) & done
wait
cat *.txt
# Every part ends with its result.
[[ $(tail -qn 1 *.txt | grep -c "ALL PASSED") == $#parts ]] && ! grep -q FAIL *.txt && echo "EVERYTHING PASSED"
